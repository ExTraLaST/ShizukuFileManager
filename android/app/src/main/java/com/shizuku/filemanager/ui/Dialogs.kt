package com.shizuku.filemanager.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shizuku.filemanager.FileManagerViewModel
import com.shizuku.filemanager.fs.*
import com.shizuku.filemanager.model.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val TIME_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm", Locale.CHINA)
        .withZone(ZoneId.systemDefault())

fun formatFileSize(bytes: Long): String {
    if (bytes <= 0) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var v = bytes.toDouble()
    var i = 0
    while (v >= 1024 && i < units.lastIndex) {
        v /= 1024
        i++
    }
    return if (i == 0) "${v.toLong()} B" else String.format(Locale.CHINA, "%.1f %s", v, units[i])
}

/** 使用线程安全且零分配的 DateTimeFormatter，避免滑动列表时反复创建 SimpleDateFormat */
fun formatTime(ms: Long): String {
    if (ms <= 0L) return ""
    return runCatching { TIME_FORMATTER.format(Instant.ofEpochMilli(ms)) }.getOrDefault("")
}

/** 文件长按操作表 — Material 3 ModalBottomSheet */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FileActionBottomSheet(
    item: FileItem,
    isLocal: Boolean,
    isDualPane: Boolean = false,
    otherPaneTitle: String? = null,
    onDismiss: () -> Unit,
    onOpenWith: () -> Unit,
    onCopy: () -> Unit,
    onCut: () -> Unit,
    onCopyToOtherPane: () -> Unit = {},
    onMoveToOtherPane: () -> Unit = {},
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onProps: () -> Unit,
    onBookmark: () -> Unit,
    onViewArchive: () -> Unit,
    onCompress: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(bottom = 16.dp)
        ) {
            // 顶部文件摘要头
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = fileKindIcon(item.kind),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = item.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (item.isDirectory) "文件夹"
                        else "${formatFileSize(item.size)} · ${formatTime(item.modified)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                color = MaterialTheme.colorScheme.outlineVariant
            )

            if (!item.isDirectory) {
                SheetActionRow(
                    icon = Icons.AutoMirrored.Rounded.OpenInNew,
                    label = "打开方式…",
                    onClick = { onOpenWith(); onDismiss() }
                )
            }
            SheetActionRow(
                icon = Icons.Rounded.ContentCopy,
                label = "复制",
                onClick = { onCopy(); onDismiss() }
            )
            SheetActionRow(
                icon = Icons.Rounded.ContentCut,
                label = "剪切",
                onClick = { onCut(); onDismiss() }
            )
            if (isDualPane) {
                val dstHint = otherPaneTitle?.takeIf { it.isNotBlank() }?.let { "目标：$it" }
                SheetActionRow(
                    icon = Icons.Rounded.FileCopy,
                    label = "复制到另一个窗口",
                    subtitle = dstHint,
                    onClick = { onCopyToOtherPane(); onDismiss() }
                )
                SheetActionRow(
                    icon = Icons.AutoMirrored.Rounded.DriveFileMove,
                    label = "移动到另一个窗口",
                    subtitle = dstHint,
                    onClick = { onMoveToOtherPane(); onDismiss() }
                )
            }
            SheetActionRow(
                icon = Icons.Rounded.DriveFileRenameOutline,
                label = "重命名",
                onClick = { onRename(); onDismiss() }
            )
            if (isLocal && item.kind == FileKind.ARCHIVE) {
                SheetActionRow(
                    icon = Icons.Rounded.FolderZip,
                    label = "查看 / 解压压缩包",
                    onClick = { onViewArchive(); onDismiss() }
                )
            }
            if (isLocal) {
                SheetActionRow(
                    icon = Icons.Rounded.Archive,
                    label = "压缩为 zip / 7z…",
                    onClick = { onCompress(); onDismiss() }
                )
            }
            if (isLocal && item.isDirectory) {
                SheetActionRow(
                    icon = Icons.Rounded.BookmarkAdd,
                    label = "添加到书签",
                    onClick = { onBookmark(); onDismiss() }
                )
            }
            SheetActionRow(
                icon = Icons.Rounded.Info,
                label = "属性详情",
                onClick = { onProps(); onDismiss() }
            )
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                color = MaterialTheme.colorScheme.outlineVariant
            )
            SheetActionRow(
                icon = Icons.Rounded.DeleteOutline,
                label = "删除",
                tint = MaterialTheme.colorScheme.error,
                onClick = { onDelete(); onDismiss() }
            )
        }
    }
}

@Composable
private fun SheetActionRow(
    icon: ImageVector,
    label: String,
    subtitle: String? = null,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .pixelClickable(
                shape = RoundedCornerShape(14.dp),
                pressedScale = 0.975f,
                rippleColor = tint,
                onClick = onClick
            )
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge, color = tint)
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

fun fileKindIcon(kind: FileKind): ImageVector = when (kind) {
    FileKind.FOLDER -> Icons.Rounded.Folder
    FileKind.IMAGE -> Icons.Rounded.Image
    FileKind.VIDEO -> Icons.Rounded.Movie
    FileKind.AUDIO -> Icons.Rounded.MusicNote
    FileKind.ARCHIVE -> Icons.Rounded.FolderZip
    FileKind.APK -> Icons.Rounded.Android
    FileKind.DOCUMENT -> Icons.Rounded.Description
    FileKind.OTHER -> Icons.Rounded.InsertDriveFile
}

/** 属性弹窗 — Material 3 */
@Composable
fun PropertiesDialog(item: FileItem, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(28.dp),
        icon = { Icon(Icons.Rounded.Info, contentDescription = null) },
        title = { Text("属性详情") },
        text = {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.55f)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PropRow("名称", item.name)
                    PropRow("路径", item.path)
                    PropRow("类型", if (item.isDirectory) "文件夹" else item.kind.name)
                    if (!item.isDirectory) PropRow("大小", "${formatFileSize(item.size)} (${item.size} B)")
                    if (item.modified > 0) PropRow("修改时间", formatTime(item.modified))
                    if (item.permissions.isNotBlank()) PropRow("权限", item.permissions)
                }
            }
        },
        confirmButton = { FilledTonalButton(onClick = onDismiss) { Text("确定") } }
    )
}

@Composable
private fun PropRow(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
    }
}

/** 压缩包查看与解压弹窗 — Material 3 */
@Composable
fun ArchiveViewerDialog(
    archiveFile: File,
    onDismiss: () -> Unit,
    onExtracted: () -> Unit,
    onToast: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var password by remember { mutableStateOf("") }
    var entries by remember { mutableStateOf<List<ArchiveEntryItem>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var progressText by remember { mutableStateOf<String?>(null) }
    var progressPct by remember { mutableStateOf<Float?>(null) }

    fun load() {
        scope.launch {
            error = null
            runCatching { ArchiveManager.listEntries(archiveFile, password.ifBlank { null }) }
                .onSuccess { entries = it }
                .onFailure { error = it.message }
        }
    }

    LaunchedEffect(archiveFile) { load() }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(28.dp),
        icon = { Icon(Icons.Rounded.FolderZip, contentDescription = null) },
        title = {
            Text(archiveFile.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 380.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("解压密码（可选）") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    FilledTonalButton(onClick = { load() }) { Text("读取") }
                }
                error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                progressText?.let {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
                        progressPct?.let { pct ->
                            LinearProgressIndicator(
                                progress = { pct },
                                strokeCap = StrokeCap.Round,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.45f),
                    modifier = Modifier.weight(1f)
                ) {
                    LazyColumn(contentPadding = PaddingValues(vertical = 4.dp)) {
                        items(entries, key = { it.path }) { e ->
                            ListItem(
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                leadingContent = {
                                    Icon(
                                        if (e.isDirectory) Icons.Rounded.Folder else Icons.Rounded.InsertDriveFile,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                },
                                headlineContent = {
                                    Text(e.path, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                                },
                                supportingContent = {
                                    if (!e.isDirectory) Text(formatFileSize(e.size), style = MaterialTheme.typography.bodySmall)
                                }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                scope.launch {
                    val outDir = File(archiveFile.parentFile, archiveFile.nameWithoutExtension)
                    runCatching {
                        ArchiveManager.extract(archiveFile, outDir, password.ifBlank { null }) { pct, cur ->
                            progressText = "解压中 $pct% · $cur"
                            progressPct = (pct / 100f).coerceIn(0f, 1f)
                        }
                    }.onSuccess {
                        onToast("已解压到 ${outDir.name}")
                        onExtracted()
                        onDismiss()
                    }.onFailure { onToast("解压失败：${it.message}") }
                }
            }) { Text("解压到同名目录") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("关闭") } }
    )
}

/** 压缩创建弹窗 — Material 3 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CompressDialog(
    sources: List<File>,
    destDir: File,
    onDismiss: () -> Unit,
    onDone: () -> Unit,
    onToast: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(sources.firstOrNull()?.nameWithoutExtension ?: "归档") }
    var format by remember { mutableStateOf(ArchiveFormat.ZIP) }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(28.dp),
        icon = { Icon(Icons.Rounded.Archive, contentDescription = null) },
        title = { Text("创建压缩包 (${sources.size} 项)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("压缩包名称") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    ArchiveFormat.entries.forEachIndexed { idx, fmt ->
                        SegmentedButton(
                            selected = format == fmt,
                            onClick = { format = fmt },
                            shape = SegmentedButtonDefaults.itemShape(idx, ArchiveFormat.entries.size),
                            label = { Text(if (fmt == ArchiveFormat.ZIP) "ZIP (AES)" else "7Z") }
                        )
                    }
                }
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("加密密码（可选）") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(enabled = !busy && name.isNotBlank(), onClick = {
                busy = true
                scope.launch {
                    val outFile = File(destDir, "${name.trim()}.${format.ext}")
                    runCatching {
                        ArchiveManager.compress(sources, outFile, format, CompressLevel.NORMAL, password.ifBlank { null })
                    }.onSuccess {
                        onToast("已生成 ${outFile.name}")
                        onDone()
                        onDismiss()
                    }.onFailure {
                        busy = false
                        onToast("压缩失败：${it.message}")
                    }
                }
            }) { Text(if (busy) "压缩中..." else "开始压缩") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

/** SMB 添加服务器弹窗 — Material 3 */
@Composable
fun SmbAddDialog(onDismiss: () -> Unit, onSave: (SmbServer) -> Unit) {
    var name by remember { mutableStateOf("NAS / 电脑共享") }
    var host by remember { mutableStateOf("") }
    var share by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(28.dp),
        icon = { Icon(Icons.Rounded.Dns, contentDescription = null) },
        title = { Text("添加 SMB 服务器") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("名称") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = host, onValueChange = { host = it }, label = { Text("主机 IP") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = share, onValueChange = { share = it }, label = { Text("共享名（留空自动枚举）") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = user, onValueChange = { user = it }, label = { Text("用户名（留空匿名）") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = pass, onValueChange = { pass = it }, label = { Text("密码") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            Button(enabled = host.isNotBlank(), onClick = {
                onSave(SmbServer(name = name.ifBlank { host }, host = host.trim(), share = share.trim(), username = user.trim(), password = pass))
                onDismiss()
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

/** 互联设置、UDP 扫描与设备添加弹窗 — Material 3 */
@Composable
fun LinkManagerDialog(vm: FileManagerViewModel, onDismiss: () -> Unit, onOpenChat: (LinkServerConfig) -> Unit) {
    val scope = rememberCoroutineScope()
    val settings by vm.settings.collectAsState()
    val devices by vm.linkDevices.collectAsState()
    val serverRunning by LinkServerEvents.running.collectAsState()

    var enabled by remember { mutableStateOf(settings.linkServerEnabled) }
    var port by remember { mutableStateOf(settings.linkServerPort.toString()) }
    var pwd by remember { mutableStateOf(settings.linkServerPassword) }
    var discovered by remember { mutableStateOf<List<DiscoveredLinkDevice>>(emptyList()) }
    var scanning by remember { mutableStateOf(false) }

    var peerHost by remember { mutableStateOf("") }
    var peerPort by remember { mutableStateOf("8898") }
    var peerPwd by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(28.dp),
        icon = { Icon(Icons.Rounded.Wifi, contentDescription = null) },
        title = { Text("Shizuku 互联") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.55f)
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("本机互联服务", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = "${if (serverRunning) "运行中" else "未开启"} · UUID ${settings.deviceId.take(8)}…",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (serverRunning) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(checked = enabled, onCheckedChange = { enabled = it })
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = port,
                                onValueChange = { port = it },
                                label = { Text("端口") },
                                modifier = Modifier.width(92.dp),
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp)
                            )
                            OutlinedTextField(
                                value = pwd,
                                onValueChange = { pwd = it },
                                label = { Text("访问密码") },
                                modifier = Modifier.weight(1f),
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp)
                            )
                        }
                        FilledTonalButton(
                            onClick = {
                                vm.updateSettings {
                                    it.copy(
                                        linkServerEnabled = enabled,
                                        linkServerPort = port.toIntOrNull() ?: 8898,
                                        linkServerPassword = pwd.trim()
                                    )
                                }
                                vm.showToast("已更新本机互联服务")
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("保存本机服务配置") }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("发现局域网设备", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    FilledTonalButton(
                        enabled = !scanning,
                        onClick = {
                            scanning = true
                            scope.launch {
                                discovered = LinkDiscovery.scan()
                                scanning = false
                            }
                        }
                    ) { Text(if (scanning) "扫描中…" else "UDP 扫描") }
                }

                discovered.forEach { d ->
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(d.name, style = MaterialTheme.typography.bodyMedium)
                                Text("${d.host}:${d.port}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TextButton(onClick = { peerHost = d.host; peerPort = d.port.toString() }) { Text("填入") }
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(value = peerHost, onValueChange = { peerHost = it }, label = { Text("对方 IP") }, modifier = Modifier.weight(1f), singleLine = true, shape = RoundedCornerShape(12.dp))
                    OutlinedTextField(value = peerPort, onValueChange = { peerPort = it }, label = { Text("端口") }, modifier = Modifier.width(80.dp), singleLine = true, shape = RoundedCornerShape(12.dp))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(value = peerPwd, onValueChange = { peerPwd = it }, label = { Text("对方密码") }, modifier = Modifier.weight(1f), singleLine = true, shape = RoundedCornerShape(12.dp))
                    Button(enabled = peerHost.isNotBlank() && peerPwd.isNotBlank(), onClick = {
                        scope.launch {
                            val cfg = LinkServerConfig(name = peerHost, host = peerHost.trim(), port = peerPort.toIntOrNull() ?: 8898, password = peerPwd)
                            runCatching { LinkClient(cfg).info() }
                                .onSuccess { info ->
                                    vm.saveLinkDevice(cfg.copy(id = info.id ?: cfg.id, name = info.name, type = info.type))
                                    peerHost = ""
                                    peerPwd = ""
                                }
                                .onFailure { vm.showToast("连接失败：${it.message}") }
                        }
                    }) { Text("添加") }
                }

                if (devices.isNotEmpty()) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Text("已保存设备", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    devices.forEach { dev ->
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.45f)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    if (dev.type == "phone") Icons.Rounded.Smartphone else Icons.Rounded.Computer,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(dev.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${dev.host}:${dev.port}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                IconButton(onClick = { onOpenChat(dev); onDismiss() }) { Icon(Icons.Rounded.Chat, "聊天") }
                                IconButton(onClick = { vm.removeLinkDevice(dev.id) }) {
                                    Icon(Icons.Rounded.DeleteOutline, "删除", tint = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } }
    )
}

/** 互联聊天与附件弹窗 — Material 3（支持长按选取部分文字复制与一键复制整条消息） */
@Composable
fun ChatDialog(vm: FileManagerViewModel, device: LinkServerConfig, onDismiss: () -> Unit) {
    var messages by remember { mutableStateOf(vm.messageStore.list(device.id)) }
    var text by remember { mutableStateOf("") }
    var copiedMsgId by remember { mutableStateOf<String?>(null) }
    val clipboardManager = LocalClipboardManager.current
    val context = LocalContext.current

    LaunchedEffect(copiedMsgId) {
        if (copiedMsgId != null) {
            delay(1500L)
            copiedMsgId = null
        }
    }

    LaunchedEffect(device.id) {
        vm.markChatRead(device.id)
        LinkServerEvents.incomingMessages.collect {
            if (it.deviceId == device.id) {
                messages = vm.messageStore.list(device.id)
                vm.markChatRead(device.id)
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(28.dp),
        icon = { Icon(Icons.Rounded.Chat, contentDescription = null) },
        title = { Text("与 ${device.name} 聊天", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(modifier = Modifier.heightIn(max = 380.dp)) {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(messages, key = { it.id }) { m ->
                        val isOut = m.dir == "out"
                        val isCopied = copiedMsgId == m.id
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = if (isOut) Arrangement.End else Arrangement.Start
                        ) {
                            Surface(
                                color = if (isOut) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.surfaceContainerHighest,
                                shape = if (isOut) RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp)
                                else RoundedCornerShape(18.dp, 18.dp, 18.dp, 4.dp),
                                modifier = Modifier.widthIn(max = 250.dp)
                            ) {
                                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                                    if (m.text.isNotBlank()) {
                                        SelectionContainer {
                                            Text(
                                                m.text,
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = if (isOut) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                                            )
                                        }
                                    }
                                    m.attachment?.let { att ->
                                        Text(
                                            "附件：${att.name} (${formatFileSize(att.size)})",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    Spacer(Modifier.height(4.dp))
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Text(
                                            formatTime(m.time),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        if (m.text.isNotBlank()) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                                                modifier = Modifier
                                                    .pixelClickable(
                                                        shape = RoundedCornerShape(8.dp),
                                                        pressedScale = 0.92f
                                                    ) {
                                                        clipboardManager.setText(AnnotatedString(m.text))
                                                        copiedMsgId = m.id
                                                        Toast.makeText(context, "已复制消息", Toast.LENGTH_SHORT).show()
                                                    }
                                                    .padding(horizontal = 4.dp, vertical = 2.dp)
                                            ) {
                                                Icon(
                                                    imageVector = if (isCopied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                                                    contentDescription = "复制消息",
                                                    tint = if (isCopied) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.size(13.dp)
                                                )
                                                Text(
                                                    text = if (isCopied) "已复制" else "复制",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = if (isCopied) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it },
                        placeholder = { Text("输入消息…") },
                        shape = CircleShape,
                        modifier = Modifier.weight(1f),
                        singleLine = true
                    )
                    Spacer(Modifier.width(6.dp))
                    FilledIconButton(
                        enabled = text.isNotBlank(),
                        onClick = {
                            vm.sendChatMessage(device, text.trim(), null)
                            text = ""
                            messages = vm.messageStore.list(device.id)
                        }
                    ) { Icon(Icons.AutoMirrored.Rounded.Send, "发送") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } }
    )
}

/** 应用设置弹窗 — Material 3（SegmentedButton + Switch） */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsDialog(vm: FileManagerViewModel, onDismiss: () -> Unit) {
    val s by vm.settings.collectAsState()
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(28.dp),
        icon = { Icon(Icons.Rounded.Settings, contentDescription = null) },
        title = { Text("设置") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("系统目录访问模式", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        WorkMode.entries.forEachIndexed { idx, m ->
                            SegmentedButton(
                                selected = s.workMode == m,
                                onClick = { vm.updateSettings { it.copy(workMode = m) } },
                                shape = SegmentedButtonDefaults.itemShape(idx, WorkMode.entries.size),
                                label = {
                                    Text(
                                        when (m) {
                                            WorkMode.NORMAL -> "普通"
                                            WorkMode.SHIZUKU -> "Shizuku"
                                            WorkMode.ROOT -> "Root"
                                        },
                                        maxLines = 1
                                    )
                                }
                            )
                        }
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("外观主题", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        ThemeMode.entries.forEachIndexed { idx, tm ->
                            SegmentedButton(
                                selected = s.themeMode == tm,
                                onClick = { vm.updateSettings { it.copy(themeMode = tm) } },
                                shape = SegmentedButtonDefaults.itemShape(idx, ThemeMode.entries.size),
                                label = {
                                    Text(
                                        when (tm) {
                                            ThemeMode.SYSTEM -> "跟随系统"
                                            ThemeMode.LIGHT -> "浅色"
                                            ThemeMode.DARK -> "深色"
                                        },
                                        maxLines = 1
                                    )
                                }
                            )
                        }
                    }
                }
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.5f)
                ) {
                    Column(Modifier.padding(horizontal = 14.dp, vertical = 6.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("Material You 动态取色", style = MaterialTheme.typography.bodyMedium)
                                Text("Android 12+ 自动提取壁纸配色", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Switch(
                                checked = s.dynamicColor,
                                onCheckedChange = { v -> vm.updateSettings { it.copy(dynamicColor = v) } }
                            )
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("显示隐藏文件", style = MaterialTheme.typography.bodyMedium)
                                Text("显示以 . 开头的目录与文件", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Switch(
                                checked = s.showHiddenFiles,
                                onCheckedChange = { v -> vm.updateSettings { it.copy(showHiddenFiles = v) } }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { FilledTonalButton(onClick = onDismiss) { Text("完成") } }
    )
}
