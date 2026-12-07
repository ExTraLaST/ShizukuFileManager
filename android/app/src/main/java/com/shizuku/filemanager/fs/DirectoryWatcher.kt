package com.shizuku.filemanager.fs

import android.os.Build
import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import java.io.File

/**
 * 安卓本机目录实时监听器（基于 Linux inotify / FileObserver）
 * 采用 250ms 静默防抖 + 1000ms 最大等待节流：
 * - 单次新建/删除/重命名约 250ms 内自动刷新
 * - Chrome 下载 .pending-* 等持续写入场景至少每秒刷新一次大小，避免防抖饥饿
 */
class DirectoryWatcher(
    private val dirPath: String,
    private val onChanged: () -> Unit
) {
    private val handler = Handler(Looper.getMainLooper())
    private var observer: FileObserver? = null
    private var debounceRunnable: Runnable? = null
    private var maxWaitRunnable: Runnable? = null
    @Volatile
    private var stopped = false

    private val flushRunnable = Runnable {
        clearTimers()
        if (!stopped) onChanged()
    }

    fun start(): Boolean {
        val dir = File(dirPath)
        if (!dir.exists() || !dir.isDirectory) return false
        stopped = false
        val mask = FileObserver.CREATE or
            FileObserver.DELETE or
            FileObserver.MOVED_FROM or
            FileObserver.MOVED_TO or
            FileObserver.CLOSE_WRITE or
            FileObserver.MODIFY or
            FileObserver.ATTRIB or
            FileObserver.DELETE_SELF or
            FileObserver.MOVE_SELF

        val obs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            object : FileObserver(dir, mask) {
                override fun onEvent(event: Int, path: String?) {
                    scheduleFlush()
                }
            }
        } else {
            @Suppress("DEPRECATION")
            object : FileObserver(dirPath, mask) {
                override fun onEvent(event: Int, path: String?) {
                    scheduleFlush()
                }
            }
        }
        return runCatching {
            obs.startWatching()
            observer = obs
            true
        }.getOrDefault(false)
    }

    private fun scheduleFlush() {
        if (stopped) return
        handler.post {
            if (stopped) return@post
            debounceRunnable?.let { handler.removeCallbacks(it) }
            debounceRunnable = flushRunnable
            handler.postDelayed(flushRunnable, DEBOUNCE_MS)
            if (maxWaitRunnable == null) {
                val maxR = Runnable { flushRunnable.run() }
                maxWaitRunnable = maxR
                handler.postDelayed(maxR, MAX_WAIT_MS)
            }
        }
    }

    private fun clearTimers() {
        debounceRunnable?.let { handler.removeCallbacks(it) }
        debounceRunnable = null
        maxWaitRunnable?.let { handler.removeCallbacks(it) }
        maxWaitRunnable = null
    }

    fun stop() {
        stopped = true
        handler.post { clearTimers() }
        runCatching { observer?.stopWatching() }
        observer = null
    }

    companion object {
        private const val DEBOUNCE_MS = 250L
        private const val MAX_WAIT_MS = 1000L
    }
}
