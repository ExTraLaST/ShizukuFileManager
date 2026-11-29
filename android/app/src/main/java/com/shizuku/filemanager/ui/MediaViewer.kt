package com.shizuku.filemanager.ui

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import com.shizuku.filemanager.MediaOpenRequest
import com.shizuku.filemanager.fs.AudioPlaybackController
import com.shizuku.filemanager.fs.LinkClient
import com.shizuku.filemanager.fs.SmbDataSource
import com.shizuku.filemanager.fs.SmbFileSystem
import com.shizuku.filemanager.model.PaneRoot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 全屏图片缩放查看器与 Media3 视频播放器（支持本机 / SMB 流播 / 互联 Range 流播）
 */
@OptIn(UnstableApi::class)
@Composable
fun MediaViewerOverlay(request: MediaOpenRequest, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        when (request) {
            is MediaOpenRequest.Image -> ImageViewerContent(request)
            is MediaOpenRequest.Video -> VideoPlayerContent(request)
        }
        Surface(
            color = Color.Black.copy(alpha = 0.45f),
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp)
            ) {
                Text(
                    text = request.let {
                        if (it is MediaOpenRequest.Image) it.title else (it as MediaOpenRequest.Video).title
                    },
                    color = Color.White,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onClose) {
                    Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = Color.White)
                }
            }
        }
    }
}

@Composable
private fun ImageViewerContent(req: MediaOpenRequest.Image) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }
    var imageBitmap by remember(req.path) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(req.path) {
        imageBitmap = withContext(Dispatchers.IO) {
            runCatching {
                when (val r = req.root) {
                    PaneRoot.Local -> BitmapFactory.decodeFile(req.path)
                    is PaneRoot.Link -> LinkClient(r.device).openDownloadStream(req.path).use { BitmapFactory.decodeStream(it) }
                    is PaneRoot.Smb -> SmbFileSystem(r.server, r.share).openInput(req.path).use { BitmapFactory.decodeStream(it) }
                }?.asImageBitmap()
            }.getOrNull()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(1f, 5f)
                    if (scale > 1f) {
                        offsetX += pan.x
                        offsetY += pan.y
                    } else {
                        offsetX = 0f
                        offsetY = 0f
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        val loaded = imageBitmap
        if (loaded != null) {
            Image(
                bitmap = loaded,
                contentDescription = req.title,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offsetX, translationY = offsetY)
            )
        } else {
            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun VideoPlayerContent(req: MediaOpenRequest.Video) {
    val context = LocalContext.current
    val player = remember(req.path) {
        when (val r = req.root) {
            PaneRoot.Local -> ExoPlayer.Builder(context).build().apply {
                setMediaItem(MediaItem.fromUri(Uri.fromFile(File(req.path))))
                prepare()
                playWhenReady = true
            }
            is PaneRoot.Link -> {
                val client = LinkClient(r.device)
                AudioPlaybackController.buildAuthorizedPlayer(context, client.authHeaders()).apply {
                    setMediaItem(MediaItem.fromUri(Uri.parse(client.downloadUrl(req.path))))
                    prepare()
                    playWhenReady = true
                }
            }
            is PaneRoot.Smb -> {
                val clean = req.path.trimStart('/')
                val share = r.share ?: clean.substringBefore('/')
                val rel = if (r.share != null) clean else clean.substringAfter('/', "")
                val factory = SmbDataSource.Factory(r.server, share, rel)
                ExoPlayer.Builder(context).build().apply {
                    val src = ProgressiveMediaSource.Factory(factory)
                        .createMediaSource(MediaItem.fromUri(Uri.parse("smb://${r.server.host}/$share/$rel")))
                    setMediaSource(src)
                    prepare()
                    playWhenReady = true
                }
            }
        }
    }

    DisposableEffect(player) {
        onDispose { player.release() }
    }

    AndroidView(
        factory = { ctx -> PlayerView(ctx).apply { this.player = player } },
        modifier = Modifier.fillMaxSize()
    )
}

/**
 * 底部音乐迷你播放条 — Material 3 悬浮圆角卡片风格（与后台 PlaybackService 实时同步）
 */
@Composable
fun MiniAudioPlayerBar(modifier: Modifier = Modifier) {
    val state by AudioPlaybackController.state.collectAsState()
    if (state.title.isBlank()) return

    ElevatedCard(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        ),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 4.dp),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Row(
            modifier = Modifier
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.tertiaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Rounded.MusicNote,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = state.title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = if (state.isPlaying) "正在播放" else "已暂停",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            FilledTonalIconButton(
                onClick = { AudioPlaybackController.togglePlayPause() },
                modifier = Modifier.size(38.dp)
            ) {
                Icon(
                    if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = "播放/暂停"
                )
            }
            Spacer(Modifier.width(4.dp))
            IconButton(
                onClick = { AudioPlaybackController.stop() },
                modifier = Modifier.size(38.dp)
            ) {
                Icon(
                    Icons.Rounded.Close,
                    contentDescription = "停止",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
