package com.shizuku.filemanager.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.shizuku.filemanager.FileManagerViewModel
import com.shizuku.filemanager.fs.ThumbnailLoader
import com.shizuku.filemanager.fs.isDownloadPendingFile
import com.shizuku.filemanager.model.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.abs

/**
 * 安卓版主界面 — 全面 Material Design 3（Material You）与高性能列表滑动优化版
 * - 支持单窗格 / 左右双窗格 / 上下双窗格、多标签页、面包屑路径导航、MD3 胶囊搜索栏
 * - 支持同步缓存缩略图、滑动期防抖解码、独立状态作用域隔离（传输浮卡不触发列表重组）
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(vm: FileManagerViewModel) {
    val settings by vm.settings.collectAsState()
    val hasPrivileged by vm.hasPrivilegedAccess.collectAsState()
    val panes by vm.panes.collectAsState()
    val rawActivePaneIdx by vm.activePaneIndex.collectAsState()
    val activePaneIdx = if (settings.layoutMode == LayoutMode.SINGLE) 0 else rawActivePaneIdx
    val bookmarks by vm.bookmarks.collectAsState()
    val smbServers by vm.smbServers.collectAsState()
    val linkDevices by vm.linkDevices.collectAsState()
    val unreadCounts by vm.unreadCounts.collectAsState()
    val mediaRequest by vm.mediaRequest.collectAsState()
    val toast by vm.toast.collectAsState()

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    vm.refreshPrivilegedAccess()
                    vm.onForegroundChanged(true)
                }
                Lifecycle.Event.ON_PAUSE -> {
                    vm.onForegroundChanged(false)
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var showOverflowMenu by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showSmbAdd by remember { mutableStateOf(false) }
    var showLinkMgr by remember { mutableStateOf(false) }
    var chatDevice by remember { mutableStateOf<LinkServerConfig?>(null) }
    var actionTarget by remember { mutableStateOf<Pair<Int, FileItem>?>(null) }
    var propsTarget by remember { mutableStateOf<FileItem?>(null) }
    var archiveViewFile by remember { mutableStateOf<File?>(null) }
    var compressReq by remember { mutableStateOf<Pair<File, List<File>>?>(null) }
    var renameTarget by remember { mutableStateOf<Pair<Int, FileItem>?>(null) }
    var showMkdir by remember { mutableStateOf(false) }
    var backExitArmed by remember { mutableStateOf(false) }

    val activePane = panes.getOrElse(activePaneIdx) { panes.first() }
    val activeTab = activePane.activeTab
    val selectedCount = activeTab.selectedPaths.size

    val canGoUpActive = remember(
        activePaneIdx,
        activeTab.root,
        activeTab.path,
        activeTab.isSearchMode,
        hasPrivileged,
        settings.workMode
    ) {
        vm.canGoUp(activePaneIdx)
    }

    LaunchedEffect(backExitArmed) {
        if (backExitArmed) {
            delay(2000L)
            backExitArmed = false
        }
    }

    LaunchedEffect(activePaneIdx, activeTab.root, activeTab.path) {
        backExitArmed = false
    }

    val hasInAppBackAction = showOverflowMenu ||
        drawerState.isOpen ||
        selectedCount > 0 ||
        activeTab.isSearchMode ||
        activeTab.filterText.isNotBlank() ||
        canGoUpActive

    // 拦截系统侧滑/返回键：优先关闭菜单/抽屉/多选/搜索，再逐级返回上级目录；
    // 无 Shizuku/Root 权限时最多返回至内部存储目录，在顶层目录双击返回退出应用
    BackHandler(enabled = hasInAppBackAction || !backExitArmed) {
        when {
            showOverflowMenu -> showOverflowMenu = false
            drawerState.isOpen -> scope.launch { drawerState.close() }
            selectedCount > 0 -> vm.clearSelection(activePaneIdx)
            activeTab.isSearchMode -> vm.goUp(activePaneIdx)
            activeTab.filterText.isNotBlank() -> vm.setFilter(activePaneIdx, "")
            vm.goUp(activePaneIdx) -> Unit
            else -> {
                backExitArmed = true
                val msg = if (activeTab.root == PaneRoot.Local && !hasPrivileged) {
                    "已在内部存储目录，再按一次返回退出"
                } else {
                    "已在顶层目录，再按一次返回退出"
                }
                vm.showToast(msg)
            }
        }
    }

    LaunchedEffect(toast) {
        toast?.let {
            snackbarHostState.showSnackbar(it)
            vm.clearToast()
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet(
                drawerShape = RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp),
                drawerContainerColor = MaterialTheme.colorScheme.surfaceContainerLow
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 14.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Rounded.FolderOpen,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text("Shizuku 文件管理器", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = when (settings.workMode) {
                                    WorkMode.NORMAL -> "普通访问模式"
                                    WorkMode.SHIZUKU -> "Shizuku 提权模式"
                                    WorkMode.ROOT -> "Root 提权模式"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                        color = MaterialTheme.colorScheme.outlineVariant
                    )

                    Text(
                        "快速访问与书签",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)
                    )
                    bookmarks.forEach { b ->
                        val isCurrent = activeTab.root == PaneRoot.Local && activeTab.path == b.path
                        NavigationDrawerItem(
                            label = { Text(b.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            selected = isCurrent,
                            icon = { Icon(Icons.Rounded.BookmarkBorder, null) },
                            modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding),
                            onClick = {
                                vm.navigate(activePaneIdx, PaneRoot.Local, b.path, b.name)
                                scope.launch { drawerState.close() }
                            }
                        )
                    }

                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                        color = MaterialTheme.colorScheme.outlineVariant
                    )

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(start = 24.dp, end = 14.dp, top = 2.dp, bottom = 4.dp)
                    ) {
                        Text(
                            "SMB 局域网共享",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f)
                        )
                        FilledTonalIconButton(
                            onClick = { showSmbAdd = true },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(Icons.Rounded.Add, "添加 SMB", modifier = Modifier.size(18.dp))
                        }
                    }
                    if (smbServers.isEmpty()) {
                        Text(
                            "暂无已保存的 SMB 共享",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp)
                        )
                    } else {
                        smbServers.forEach { s ->
                            val isCurrent = (activeTab.root as? PaneRoot.Smb)?.server?.id == s.id
                            NavigationDrawerItem(
                                label = { Text(s.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                selected = isCurrent,
                                icon = { Icon(Icons.Rounded.Dns, null) },
                                modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding),
                                onClick = {
                                    val startPath = if (s.share.isNotBlank()) "/${s.share}" else "/"
                                    vm.navigate(activePaneIdx, PaneRoot.Smb(s, s.share.ifBlank { null }), startPath, s.name)
                                    scope.launch { drawerState.close() }
                                }
                            )
                        }
                    }

                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                        color = MaterialTheme.colorScheme.outlineVariant
                    )

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(start = 24.dp, end = 14.dp, top = 2.dp, bottom = 4.dp)
                    ) {
                        Text(
                            "互联设备",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f)
                        )
                        FilledTonalIconButton(
                            onClick = { showLinkMgr = true },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(Icons.Rounded.Wifi, "管理互联", modifier = Modifier.size(18.dp))
                        }
                    }
                    if (linkDevices.isEmpty()) {
                        Text(
                            "点击右侧图标扫描或添加设备",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp)
                        )
                    } else {
                        linkDevices.forEach { d ->
                            val unread = unreadCounts[d.id] ?: 0
                            val isCurrent = (activeTab.root as? PaneRoot.Link)?.device?.id == d.id
                            NavigationDrawerItem(
                                label = { Text(d.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                selected = isCurrent,
                                icon = {
                                    Icon(
                                        if (d.type == "phone") Icons.Rounded.Smartphone else Icons.Rounded.Computer,
                                        null
                                    )
                                },
                                badge = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (unread > 0) Badge { Text("$unread") }
                                        IconButton(onClick = { chatDevice = d }) {
                                            Icon(Icons.Rounded.Chat, "聊天", modifier = Modifier.size(18.dp))
                                        }
                                    }
                                },
                                modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding),
                                onClick = {
                                    vm.navigate(activePaneIdx, PaneRoot.Link(d), "", d.name)
                                    scope.launch { drawerState.close() }
                                }
                            )
                        }
                    }
                }
            }
        }
    ) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.surface,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                if (selectedCount > 0) {
                    // MD3 多选上下文操作栏
                    TopAppBar(
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                        ),
                        navigationIcon = {
                            IconButton(onClick = { vm.clearSelection(activePaneIdx) }) {
                                Icon(Icons.Rounded.Close, "取消选择")
                            }
                        },
                        title = { Text("已选 $selectedCount 项", style = MaterialTheme.typography.titleMedium) },
                        actions = {
                            val selectedItems = remember(activeTab.items, activeTab.selectedPaths) {
                                activeTab.items.filter { activeTab.selectedPaths.contains(it.path) }
                            }
                            IconButton(onClick = { vm.selectAll(activePaneIdx) }) {
                                Icon(Icons.Rounded.SelectAll, "全选")
                            }
                            IconButton(onClick = { vm.copyOrCut(activePaneIdx, false, selectedItems) }) {
                                Icon(Icons.Rounded.ContentCopy, "复制")
                            }
                            IconButton(onClick = { vm.copyOrCut(activePaneIdx, true, selectedItems) }) {
                                Icon(Icons.Rounded.ContentCut, "剪切")
                            }
                            IconButton(onClick = { vm.deleteItems(activePaneIdx, selectedItems) }) {
                                Icon(
                                    Icons.Rounded.DeleteOutline,
                                    "删除",
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    )
                } else {
                    TopAppBar(
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.surface
                        ),
                        title = {
                            Text(
                                text = activeTab.title.ifBlank { "Shizuku 文件管理器" },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleLarge
                            )
                        },
                        navigationIcon = {
                            IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                Icon(Icons.Rounded.Menu, "菜单")
                            }
                        },
                        actions = {
                            IconButton(onClick = {
                                val nextView = if (settings.viewMode == ViewMode.LIST) ViewMode.GRID else ViewMode.LIST
                                vm.updateSettings { it.copy(viewMode = nextView) }
                            }) {
                                Icon(
                                    imageVector = if (settings.viewMode == ViewMode.LIST) {
                                        Icons.AutoMirrored.Rounded.ViewList
                                    } else {
                                        Icons.Rounded.GridView
                                    },
                                    contentDescription = if (settings.viewMode == ViewMode.LIST) {
                                        "列表视图（点击切换网格）"
                                    } else {
                                        "网格视图（点击切换列表）"
                                    }
                                )
                            }
                            IconButton(onClick = {
                                val next = when (settings.layoutMode) {
                                    LayoutMode.SINGLE -> LayoutMode.DUAL_HORIZONTAL
                                    LayoutMode.DUAL_HORIZONTAL -> LayoutMode.DUAL_VERTICAL
                                    LayoutMode.DUAL_VERTICAL -> LayoutMode.SINGLE
                                }
                                vm.updateSettings { it.copy(layoutMode = next) }
                            }) {
                                Icon(
                                    imageVector = when (settings.layoutMode) {
                                        LayoutMode.SINGLE -> Icons.Rounded.CropSquare
                                        LayoutMode.DUAL_HORIZONTAL -> Icons.Rounded.Splitscreen
                                        LayoutMode.DUAL_VERTICAL -> Icons.Rounded.Splitscreen
                                    },
                                    contentDescription = when (settings.layoutMode) {
                                        LayoutMode.SINGLE -> "单窗格（点击切换左右双窗格）"
                                        LayoutMode.DUAL_HORIZONTAL -> "左右双窗格（点击切换上下双窗格）"
                                        LayoutMode.DUAL_VERTICAL -> "上下双窗格（点击切换单窗格）"
                                    },
                                    modifier = if (settings.layoutMode == LayoutMode.DUAL_HORIZONTAL) {
                                        Modifier.rotate(90f)
                                    } else {
                                        Modifier
                                    }
                                )
                            }
                            Box {
                                IconButton(onClick = { showOverflowMenu = true }) {
                                    Icon(Icons.Rounded.MoreVert, "更多")
                                }
                                DropdownMenu(
                                    expanded = showOverflowMenu,
                                    onDismissRequest = { showOverflowMenu = false },
                                    shape = RoundedCornerShape(16.dp)
                                ) {
                                    if (settings.layoutMode != LayoutMode.SINGLE) {
                                        DropdownMenuItem(
                                            text = { Text("交换双窗格") },
                                            leadingIcon = { Icon(Icons.Rounded.SwapHoriz, null) },
                                            onClick = { showOverflowMenu = false; vm.swapPanes() }
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text("Shizuku 互联") },
                                        leadingIcon = { Icon(Icons.Rounded.Wifi, null) },
                                        onClick = { showOverflowMenu = false; showLinkMgr = true }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("添加 SMB 共享") },
                                        leadingIcon = { Icon(Icons.Rounded.Dns, null) },
                                        onClick = { showOverflowMenu = false; showSmbAdd = true }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("设置") },
                                        leadingIcon = { Icon(Icons.Rounded.Settings, null) },
                                        onClick = { showOverflowMenu = false; showSettings = true }
                                    )
                                }
                            }
                        }
                    )
                }
            },
            floatingActionButton = {
                if (selectedCount == 0 && (activeTab.root == PaneRoot.Local || activeTab.path.isNotBlank())) {
                    val fabInteraction = remember { MutableInteractionSource() }
                    val fabView = LocalView.current
                    FloatingActionButton(
                        onClick = {
                            PixelHaptics.action(fabView)
                            showMkdir = true
                        },
                        interactionSource = fabInteraction,
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.pixelPressScale(fabInteraction, pressedScale = 0.92f)
                    ) {
                        Icon(Icons.Rounded.CreateNewFolder, contentDescription = "新建文件夹")
                    }
                }
            },
            bottomBar = {
                // 独立状态收集作用域：传输速度高频刷新与剪贴板更新不会触发主列表重组
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                ) {
                    TransferProgressCard(vm)
                    ClipboardActionBanner(
                        vm = vm,
                        activePaneIdx = activePaneIdx,
                        targetTitle = if (settings.layoutMode != LayoutMode.SINGLE) activeTab.title else null
                    )
                    MiniAudioPlayerBar()
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                when (settings.layoutMode) {
                    LayoutMode.SINGLE -> PaneView(
                        paneIdx = 0,
                        pane = panes[0],
                        isActive = true,
                        showActiveOutline = false,
                        viewMode = settings.viewMode,
                        vm = vm,
                        onLongPress = { actionTarget = 0 to it },
                        modifier = Modifier.fillMaxSize()
                    )
                    LayoutMode.DUAL_HORIZONTAL -> Row(Modifier.fillMaxSize()) {
                        PaneView(
                            paneIdx = 0,
                            pane = panes[0],
                            isActive = activePaneIdx == 0,
                            showActiveOutline = true,
                            viewMode = settings.viewMode,
                            vm = vm,
                            onLongPress = { actionTarget = 0 to it },
                            modifier = Modifier.weight(1f).fillMaxHeight()
                        )
                        VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        PaneView(
                            paneIdx = 1,
                            pane = panes[1],
                            isActive = activePaneIdx == 1,
                            showActiveOutline = true,
                            viewMode = settings.viewMode,
                            vm = vm,
                            onLongPress = { actionTarget = 1 to it },
                            modifier = Modifier.weight(1f).fillMaxHeight()
                        )
                    }
                    LayoutMode.DUAL_VERTICAL -> Column(Modifier.fillMaxSize()) {
                        PaneView(
                            paneIdx = 0,
                            pane = panes[0],
                            isActive = activePaneIdx == 0,
                            showActiveOutline = true,
                            viewMode = settings.viewMode,
                            vm = vm,
                            onLongPress = { actionTarget = 0 to it },
                            modifier = Modifier.weight(1f).fillMaxWidth()
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        PaneView(
                            paneIdx = 1,
                            pane = panes[1],
                            isActive = activePaneIdx == 1,
                            showActiveOutline = true,
                            viewMode = settings.viewMode,
                            vm = vm,
                            onLongPress = { actionTarget = 1 to it },
                            modifier = Modifier.weight(1f).fillMaxWidth()
                        )
                    }
                }
            }
        }
    }

    // 各类 MD3 弹窗与 BottomSheet
    mediaRequest?.let { MediaViewerOverlay(it, onClose = { vm.closeMediaViewer() }) }
    if (showSettings) SettingsDialog(vm, onDismiss = { showSettings = false })
    if (showSmbAdd) SmbAddDialog(onDismiss = { showSmbAdd = false }, onSave = { vm.saveSmbServer(it) })
    if (showLinkMgr) LinkManagerDialog(vm, onDismiss = { showLinkMgr = false }, onOpenChat = { chatDevice = it })
    chatDevice?.let { ChatDialog(vm, it, onDismiss = { chatDevice = null }) }
    propsTarget?.let { PropertiesDialog(it, onDismiss = { propsTarget = null }) }
    archiveViewFile?.let { f ->
        ArchiveViewerDialog(
            archiveFile = f,
            onDismiss = { archiveViewFile = null },
            onExtracted = { vm.reloadPane(activePaneIdx) },
            onToast = { vm.showToast(it) }
        )
    }
    compressReq?.let { (dir, srcs) ->
        CompressDialog(
            sources = srcs,
            destDir = dir,
            onDismiss = { compressReq = null },
            onDone = { vm.reloadPane(activePaneIdx) },
            onToast = { vm.showToast(it) }
        )
    }
    actionTarget?.let { (pIdx, item) ->
        val tab = panes[pIdx].activeTab
        val isDual = settings.layoutMode != LayoutMode.SINGLE
        val otherTab = if (isDual) panes.getOrNull(if (pIdx == 0) 1 else 0)?.activeTab else null
        FileActionBottomSheet(
            item = item,
            isLocal = tab.root == PaneRoot.Local,
            isDualPane = isDual,
            otherPaneTitle = otherTab?.title,
            onDismiss = { actionTarget = null },
            onOpenWith = { vm.openWithSystem(item, tab.root) },
            onCopy = { vm.copyOrCut(pIdx, false, listOf(item)) },
            onCut = { vm.copyOrCut(pIdx, true, listOf(item)) },
            onCopyToOtherPane = { vm.transferToOtherPane(pIdx, false, listOf(item)) },
            onMoveToOtherPane = { vm.transferToOtherPane(pIdx, true, listOf(item)) },
            onRename = { renameTarget = pIdx to item },
            onDelete = { vm.deleteItems(pIdx, listOf(item)) },
            onProps = { propsTarget = item },
            onBookmark = { vm.addBookmark(item.name, item.path) },
            onViewArchive = { archiveViewFile = File(item.path) },
            onCompress = { compressReq = File(tab.path) to listOf(File(item.path)) }
        )
    }
    renameTarget?.let { (pIdx, item) ->
        var nextName by remember(item.path) { mutableStateOf(item.name) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            shape = RoundedCornerShape(28.dp),
            icon = { Icon(Icons.Rounded.DriveFileRenameOutline, contentDescription = null) },
            title = { Text("重命名") },
            text = {
                OutlinedTextField(
                    value = nextName,
                    onValueChange = { nextName = it },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    enabled = nextName.isNotBlank(),
                    onClick = { vm.renameItem(pIdx, item, nextName.trim()); renameTarget = null }
                ) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("取消") } }
        )
    }
    if (showMkdir) {
        var folderName by remember { mutableStateOf("新建文件夹") }
        AlertDialog(
            onDismissRequest = { showMkdir = false },
            shape = RoundedCornerShape(28.dp),
            icon = { Icon(Icons.Rounded.CreateNewFolder, contentDescription = null) },
            title = { Text("新建文件夹") },
            text = {
                OutlinedTextField(
                    value = folderName,
                    onValueChange = { folderName = it },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    enabled = folderName.isNotBlank(),
                    onClick = { vm.createFolder(activePaneIdx, folderName.trim()); showMkdir = false }
                ) { Text("创建") }
            },
            dismissButton = { TextButton(onClick = { showMkdir = false }) { Text("取消") } }
        )
    }
}

/** 独立收集传输进度状态的 MD3 悬浮进度卡片（下载/上传/复制/移动），隔离高频刷新避免列表重组 */
@Composable
private fun TransferProgressCard(vm: FileManagerViewModel) {
    val transfer by vm.transfer.collectAsState()
    if (!transfer.active) return

    val progress = if (transfer.totalBytes > 0L) {
        (transfer.doneBytes.toFloat() / transfer.totalBytes.toFloat()).coerceIn(0f, 1f)
    } else null

    ElevatedCard(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        ),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 4.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Rounded.Downloading,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = transfer.title.ifBlank { "正在传输" },
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = transfer.currentFile,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                FilledTonalButton(
                    onClick = { vm.cancelTransfer() },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                ) {
                    Text("取消")
                }
            }

            if (progress != null) {
                LinearProgressIndicator(
                    progress = { progress },
                    strokeCap = StrokeCap.Round,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                )
            } else {
                LinearProgressIndicator(
                    strokeCap = StrokeCap.Round,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = buildString {
                        if (transfer.totalBytes > 0) {
                            append("${formatFileSize(transfer.doneBytes)} / ${formatFileSize(transfer.totalBytes)}")
                        }
                        if (transfer.totalCount > 0) {
                            if (isNotEmpty()) append(" · ")
                            append("${transfer.doneCount}/${transfer.totalCount} 项")
                        }
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "${formatFileSize(transfer.speedBytesPerSec)}/s",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

/** 独立收集剪贴板状态的 MD3 粘贴悬浮条 */
@Composable
private fun ClipboardActionBanner(
    vm: FileManagerViewModel,
    activePaneIdx: Int,
    targetTitle: String? = null
) {
    val clipboard by vm.clipboard.collectAsState()
    val clip = clipboard ?: return

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        tonalElevation = 2.dp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                if (clip.isCut) Icons.Rounded.ContentCut else Icons.Rounded.ContentCopy,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "已${if (clip.isCut) "剪切" else "复制"} ${clip.items.size} 项",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!targetTitle.isNullOrBlank()) {
                    Text(
                        "目标窗口：$targetTitle",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Button(
                onClick = { vm.pasteInto(activePaneIdx) },
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
            ) {
                Text("粘贴到此处")
            }
            IconButton(
                onClick = { vm.clearClipboard() },
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    Icons.Rounded.Close,
                    contentDescription = "取消剪贴板",
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PaneView(
    paneIdx: Int,
    pane: PaneState,
    isActive: Boolean,
    showActiveOutline: Boolean,
    viewMode: ViewMode,
    vm: FileManagerViewModel,
    onLongPress: (FileItem) -> Unit,
    modifier: Modifier = Modifier
) {
    val tab = pane.activeTab
    val filtered = remember(tab.items, tab.filterText) {
        if (tab.filterText.isBlank()) tab.items
        else tab.items.filter { it.name.contains(tab.filterText, ignoreCase = true) }
    }
    val inSelectionMode = tab.selectedPaths.isNotEmpty()
    var showSortMenu by remember { mutableStateOf(false) }
    val latestIsActive by rememberUpdatedState(isActive)

    // MT 管理器式左滑多选：左滑第 1 个文件设起点，左滑第 2 个文件自动全选（或批量取消）两者之间所有文件
    var swipeAnchor by remember(tab.id, tab.path) { mutableStateOf<Pair<String, Boolean>?>(null) }
    LaunchedEffect(inSelectionMode) {
        if (!inSelectionMode) swipeAnchor = null
    }

    val handleLeftSwipe: (FileItem) -> Unit = { item ->
        vm.setActivePane(paneIdx)
        val curIdx = filtered.indexOfFirst { it.path == item.path }
        if (curIdx >= 0) {
            val anchor = swipeAnchor
            val anchorIdx = if (anchor != null) filtered.indexOfFirst { it.path == anchor.first } else -1
            if (anchor == null || anchorIdx < 0) {
                val targetSelect = !tab.selectedPaths.contains(item.path)
                vm.setPathsSelected(paneIdx, listOf(item.path), targetSelect)
                swipeAnchor = item.path to targetSelect
            } else if (anchorIdx == curIdx) {
                val nextSelect = !tab.selectedPaths.contains(item.path)
                vm.setPathsSelected(paneIdx, listOf(item.path), nextSelect)
                swipeAnchor = null
            } else {
                val start = minOf(anchorIdx, curIdx)
                val end = maxOf(anchorIdx, curIdx)
                val rangePaths = (start..end).map { filtered[it].path }
                vm.setPathsSelected(paneIdx, rangePaths, anchor.second)
                swipeAnchor = null
            }
        }
    }

    // 在 Initial 阶段非消费式监听任意点击/按压/滑动/滚轮，确保触碰或滑动任一窗口即立刻聚焦
    Column(
        modifier = modifier
            .pointerInput(paneIdx) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (
                            !latestIsActive &&
                            (event.type == PointerEventType.Press ||
                                event.type == PointerEventType.Move ||
                                event.type == PointerEventType.Scroll)
                        ) {
                            vm.setActivePane(paneIdx)
                        }
                    }
                }
            }
            .then(
                if (showActiveOutline && isActive) {
                    Modifier.border(2.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.72f))
                } else Modifier
            )
    ) {
        val paneView = LocalView.current
        // MD3 胶囊多标签栏
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    if (showActiveOutline && isActive) MaterialTheme.colorScheme.surfaceContainerHigh
                    else MaterialTheme.colorScheme.surfaceContainerLow
                )
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            pane.tabs.forEachIndexed { idx, t ->
                val selected = idx == pane.activeTabIndex
                val tabInteraction = remember(t.id) { MutableInteractionSource() }
                val tabBg by animateColorAsState(
                    targetValue = if (selected) MaterialTheme.colorScheme.secondaryContainer
                    else MaterialTheme.colorScheme.surfaceContainer,
                    animationSpec = tween(160),
                    label = "tabBg"
                )
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = tabBg,
                    interactionSource = tabInteraction,
                    modifier = Modifier.pixelPressScale(tabInteraction, pressedScale = 0.94f),
                    onClick = {
                        PixelHaptics.tap(paneView)
                        vm.setActivePane(paneIdx)
                        vm.selectTab(paneIdx, idx)
                    }
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(start = 12.dp, end = if (pane.tabs.size > 1) 4.dp else 12.dp, top = 6.dp, bottom = 6.dp)
                    ) {
                        Text(
                            text = t.title,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 120.dp)
                        )
                        if (pane.tabs.size > 1) {
                            Spacer(Modifier.width(4.dp))
                            IconButton(
                                onClick = {
                                    PixelHaptics.tap(paneView)
                                    vm.closeTab(paneIdx, idx)
                                },
                                modifier = Modifier.size(20.dp)
                            ) {
                                Icon(
                                    Icons.Rounded.Close,
                                    "关闭标签",
                                    modifier = Modifier.size(14.dp),
                                    tint = if (selected) MaterialTheme.colorScheme.onSecondaryContainer
                                    else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
            val addTabInteraction = remember { MutableInteractionSource() }
            FilledTonalIconButton(
                onClick = {
                    PixelHaptics.tap(paneView)
                    vm.addTab(paneIdx)
                },
                interactionSource = addTabInteraction,
                modifier = Modifier
                    .size(32.dp)
                    .pixelPressScale(addTabInteraction, pressedScale = 0.90f)
            ) {
                Icon(Icons.Rounded.Add, "新建标签", modifier = Modifier.size(18.dp))
            }
        }

        // MD3 紧凑胶囊搜索栏
        var queryDraft by remember(tab.id) { mutableStateOf(tab.filterText) }
        LaunchedEffect(tab.path, tab.root, tab.isSearchMode, tab.filterText) {
            if (tab.filterText.isEmpty() && !tab.isSearchMode && queryDraft.isNotEmpty()) {
                queryDraft = ""
            }
        }
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(42.dp)
                    .padding(start = 14.dp, end = 6.dp)
            ) {
                Icon(
                    Icons.Rounded.Search,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(10.dp))
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (queryDraft.isEmpty()) {
                        Text(
                            text = if (tab.root == PaneRoot.Local) "筛选当前目录或回车递归搜索…" else "筛选当前目录…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    BasicTextField(
                        value = queryDraft,
                        onValueChange = {
                            queryDraft = it
                            vm.setFilter(paneIdx, it)
                        },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = MaterialTheme.colorScheme.onSurface
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(
                            onSearch = {
                                if (tab.root == PaneRoot.Local && queryDraft.isNotBlank()) {
                                    vm.startLocalSearch(paneIdx, queryDraft)
                                }
                            }
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (queryDraft.isNotEmpty()) {
                    IconButton(
                        onClick = {
                            PixelHaptics.tap(paneView)
                            queryDraft = ""
                            vm.setFilter(paneIdx, "")
                            if (tab.isSearchMode) vm.reloadPane(paneIdx)
                        },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(Icons.Rounded.Close, "清除", modifier = Modifier.size(16.dp))
                    }
                }
                if (tab.root == PaneRoot.Local && queryDraft.isNotBlank()) {
                    FilledTonalIconButton(
                        onClick = {
                            PixelHaptics.tap(paneView)
                            vm.startLocalSearch(paneIdx, queryDraft)
                        },
                        modifier = Modifier.size(30.dp)
                    ) {
                        Icon(Icons.Rounded.TravelExplore, "递归搜索", modifier = Modifier.size(16.dp))
                    }
                }
            }
        }

        // 面包屑路径导航 + 排序/刷新工具行
        val hasPrivileged by vm.hasPrivilegedAccess.collectAsState()
        val canGoUp = remember(paneIdx, tab.root, tab.path, tab.isSearchMode, hasPrivileged) {
            vm.canGoUp(paneIdx)
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = {
                    PixelHaptics.tap(paneView)
                    vm.setActivePane(paneIdx)
                    vm.goUp(paneIdx)
                },
                enabled = canGoUp,
                modifier = Modifier.size(34.dp)
            ) {
                Icon(Icons.Rounded.ArrowUpward, "上级目录", modifier = Modifier.size(18.dp))
            }

            // 可横向滚动路径条
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 2.dp)
            ) {
                val displayPath = tab.path.ifBlank { tab.title }
                val segments = remember(displayPath, tab.root, vm.internalStorageRoot) {
                    buildBreadcrumbs(displayPath, tab.root, vm.internalStorageRoot)
                }
                segments.forEachIndexed { idx, (label, targetPath) ->
                    if (idx > 0) {
                        Icon(
                            Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    val isLast = idx == segments.lastIndex
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (isLast) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (isLast) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .pixelClickable(
                                shape = RoundedCornerShape(10.dp),
                                enabled = targetPath != null && !isLast,
                                pressedScale = 0.94f
                            ) {
                                targetPath?.let { vm.navigate(paneIdx, tab.root, it, label) }
                            }
                            .padding(horizontal = 7.dp, vertical = 5.dp)
                    )
                }
            }

            Box {
                IconButton(onClick = { showSortMenu = true }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.AutoMirrored.Rounded.Sort, "排序", modifier = Modifier.size(18.dp))
                }
                DropdownMenu(
                    expanded = showSortMenu,
                    onDismissRequest = { showSortMenu = false },
                    shape = RoundedCornerShape(16.dp)
                ) {
                    val sortLabels = listOf(
                        SortField.NAME to "按名称",
                        SortField.DATE to "按修改时间",
                        SortField.SIZE to "按大小",
                        SortField.TYPE to "按类型"
                    )
                    sortLabels.forEach { (field, label) ->
                        val active = tab.sortField == field
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (active) "$label (${if (tab.sortOrder == SortOrder.ASC) "升序" else "降序"})"
                                    else label
                                )
                            },
                            leadingIcon = {
                                if (active) Icon(Icons.Rounded.Check, null, tint = MaterialTheme.colorScheme.primary)
                            },
                            onClick = {
                                showSortMenu = false
                                val nextOrder = if (active) {
                                    if (tab.sortOrder == SortOrder.ASC) SortOrder.DESC else SortOrder.ASC
                                } else SortOrder.ASC
                                vm.setSort(paneIdx, field, nextOrder)
                            }
                        )
                    }
                }
            }

            IconButton(onClick = { vm.reloadPane(paneIdx) }, modifier = Modifier.size(34.dp)) {
                Icon(Icons.Rounded.Refresh, "刷新", modifier = Modifier.size(18.dp))
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

        // 内容列表或图标网格（高性能滚动状态管理）
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                tab.loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                tab.error != null -> Column(
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(40.dp)
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        tab.error,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                filtered.isEmpty() -> Column(
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        Icons.Rounded.FolderOpen,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                        modifier = Modifier.size(48.dp)
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = if (tab.filterText.isNotBlank()) "没有匹配的文件" else "文件夹为空",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                viewMode == ViewMode.LIST -> {
                    val listState = rememberLazyListState()
                    val isScrollingProvider = remember(listState) { { listState.isScrollInProgress } }
                    LaunchedEffect(listState.isScrollInProgress) {
                        if (listState.isScrollInProgress && !latestIsActive) {
                            vm.setActivePane(paneIdx)
                        }
                    }
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 88.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(
                            items = filtered,
                            key = { it.path },
                            contentType = { if (it.isDirectory) 0 else 1 }
                        ) { item ->
                            val isSel = tab.selectedPaths.contains(item.path)
                            val isAnchor = swipeAnchor?.first == item.path
                            FileListRow(
                                item = item,
                                root = tab.root,
                                isSelected = isSel,
                                isSwipeAnchor = isAnchor,
                                isScrollingProvider = isScrollingProvider,
                                onClick = {
                                    vm.setActivePane(paneIdx)
                                    if (inSelectionMode) vm.toggleSelect(paneIdx, item.path)
                                    else vm.openItem(paneIdx, item)
                                },
                                onLongClick = {
                                    vm.setActivePane(paneIdx)
                                    onLongPress(item)
                                },
                                onToggleSelect = {
                                    vm.setActivePane(paneIdx)
                                    vm.toggleSelect(paneIdx, item.path)
                                },
                                onLeftSwipe = { handleLeftSwipe(item) }
                            )
                        }
                    }
                }
                else -> {
                    val gridState = rememberLazyGridState()
                    val isScrollingProvider = remember(gridState) { { gridState.isScrollInProgress } }
                    LaunchedEffect(gridState.isScrollInProgress) {
                        if (gridState.isScrollInProgress && !latestIsActive) {
                            vm.setActivePane(paneIdx)
                        }
                    }
                    LazyVerticalGrid(
                        state = gridState,
                        columns = GridCells.Adaptive(108.dp),
                        contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 88.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(
                            items = filtered,
                            key = { it.path },
                            contentType = { if (it.isDirectory) 0 else 1 }
                        ) { item ->
                            val isSel = tab.selectedPaths.contains(item.path)
                            val isAnchor = swipeAnchor?.first == item.path
                            FileGridCard(
                                item = item,
                                root = tab.root,
                                isSelected = isSel,
                                isSwipeAnchor = isAnchor,
                                isScrollingProvider = isScrollingProvider,
                                onClick = {
                                    vm.setActivePane(paneIdx)
                                    if (inSelectionMode) vm.toggleSelect(paneIdx, item.path)
                                    else vm.openItem(paneIdx, item)
                                },
                                onLongClick = {
                                    vm.setActivePane(paneIdx)
                                    onLongPress(item)
                                },
                                onLeftSwipe = { handleLeftSwipe(item) }
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 仅响应纯左滑的手势修饰符（MT 管理器式区间选择）：
 * - 纵向滑动立即让出，对 LazyColumn/LazyVerticalGrid 滑动帧率零影响
 * - 向右滑动立即让出，不干扰侧滑抽屉手势
 * - 仅在 draw 阶段应用 graphicsLayer 位移，松手弹性回弹并触发触感反馈
 */
private fun Modifier.leftSwipeToSelect(
    key: Any,
    onLeftSwipe: () -> Unit
): Modifier = composed {
    val currentOnLeftSwipe by rememberUpdatedState(onLeftSwipe)
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val maxDragPx = remember(density) { with(density) { 52.dp.toPx() } }
    val triggerPx = remember(density) { with(density) { 32.dp.toPx() } }
    var dragOffsetPx by remember(key) { mutableFloatStateOf(0f) }

    this
        .graphicsLayer { translationX = dragOffsetPx }
        .pointerInput(key, maxDragPx, triggerPx) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                var totalDx = 0f
                var totalDy = 0f
                var trackingLeft = false
                var crossedThreshold = false
                val touchSlop = viewConfiguration.touchSlop
                try {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            if (trackingLeft && crossedThreshold) {
                                currentOnLeftSwipe()
                            }
                            break
                        }
                        val delta = change.positionChange()
                        totalDx += delta.x
                        totalDy += delta.y
                        if (!trackingLeft) {
                            if (abs(totalDy) > touchSlop) break
                            if (totalDx > touchSlop) break
                            if (totalDx < -touchSlop && abs(totalDx) > abs(totalDy) * 1.2f) {
                                trackingLeft = true
                                change.consume()
                                val next = totalDx.coerceIn(-maxDragPx, 0f)
                                dragOffsetPx = next
                                if (!crossedThreshold && next <= -triggerPx) {
                                    crossedThreshold = true
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                }
                            }
                        } else {
                            change.consume()
                            val next = (dragOffsetPx + delta.x).coerceIn(-maxDragPx, 0f)
                            dragOffsetPx = next
                            if (!crossedThreshold && next <= -triggerPx) {
                                crossedThreshold = true
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            }
                        }
                    }
                } finally {
                    val start = dragOffsetPx
                    if (start != 0f) {
                        scope.launch {
                            animate(
                                initialValue = start,
                                targetValue = 0f,
                                animationSpec = spring()
                            ) { v, _ -> dragOffsetPx = v }
                        }
                    }
                }
            }
        }
}

/** 高性能 MD3 / PixelOS 列表行组件（弹性按压、动态色波纹、触觉反馈、副标题预缓存，支持左滑范围多选） */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileListRow(
    item: FileItem,
    root: PaneRoot,
    isSelected: Boolean,
    isSwipeAnchor: Boolean,
    isScrollingProvider: () -> Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onToggleSelect: () -> Unit,
    onLeftSwipe: () -> Unit
) {
    val subtitle = remember(item.name, item.isDirectory, item.size, item.modified) {
        if (item.isDirectory) {
            if (item.modified > 0L) "文件夹 · ${formatTime(item.modified)}" else "文件夹"
        } else {
            val pending = isDownloadPendingFile(item.name)
            val t = formatTime(item.modified)
            val prefix = if (pending) "下载中 · ${formatFileSize(item.size)}" else formatFileSize(item.size)
            if (t.isNotEmpty()) "$prefix · $t" else prefix
        }
    }

    val rowInteraction = remember { MutableInteractionSource() }
    val badgeInteraction = remember { MutableInteractionSource() }
    val view = LocalView.current
    val rowShape = RoundedCornerShape(16.dp)
    val containerColor by animateColorAsState(
        targetValue = if (isSelected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
        animationSpec = tween(160),
        label = "fileRowBg"
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .leftSwipeToSelect(key = item.path, onLeftSwipe = onLeftSwipe)
            .pixelPressScale(rowInteraction, pressedScale = 0.975f)
            .clip(rowShape)
            .background(containerColor)
            .then(
                if (isSwipeAnchor) {
                    Modifier.border(1.5.dp, MaterialTheme.colorScheme.primary, rowShape)
                } else Modifier
            )
            .combinedClickable(
                interactionSource = rowInteraction,
                indication = ripple(bounded = true, color = MaterialTheme.colorScheme.primary),
                onClick = {
                    PixelHaptics.tap(view)
                    onClick()
                },
                onLongClick = {
                    PixelHaptics.longPress(view)
                    onLongClick()
                }
            )
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .pixelPressScale(badgeInteraction, pressedScale = 0.90f)
                .clip(RoundedCornerShape(12.dp))
                .clickable(
                    interactionSource = badgeInteraction,
                    indication = ripple(bounded = true, color = MaterialTheme.colorScheme.primary),
                    onClick = {
                        PixelHaptics.tap(view)
                        onToggleSelect()
                    }
                ),
            contentAlignment = Alignment.Center
        ) {
            if (isSelected) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Rounded.Check,
                        contentDescription = "已选中",
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(22.dp)
                    )
                }
            } else {
                FileThumbBadge(
                    item = item,
                    root = root,
                    sizeDp = 44,
                    isScrollingProvider = isScrollingProvider
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = item.name,
                style = MaterialTheme.typography.bodyLarge,
                color = if (isSelected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (isSwipeAnchor) {
            Spacer(Modifier.width(8.dp))
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer
            ) {
                Text(
                    text = "起点",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        }
    }
}

/** 高性能 MD3 / PixelOS 网格卡片组件（弹性微缩、表层动态色波纹与触觉反馈，支持左滑范围多选） */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileGridCard(
    item: FileItem,
    root: PaneRoot,
    isSelected: Boolean,
    isSwipeAnchor: Boolean,
    isScrollingProvider: () -> Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onLeftSwipe: () -> Unit
) {
    val sizeLabel = remember(item.name, item.isDirectory, item.size) {
        when {
            item.isDirectory -> "文件夹"
            isDownloadPendingFile(item.name) -> "下载中 · ${formatFileSize(item.size)}"
            else -> formatFileSize(item.size)
        }
    }

    val cardInteraction = remember { MutableInteractionSource() }
    val view = LocalView.current
    val cardShape = RoundedCornerShape(16.dp)
    val cardColor by animateColorAsState(
        targetValue = if (isSelected) MaterialTheme.colorScheme.secondaryContainer
        else MaterialTheme.colorScheme.surfaceContainerLow,
        animationSpec = tween(160),
        label = "fileGridBg"
    )

    Surface(
        shape = cardShape,
        color = cardColor,
        tonalElevation = if (isSelected) 2.dp else 0.dp,
        modifier = Modifier
            .fillMaxWidth()
            .leftSwipeToSelect(key = item.path, onLeftSwipe = onLeftSwipe)
            .pixelPressScale(cardInteraction, pressedScale = 0.95f)
            .then(
                if (isSwipeAnchor) {
                    Modifier.border(1.5.dp, MaterialTheme.colorScheme.primary, cardShape)
                } else Modifier
            )
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    interactionSource = cardInteraction,
                    indication = ripple(bounded = true, color = MaterialTheme.colorScheme.primary),
                    onClick = {
                        PixelHaptics.tap(view)
                        onClick()
                    },
                    onLongClick = {
                        PixelHaptics.longPress(view)
                        onLongClick()
                    }
                )
                .padding(10.dp)
        ) {
            Box(contentAlignment = Alignment.TopEnd) {
                FileThumbBadge(
                    item = item,
                    root = root,
                    sizeDp = 60,
                    isScrollingProvider = isScrollingProvider
                )
                if (isSelected) {
                    Box(
                        modifier = Modifier
                            .padding(2.dp)
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Rounded.Check,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(13.dp)
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = item.name,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelMedium,
                color = if (isSelected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = if (isSwipeAnchor) "起点 · $sizeLabel" else sizeLabel,
                maxLines = 1,
                style = MaterialTheme.typography.labelSmall,
                color = if (isSwipeAnchor) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * 同步缓存优先 + 滑动静默节流的 MD3 文件图标/缩略图徽章
 * - 命中内存缓存时在第 0 帧直接绘制 ImageBitmap，零闪烁、零协程开销
 * - 未命中时若列表正在快速滑动，等待滚动停稳后再进入限流解码队列，彻底消除滑动卡顿
 */
@Composable
private fun FileThumbBadge(
    item: FileItem,
    root: PaneRoot,
    sizeDp: Int,
    isScrollingProvider: () -> Boolean
) {
    val context = LocalContext.current
    val reqPx = if (sizeDp <= 48) 128 else 192
    val needsThumb = !item.isDirectory && when (root) {
        PaneRoot.Local -> item.kind == FileKind.IMAGE ||
            item.kind == FileKind.VIDEO ||
            item.kind == FileKind.AUDIO ||
            item.kind == FileKind.APK
        is PaneRoot.Link -> item.kind == FileKind.IMAGE || item.kind == FileKind.VIDEO
        is PaneRoot.Smb -> false
    }

    val cached = remember(item.path, root, reqPx) {
        if (!needsThumb) null
        else when (root) {
            PaneRoot.Local -> ThumbnailLoader.peekLocal(item.path, reqPx)
            is PaneRoot.Link -> ThumbnailLoader.peekRemote(root.device, item.path, 256)
            is PaneRoot.Smb -> null
        }
    }

    var loaded by remember(item.path, root, reqPx) { mutableStateOf<ImageBitmap?>(cached) }

    if (needsThumb && loaded == null) {
        val knownMissing = remember(item.path, root, reqPx) {
            when (root) {
                PaneRoot.Local -> ThumbnailLoader.isKnownMissingLocal(item.path, reqPx)
                is PaneRoot.Link -> ThumbnailLoader.isKnownMissingRemote(root.device, item.path, 256)
                is PaneRoot.Smb -> true
            }
        }
        if (!knownMissing) {
            LaunchedEffect(item.path, root, reqPx) {
                if (isScrollingProvider()) {
                    snapshotFlow { isScrollingProvider() }.first { !it }
                }
                val img = when (root) {
                    PaneRoot.Local -> ThumbnailLoader.loadLocalImage(context, item.path, reqPx)
                    is PaneRoot.Link -> ThumbnailLoader.loadRemoteImage(root.device, item.path, 256)
                    is PaneRoot.Smb -> null
                }
                if (img != null) loaded = img
            }
        }
    }

    val shape = RoundedCornerShape(12.dp)
    val img = loaded
    if (img != null) {
        Image(
            bitmap = img,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(sizeDp.dp)
                .clip(shape)
        )
    } else {
        val (bgColor, iconColor) = fileKindTonalColors(item.kind)
        Box(
            modifier = Modifier
                .size(sizeDp.dp)
                .clip(shape)
                .background(bgColor),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = fileKindIcon(item.kind),
                contentDescription = null,
                tint = iconColor,
                modifier = Modifier.size((sizeDp * 0.54f).dp)
            )
        }
    }
}

@Composable
private fun fileKindTonalColors(kind: FileKind): Pair<Color, Color> {
    val cs = MaterialTheme.colorScheme
    return when (kind) {
        FileKind.FOLDER -> cs.primaryContainer to cs.onPrimaryContainer
        FileKind.IMAGE -> cs.tertiaryContainer to cs.onTertiaryContainer
        FileKind.VIDEO -> cs.secondaryContainer to cs.onSecondaryContainer
        FileKind.AUDIO -> cs.tertiaryContainer to cs.onTertiaryContainer
        FileKind.ARCHIVE -> cs.surfaceContainerHighest to cs.primary
        FileKind.APK -> cs.primaryContainer to cs.onPrimaryContainer
        FileKind.DOCUMENT -> cs.secondaryContainer to cs.onSecondaryContainer
        FileKind.OTHER -> cs.surfaceContainerHighest to cs.onSurfaceVariant
    }
}

/** 构造面包屑分段（标签名 -> 目标路径，null 表示不可跳转） */
private fun buildBreadcrumbs(
    path: String,
    root: PaneRoot,
    internalRoot: String = "/storage/emulated/0"
): List<Pair<String, String?>> {
    if (path.isBlank()) return listOf("设备根目录" to null)
    val normInternal = internalRoot.trimEnd('/').ifEmpty { "/storage/emulated/0" }
    val normPath = path.trimEnd('/').ifEmpty { "/" }
    if (root == PaneRoot.Local && (normPath == normInternal || normPath.startsWith("$normInternal/"))) {
        val rest = normPath.removePrefix(normInternal).trim('/').split('/').filter { it.isNotEmpty() }
        val out = mutableListOf<Pair<String, String?>>("内部存储" to normInternal)
        var acc = normInternal
        rest.forEach { seg ->
            acc = "$acc/$seg"
            out += seg to acc
        }
        return out
    }
    if (path.startsWith("/")) {
        val parts = path.trim('/').split('/').filter { it.isNotEmpty() }
        val out = mutableListOf<Pair<String, String?>>("/" to "/")
        var acc = ""
        parts.forEach { seg ->
            acc = "$acc/$seg"
            out += seg to acc
        }
        return out
    }
    // Windows 远程路径，如 C:/Users/demo
    val clean = path.trimEnd('/')
    val parts = clean.split('/').filter { it.isNotEmpty() }
    if (parts.isEmpty()) return listOf(path to null)
    val out = mutableListOf<Pair<String, String?>>()
    var acc = ""
    parts.forEachIndexed { idx, seg ->
        acc = if (idx == 0) "$seg/" else "${acc.trimEnd('/')}/$seg"
        out += seg to acc
    }
    return out
}
