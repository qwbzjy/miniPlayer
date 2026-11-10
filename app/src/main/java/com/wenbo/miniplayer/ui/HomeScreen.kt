package com.wenbo.miniplayer.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.PlaylistPlay
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wenbo.miniplayer.core.MediaEntry
import com.wenbo.miniplayer.core.PlaybackEngine
import com.wenbo.miniplayer.core.formatDuration
import com.wenbo.miniplayer.core.formatRelativeTime
import com.wenbo.miniplayer.core.formatSize

private enum class HomeTab(val title: String) {
    Videos("视频"), Audios("音频"), Files("文件"), History("历史")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    vm: MainViewModel,
    mediaGranted: Boolean,
    onRequestPermission: () -> Unit,
    onPlay: (List<MediaEntry>, Int) -> Unit,
    onOpenSettings: () -> Unit,
    onHistoryResume: (com.wenbo.miniplayer.core.HistoryItem) -> Unit,
) {
    var tab by remember { mutableStateOf(HomeTab.entries.getOrElse(vm.prefs.lastTab) { HomeTab.Videos }) }
    var showUrlDialog by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("miniPlayer") },
                actions = {
                    IconButton(onClick = { showUrlDialog = true }) {
                        Icon(Icons.Default.Link, contentDescription = "按地址播放")
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Default.Settings, contentDescription = "设置")
                    }
                },
            )
        },
        bottomBar = {
            NavigationBar {
                HomeTab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t,
                        onClick = { tab = t; vm.prefs.lastTab = t.ordinal },
                        icon = {
                            when (t) {
                                HomeTab.Videos -> Icon(Icons.Default.VideoLibrary, contentDescription = null)
                                HomeTab.Audios -> Icon(Icons.Default.QueueMusic, contentDescription = null)
                                HomeTab.Files -> Icon(Icons.Default.Folder, contentDescription = null)
                                HomeTab.History -> Icon(Icons.Default.History, contentDescription = null)
                            }
                        },
                        label = { Text(t.title) },
                    )
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (tab) {
                HomeTab.Videos -> MediaListTab(vm, mediaGranted, onRequestPermission, isVideo = true, onPlay = onPlay)
                HomeTab.Audios -> MediaListTab(vm, mediaGranted, onRequestPermission, isVideo = false, onPlay = onPlay)
                HomeTab.Files -> FilesTab(vm, onPlay = onPlay)
                HomeTab.History -> HistoryTab(vm, onResume = onHistoryResume)
            }
        }
    }

    if (showUrlDialog) {
        UrlDialog(
            onDismiss = { showUrlDialog = false },
            onPlay = { entry ->
                showUrlDialog = false
                onPlay(listOf(entry), 0)
            },
        )
    }
}

// ---------------- 视频 / 音频页签 ----------------

@Composable
private fun MediaListTab(
    vm: MainViewModel,
    granted: Boolean,
    onRequestPermission: () -> Unit,
    isVideo: Boolean,
    onPlay: (List<MediaEntry>, Int) -> Unit,
) {
    LaunchedEffect(granted) {
        if (granted) vm.rescan()
    }
    val videos by vm.videos.collectAsState()
    val audios by vm.audios.collectAsState()
    val scanning by vm.scanning.collectAsState()
    val items = if (isVideo) videos else audios

    if (!granted) {
        Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text("需要读取媒体的权限才能列出本机视频/音频", style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.height(16.dp))
            Button(onClick = onRequestPermission) { Text("授予存储权限") }
        }
        return
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "${items.size} 个${if (isVideo) "视频" else "音频"}",
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.weight(1f),
            )
            if (scanning) CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            SortMenu(vm)
        }
        if (items.isEmpty() && !scanning) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("没有找到${if (isVideo) "视频" else "音频"}文件", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                items(items, key = { it.uri.toString() + (if (isVideo) "v" else "a") }) { entry ->
                    MediaRow(entry = entry, isVideo = isVideo) {
                        onPlay(items, items.indexOf(entry))
                    }
                }
            }
        }
    }
}

@Composable
private fun SortMenu(vm: MainViewModel) {
    var expanded by remember { mutableStateOf(false) }
    TextButton(onClick = { expanded = true }) { Text("排序") }
    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
        DropdownMenuItem(text = { Text("按名称") }, onClick = { vm.setSort(com.wenbo.miniplayer.core.MediaScanner.Sort.NAME); expanded = false })
        DropdownMenuItem(text = { Text("最近添加") }, onClick = { vm.setSort(com.wenbo.miniplayer.core.MediaScanner.Sort.DATE_DESC); expanded = false })
        DropdownMenuItem(text = { Text("按大小") }, onClick = { vm.setSort(com.wenbo.miniplayer.core.MediaScanner.Sort.SIZE_DESC); expanded = false })
    }
}

@Composable
private fun MediaRow(entry: MediaEntry, isVideo: Boolean, onClick: () -> Unit) {
    ListItem(
        modifier = Modifier.clickable(onClick = onClick),
        headlineContent = { Text(entry.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            val extra = if (entry.isAudio && entry.artist != null) "${entry.artist} · " else ""
            Text(
                extra + listOfNotNull(
                    if (entry.durationMs > 0) formatDuration(entry.durationMs) else null,
                    if (entry.sizeBytes > 0) formatSize(entry.sizeBytes) else null,
                ).joinToString(" · ")
            )
        },
        leadingContent = {
            if (isVideo && !entry.isAudio) {
                VideoThumbnail(entry.uri, Modifier.size(width = 76.dp, height = 48.dp))
            } else {
                Icon(
                    if (entry.isAudio) Icons.Default.QueueMusic else Icons.Default.PlaylistPlay,
                    contentDescription = null,
                    modifier = Modifier.size(40.dp),
                )
            }
        },
    )
}

// ---------------- 文件页签(SAF) ----------------

@Composable
private fun FilesTab(vm: MainViewModel, onPlay: (List<MediaEntry>, Int) -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val roots by vm.roots.collectAsState()
    val browse by vm.browse.collectAsState()
    var pickFolder by remember { mutableStateOf(false) }

    if (pickFolder) {
        FolderPicker { uri ->
            pickFolder = false
            uri?.let { vm.addRoot(it); vm.openRoot(it) }
        }
    }

    Column(Modifier.fillMaxSize()) {
        // 根目录选择行
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (roots.isEmpty()) {
                Button(onClick = { pickFolder = true }, modifier = Modifier.padding(8.dp)) {
                    Text("选择浏览文件夹")
                }
                Text(
                    " SAF 授权任意目录,可浏览并播放任意格式文件",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
                return@Column
            }
            roots.forEach { r ->
                FilterChip(
                    selected = browse.rootUri == r,
                    onClick = { vm.openRoot(r) },
                    label = { Text(treeName(ctx, r), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier.padding(end = 4.dp),
                )
            }
            IconButton(onClick = { pickFolder = true }) {
                Icon(Icons.Default.Folder, contentDescription = "添加文件夹")
            }
        }

        // 面包屑
        if (browse.rootUri != null) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { vm.goToLevel(0) }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                    Text(browse.rootUri?.let { treeName(ctx, it) } ?: "根", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                browse.pathSegments.forEachIndexed { i, seg ->
                    Text(" / ", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = { vm.goToLevel(i + 1) }, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)) {
                        Text(seg, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (browse.pathSegments.isNotEmpty()) {
                    IconButton(onClick = { vm.browseUp() }) {
                        Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "上一级")
                    }
                }
            }
        }

        if (browse.loading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            return@Column
        }
        if (browse.error != null) {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(browse.error ?: "", color = MaterialTheme.colorScheme.error)
            }
            return@Column
        }

        val mediaNodes = browse.nodes.filter { !it.isDirectory && !isSubtitleFile(it.name) }
        LazyColumn(Modifier.fillMaxSize()) {
            items(browse.nodes, key = { it.uri.toString() }) { node ->
                FileRow(
                    node = node,
                    onClick = {
                        if (node.isDirectory) {
                            vm.enterDir(node)
                        } else if (isSubtitleFile(node.name)) {
                            // 点击字幕文件 -> 载入给当前播放的视频
                            runCatching { PlaybackEngine.loadSubtitle(node.uri) }
                        } else {
                            val entries = mediaNodes.map { nodeToEntry(it) }
                            val idx = mediaNodes.indexOf(node)
                            if (idx >= 0 && entries.isNotEmpty()) onPlay(entries, idx)
                        }
                    },
                )
            }
        }
    }
}

private fun isSubtitleFile(name: String): Boolean {
    val ext = name.substringAfterLast('.', "").lowercase()
    return ext in setOf("srt", "ass", "ssa", "vtt", "sub", "idx")
}

private fun nodeToEntry(node: FileNode): MediaEntry = MediaEntry(
    uri = node.uri,
    title = node.name,
    durationMs = 0,
    sizeBytes = node.sizeBytes,
    isAudio = node.isAudio && !isSubtitleFile(node.name),
)

@Composable
private fun FileRow(node: FileNode, onClick: () -> Unit) {
    ListItem(
        modifier = Modifier.clickable(onClick = onClick),
        headlineContent = { Text(node.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = { if (!node.isDirectory) Text(formatSize(node.sizeBytes)) },
        leadingContent = {
            Icon(
                if (node.isDirectory) Icons.Default.Folder else Icons.Default.InsertDriveFile,
                contentDescription = null,
                modifier = Modifier.size(32.dp),
            )
        },
    )
}

private fun treeName(ctx: android.content.Context, treeUri: android.net.Uri): String =
    try {
        androidx.documentfile.provider.DocumentFile.fromTreeUri(ctx, treeUri)?.name ?: "文件夹"
    } catch (e: Exception) {
        "文件夹"
    }

@Composable
private fun FolderPicker(onPicked: (android.net.Uri?) -> Unit) {
    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()
    ) { uri -> onPicked(uri) }
    LaunchedEffect(Unit) { launcher.launch(null) }
}

// ---------------- 历史页签 ----------------

@Composable
private fun HistoryTab(vm: MainViewModel, onResume: (com.wenbo.miniplayer.core.HistoryItem) -> Unit) {
    val history by vm.history.collectAsState()
    LaunchedEffect(Unit) { vm.refreshHistory() }

    if (history.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text("暂无播放历史", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("共 ${history.size} 条", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            TextButton(onClick = { vm.clearHistory() }) { Text("清空") }
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(history, key = { it.uri.toString() }) { item ->
                val resumePos = remember(item) { vm.prefs.getResume(item.uri) }
                ListItem(
                    modifier = Modifier.clickable { onResume(item) },
                    headlineContent = { Text(item.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    supportingContent = {
                        Text(
                            buildString {
                                append(formatRelativeTime(item.lastPlayedSec))
                                if (resumePos > 3000) append(" · 上次看到 ${formatDuration(resumePos)}")
                            }
                        )
                    },
                    leadingContent = {
                        Icon(
                            if (item.isAudio) Icons.Default.QueueMusic else Icons.Default.PlaylistPlay,
                            contentDescription = null,
                            modifier = Modifier.size(32.dp),
                        )
                    },
                    trailingContent = {
                        IconButton(onClick = { vm.removeHistory(item) }) {
                            Icon(Icons.Default.Close, contentDescription = "删除记录")
                        }
                    },
                )
            }
        }
    }
}

// ---------------- URL 播放对话框 ----------------

@Composable
private fun UrlDialog(onDismiss: () -> Unit, onPlay: (MediaEntry) -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("按地址播放") },
        text = {
            Column {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = { Text("http(s):// · rtsp:// · m3u8 …") },
                    singleLine = false,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "支持 libVLC 可播放的网络流:http/https/HLS(m3u8)/RTSP/UDP 组播",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        },
        confirmButton = {
            val entry = entryFromUrl(text.trim())
            TextButton(
                onClick = { entry?.let(onPlay) },
                enabled = entry != null,
            ) { Text("播放") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
