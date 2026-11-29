package com.shizuku.filemanager.fs

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.media.MediaMetadataRetriever
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.shizuku.filemanager.model.FileKind
import com.shizuku.filemanager.model.LinkServerConfig
import com.shizuku.filemanager.model.detectFileKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Collections

/**
 * 高性能缩略图与图标异步加载器（带 ImageBitmap 同步缓存、并发限流与失败负缓存）
 * 支持：本机图片缩略图、视频预览帧、音乐专辑封面、APK 图标、互联远程缩略图 (/api/thumbnail)。
 */
@OptIn(ExperimentalCoroutinesApi::class)
object ThumbnailLoader {
    private data class CachedThumb(val imageBitmap: ImageBitmap, val byteCount: Int)

    private val cache = object : LruCache<String, CachedThumb>(32 * 1024 * 1024) {
        override fun sizeOf(key: String, value: CachedThumb): Int = value.byteCount
    }

    /** 失败路径负缓存，防止滚动时对无封面/损坏文件反复触发 MediaMetadataRetriever */
    private val negativeCache = Collections.synchronizedSet(object : LinkedHashSet<String>() {
        override fun add(element: String): Boolean {
            if (size >= 512) {
                val it = iterator()
                if (it.hasNext()) {
                    it.next()
                    it.remove()
                }
            }
            return super.add(element)
        }
    })

    private val decodeDispatcher = Dispatchers.IO.limitedParallelism(2)
    private val decodeSemaphore = Semaphore(permits = 2)

    private fun localKey(path: String, sizePx: Int): String = "local|$path|$sizePx"

    private fun remoteKey(device: LinkServerConfig, wirePath: String, sizePx: Int): String =
        "remote|${device.host}:${device.port}|$wirePath|$sizePx"

    /** 同步读取本机缩略图内存缓存（主线程 O(1)，列表复用零闪烁） */
    fun peekLocal(path: String, sizePx: Int = 128): ImageBitmap? =
        cache.get(localKey(path, sizePx))?.imageBitmap

    /** 同步读取远程缩略图内存缓存 */
    fun peekRemote(device: LinkServerConfig, wirePath: String, sizePx: Int = 256): ImageBitmap? =
        cache.get(remoteKey(device, wirePath, sizePx))?.imageBitmap

    fun isKnownMissingLocal(path: String, sizePx: Int = 128): Boolean =
        negativeCache.contains(localKey(path, sizePx))

    fun isKnownMissingRemote(device: LinkServerConfig, wirePath: String, sizePx: Int = 256): Boolean =
        negativeCache.contains(remoteKey(device, wirePath, sizePx))

    suspend fun loadLocalImage(context: Context, path: String, sizePx: Int = 128): ImageBitmap? {
        val key = localKey(path, sizePx)
        cache.get(key)?.let { return it.imageBitmap }
        if (negativeCache.contains(key)) return null
        return decodeSemaphore.withPermit {
            cache.get(key)?.let { return@withPermit it.imageBitmap }
            withContext(decodeDispatcher) {
                val bmp = loadLocalBitmapSync(context, path, sizePx)
                if (bmp == null) {
                    negativeCache.add(key)
                    null
                } else {
                    val img = bmp.asImageBitmap()
                    cache.put(key, CachedThumb(img, bmp.byteCount))
                    img
                }
            }
        }
    }

    suspend fun loadRemoteImage(
        device: LinkServerConfig,
        wirePath: String,
        sizePx: Int = 256
    ): ImageBitmap? {
        val key = remoteKey(device, wirePath, sizePx)
        cache.get(key)?.let { return it.imageBitmap }
        if (negativeCache.contains(key)) return null
        return decodeSemaphore.withPermit {
            cache.get(key)?.let { return@withPermit it.imageBitmap }
            withContext(decodeDispatcher) {
                val bytes = LinkClient(device).thumbnail(wirePath, sizePx)
                val bmp = bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                if (bmp == null) {
                    negativeCache.add(key)
                    null
                } else {
                    val img = bmp.asImageBitmap()
                    cache.put(key, CachedThumb(img, bmp.byteCount))
                    img
                }
            }
        }
    }

    fun loadLocalBitmapSync(context: Context, path: String, sizePx: Int = 256): Bitmap? {
        val file = File(path)
        if (!file.isFile) return null
        return when (detectFileKind(file.name)) {
            FileKind.IMAGE -> decodeSampledImage(path, sizePx)
            FileKind.VIDEO -> extractVideoFrame(path, sizePx)
            FileKind.AUDIO -> extractAudioCover(path, sizePx)
            FileKind.APK -> loadApkIcon(context, path, sizePx)
            else -> null
        }
    }

    private fun decodeSampledImage(path: String, reqSize: Int): Bitmap? = runCatching {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return@runCatching null
        var sample = 1
        while (opts.outWidth / sample > reqSize * 2 || opts.outHeight / sample > reqSize * 2) {
            sample *= 2
        }
        val decoded = BitmapFactory.decodeFile(
            path,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
        ) ?: return@runCatching null
        scaleDown(decoded, reqSize)
    }.getOrNull()

    private fun extractVideoFrame(path: String, reqSize: Int): Bitmap? = runCatching {
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(path)
            val frame = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1) {
                mmr.getScaledFrameAtTime(
                    1_000_000L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    reqSize,
                    reqSize
                ) ?: mmr.frameAtTime
            } else {
                mmr.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: mmr.frameAtTime
            }
            frame?.let { scaleDown(it, reqSize) }
        } finally {
            runCatching { mmr.release() }
        }
    }.getOrNull()

    private fun extractAudioCover(path: String, reqSize: Int): Bitmap? = runCatching {
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(path)
            val art = mmr.embeddedPicture ?: return@runCatching null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(art, 0, art.size, bounds)
            var sample = 1
            while (bounds.outWidth / sample > reqSize * 2 || bounds.outHeight / sample > reqSize * 2) {
                sample *= 2
            }
            val decoded = BitmapFactory.decodeByteArray(
                art,
                0,
                art.size,
                BitmapFactory.Options().apply { inSampleSize = sample }
            ) ?: return@runCatching null
            scaleDown(decoded, reqSize)
        } finally {
            runCatching { mmr.release() }
        }
    }.getOrNull()

    private fun loadApkIcon(context: Context, path: String, reqSize: Int): Bitmap? = runCatching {
        val pm = context.packageManager
        // flags = 0 仅读取应用基本信息与图标，避免解析全部 Activity 造成明显卡顿
        @Suppress("DEPRECATION")
        val info = pm.getPackageArchiveInfo(path, 0) ?: return@runCatching null
        val appInfo = info.applicationInfo ?: return@runCatching null
        appInfo.sourceDir = path
        appInfo.publicSourceDir = path
        val drawable = appInfo.loadIcon(pm)
        val bmp = Bitmap.createBitmap(reqSize, reqSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, reqSize, reqSize)
        drawable.draw(canvas)
        bmp
    }.getOrNull()

    private fun scaleDown(src: Bitmap, maxEdge: Int): Bitmap {
        val max = maxOf(src.width, src.height)
        if (max <= maxEdge) return src
        val ratio = maxEdge.toFloat() / max.toFloat()
        val scaled = Bitmap.createScaledBitmap(
            src,
            maxOf(1, (src.width * ratio).toInt()),
            maxOf(1, (src.height * ratio).toInt()),
            true
        )
        if (scaled !== src) src.recycle()
        return scaled
    }
}
