package com.wenbo.miniplayer.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.wenbo.miniplayer.core.HistoryItem
import com.wenbo.miniplayer.core.MediaEntry
import com.wenbo.miniplayer.core.MediaScanner
import com.wenbo.miniplayer.core.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale

/** 文件浏览器条目 */
data class FileNode(
    val uri: Uri,
    val name: String,
    val isDirectory: Boolean,
    val isAudio: Boolean,
    val sizeBytes: Long,
)

class MainViewModel(app: Application) : AndroidViewModel(app) {

    val prefs = Prefs.get(app)

    // ---------------- 权限 ----------------
    private val _mediaPermissionGranted = MutableStateFlow(false)
    val mediaPermissionGranted: StateFlow<Boolean> = _mediaPermissionGranted.asStateFlow()

    fun requiredPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= 33) {
            arrayOf(
                android.Manifest.permission.READ_MEDIA_VIDEO,
                android.Manifest.permission.READ_MEDIA_AUDIO,
            )
        } else {
            @Suppress("DEPRECATION")
            arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE)
        }

    fun refreshPermissionState() {
        val ctx = getApplication<Application>()
        _mediaPermissionGranted.value = requiredPermissions().all {
            ctx.checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED
        }
    }

    // ---------------- 媒体库扫描 ----------------
    private val _videos = MutableStateFlow<List<MediaEntry>>(emptyList())
    val videos: StateFlow<List<MediaEntry>> = _videos.asStateFlow()

    private val _audios = MutableStateFlow<List<MediaEntry>>(emptyList())
    val audios: StateFlow<List<MediaEntry>> = _audios.asStateFlow()

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    var sort: MediaScanner.Sort = MediaScanner.Sort.NAME
        private set

    fun rescan() {
        if (_scanning.value) return
        viewModelScope.launch(Dispatchers.IO) {
            _scanning.value = true
            val ctx = getApplication<Application>()
            _videos.value = MediaScanner.scanVideos(ctx, sort)
            _audios.value = MediaScanner.scanAudios(ctx, sort)
            _scanning.value = false
        }
    }

    fun setSort(s: MediaScanner.Sort) {
        sort = s
        rescan()
    }

    // ---------------- 播放历史 ----------------
    private val _history = MutableStateFlow<List<HistoryItem>>(emptyList())
    val history: StateFlow<List<HistoryItem>> = _history.asStateFlow()

    fun refreshHistory() {
        _history.value = prefs.history()
    }

    fun clearHistory() {
        prefs.clearHistory()
        refreshHistory()
    }

    fun removeHistory(item: HistoryItem) {
        prefs.removeHistory(item.uri)
        refreshHistory()
    }

    // ---------------- SAF 文件浏览器 ----------------
    private val _roots = MutableStateFlow<List<Uri>>(emptyList())
    val roots: StateFlow<List<Uri>> = _roots.asStateFlow()

    data class BrowseState(
        val rootUri: Uri? = null,
        val pathSegments: List<String> = emptyList(), // 从根开始的目录名
        val nodes: List<FileNode> = emptyList(),
        val loading: Boolean = false,
        val error: String? = null,
    )

    private val _browse = MutableStateFlow(BrowseState())
    val browse: StateFlow<BrowseState> = _browse.asStateFlow()

    /** 当前目录栈(用于面包屑点击回退) */
    private val dirStack = mutableListOf<Uri>()

    fun refreshRoots() {
        _roots.value = prefs.treeUris().filter { canPersistRead(it) }
    }

    private fun canPersistRead(uri: Uri): Boolean {
        val ctx = getApplication<Application>()
        return try {
            ctx.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
        } catch (e: Exception) {
            false
        }
    }

    fun addRoot(uri: Uri) {
        val ctx = getApplication<Application>()
        runCatching {
            ctx.contentResolver.takePersistableUriPermission(
                uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        prefs.addTreeUri(uri)
        refreshRoots()
        _roots.value.firstOrNull()?.let { openRoot(it) }
    }

    fun removeRoot(uri: Uri) {
        val ctx = getApplication<Application>()
        runCatching { ctx.contentResolver.releasePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        prefs.removeTreeUri(uri)
        refreshRoots()
        if (_browse.value.rootUri == uri) _browse.value = BrowseState()
    }

    fun openRoot(rootUri: Uri) {
        dirStack.clear()
        dirStack.add(rootUri)
        _browse.value = BrowseState(rootUri = rootUri)
        browseDirIn(rootUri, emptyList())
    }

    fun enterDir(node: FileNode) {
        if (!node.isDirectory) return
        dirStack.add(node.uri)
        _browse.value = _browse.value.copy(
            pathSegments = _browse.value.pathSegments + node.name,
            nodes = emptyList(),
            loading = true,
        )
        browseDirIn(node.uri, _browse.value.pathSegments)
    }

    fun goToLevel(level: Int) {
        // level=0 表示根
        if (level < 0 || level >= dirStack.size) return
        val target = dirStack[level]
        while (dirStack.size > level + 1) dirStack.removeAt(dirStack.size - 1)
        _browse.value = _browse.value.copy(pathSegments = _browse.value.pathSegments.take(level), nodes = emptyList(), loading = true)
        browseDirIn(target, _browse.value.pathSegments)
    }

    fun browseUp() {
        if (dirStack.size > 1) {
            dirStack.removeAt(dirStack.size - 1)
            val cur = dirStack.last()
            _browse.value = _browse.value.copy(
                pathSegments = _browse.value.pathSegments.dropLast(1),
                nodes = emptyList(),
                loading = true,
            )
            browseDirIn(cur, _browse.value.pathSegments)
        }
    }

    private fun browseDirIn(dirUri: Uri, segments: List<String>) {
        viewModelScope.launch(Dispatchers.IO) {
            _browse.value = _browse.value.copy(loading = true, error = null)
            val nodes = try {
                val tree = DocumentFile.fromTreeUri(getApplication(), dirUri)
                    ?: error("无效的目录")
                val videoExts = setOf("mkv", "mp4", "avi", "mov", "wmv", "flv", "rmvb", "rm", "webm", "ts", "m2ts", "mpg", "mpeg", "3gp", "m4v", "vob", "asf", "f4v", "ogv", "divx")
                val audioExts = setOf("mp3", "flac", "wav", "aac", "m4a", "ogg", "opus", "wma", "ape", "aiff", "dsd", "mka", "m4b")
                val subtitleExts = setOf("srt", "ass", "ssa", "vtt", "sub", "idx")
                tree.listFiles()
                    .mapNotNull { f ->
                        val name = f.name ?: return@mapNotNull null
                        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                        val visible = f.isDirectory || ext in videoExts || ext in audioExts || ext in subtitleExts
                        if (!visible) return@mapNotNull null
                        FileNode(
                            uri = f.uri,
                            name = name,
                            isDirectory = f.isDirectory,
                            isAudio = ext in audioExts,
                            sizeBytes = runCatching { if (f.isDirectory) 0L else f.length() }.getOrDefault(0L),
                        )
                    }
                    .sortedWith(compareByDescending<FileNode> { it.isDirectory }.thenBy { it.name.lowercase(Locale.ROOT) })
            } catch (e: Exception) {
                _browse.value = _browse.value.copy(loading = false, error = "读取失败: ${e.message}")
                return@launch
            }
            _browse.value = _browse.value.copy(loading = false, nodes = nodes, pathSegments = segments)
        }
    }

    init {
        refreshPermissionState()
        refreshHistory()
        refreshRoots()
    }
}

// 便捷扩展
fun Context.checkPermission(permission: String): Boolean =
    checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED
