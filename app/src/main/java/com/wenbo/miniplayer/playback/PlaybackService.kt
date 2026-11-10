package com.wenbo.miniplayer.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.wenbo.miniplayer.MainActivity
import com.wenbo.miniplayer.R
import com.wenbo.miniplayer.core.PlaybackEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * 后台播放服务:前台通知 + 系统 MediaSession(锁屏/耳机/蓝牙控制)。
 * 播放本体在 PlaybackEngine(单例,同进程),本服务只做"状态镜像"与系统整合。
 */
class PlaybackService : Service() {

    companion object {
        private const val CHANNEL_ID = "playback"
        private const val NOTIF_ID = 1
        const val ACTION_PLAY = "com.wenbo.miniplayer.action.PLAY"
        const val ACTION_PAUSE = "com.wenbo.miniplayer.action.PAUSE"
        const val ACTION_NEXT = "com.wenbo.miniplayer.action.NEXT"
        const val ACTION_PREV = "com.wenbo.miniplayer.action.PREV"
        const val ACTION_STOP = "com.wenbo.miniplayer.action.STOP"
    }

    private var session: MediaSession? = null
    private lateinit var audioManager: AudioManager
    private var focusRequest: AudioFocusRequest? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var noisyWatcher: BroadcastReceiver? = null
    private var lastNotifKey: String = ""

    override fun onCreate() {
        super.onCreate()
        PlaybackEngine.init(this)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        createChannel()
        startForeground(NOTIF_ID, buildNotification())

        session = MediaSession(this, "miniPlayer").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() {
                    if (requestAudioFocus()) PlaybackEngine.playOrResume()
                }

                override fun onPause() = PlaybackEngine.pause()
                override fun onStop() = stopEverything()
                override fun onSeekTo(pos: Long) = PlaybackEngine.seekTo(pos)
                override fun onSkipToNext() = PlaybackEngine.next()
                override fun onSkipToPrevious() = PlaybackEngine.prev()
                override fun onSetPlaybackSpeed(speed: Float) =
                    PlaybackEngine.setRate(speed.coerceIn(0.25f, 4f))
            })
            isActive = true
        }

        // 拔出耳机/蓝牙断开 -> 暂停
        noisyWatcher = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                    PlaybackEngine.pause()
                }
            }
        }
        ContextCompat.registerReceiver(
            this, noisyWatcher, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        // 镜像引擎状态 -> 通知栏 + MediaSession
        scope.launch {
            var wasPlaying = false
            PlaybackEngine.state.collect { s ->
                if (s.item == null) {
                    releaseWakelocks()
                    abandonAudioFocus()
                    stopSelf()
                    return@collect
                }
                if (s.isPlaying && !wasPlaying) {
                    if (!requestAudioFocus()) PlaybackEngine.pause()
                    acquireWakelocks()
                }
                if (!s.isPlaying && wasPlaying) releaseWakelocks()
                wasPlaying = s.isPlaying

                updateSession(s)
                updateNotification(s)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY -> if (requestAudioFocus()) PlaybackEngine.playOrResume()
            ACTION_PAUSE -> PlaybackEngine.pause()
            ACTION_NEXT -> PlaybackEngine.next()
            ACTION_PREV -> PlaybackEngine.prev()
            ACTION_STOP -> stopEverything()
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!PlaybackEngine.state.value.isPlaying) stopEverything()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        noisyWatcher?.let { runCatching { unregisterReceiver(it) } }
        abandonAudioFocus()
        releaseWakelocks()
        session?.let { it.isActive = false; it.release() }
        session = null
        scope.cancel()
        super.onDestroy()
    }

    private fun stopEverything() {
        PlaybackEngine.stop()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    // ---------------- MediaSession 状态同步 ----------------

    private fun updateSession(s: PlaybackEngine.State) {
        val sm = session ?: return
        val item = s.item ?: return
        sm.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, item.title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, item.artist ?: "miniPlayer")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, if (s.durationMs > 0) s.durationMs else item.durationMs)
                .build()
        )
        val actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP or
            PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_FAST_FORWARD or
            PlaybackState.ACTION_REWIND or PlaybackState.ACTION_SKIP_TO_NEXT or
            PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SET_PLAYBACK_SPEED
        val playState = if (s.isPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
        sm.setPlaybackState(
            PlaybackState.Builder()
                .setActions(actions)
                .setState(playState, s.positionMs, s.rate)
                .build()
        )
    }

    // ---------------- 通知 ----------------

    private fun createChannel() {
        val channel = NotificationChannel(CHANNEL_ID, getString(R.string.app_name), NotificationManager.IMPORTANCE_LOW)
            .apply { setShowBadge(false) }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun updateNotification(s: PlaybackEngine.State) {
        // 仅在关键状态变化时重建通知(位置由 PlaybackState 插值,不必刷屏)
        val key = "${s.item?.key}-${s.isPlaying}-${s.isBuffering}-${s.rate}"
        if (key == lastNotifKey) return
        lastNotifKey = key
        try {
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification())
        } catch (e: Exception) {
            // 通知权限被拒:前台服务仍在运行
        }
    }

    private fun pi(action: String, code: Int): PendingIntent {
        val i = Intent(this, PlaybackService::class.java).setAction(action)
        return PendingIntent.getService(this, code, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun buildNotification(): Notification {
        val s = PlaybackEngine.state.value
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_OPEN_PLAYER, true),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_play)
            .setContentTitle(s.item?.title ?: "miniPlayer")
            .setContentText(
                when {
                    s.item == null -> "未在播放"
                    s.isBuffering -> "缓冲中…"
                    !s.isPlaying -> "已暂停"
                    else -> when {
                        s.rate != 1f -> "%.2f× 倍速播放中".format(s.rate)
                        s.hasVideo -> "视频播放中"
                        else -> "音频播放中"
                    }
                }
            )
            .setContentIntent(openIntent)
            .setOngoing(s.isPlaying)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(R.drawable.ic_notif_prev, "上一曲", pi(ACTION_PREV, 3))
            .addAction(
                if (s.isPlaying) R.drawable.ic_notif_pause else R.drawable.ic_notif_play,
                if (s.isPlaying) "暂停" else "播放",
                pi(if (s.isPlaying) ACTION_PAUSE else ACTION_PLAY, 2)
            )
            .addAction(R.drawable.ic_notif_next, "下一曲", pi(ACTION_NEXT, 4))
            .setDeleteIntent(pi(ACTION_STOP, 5))
            .setStyle(
                Notification.MediaStyle()
                    .setMediaSession(session?.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )
            .setColor(0xFF4FC3F7.toInt())
        return builder.build()
    }

    // ---------------- 音频焦点 / WakeLock ----------------

    private fun requestAudioFocus(): Boolean {
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build()
            )
            .setOnAudioFocusChangeListener { change ->
                when (change) {
                    AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT ->
                        PlaybackEngine.pause()
                    AudioManager.AUDIOFOCUS_GAIN ->
                        PlaybackEngine.playOrResume()
                }
            }
            .build()
        focusRequest = req
        return audioManager.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonAudioFocus() {
        focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        focusRequest = null
    }

    private fun acquireWakelocks() {
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "miniPlayer:playback").apply {
                setReferenceCounted(false)
            }
        }
        runCatching { if (wakeLock?.isHeld == false) wakeLock?.acquire(12 * 60 * 60 * 1000L) }
        if (wifiLock == null) {
            wifiLock = (getSystemService(Context.WIFI_SERVICE) as WifiManager)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "miniPlayer:stream")
                .apply { setReferenceCounted(false) }
        }
        runCatching { if (wifiLock?.isHeld == false) wifiLock?.acquire() }
    }

    private fun releaseWakelocks() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
    }
}
