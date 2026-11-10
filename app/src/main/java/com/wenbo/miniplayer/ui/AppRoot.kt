package com.wenbo.miniplayer.ui

import android.Manifest
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import com.wenbo.miniplayer.MainActivity
import com.wenbo.miniplayer.core.PlaybackEngine

enum class Screen { Home, Player, Settings }

@Composable
fun AppRoot(activity: MainActivity) {
    val vm: MainViewModel = viewModel()
    val context = LocalContext.current

    var screen by remember { mutableStateOf(Screen.Home) }
    var pendingMedia by remember { mutableStateOf<List<com.wenbo.miniplayer.core.MediaEntry>?>(null) }
    var pendingIndex by remember { mutableStateOf(0) }

    // ---------- 权限 ----------
    val mediaGranted by vm.mediaPermissionGranted.collectAsState()

    val mediaLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { vm.refreshPermissionState(); if (vm.mediaPermissionGranted.value) vm.rescan() }

    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    LaunchedEffect(Unit) {
        vm.refreshPermissionState()
        if (!mediaGranted) mediaLauncher.launch(vm.requiredPermissions())
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // 进入播放页时若权限刚授予,刷新库
    LaunchedEffect(Unit) {
        if (mediaGranted) vm.rescan()
    }

    // ---------- 外部分享/打开的媒体 ----------
    val external = activity.externalMedia.value
    LaunchedEffect(external) {
        if (external != null) {
            PlaybackEngine.play(external)
            activity.externalMedia.value = null
            screen = Screen.Player
        }
    }

    // ---------- 通知栏点击进入播放页 ----------
    val openPlayer by activity.openPlayerRequest.collectAsState()
    LaunchedEffect(openPlayer) {
        if (openPlayer && !PlaybackEngine.state.value.isIdle) {
            screen = Screen.Player
            activity.openPlayerRequest.value = false
        }
    }

    // ---------- 播放请求(列表点击) ----------
    val play: (List<com.wenbo.miniplayer.core.MediaEntry>, Int) -> Unit = { entries, index ->
        pendingMedia = entries
        pendingIndex = index
        PlaybackEngine.playQueue(entries, index)
        screen = Screen.Player
    }

    BackHandler(enabled = screen != Screen.Home) {
        PlaybackEngine.saveCurrentPosition()
        screen = Screen.Home
    }

    when (screen) {
        Screen.Home -> HomeScreen(
            vm = vm,
            mediaGranted = mediaGranted,
            onRequestPermission = { mediaLauncher.launch(vm.requiredPermissions()) },
            onPlay = play,
            onOpenSettings = { screen = Screen.Settings },
            onHistoryResume = { item ->
                PlaybackEngine.play(
                    com.wenbo.miniplayer.core.MediaEntry(
                        uri = item.uri,
                        title = item.title,
                        durationMs = item.durationMs,
                        isAudio = item.isAudio,
                    )
                )
                screen = Screen.Player
            },
        )

        Screen.Player -> PlayerScreen(
            onExit = {
                PlaybackEngine.saveCurrentPosition()
                screen = Screen.Home
            },
            onRequestPermission = { mediaLauncher.launch(vm.requiredPermissions()) },
        )

        Screen.Settings -> SettingsScreen(vm = vm, onBack = { screen = Screen.Home })
    }
}

/** 从 URL 播放(网络流) */
fun entryFromUrl(url: String): com.wenbo.miniplayer.core.MediaEntry? {
    val uri = try { Uri.parse(url) } catch (e: Exception) { return null }
    if (uri.scheme !in setOf("http", "https", "rtsp", "rtp", "udp", "ftp", "smb", "sftp")) return null
    val path = uri.lastPathSegment ?: uri.host ?: url
    return com.wenbo.miniplayer.core.MediaEntry(
        uri = uri,
        title = path.substringAfterLast('/').ifEmpty { url },
        isAudio = com.wenbo.miniplayer.core.MediaEntry.guessIsAudio(path, null),
    )
}
