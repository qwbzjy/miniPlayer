package com.wenbo.miniplayer.core

import android.net.Uri
import org.json.JSONObject

/** 一个可播放的媒体条目(本地文件 / SAF 文件 / 网络地址) */
data class MediaEntry(
    val uri: Uri,
    val title: String,
    val artist: String? = null,
    val durationMs: Long = 0L,
    val sizeBytes: Long = 0L,
    val isAudio: Boolean,
) {
    val key: String get() = uri.toString()

    /** 根据扩展名/MIME 猜测是否为音频(用于 SAF 浏览与 VIEW intent) */
    companion object {
        private val VIDEO_EXT = setOf(
            "mp4", "m4v", "mkv", "webm", "avi", "mov", "flv", "f4v", "wmv", "asf", "rm", "rmvb",
            "ts", "m2ts", "mts", "mpg", "mpeg", "mpe", "vob", "svi", "3gp", "3g2", "gifv", "ogv",
            "drc", "mxf", "nut", "y4m", "divx", "xvid", "h264", "hevc", "mp2", "mp2v"
        )

        fun isAudioExtension(name: String?, mime: String? = null): Boolean {
            if (mime != null) {
                if (mime.startsWith("audio/")) return true
                if (mime.startsWith("video/")) return false
            }
            val ext = name?.substringAfterLast('.', "")?.lowercase() ?: ""
            if (ext.isEmpty()) return false
            return ext !in VIDEO_EXT
        }

        fun guessIsAudio(name: String?, mime: String? = null): Boolean = isAudioExtension(name, mime)
    }
}

/** 播放历史条目 */
data class HistoryItem(
    val uri: Uri,
    val title: String,
    val isAudio: Boolean,
    val durationMs: Long,
    val lastPlayedSec: Long, // System.currentTimeMillis()/1000
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("uri", uri.toString())
        put("title", title)
        put("isAudio", isAudio)
        put("durationMs", durationMs)
        put("ts", lastPlayedSec)
    }

    companion object {
        fun fromJson(o: JSONObject): HistoryItem? = try {
            HistoryItem(
                uri = Uri.parse(o.getString("uri")),
                title = o.getString("title"),
                isAudio = o.optBoolean("isAudio"),
                durationMs = o.optLong("durationMs"),
                lastPlayedSec = o.optLong("ts"),
            )
        } catch (e: Exception) {
            null
        }
    }
}

/** 时长/大小等显示格式化 */
fun formatDuration(ms: Long): String {
    if (ms <= 0) return "--:--"
    val totalSec = ms / 1000
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}

fun formatSize(bytes: Long): String {
    if (bytes <= 0) return ""
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    val gb = mb / 1024.0
    return when {
        gb >= 1 -> "%.2f GB".format(gb)
        mb >= 1 -> "%.1f MB".format(mb)
        else -> "%.0f KB".format(kb)
    }
}

fun formatRelativeTime(epochSec: Long): String {
    val now = System.currentTimeMillis() / 1000
    val diff = now - epochSec
    return when {
        diff < 60 -> "刚刚"
        diff < 3600 -> "${diff / 60} 分钟前"
        diff < 86400 -> "${diff / 3600} 小时前"
        diff < 86400 * 7 -> "${diff / 86400} 天前"
        else -> java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault())
            .format(java.util.Date(epochSec * 1000))
    }
}
