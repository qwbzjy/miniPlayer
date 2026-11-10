package com.wenbo.miniplayer.ui

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import android.view.WindowManager
import com.wenbo.miniplayer.core.PlaybackEngine
import com.wenbo.miniplayer.core.formatDuration
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout
import kotlin.math.abs

private val SPEED_OPTIONS = listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f, 4f)

private sealed class GestureOverlay {
    data object None : GestureOverlay()
    data class Seek(val targetMs: Long, val deltaMs: Long) : GestureOverlay()
    data class Volume(val value: Int) : GestureOverlay()
    data class Brightness(val value: Float) : GestureOverlay()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(
    onExit: () -> Unit,
    onRequestPermission: () -> Unit,
) {
    val s by PlaybackEngine.state.collectAsState()
    val view = LocalView.current
    val window = remember(view) { (view.context.findActivity())?.window }

    var controlsVisible by remember { mutableStateOf(true) }
    var scrubMs by remember { mutableStateOf<Long?>(null) }
    var overlay by remember { mutableStateOf<GestureOverlay>(GestureOverlay.None) }
    var showSpeedSheet by remember { mutableStateOf(false) }
    var showTrackSheet by remember { mutableStateOf(false) }
    var toast by remember { mutableStateOf<String?>(null) }

    // 位置轮询(UI 刷新)
    LaunchedEffect(s.item?.key, s.isPlaying) {
        while (isActive) {
            PlaybackEngine.poll()
            delay(500)
        }
    }

    // 控制条自动隐藏(暂停时保持显示)
    LaunchedEffect(controlsVisible, s.isPlaying) {
        if (controlsVisible && s.isPlaying && showSpeedSheet.not() && showTrackSheet.not()) {
            delay(3500)
            controlsVisible = false
        }
    }

    // 手势提示自动消失
    LaunchedEffect(overlay) {
        if (overlay != GestureOverlay.None) {
            delay(800)
            overlay = GestureOverlay.None
        }
    }

    LaunchedEffect(toast) {
        if (toast != null) { delay(2000); toast = null }
    }

    // 沉浸模式 + 屏幕常亮
    DisposableEffect(Unit) {
        val controller = androidx.core.view.WindowCompat.getInsetsController(
            window ?: return@DisposableEffect onDispose {}, view
        )
        controller.systemBarsBehavior =
            androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            controller.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            // 还原亮度
            window?.let { w ->
                w.attributes = w.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
            }
        }
    }

    val subLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            PlaybackEngine.loadSubtitle(uri)
            toast = "字幕已加载"
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        // ---- 视频输出 ----
        AndroidView(
            factory = { ctx ->
                VLCVideoLayout(ctx).also { PlaybackEngine.attachVideo(it) }
            },
            modifier = Modifier.fillMaxSize(),
        )

        // ---- 音频模式占位 ----
        if (s.item != null && !s.hasVideo) {
            Column(
                modifier = Modifier.fillMaxSize().padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(
                    Icons.Default.MusicNote,
                    contentDescription = null,
                    tint = Color(0xFF4FC3F7),
                    modifier = Modifier.size(96.dp),
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    s.item?.title ?: "",
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                s.item?.artist?.let {
                    Spacer(Modifier.height(4.dp))
                    Text(it, color = Color.LightGray, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }

        // ---- 手势层 ----
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(s.item?.key) {
                    var lastTapTime = 0L
                    var lastTapX = 0f
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val startX = down.position.x
                        val startY = down.position.y
                        var axis = 0 // 0未定 1横 2竖
                        var accX = 0f
                        var accY = 0f
                        val dur = s.durationMs
                        val startPos = scrubMs ?: s.positionMs
                        val isLeftSide = startX < size.width / 2f
                        val startVolume = s.volume
                        val startBright = window?.attributes?.screenBrightness?.let {
                            if (it < 0f) 0.5f else it
                        } ?: 0.5f
                        var pendingSeekMs = startPos
                        var dragged = false
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id }
                            if (change == null || !change.pressed) {
                                if (!dragged && axis == 0) {
                                    val now = System.currentTimeMillis()
                                    if (now - lastTapTime < 320 && abs(startX - lastTapX) < 120f) {
                                        // 双击:播放/暂停
                                        if (s.isPlaying) PlaybackEngine.pause() else PlaybackEngine.playOrResume()
                                        lastTapTime = 0L
                                    } else {
                                        lastTapTime = now
                                        lastTapX = startX
                                        controlsVisible = !controlsVisible
                                    }
                                }
                                if (axis == 1) {
                                    PlaybackEngine.seekTo(pendingSeekMs)
                                }
                                break
                            }
                            if (change.isConsumed) continue
                            val d = Offset(change.position.x - change.previousPosition.x, change.position.y - change.previousPosition.y)
                            accX += d.x
                            accY += d.y
                            if (axis == 0 && (abs(accX) > viewConfiguration.touchSlop || abs(accY) > viewConfiguration.touchSlop)) {
                                axis = if (abs(accX) >= abs(accY)) 1 else 2
                            }
                            when (axis) {
                                1 -> {
                                    dragged = true
                                    val fullWidthMs = if (dur > 0) dur / 4 else 60_000L
                                    pendingSeekMs = (startPos + (accX / size.width * fullWidthMs).toLong())
                                        .coerceIn(0, if (dur > 0) dur - 1000 else Long.MAX_VALUE / 2)
                                    overlay = GestureOverlay.Seek(pendingSeekMs, pendingSeekMs - startPos)
                                    change.consume()
                                }
                                2 -> {
                                    dragged = true
                                    val frac = (accY / size.height).coerceIn(-1f, 1f)
                                    if (isLeftSide) {
                                        val b = (startBright - frac).coerceIn(0.01f, 1f)
                                        window?.let { w ->
                                            w.attributes = w.attributes.apply { screenBrightness = b }
                                        }
                                        overlay = GestureOverlay.Brightness(b)
                                    } else {
                                        val v = (startVolume - (frac * 100).toInt()).coerceIn(0, 200)
                                        PlaybackEngine.setVolume(v)
                                        overlay = GestureOverlay.Volume(v)
                                    }
                                    change.consume()
                                }
                            }
                        }
                        // 手势结束后短暂显示再清除
                    }
                }
        )

        // ---- 中央暂停/播放指示 ----
        if (s.item != null && !s.isPlaying && !controlsVisible) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Default.PlayArrow,
                    contentDescription = "播放",
                    tint = Color.White.copy(alpha = 0.7f),
                    modifier = Modifier.size(64.dp),
                )
            }
        }

        // ---- 缓冲指示 ----
        if (s.isBuffering && s.item != null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                androidx.compose.material3.CircularProgressIndicator(color = Color.White)
            }
        }

        // ---- 手势提示 ----
        when (val o = overlay) {
            is GestureOverlay.Seek -> OverlayChip("${formatDuration(o.targetMs)}  (${if (o.deltaMs >= 0) "+" else "-"}${formatDuration(abs(o.deltaMs))})")
            is GestureOverlay.Volume -> OverlayChip("音量 ${o.value}%")
            is GestureOverlay.Brightness -> OverlayChip("亮度 ${(o.value * 100).toInt()}%")
            GestureOverlay.None -> {}
        }

        // ---- 错误提示 ----
        if (s.error != null) {
            Column(
                Modifier.align(Alignment.Center).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(s.error ?: "", color = Color(0xFFFF8A80), style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = { s.item?.let { PlaybackEngine.play(it) } }) { Text("重试") }
                    OutlinedButton(onClick = onExit) { Text("关闭") }
                }
            }
        }

        // ---- 控制条 ----
        if (s.item != null && (controlsVisible || !s.isPlaying)) {
            // 顶部
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.45f))
                    .padding(horizontal = 4.dp, vertical = 6.dp)
                    .padding(top = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onExit) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = Color.White)
                }
                Text(
                    s.item?.title ?: "",
                    color = Color.White,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                )
                if (s.queueSize > 1) {
                    Text(
                        "${s.queueIndex + 1}/${s.queueSize}",
                        color = Color.White.copy(alpha = 0.7f),
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(end = 8.dp),
                    )
                }
            }

            // 底部
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.45f))
                    .padding(horizontal = 8.dp, vertical = 8.dp)
                    .padding(bottom = 16.dp),
            ) {
                val durF = if (s.durationMs > 0) s.durationMs / 1000f else 0f
                val posF = (scrubMs ?: s.positionMs) / 1000f
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        formatDuration(scrubMs ?: s.positionMs),
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                    )
                    Slider(
                        value = if (durF > 0) posF.coerceIn(0f, durF) else 0f,
                        onValueChange = { scrubMs = (it * 1000).toLong() },
                        valueRange = if (durF > 0) 0f..durF else 0f..1f,
                        enabled = durF > 0,
                        modifier = Modifier.weight(1f),
                        colors = SliderDefaults.colors(
                            thumbColor = Color(0xFF4FC3F7),
                            activeTrackColor = Color(0xFF4FC3F7),
                            inactiveTrackColor = Color.White.copy(alpha = 0.3f),
                        ),
                        onValueChangeFinished = {
                            scrubMs?.let { PlaybackEngine.seekTo(it) }
                            scrubMs = null
                        },
                    )
                    Text(
                        formatDuration(s.durationMs),
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { PlaybackEngine.prev() }) {
                            Icon(Icons.Default.SkipPrevious, contentDescription = "上一曲", tint = Color.White)
                        }
                        IconButton(onClick = { if (s.isPlaying) PlaybackEngine.pause() else PlaybackEngine.playOrResume() }) {
                            Icon(
                                if (s.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = if (s.isPlaying) "暂停" else "播放",
                                tint = Color.White,
                                modifier = Modifier.size(36.dp),
                            )
                        }
                        IconButton(onClick = { PlaybackEngine.next() }) {
                            Icon(Icons.Default.SkipNext, contentDescription = "下一曲", tint = Color.White)
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { showSpeedSheet = true; controlsVisible = true }) {
                            Text(
                                if (s.rate == 1f) "倍速" else "${s.rate}×",
                                color = Color.White,
                            )
                        }
                        IconButton(onClick = { showTrackSheet = true; controlsVisible = true }) {
                            Icon(Icons.Default.Subtitles, contentDescription = "音轨/字幕", tint = Color.White)
                        }
                        IconButton(onClick = { PlaybackEngine.cycleScale() }) {
                            Icon(
                                Icons.Default.AspectRatio,
                                contentDescription = if (s.hasVideo) "画面:适应" else "画面比例",
                                tint = Color.White,
                            )
                        }
                        IconButton(onClick = { PlaybackEngine.toggleMute() }) {
                            Icon(
                                if (s.muted) Icons.Default.VolumeOff else Icons.Default.VolumeUp,
                                contentDescription = "静音",
                                tint = Color.White,
                            )
                        }
                    }
                }
            }
        }
    }

    // ---- 倍速选择 ----
    if (showSpeedSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSpeedSheet = false },
            sheetState = rememberModalBottomSheetState(),
        ) {
            Column(Modifier.padding(bottom = 24.dp)) {
                Text("  播放速度", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(vertical = 8.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SPEED_OPTIONS.forEach { r ->
                        val selected = r == s.rate
                        if (selected) {
                            Button(onClick = { PlaybackEngine.setRate(r); showSpeedSheet = false }) { Text("${r}×") }
                        } else {
                            OutlinedButton(onClick = { PlaybackEngine.setRate(r); showSpeedSheet = false }) { Text("${r}×") }
                        }
                    }
                }
            }
        }
    }

    // ---- 音轨/字幕选择 ----
    if (showTrackSheet) {
        ModalBottomSheet(
            onDismissRequest = { showTrackSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Column(
                Modifier
                    .padding(bottom = 24.dp)
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text("  音轨", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(vertical = 8.dp))
                if (s.audioTracks.isEmpty()) {
                    Text("  (无)", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp))
                }
                s.audioTracks.forEach { (id, name) ->
                    TrackRow(name = name, selected = id == s.currentAudioTrack) {
                        PlaybackEngine.selectAudioTrack(id)
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text("  字幕", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(vertical = 8.dp))
                TrackRow(name = "关闭字幕", selected = s.currentSpuTrack == -1) {
                    PlaybackEngine.selectSpuTrack(-1)
                }
                s.spuTracks.forEach { (id, name) ->
                    TrackRow(name = name, selected = id == s.currentSpuTrack) {
                        PlaybackEngine.selectSpuTrack(id)
                    }
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(onClick = { subLauncher.launch(arrayOf("*/*")) }) {
                        Text("加载外挂字幕…")
                    }
                    if (s.spuTracks.isEmpty()) {
                        Text(
                            "无内封字幕",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 12.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackRow(name: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (selected) Icons.Default.Check else Icons.Default.Subtitles,
            contentDescription = null,
            modifier = Modifier.size(20.dp).padding(start = 8.dp, end = 12.dp),
            tint = if (selected) Color(0xFF4FC3F7) else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun OverlayChip(text: String) {
    Box(Modifier.fillMaxSize().padding(top = 96.dp), contentAlignment = Alignment.TopCenter) {
        Text(
            text,
            color = Color.White,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier
                .background(Color.Black.copy(alpha = 0.6f), androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
                .padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }
}

private fun android.content.Context.findActivity(): Activity? {
    var ctx = this
    while (ctx is android.content.ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}
