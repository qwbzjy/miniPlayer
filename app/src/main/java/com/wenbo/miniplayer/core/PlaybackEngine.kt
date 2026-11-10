package com.wenbo.miniplayer.core

import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.util.VLCVideoLayout
import java.io.File
import java.io.FileOutputStream

/**
 * 全局单例播放引擎:持有 LibVLC/MediaPlayer,UI 直接读状态;
 * PlaybackService 只负责通知栏与媒体会话(同进程共享本引擎)。
 */
object PlaybackEngine {

    private const val TAG = "PlaybackEngine"

    data class State(
        val item: MediaEntry? = null,
        val queueSize: Int = 0,
        val queueIndex: Int = -1,
        val positionMs: Long = 0L,
        val durationMs: Long = 0L,
        val isPlaying: Boolean = false,
        val isBuffering: Boolean = false,
        val hasVideo: Boolean = false,
        val rate: Float = 1f,
        val volume: Int = 100,       // 0..200
        val muted: Boolean = false,
        val audioTracks: List<Pair<Int, String>> = emptyList(), // id 到 名称(含 -1 关闭)
        val spuTracks: List<Pair<Int, String>> = emptyList(),
        val currentAudioTrack: Int = -2,
        val currentSpuTrack: Int = -2,
        val scale: MediaPlayer.ScaleType = MediaPlayer.ScaleType.SURFACE_BEST_FIT,
        val error: String? = null,
    ) {
        val isIdle: Boolean get() = item == null
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private var appContext: Context? = null
    private var prefs: Prefs? = null
    private var libVLC: LibVLC? = null
    private var player: MediaPlayer? = null
    private var openedFd: ParcelFileDescriptor? = null
    private var currentMedia: Media? = null

    private val queue = mutableListOf<MediaEntry>()
    private var index = -1

    private var pendingSeekMs = 0L
    private var pendingSubtitle: Uri? = null
    private var triedSoftFallback = false
    private var lastVolumeBeforeMute = 100

    fun init(context: Context) {
        if (appContext != null) return
        appContext = context.applicationContext
        prefs = Prefs.get(context.applicationContext)
    }

    private fun ensurePlayer(): MediaPlayer? {
        val ctx = appContext ?: return null
        player?.let { if (!it.isReleased) return it }
        // 不传自定义参数:libVLC 3.7 对无效全局选项会直接导致 nativeNew 失败
        val lib = LibVLC(ctx)
        val p = MediaPlayer(lib)
        p.setEventListener { ev -> handleEvent(ev) }
        libVLC = lib
        player = p
        return p
    }

    // ---------------- 播放控制 ----------------

    /** 播放单条目(不建队列) */
    fun play(entry: MediaEntry) = playQueue(listOf(entry), 0)

    /** 播放列表,从 startIndex 开始 */
    fun playQueue(entries: List<MediaEntry>, startIndex: Int) {
        if (entries.isEmpty()) return
        val i = startIndex.coerceIn(0, entries.size - 1)
        synchronized(this) {
            saveCurrentPosition()
            queue.clear()
            queue.addAll(entries)
            index = i
            triedSoftFallback = false
            pendingSubtitle = null
            loadCurrent(resume = true)
        }
        startService()
    }

    fun pause() {
        synchronized(this) { if (_state.value.isPlaying) player?.pause() }
    }

    /** 通知栏/锁屏继续播放:若无条目则恢复最近一条历史 */
    fun playOrResume() {
        synchronized(this) {
            val p = player ?: return
            if (_state.value.isPlaying) return
            if (_state.value.item != null) {
                p.play()
                startService()
            } else {
                prefs?.history()?.firstOrNull()?.let { h ->
                    play(MediaEntry(h.uri, h.title, durationMs = h.durationMs, isAudio = h.isAudio))
                }
            }
        }
    }

    fun stop() = synchronized(this) {
        saveCurrentPosition()
        player?.stop()
        releaseFd()
        queue.clear()
        index = -1
        _state.update { it.copy(
            item = null, positionMs = 0, durationMs = 0, isPlaying = false,
            isBuffering = false, hasVideo = false, error = null,
            queueSize = 0, queueIndex = -1,
            audioTracks = emptyList(), spuTracks = emptyList(),
            currentAudioTrack = -2, currentSpuTrack = -2,
        ) }
    }

    fun next() = synchronized(this) {
        if (queue.isNotEmpty() && index < queue.size - 1) {
            index++
            triedSoftFallback = false
            pendingSubtitle = null
            loadCurrent(resume = true)
        } else {
            stop()
        }
    }

    fun prev() = synchronized(this) {
        if (queue.isNotEmpty() && index > 0) {
            index--
            triedSoftFallback = false
            pendingSubtitle = null
            loadCurrent(resume = true)
        } else if (queue.isNotEmpty()) {
            // 第一曲:回到开头
            seekTo(0)
        }
    }

    fun seekTo(ms: Long) {
        synchronized(this) {
            val s = _state.value
            if (s.item == null) return
            val t = ms.coerceIn(0, if (s.durationMs > 0) s.durationMs else ms)
            player?.setTime(t)
            _state.update { it.copy(positionMs = t) }
        }
    }

    fun seekBy(deltaMs: Long) {
        val dur = _state.value.durationMs
        var t = _state.value.positionMs + deltaMs
        if (dur > 0) t = t.coerceIn(0, dur - 1000) else t = t.coerceAtLeast(0)
        seekTo(t)
    }

    fun setRate(rate: Float) = synchronized(this) {
        player?.setRate(rate)
        _state.update { it.copy(rate = rate) }
    }

    fun setVolume(v: Int) = synchronized(this) {
        val nv = v.coerceIn(0, 200)
        player?.volume = nv
        if (nv > 0) lastVolumeBeforeMute = nv
        _state.update { it.copy(volume = nv, muted = nv == 0) }
    }

    fun toggleMute() = synchronized(this) {
        if (_state.value.muted) setVolume(if (lastVolumeBeforeMute > 0) lastVolumeBeforeMute else 100)
        else setVolume(0)
    }

    fun cycleScale() = synchronized(this) {
        val next = when (_state.value.scale) {
            MediaPlayer.ScaleType.SURFACE_BEST_FIT -> MediaPlayer.ScaleType.SURFACE_FILL
            MediaPlayer.ScaleType.SURFACE_FILL -> MediaPlayer.ScaleType.SURFACE_ORIGINAL
            else -> MediaPlayer.ScaleType.SURFACE_BEST_FIT
        }
        player?.setVideoScale(next)
        _state.update { it.copy(scale = next) }
    }

    fun selectAudioTrack(id: Int) = synchronized(this) {
        player?.setAudioTrack(id)
        _state.update { it.copy(currentAudioTrack = id) }
    }

    fun selectSpuTrack(id: Int) = synchronized(this) {
        player?.setSpuTrack(id)
        _state.update { it.copy(currentSpuTrack = id) }
    }

    /** 播放中加载外挂字幕(srt/ass/vtt…);URI 需当前可读或已持久授权 */
    fun loadSubtitle(uri: Uri) {
        synchronized(this) {
            if (_state.value.item == null) return
            val path = resolveReadablePath(uri)
            val ok = if (path != null) player?.addSlave(IMedia.Slave.Type.Subtitle, path, true) == true
                     else player?.addSlave(IMedia.Slave.Type.Subtitle, uri.toString(), true) == true
            if (ok) refreshTracks() else _state.update { it.copy(error = "字幕加载失败") }
            pendingSubtitle = if (ok) null else uri
        }
    }

    /** UI 定时调用:刷新播放位置 */
    fun poll() {
        val p = player ?: return
        val s = _state.value
        if (s.item == null) return
        val t = try { p.time } catch (e: Exception) { s.positionMs }
        val l = try { p.length } catch (e: Exception) { s.durationMs }
        _state.update { it.copy(positionMs = if (t > 0) t else it.positionMs, durationMs = if (l > 0) l else it.durationMs) }
    }

    fun saveCurrentPosition() {
        val s = _state.value
        val item = s.item ?: return
        if (s.positionMs > 3000 && (s.durationMs <= 0 || s.positionMs < s.durationMs - 15000)) {
            prefs?.setResume(item.uri, s.positionMs)
        } else if (s.durationMs > 0 && s.positionMs >= s.durationMs - 15000) {
            prefs?.clearResume(item.uri)
        }
    }

    // ---------------- 视频输出 ----------------

    fun attachVideo(layout: VLCVideoLayout) {
        synchronized(this) {
            val p = ensurePlayer() ?: return
            runCatching { p.detachViews() } // 旧 surface 先断掉(可能来自上一个 Compose 实例)
            runCatching { p.attachViews(layout, null, false, false) }
            runCatching { p.updateVideoSurfaces() }
        }
    }

    fun detachVideo() = synchronized(this) {
        runCatching { player?.detachViews() }
    }

    // ---------------- 内部 ----------------

    private fun loadCurrent(resume: Boolean) {
        val ctx = appContext ?: return
        val p = ensurePlayer() ?: return
        val entry = queue.getOrNull(index) ?: return

        player?.stop()
        releaseFd()
        currentMedia?.release()

        val lib = libVLC ?: return
        val media: Media? = runCatching {
            when (entry.uri.scheme) {
                "content", "file" -> {
                    val fd = tryOpenFd(ctx, entry.uri)
                    if (fd != null) {
                        openedFd = fd
                        Media(lib, fd.fileDescriptor)
                    } else {
                        Media(lib, entry.uri)
                    }
                }
                else -> Media(lib, entry.uri.toString())
            }
        }.getOrNull()

        if (media == null) {
            _state.update { it.copy(error = "无法打开: ${entry.title}") }
            return
        }

        val useHw = prefs?.hwDecode ?: true
        media.setHWDecoderEnabled(useHw, false)
        val scheme = entry.uri.scheme
        if (scheme == "http" || scheme == "https" || scheme == "rtsp") {
            media.addOption(":network-caching=1500")
        }

        pendingSeekMs = if (resume) prefs?.getResume(entry.uri) ?: 0 else 0

        p.play(media)
        // 倍速是 player 级设置,play 之后重新应用
        runCatching { p.setRate(_state.value.rate) }
        currentMedia = media

        prefs?.addHistory(entry)
        _state.update {
            it.copy(
                item = entry,
                queueSize = queue.size,
                queueIndex = index,
                positionMs = pendingSeekMs,
                durationMs = entry.durationMs,
                isPlaying = false,
                isBuffering = true,
                hasVideo = !entry.isAudio,
                error = null,
                audioTracks = emptyList(),
                spuTracks = emptyList(),
                currentAudioTrack = -2,
                currentSpuTrack = -2,
            )
        }
    }

    private fun tryOpenFd(ctx: Context, uri: Uri): ParcelFileDescriptor? = try {
        if (uri.scheme == "content") ctx.contentResolver.openFileDescriptor(uri, "r") else null
    } catch (e: Exception) {
        null
    }

    private fun releaseFd() {
        runCatching { openedFd?.close() }
        openedFd = null
    }

    private fun handleEvent(ev: MediaPlayer.Event) {
        when (ev.type) {
            MediaPlayer.Event.Opening -> _state.update { it.copy(isBuffering = true) }
            MediaPlayer.Event.Buffering -> _state.update { it.copy(isBuffering = ev.buffering < 0.999f) }
            MediaPlayer.Event.Playing -> {
                if (pendingSeekMs > 0) {
                    runCatching { player?.setTime(pendingSeekMs, true) }
                    _state.update { it.copy(positionMs = pendingSeekMs) }
                    pendingSeekMs = 0
                }
                runCatching { pendingSubtitle?.let { u -> loadSubtitle(u) } }
                _state.update { it.copy(isPlaying = true, isBuffering = false, error = null) }
                refreshTracks()
            }
            MediaPlayer.Event.Paused -> _state.update { it.copy(isPlaying = false) }
            MediaPlayer.Event.Stopped -> _state.update { it.copy(isPlaying = false) }
            MediaPlayer.Event.EndReached -> {
                prefs?.clearResume(_state.value.item?.uri ?: return)
                // 自动连播
                if (index < queue.size - 1) {
                    index++
                    triedSoftFallback = false
                    pendingSubtitle = null
                    loadCurrent(resume = true)
                } else {
                    player?.stop()
                    _state.update { it.copy(isPlaying = false, positionMs = it.durationMs) }
                }
            }
            MediaPlayer.Event.LengthChanged ->
                if (ev.lengthChanged > 0) _state.update { it.copy(durationMs = ev.lengthChanged) }
            MediaPlayer.Event.Vout ->
                _state.update { it.copy(hasVideo = ev.voutCount > 0) }
            MediaPlayer.Event.ESAdded, MediaPlayer.Event.ESDeleted, MediaPlayer.Event.ESSelected ->
                refreshTracks()
            MediaPlayer.Event.EncounteredError -> {
                val s = _state.value
                val item = s.item
                if (item != null && !triedSoftFallback && (prefs?.hwDecode ?: false)) {
                    // 硬件解码失败 -> 自动软解重试一次
                    triedSoftFallback = true
                    Log.i(TAG, "hw decode failed, retry with software decoder: ${item.title}")
                    loadCurrentSoft(item)
                } else {
                    _state.update {
                        it.copy(isPlaying = false, isBuffering = false, error = "解码失败: ${item?.title ?: "?"}")
                    }
                }
            }
        }
    }

    private fun loadCurrentSoft(entry: MediaEntry) {
        val ctx = appContext ?: return
        val p = player ?: return
        val lib = libVLC ?: return
        releaseFd()
        currentMedia?.release()
        val media = runCatching {
            val fd = tryOpenFd(ctx, entry.uri)
            if (fd != null) { openedFd = fd; Media(lib, fd.fileDescriptor) } else Media(lib, entry.uri)
        }.getOrNull() ?: return
        media.setHWDecoderEnabled(false, false)
        if (entry.uri.scheme in setOf("http", "https", "rtsp")) media.addOption(":network-caching=1500")
        p.stop()
        pendingSeekMs = 0 // 软解重试从头播,避免状态错乱
        p.play(media)
        runCatching { p.setRate(_state.value.rate) }
        currentMedia = media
    }

    private fun refreshTracks() {
        val p = player ?: return
        runCatching {
            val audio = p.audioTracks?.map { it.id to (it.name ?: "#${it.id}") } ?: emptyList()
            val spu = p.spuTracks?.map { it.id to (it.name ?: "#${it.id}") } ?: emptyList()
            _state.update {
                it.copy(
                    audioTracks = if (audio.isEmpty()) it.audioTracks else audio,
                    spuTracks = if (spu.isEmpty()) it.spuTracks else spu,
                    currentAudioTrack = p.audioTrack,
                    currentSpuTrack = p.spuTrack,
                )
            }
        }
    }

    /** content:// 转可读路径:优先 DATA 列,失败则拷贝到缓存 */
    private fun resolveReadablePath(uri: Uri): String? {
        val ctx = appContext ?: return null
        if (uri.scheme == "file") return uri.path
        if (uri.scheme != "content") return null
        // 1) MediaStore DATA 列
        try {
            val cursor: Cursor? = ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, "_data"), null, null, null)
            cursor?.use { c ->
                if (c.moveToFirst()) {
                    val dataIdx = c.getColumnIndex("_data")
                    if (dataIdx >= 0 && !c.isNull(dataIdx)) {
                        val path = c.getString(dataIdx)
                        if (path != null && File(path).canRead()) return path
                    }
                }
            }
        } catch (e: Exception) { /* ignore */ }
        // 2) 拷贝到缓存目录
        return try {
            val name = try {
                ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            } catch (e: Exception) { null } ?: "subtitle_${System.currentTimeMillis()}.srt"
            val dest = File(ctx.cacheDir, "subs")
            dest.mkdirs()
            val out = File(dest, name)
            ctx.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(out).use { o -> input.copyTo(o) }
            } ?: return null
            out.absolutePath
        } catch (e: Exception) {
            null
        }
    }

    private fun startService() {
        val ctx = appContext ?: return
        runCatching {
            ContextCompat.startForegroundService(ctx, Intent(ctx, com.wenbo.miniplayer.playback.PlaybackService::class.java))
        }
    }
}
