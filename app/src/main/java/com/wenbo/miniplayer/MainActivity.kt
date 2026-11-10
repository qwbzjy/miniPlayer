package com.wenbo.miniplayer

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.wenbo.miniplayer.core.MediaEntry
import com.wenbo.miniplayer.core.PlaybackEngine
import com.wenbo.miniplayer.ui.AppRoot
import com.wenbo.miniplayer.ui.theme.MiniPlayerTheme
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {

    /** 外部(其它 App / 通知栏)请求:进入播放页 */
    val openPlayerRequest = MutableStateFlow(false)

    /** VIEW intent 带进来的媒体 */
    val externalMedia = mutableStateOf<MediaEntry?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        PlaybackEngine.init(this)

        handleViewIntent(intent)

        setContent {
            MiniPlayerTheme {
                AppRoot(activity = this)
            }
        }

        lifecycle.addObserver(object : LifecycleEventObserver {
            override fun onStateChanged(source: androidx.lifecycle.LifecycleOwner, event: Lifecycle.Event) {
                if (event == Lifecycle.Event.ON_STOP) {
                    PlaybackEngine.saveCurrentPosition()
                }
            }
        })
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleViewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_OPEN_PLAYER, false)) {
            openPlayerRequest.value = true
        }
    }

    private fun handleViewIntent(intent: Intent?) {
        intent ?: return
        if (intent.action == Intent.ACTION_VIEW) {
            val uri = intent.data ?: return
            val entry = entryFromUri(uri, intent.type)
            externalMedia.value = entry
            if (intent.getBooleanExtra(EXTRA_OPEN_PLAYER, false)) openPlayerRequest.value = true
        } else if (intent.getBooleanExtra(EXTRA_OPEN_PLAYER, false)) {
            openPlayerRequest.value = true
        }
    }

    private fun entryFromUri(uri: Uri, mime: String?): MediaEntry {
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: uri.toString()
        var size = 0L
        var duration = 0L
        if (uri.scheme == "content") {
            try {
                contentResolver.query(uri, null, null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (nameIdx >= 0 && !c.isNull(nameIdx)) name = c.getString(nameIdx) ?: name
                        val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                        if (sizeIdx >= 0 && !c.isNull(sizeIdx)) size = c.getLong(sizeIdx)
                    }
                }
            } catch (e: Exception) { /* ignore */ }
        }
        val isAudio = MediaEntry.guessIsAudio(name, mime)
        return MediaEntry(uri = uri, title = name, durationMs = duration, sizeBytes = size, isAudio = isAudio)
    }

    fun openPlayerNow() {
        openPlayerRequest.value = true
    }

    companion object {
        const val EXTRA_OPEN_PLAYER = "open_player"
    }
}
