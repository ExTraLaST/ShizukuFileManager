package com.shizuku.filemanager

import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.shizuku.filemanager.data.AppRepository
import com.shizuku.filemanager.data.MessageStore
import com.shizuku.filemanager.fs.*
import com.shizuku.filemanager.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.io.File
import java.io.FileOutputStream

/** 媒体预览打开请求 */
sealed class MediaOpenRequest {
    data class Image(val title: String, val path: String, val root: PaneRoot) : MediaOpenRequest()
    data class Video(val title: String, val path: String, val root: PaneRoot) : MediaOpenRequest()
}

/**
 * Shizuku 文件管理器安卓版核心 ViewModel
 */
class FileManagerViewModel(application: Application) : AndroidViewModel(application) {
    private val appCtx = application.applicationContext
    private val repo = AppRepository(appCtx)
    val messageStore = MessageStore(appCtx.filesDir)

    /** 内部存储根目录（包含 Download / Documents / DCIM 等公共目录） */
    val internalStorageRoot: String = runCatching {
        Environment.getExternalStorageDirectory()?.absolutePath?.trimEnd('/')?.ifBlank { null }
    }.getOrNull() ?: "/storage/emulated/0"

    private val _settings = MutableStateFlow(repo.loadSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _hasPrivilegedAccess = MutableStateFlow(false)
    val hasPrivilegedAccess: StateFlow<Boolean> = _hasPrivilegedAccess.asStateFlow()

    private val _bookmarks = MutableStateFlow(repo.loadBookmarks())
    val bookmarks: StateFlow<List<Bookmark>> = _bookmarks.asStateFlow()

    private val _smbServers = MutableStateFlow(repo.loadSmbServers())
    val smbServers: StateFlow<List<SmbServer>> = _smbServers.asStateFlow()

    private val _linkDevices = MutableStateFlow(repo.loadLinkDevices())
    val linkDevices: StateFlow<List<LinkServerConfig>> = _linkDevices.asStateFlow()

    private val initialSession = repo.loadSessionState(
        internalStorageRoot = internalStorageRoot,
        smbServers = _smbServers.value,
        linkDevices = _linkDevices.value
    )

    private val _panes = MutableStateFlow(initialSession.first)
    val panes: StateFlow<List<PaneState>> = _panes.asStateFlow()

    private val _activePaneIndex = MutableStateFlow(
        if (_settings.value.layoutMode == LayoutMode.SINGLE) 0 else initialSession.second
    )
    val activePaneIndex: StateFlow<Int> = _activePaneIndex.asStateFlow()

    private val _clipboard = MutableStateFlow<ClipboardData?>(null)
    val clipboard: StateFlow<ClipboardData?> = _clipboard.asStateFlow()

    private val _transfer = MutableStateFlow(TransferProgress())
    val transfer: StateFlow<TransferProgress> = _transfer.asStateFlow()

    private val _mediaRequest = MutableStateFlow<MediaOpenRequest?>(null)
    val mediaRequest: StateFlow<MediaOpenRequest?> = _mediaRequest.asStateFlow()

    private val _unreadCounts = MutableStateFlow(messageStore.unreadCounts())
    val unreadCounts: StateFlow<Map<String, Int>> = _unreadCounts.asStateFlow()

    private val _toast = MutableStateFlow<String?>(null)
    val toast: StateFlow<String?> = _toast.asStateFlow()

    private val localFs = LocalFileSystem { _settings.value.workMode }
    private var transferJob: Job? = null
    private val paneWatchers = arrayOfNulls<DirectoryWatcher>(2)
    private val watchedPaths = arrayOfNulls<String>(2)
    private val reloadJobs = arrayOfNulls<Job>(2)
    private var pollJob: Job? = null
    private var isForeground = true

    private val shizukuPermissionListener = Shizuku.OnRequestPermissionResultListener { _, grantResult ->
        if (grantResult == PackageManager.PERMISSION_GRANTED) {
            ShizukuBridge.bindIfReady()
        }
        refreshPrivilegedAccess()
    }

    init {
        AudioPlaybackController.connect(appCtx)
        messageStore.prune(_settings.value.messageRetention)
        ShizukuBridge.addPermissionListener(shizukuPermissionListener)
        refreshPrivilegedAccess()
        reloadPane(0)
        reloadPane(1)
        startForegroundPolling()
        if (_settings.value.linkServerEnabled && _settings.value.linkServerPassword.isNotBlank()) {
            LinkServerService.start(appCtx)
        }
        viewModelScope.launch {
            LinkServerEvents.incomingMessages.collect {
                _unreadCounts.value = messageStore.unreadCounts()
                showToast("${it.from.ifBlank { "互联设备" }} 发来新消息")
            }
        }
    }

    private fun persistSession() {
        repo.saveSessionState(_panes.value, _activePaneIndex.value)
    }

    override fun onCleared() {
        super.onCleared()
        persistSession()
        stopAllWatchers()
        pollJob?.cancel()
        ShizukuBridge.removePermissionListener(shizukuPermissionListener)
    }

    /** 跟随前后台切换启停目录实时监听与轻量轮询，切回前台时立即静默刷新 */
    fun onForegroundChanged(foreground: Boolean) {
        isForeground = foreground
        if (foreground) {
            syncAllWatchers()
            startForegroundPolling()
            reloadVisiblePanes(silent = true)
        } else {
            persistSession()
            pollJob?.cancel()
            pollJob = null
            stopAllWatchers()
        }
    }

    private fun visiblePaneIndices(): List<Int> =
        if (_settings.value.layoutMode == LayoutMode.SINGLE) listOf(0) else listOf(0, 1)

    private fun reloadVisiblePanes(silent: Boolean) {
        visiblePaneIndices().forEach { idx ->
            val tab = _panes.value.getOrNull(idx)?.activeTab ?: return@forEach
            if (!tab.isSearchMode) {
                reloadPane(idx, silent = silent)
            }
        }
    }

    private fun startForegroundPolling() {
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            while (isActive && isForeground) {
                delay(2500L)
                if (isForeground) {
                    reloadVisiblePanes(silent = true)
                }
            }
        }
    }

    private fun stopWatcher(paneIdx: Int) {
        if (paneIdx !in paneWatchers.indices) return
        paneWatchers[paneIdx]?.stop()
        paneWatchers[paneIdx] = null
        watchedPaths[paneIdx] = null
    }

    private fun stopAllWatchers() {
        for (i in paneWatchers.indices) stopWatcher(i)
    }

    private fun syncAllWatchers() {
        for (i in paneWatchers.indices) syncWatcherForPane(i)
    }

    private fun syncWatcherForPane(paneIdx: Int) {
        if (paneIdx !in paneWatchers.indices) return
        if (!isForeground || (paneIdx == 1 && _settings.value.layoutMode == LayoutMode.SINGLE)) {
            stopWatcher(paneIdx)
            return
        }
        val tab = _panes.value.getOrNull(paneIdx)?.activeTab
        if (tab == null || tab.root != PaneRoot.Local || tab.isSearchMode || tab.path.isBlank()) {
            stopWatcher(paneIdx)
            return
        }
        val targetPath = tab.path
        if (watchedPaths[paneIdx] == targetPath && paneWatchers[paneIdx] != null) return
        stopWatcher(paneIdx)
        val watcher = DirectoryWatcher(targetPath) {
            if (isForeground) reloadPane(paneIdx, silent = true)
        }
        if (watcher.start()) {
            paneWatchers[paneIdx] = watcher
            watchedPaths[paneIdx] = targetPath
        }
    }

    fun normalizeLocalPath(path: String): String {
        val trimmed = path.trimEnd('/')
        return if (trimmed.isEmpty()) "/" else trimmed
    }

    fun isInsideInternalStorage(path: String): Boolean {
        val norm = normalizeLocalPath(path)
        return norm == internalStorageRoot || norm.startsWith("$internalStorageRoot/")
    }

    /** 当前是否已实际获得 Shizuku 或 Root 提权权限 */
    fun hasEffectivePrivilegedAccess(): Boolean = when (_settings.value.workMode) {
        WorkMode.NORMAL -> false
        WorkMode.SHIZUKU -> ShizukuBridge.hasPermission()
        WorkMode.ROOT -> _hasPrivilegedAccess.value
    }

    /** 异步刷新 Shizuku/Root 权限状态；无权限时自动将超出内部存储的本地标签页收回到内部存储目录 */
    fun refreshPrivilegedAccess() {
        viewModelScope.launch {
            val mode = _settings.value.workMode
            val granted = withContext(Dispatchers.IO) {
                when (mode) {
                    WorkMode.NORMAL -> false
                    WorkMode.SHIZUKU -> {
                        val ok = ShizukuBridge.hasPermission()
                        if (ok) ShizukuBridge.bindIfReady()
                        ok
                    }
                    WorkMode.ROOT -> RootShell.isRootAvailable()
                }
            }
            _hasPrivilegedAccess.value = granted
            if (!granted) {
                clampLocalTabsToInternalStorage()
            }
        }
    }

    private fun clampLocalTabsToInternalStorage() {
        val panesToReload = mutableListOf<Int>()
        val updated = _panes.value.mapIndexed { paneIdx, pane ->
            var changed = false
            val newTabs = pane.tabs.map { tab ->
                if (tab.root == PaneRoot.Local && !isInsideInternalStorage(tab.path)) {
                    changed = true
                    tab.copy(
                        path = internalStorageRoot,
                        title = "内部存储",
                        selectedPaths = emptySet(),
                        filterText = "",
                        isSearchMode = false,
                        searchQuery = ""
                    )
                } else tab
            }
            if (changed) {
                panesToReload.add(paneIdx)
                pane.copy(tabs = newTabs)
            } else pane
        }
        if (panesToReload.isNotEmpty()) {
            _panes.value = updated
            persistSession()
            panesToReload.forEach { reloadPane(it) }
        }
    }

    fun showToast(msg: String) {
        _toast.value = msg
    }

    fun clearToast() {
        _toast.value = null
    }

    fun setActivePane(index: Int) {
        val next = index.coerceIn(0, 1)
        if (_activePaneIndex.value != next) {
            _activePaneIndex.value = next
            persistSession()
        }
    }

    /** 交换左右/上下双窗格 */
    fun swapPanes() {
        val cur = _panes.value
        if (cur.size >= 2) {
            _panes.value = listOf(cur[1].copy(id = "pane-0"), cur[0].copy(id = "pane-1"))
            persistSession()
            syncAllWatchers()
        }
    }

    // ---------------- 设置与主题 ----------------

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val next = transform(_settings.value)
        _settings.value = next
        repo.saveSettings(next)
        if (next.layoutMode == LayoutMode.SINGLE) {
            _activePaneIndex.value = 0
            persistSession()
        }
        if (next.workMode == WorkMode.NORMAL) {
            _hasPrivilegedAccess.value = false
        } else if (next.workMode == WorkMode.SHIZUKU) {
            if (!ShizukuBridge.hasPermission()) ShizukuBridge.requestPermission()
            else ShizukuBridge.bindIfReady()
        }
        refreshPrivilegedAccess()
        if (next.linkServerEnabled && next.linkServerPassword.isNotBlank()) {
            LinkServerService.start(appCtx)
        } else {
            LinkServerService.stop(appCtx)
        }
        reloadPane(0)
        reloadPane(1)
    }

    // ---------------- 多标签页与导航 ----------------

    fun addTab(paneIdx: Int) {
        updatePane(paneIdx) { p ->
            val newTab = TabState(title = "内部存储", path = internalStorageRoot)
            p.copy(tabs = p.tabs + newTab, activeTabIndex = p.tabs.size)
        }
        persistSession()
        reloadPane(paneIdx)
    }

    fun selectTab(paneIdx: Int, tabIdx: Int) {
        updatePane(paneIdx) { p -> p.copy(activeTabIndex = tabIdx.coerceIn(0, p.tabs.lastIndex)) }
        persistSession()
        reloadPane(paneIdx)
    }

    fun closeTab(paneIdx: Int, tabIdx: Int) {
        updatePane(paneIdx) { p ->
            if (p.tabs.size <= 1) p
            else {
                val next = p.tabs.filterIndexed { i, _ -> i != tabIdx }
                p.copy(tabs = next, activeTabIndex = p.activeTabIndex.coerceAtMost(next.lastIndex))
            }
        }
        persistSession()
        reloadPane(paneIdx)
    }

    fun navigate(paneIdx: Int, root: PaneRoot, path: String, title: String? = null) {
        val resolvedPath = if (root == PaneRoot.Local) {
            val norm = normalizeLocalPath(path)
            if (!hasEffectivePrivilegedAccess() && !isInsideInternalStorage(norm)) {
                showToast("未获得 Shizuku/Root 权限，仅可访问内部存储目录")
                return
            }
            norm
        } else path

        updateActiveTab(paneIdx) { t ->
            t.copy(
                root = root,
                path = resolvedPath,
                title = title ?: when {
                    root == PaneRoot.Local && resolvedPath == internalStorageRoot -> "内部存储"
                    else -> resolvedPath.trimEnd('/').substringAfterLast('/').ifBlank {
                        when (root) {
                            PaneRoot.Local -> "根目录 /"
                            is PaneRoot.Smb -> root.server.name
                            is PaneRoot.Link -> root.device.name
                        }
                    }
                },
                selectedPaths = emptySet(),
                filterText = "",
                isSearchMode = false,
                searchQuery = ""
            )
        }
        persistSession()
        reloadPane(paneIdx)
    }

    /** 判断指定窗格当前是否还能返回上一层级（无 Shizuku/Root 权限时本地目录上限为内部存储根目录） */
    fun canGoUp(paneIdx: Int): Boolean {
        val tab = _panes.value.getOrNull(paneIdx)?.activeTab ?: return false
        if (tab.isSearchMode) return true
        return when (tab.root) {
            PaneRoot.Local -> {
                val norm = normalizeLocalPath(tab.path)
                if (!hasEffectivePrivilegedAccess()) {
                    norm.startsWith("$internalStorageRoot/")
                } else {
                    norm != "/" && norm.isNotBlank()
                }
            }
            is PaneRoot.Smb -> tab.path.trimEnd('/').isNotEmpty()
            is PaneRoot.Link -> tab.path.isNotBlank()
        }
    }

    /** 返回上一层级；返回 true 表示已处理导航，false 表示已处于最顶层目录 */
    fun goUp(paneIdx: Int): Boolean {
        val tab = _panes.value.getOrNull(paneIdx)?.activeTab ?: return false
        if (tab.isSearchMode) {
            updateActiveTab(paneIdx) { it.copy(isSearchMode = false, searchQuery = "", filterText = "") }
            reloadPane(paneIdx)
            return true
        }
        return when (val r = tab.root) {
            PaneRoot.Local -> {
                val norm = normalizeLocalPath(tab.path)
                if (!hasEffectivePrivilegedAccess()) {
                    if (norm == internalStorageRoot) return false
                    if (!isInsideInternalStorage(norm)) {
                        navigate(paneIdx, PaneRoot.Local, internalStorageRoot, "内部存储")
                        return true
                    }
                    val parent = normalizeLocalPath(File(norm).parent ?: internalStorageRoot)
                    val target = if (isInsideInternalStorage(parent)) parent else internalStorageRoot
                    navigate(paneIdx, PaneRoot.Local, target, if (target == internalStorageRoot) "内部存储" else null)
                    true
                } else {
                    if (norm == "/" || norm.isBlank()) return false
                    val parent = normalizeLocalPath(File(norm).parent ?: "/")
                    navigate(paneIdx, PaneRoot.Local, parent, if (parent == internalStorageRoot) "内部存储" else null)
                    true
                }
            }
            is PaneRoot.Smb -> {
                val clean = tab.path.trimEnd('/')
                if (clean.isEmpty()) return false
                val parent = clean.substringBeforeLast('/', "")
                navigate(paneIdx, r, if (parent.isBlank()) "/" else parent)
                true
            }
            is PaneRoot.Link -> {
                val clean = tab.path.trimEnd('/')
                if (clean.isBlank()) return false
                if (clean == "/" || Regex("^[A-Za-z]:$").matches(clean)) {
                    navigate(paneIdx, r, "", r.device.name)
                } else {
                    val idx = clean.lastIndexOf('/')
                    val parent = when {
                        idx <= 0 -> if (clean.startsWith("/")) "/" else ""
                        Regex("^[A-Za-z]:$").matches(clean.substring(0, idx)) -> clean.substring(0, idx) + "/"
                        else -> clean.substring(0, idx)
                    }
                    navigate(paneIdx, r, parent)
                }
                true
            }
        }
    }

    private fun fsFor(root: PaneRoot): UnifiedFileSystem = when (root) {
        PaneRoot.Local -> localFs
        is PaneRoot.Smb -> SmbFileSystem(root.server, root.share)
        is PaneRoot.Link -> LinkFileSystem(root.device)
    }

    fun reloadPane(paneIdx: Int, silent: Boolean = false) {
        val tab = _panes.value.getOrNull(paneIdx)?.activeTab ?: return
        syncWatcherForPane(paneIdx)
        val expectedTabId = tab.id
        val expectedPath = tab.path
        val expectedRoot = tab.root
        val expectedSearch = tab.isSearchMode
        val expectedQuery = tab.searchQuery

        if (paneIdx in reloadJobs.indices) {
            reloadJobs[paneIdx]?.cancel()
        }
        val job = viewModelScope.launch {
            if (!silent) {
                updateActiveTab(paneIdx) { it.copy(loading = true, error = null) }
            }
            try {
                val raw = if (expectedSearch && expectedRoot == PaneRoot.Local && expectedQuery.isNotBlank()) {
                    localFs.searchRecursive(expectedPath, expectedQuery)
                } else {
                    fsFor(expectedRoot).list(expectedPath, _settings.value.showHiddenFiles)
                }
                val latest = _panes.value.getOrNull(paneIdx)?.activeTab ?: return@launch
                if (latest.id != expectedTabId || latest.path != expectedPath || latest.root != expectedRoot) {
                    return@launch
                }
                val sorted = sortItems(raw, latest.sortField, latest.sortOrder)
                if (silent && sorted == latest.items && !latest.loading && latest.error == null) {
                    return@launch
                }
                val validPaths = if (latest.selectedPaths.isNotEmpty()) {
                    val existing = sorted.mapTo(HashSet(sorted.size)) { it.path }
                    latest.selectedPaths.filterTo(LinkedHashSet()) { it in existing }
                } else latest.selectedPaths
                updateActiveTab(paneIdx) {
                    it.copy(items = sorted, selectedPaths = validPaths, loading = false, error = null)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!silent) {
                    updateActiveTab(paneIdx) { it.copy(loading = false, error = e.message ?: "加载失败") }
                }
            }
        }
        if (paneIdx in reloadJobs.indices) {
            reloadJobs[paneIdx] = job
        }
    }

    // ---------------- 排序、筛选、递归搜索、多选 ----------------

    fun setSort(paneIdx: Int, field: SortField, order: SortOrder) {
        updateActiveTab(paneIdx) { t ->
            t.copy(sortField = field, sortOrder = order, items = sortItems(t.items, field, order))
        }
        persistSession()
    }

    fun setFilter(paneIdx: Int, text: String) {
        updateActiveTab(paneIdx) { it.copy(filterText = text) }
    }

    fun startLocalSearch(paneIdx: Int, query: String) {
        updateActiveTab(paneIdx) { it.copy(searchQuery = query, isSearchMode = query.isNotBlank()) }
        reloadPane(paneIdx)
    }

    fun toggleSelect(paneIdx: Int, path: String) {
        updateActiveTab(paneIdx) { t ->
            val next = if (t.selectedPaths.contains(path)) t.selectedPaths - path else t.selectedPaths + path
            t.copy(selectedPaths = next)
        }
    }

    fun setPathsSelected(paneIdx: Int, paths: Collection<String>, selected: Boolean) {
        if (paths.isEmpty()) return
        updateActiveTab(paneIdx) { t ->
            val next = if (selected) t.selectedPaths + paths else t.selectedPaths - paths.toSet()
            t.copy(selectedPaths = next)
        }
    }

    fun selectAll(paneIdx: Int) {
        updateActiveTab(paneIdx) { t -> t.copy(selectedPaths = t.items.map { it.path }.toSet()) }
    }

    fun clearSelection(paneIdx: Int) {
        updateActiveTab(paneIdx) { it.copy(selectedPaths = emptySet()) }
    }

    // ---------------- 文件操作、打开方式与跨根传输 ----------------

    fun openItem(paneIdx: Int, item: FileItem) {
        val tab = _panes.value[paneIdx].activeTab
        if (item.isDirectory) {
            navigate(paneIdx, tab.root, item.path, item.name)
            return
        }
        when (item.kind) {
            FileKind.IMAGE -> _mediaRequest.value = MediaOpenRequest.Image(item.name, item.path, tab.root)
            FileKind.VIDEO -> _mediaRequest.value = MediaOpenRequest.Video(item.name, item.path, tab.root)
            FileKind.AUDIO -> playAudio(item, tab.root)
            else -> openWithSystem(item, tab.root)
        }
    }

    private fun playAudio(item: FileItem, root: PaneRoot) {
        when (root) {
            PaneRoot.Local -> AudioPlaybackController.playUri(appCtx, item.name, Uri.fromFile(File(item.path)))
            is PaneRoot.Link -> {
                val url = LinkClient(root.device).downloadUrl(item.path)
                AudioPlaybackController.playUri(appCtx, item.name, Uri.parse(url))
            }
            is PaneRoot.Smb -> {
                // 先缓存至临时目录再交由后台播放服务，确保后台/锁屏不中断
                viewModelScope.launch {
                    val tmp = File(appCtx.cacheDir, "smb_audio_${item.name}")
                    withContext(Dispatchers.IO) {
                        SmbFileSystem(root.server, root.share).openInput(item.path).use { ins ->
                            FileOutputStream(tmp).use { out -> ins.copyTo(out) }
                        }
                    }
                    AudioPlaybackController.playUri(appCtx, item.name, Uri.fromFile(tmp))
                }
            }
        }
    }

    fun closeMediaViewer() {
        _mediaRequest.value = null
    }

    /** 系统“打开方式” */
    fun openWithSystem(item: FileItem, root: PaneRoot) {
        viewModelScope.launch {
            try {
                val localFile = if (root == PaneRoot.Local) {
                    File(item.path)
                } else {
                    val tmp = File(appCtx.cacheDir, "open_${item.name}")
                    withContext(Dispatchers.IO) {
                        fsFor(root).openInput(item.path).use { ins ->
                            FileOutputStream(tmp).use { out -> ins.copyTo(out) }
                        }
                    }
                    tmp
                }
                val uri = FileProvider.getUriForFile(appCtx, "${BuildConfig.APPLICATION_ID}.fileprovider", localFile)
                val ext = localFile.extension.lowercase()
                val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, mime)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appCtx.startActivity(Intent.createChooser(intent, "选择打开方式").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: Exception) {
                showToast("无法打开：${e.message}")
            }
        }
    }

    fun createFolder(paneIdx: Int, name: String) {
        val tab = _panes.value[paneIdx].activeTab
        viewModelScope.launch {
            runCatching { fsFor(tab.root).mkdir(tab.path, name) }
                .onSuccess { reloadPane(paneIdx); showToast("已创建文件夹 $name") }
                .onFailure { showToast(it.message ?: "创建失败") }
        }
    }

    fun renameItem(paneIdx: Int, item: FileItem, newName: String) {
        val tab = _panes.value[paneIdx].activeTab
        viewModelScope.launch {
            runCatching { fsFor(tab.root).rename(item.path, newName) }
                .onSuccess { reloadPane(paneIdx); showToast("已重命名为 $newName") }
                .onFailure { showToast(it.message ?: "重命名失败") }
        }
    }

    fun deleteItems(paneIdx: Int, items: List<FileItem>) {
        val tab = _panes.value[paneIdx].activeTab
        viewModelScope.launch {
            runCatching {
                val fs = fsFor(tab.root)
                items.forEach { fs.delete(it.path) }
            }.onSuccess {
                clearSelection(paneIdx)
                reloadPane(paneIdx)
                showToast("已删除 ${items.size} 项")
            }.onFailure { showToast(it.message ?: "删除失败") }
        }
    }

    fun copyOrCut(paneIdx: Int, isCut: Boolean, items: List<FileItem>) {
        val tab = _panes.value[paneIdx].activeTab
        _clipboard.value = ClipboardData(isCut = isCut, sourceRoot = tab.root, items = items)
        clearSelection(paneIdx)
        showToast("已${if (isCut) "剪切" else "复制"} ${items.size} 项")
    }

    fun clearClipboard() {
        _clipboard.value = null
    }

    fun cancelTransfer() {
        transferJob?.cancel()
        _transfer.value = TransferProgress()
    }

    /** 粘贴（支持本机/SMB/互联任意跨源传输，带实时进度与速度） */
    fun pasteInto(paneIdx: Int) {
        val clip = _clipboard.value ?: return
        val dstTab = _panes.value.getOrNull(paneIdx)?.activeTab ?: return
        executeTransfer(
            srcRoot = clip.sourceRoot,
            dstRoot = dstTab.root,
            dstPath = dstTab.path,
            isMove = clip.isCut,
            items = clip.items,
            clearClipboardOnDone = clip.isCut
        )
    }

    /** 多窗口模式下直接复制或移动到另一个窗口当前目录（不覆盖剪贴板） */
    fun transferToOtherPane(srcPaneIdx: Int, isMove: Boolean, items: List<FileItem>) {
        if (items.isEmpty()) return
        val srcTab = _panes.value.getOrNull(srcPaneIdx)?.activeTab ?: return
        val dstPaneIdx = if (srcPaneIdx == 0) 1 else 0
        val dstTab = _panes.value.getOrNull(dstPaneIdx)?.activeTab ?: return
        executeTransfer(
            srcRoot = srcTab.root,
            dstRoot = dstTab.root,
            dstPath = dstTab.path,
            isMove = isMove,
            items = items,
            clearClipboardOnDone = false,
            clearSelectionPaneIdx = srcPaneIdx
        )
    }

    private fun normalizeComparePath(path: String): String {
        val trimmed = path.trimEnd('/')
        return if (trimmed.isEmpty() && path.startsWith("/")) "/" else trimmed
    }

    private fun parentComparePath(normPath: String): String {
        val idx = normPath.lastIndexOf('/')
        return when {
            idx < 0 -> ""
            idx == 0 -> "/"
            else -> normPath.substring(0, idx)
        }
    }

    private fun executeTransfer(
        srcRoot: PaneRoot,
        dstRoot: PaneRoot,
        dstPath: String,
        isMove: Boolean,
        items: List<FileItem>,
        clearClipboardOnDone: Boolean,
        clearSelectionPaneIdx: Int? = null
    ) {
        if (dstRoot is PaneRoot.Link && dstPath.isBlank()) {
            showToast("目标窗口尚未进入具体目录")
            return
        }
        if (dstRoot is PaneRoot.Smb && dstRoot.share.isNullOrBlank() && (dstPath.isBlank() || dstPath == "/")) {
            showToast("目标窗口尚未进入具体共享目录")
            return
        }

        val dstNorm = normalizeComparePath(dstPath)
        if (srcRoot == dstRoot) {
            for (item in items) {
                val itemNorm = normalizeComparePath(item.path)
                if (item.isDirectory && (dstNorm == itemNorm || dstNorm.startsWith("$itemNorm/"))) {
                    showToast("不能将文件夹${if (isMove) "移动" else "复制"}到其自身目录内")
                    return
                }
            }
            if (isMove && items.all { parentComparePath(normalizeComparePath(it.path)) == dstNorm }) {
                showToast("已在目标目录中，无需移动")
                return
            }
        }

        transferJob?.cancel()
        transferJob = viewModelScope.launch {
            val totalBytes = items.sumOf { it.size }
            var doneBytes = 0L
            val startTime = System.currentTimeMillis()
            val finished = java.util.concurrent.atomic.AtomicBoolean(false)
            val updateProgress: (String, Int, Long) -> Unit = { name, doneCnt, delta ->
                if (!finished.get() && isActive) {
                    doneBytes += delta
                    val elapsed = ((System.currentTimeMillis() - startTime) / 1000.0).coerceAtLeast(0.1)
                    _transfer.value = TransferProgress(
                        active = true,
                        title = if (isMove) "正在移动" else "正在复制",
                        currentFile = name,
                        doneBytes = doneBytes,
                        totalBytes = totalBytes,
                        speedBytesPerSec = (doneBytes / elapsed).toLong(),
                        doneCount = doneCnt,
                        totalCount = items.size
                    )
                }
            }
            try {
                val srcFs = fsFor(srcRoot)
                val dstFs = fsFor(dstRoot)
                items.forEachIndexed { idx, item ->
                    updateProgress(item.name, idx, 0)
                    if (srcRoot == dstRoot) {
                        if (isMove) srcFs.move(item.path, dstPath) { d -> updateProgress(item.name, idx, d) }
                        else srcFs.copy(item.path, dstPath) { d -> updateProgress(item.name, idx, d) }
                    } else {
                        transferCrossRoot(srcRoot, srcFs, item, dstRoot, dstFs, dstPath) { d ->
                            updateProgress(item.name, idx, d)
                        }
                        if (isMove) srcFs.delete(item.path)
                    }
                }
                finished.set(true)
                _transfer.value = TransferProgress()
                if (clearClipboardOnDone) _clipboard.value = null
                if (clearSelectionPaneIdx != null) clearSelection(clearSelectionPaneIdx)
                showToast(if (isMove) "移动完成" else "复制完成")
                reloadPane(0)
                reloadPane(1)
            } catch (e: kotlinx.coroutines.CancellationException) {
                finished.set(true)
                _transfer.value = TransferProgress()
                throw e
            } catch (e: Exception) {
                finished.set(true)
                _transfer.value = TransferProgress()
                showToast("传输失败：${e.message}")
            } finally {
                finished.set(true)
                _transfer.value = TransferProgress()
            }
        }
    }

    private suspend fun transferCrossRoot(
        srcRoot: PaneRoot,
        srcFs: UnifiedFileSystem,
        item: FileItem,
        dstRoot: PaneRoot,
        dstFs: UnifiedFileSystem,
        dstDir: String,
        onBytes: (Long) -> Unit
    ) {
        withContext(Dispatchers.IO) {
            val dstPath = if (dstDir.endsWith("/")) "$dstDir${item.name}" else "$dstDir/${item.name}"
            if (item.isDirectory) {
                dstFs.mkdir(dstDir, item.name)
                srcFs.list(item.path, true).forEach { child ->
                    transferCrossRoot(srcRoot, srcFs, child, dstRoot, dstFs, dstPath, onBytes)
                }
            } else if (srcRoot == PaneRoot.Local && dstRoot is PaneRoot.Link) {
                LinkClient(dstRoot.device).uploadFile(File(item.path), dstPath, onBytes)
            } else {
                srcFs.openInput(item.path).use { ins ->
                    dstFs.openOutput(dstPath).use { out ->
                        val buf = ByteArray(128 * 1024)
                        var n: Int
                        while (ins.read(buf).also { n = it } != -1) {
                            out.write(buf, 0, n)
                            onBytes(n.toLong())
                        }
                    }
                }
            }
        }
    }

    // ---------------- 书签、SMB、互联设备、消息 ----------------

    fun addBookmark(name: String, path: String) {
        val next = _bookmarks.value + Bookmark(name = name, path = path)
        _bookmarks.value = next
        repo.saveBookmarks(next)
        showToast("已添加书签：$name")
    }

    fun removeBookmark(id: String) {
        val next = _bookmarks.value.filterNot { it.id == id }
        _bookmarks.value = next
        repo.saveBookmarks(next)
    }

    fun saveSmbServer(server: SmbServer) {
        val next = _smbServers.value.filterNot { it.id == server.id } + server
        _smbServers.value = next
        repo.saveSmbServers(next)
        showToast("已保存 SMB：${server.name}")
    }

    fun removeSmbServer(id: String) {
        val next = _smbServers.value.filterNot { it.id == id }
        _smbServers.value = next
        repo.saveSmbServers(next)
    }

    fun saveLinkDevice(dev: LinkServerConfig) {
        val next = _linkDevices.value.filterNot { it.id == dev.id } + dev
        _linkDevices.value = next
        repo.saveLinkDevices(next)
        showToast("已保存互联设备：${dev.name}")
    }

    fun removeLinkDevice(id: String) {
        val next = _linkDevices.value.filterNot { it.id == id }
        _linkDevices.value = next
        repo.saveLinkDevices(next)
    }

    fun sendChatMessage(device: LinkServerConfig, text: String, attachmentFile: File?) {
        viewModelScope.launch {
            try {
                val client = LinkClient(device)
                val s = _settings.value
                val att = if (attachmentFile != null && attachmentFile.isFile) {
                    val fid = client.uploadMessageFile(attachmentFile)
                    messageStore.copyIntoStore(device.id, fid, attachmentFile)
                    LinkAttachment(fid, attachmentFile.name, attachmentFile.length(), "application/octet-stream")
                } else null
                val now = System.currentTimeMillis()
                client.sendMessage(text, s.deviceName, s.deviceId, now, att)
                messageStore.add(
                    LinkMessage(
                        deviceId = device.id,
                        dir = "out",
                        text = text,
                        from = s.deviceName,
                        fromId = s.deviceId,
                        time = now,
                        attachment = att,
                        read = true
                    )
                )
            } catch (e: Exception) {
                showToast("发送失败：${e.message}")
            }
        }
    }

    fun markChatRead(deviceId: String) {
        messageStore.markRead(deviceId)
        _unreadCounts.value = messageStore.unreadCounts()
    }

    // ---------------- 内部工具 ----------------

    private fun updatePane(paneIdx: Int, block: (PaneState) -> PaneState) {
        val list = _panes.value.toMutableList()
        if (paneIdx in list.indices) {
            list[paneIdx] = block(list[paneIdx])
            _panes.value = list
        }
    }

    private fun updateActiveTab(paneIdx: Int, block: (TabState) -> TabState) {
        updatePane(paneIdx) { p ->
            val tabs = p.tabs.toMutableList()
            val idx = p.activeTabIndex.coerceIn(0, tabs.lastIndex)
            tabs[idx] = block(tabs[idx])
            p.copy(tabs = tabs)
        }
    }

    private fun sortItems(items: List<FileItem>, field: SortField, order: SortOrder): List<FileItem> {
        val cmp = Comparator<FileItem> { a, b ->
            if (a.isDirectory != b.isDirectory) return@Comparator if (a.isDirectory) -1 else 1
            val r = when (field) {
                SortField.NAME -> a.name.compareTo(b.name, ignoreCase = true)
                SortField.DATE -> a.modified.compareTo(b.modified)
                SortField.SIZE -> a.size.compareTo(b.size)
                SortField.TYPE -> a.kind.name.compareTo(b.kind.name)
            }
            if (order == SortOrder.ASC) r else -r
        }
        return items.sortedWith(cmp)
    }
}
