package com.wenbo.miniplayer.core

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/**
 * SharedPreferences 持久层:断点续播位置、播放历史、SAF 根目录、设置项。
 */
class Prefs private constructor(private val sp: SharedPreferences) {

    // ---------- 设置项 ----------
    var hwDecode: Boolean
        get() = sp.getBoolean(KEY_HW, true)
        set(v) = sp.edit().putBoolean(KEY_HW, v).apply()

    /** 上次打开的标签页序号 */
    var lastTab: Int
        get() = sp.getInt(KEY_LAST_TAB, 0)
        set(v) = sp.edit().putInt(KEY_LAST_TAB, v).apply()

    // ---------- 断点续播 ----------
    /** uri -> 播放位置(ms)。用带顺序的 JSON 数组实现 LRU。 */
    fun getResume(uri: Uri): Long {
        val arr = resumeArray()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("u") == uri.toString()) return o.optLong("p")
        }
        return 0
    }

    fun setResume(uri: Uri, positionMs: Long) {
        if (positionMs <= 0) return
        val arr = resumeArray()
        val key = uri.toString()
        // 移除旧值,插到末尾(最近使用)
        for (i in arr.length() - 1 downTo 0) {
            if (arr.optJSONObject(i)?.optString("u") == key) arr.remove(i)
        }
        arr.put(JSONObject().put("u", key).put("p", positionMs))
        // 超出上限时丢弃最旧的
        while (arr.length() > RESUME_CAP) arr.remove(0)
        sp.edit().putString(KEY_RESUME, arr.toString()).apply()
    }

    fun clearResume(uri: Uri) {
        val arr = resumeArray()
        val key = uri.toString()
        for (i in arr.length() - 1 downTo 0) {
            if (arr.optJSONObject(i)?.optString("u") == key) arr.remove(i)
        }
        sp.edit().putString(KEY_RESUME, arr.toString()).apply()
    }

    private fun resumeArray(): JSONArray =
        try { JSONArray(sp.getString(KEY_RESUME, "[]") ?: "[]") } catch (e: Exception) { JSONArray() }

    // ---------- 播放历史 ----------
    fun addHistory(entry: MediaEntry) {
        val arr = historyArray()
        val key = entry.key
        for (i in arr.length() - 1 downTo 0) {
            if (arr.optJSONObject(i)?.optString("uri") == key) arr.remove(i)
        }
        arr.put(
            HistoryItem(entry.uri, entry.title, entry.isAudio, entry.durationMs, System.currentTimeMillis() / 1000).toJson()
        )
        while (arr.length() > HISTORY_CAP) arr.remove(0)
        sp.edit().putString(KEY_HISTORY, arr.toString()).apply()
    }

    fun history(): List<HistoryItem> {
        val arr = historyArray()
        val list = ArrayList<HistoryItem>(arr.length())
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let { HistoryItem.fromJson(it)?.let(list::add) }
        }
        list.reverse() // 最新在前
        return list
    }

    fun removeHistory(uri: Uri) {
        val arr = historyArray()
        val key = uri.toString()
        for (i in arr.length() - 1 downTo 0) {
            if (arr.optJSONObject(i)?.optString("uri") == key) arr.remove(i)
        }
        sp.edit().putString(KEY_HISTORY, arr.toString()).apply()
        clearResume(uri)
    }

    fun clearHistory() {
        sp.edit().remove(KEY_HISTORY).remove(KEY_RESUME).apply()
    }

    private fun historyArray(): JSONArray =
        try { JSONArray(sp.getString(KEY_HISTORY, "[]") ?: "[]") } catch (e: Exception) { JSONArray() }

    // ---------- SAF 已授权根目录 ----------
    fun treeUris(): List<Uri> =
        (sp.getStringSet(KEY_TREES, emptySet()) ?: emptySet()).mapNotNull {
            try { Uri.parse(it) } catch (e: Exception) { null }
        }.sorted()

    fun addTreeUri(uri: Uri) {
        val set = sp.getStringSet(KEY_TREES, emptySet())?.toMutableSet() ?: mutableSetOf()
        set.add(uri.toString())
        sp.edit().putStringSet(KEY_TREES, set).apply()
    }

    fun removeTreeUri(uri: Uri) {
        val set = sp.getStringSet(KEY_TREES, emptySet())?.toMutableSet() ?: mutableSetOf()
        set.remove(uri.toString())
        sp.edit().putStringSet(KEY_TREES, set).apply()
    }

    companion object {
        private const val KEY_HW = "hw_decode"
        private const val KEY_LAST_TAB = "last_tab"
        private const val KEY_RESUME = "resume"
        private const val KEY_HISTORY = "history"
        private const val KEY_TREES = "tree_uris"
        private const val RESUME_CAP = 800
        private const val HISTORY_CAP = 200

        @Volatile
        private var instance: Prefs? = null

        fun get(context: Context): Prefs =
            instance ?: synchronized(this) {
                instance ?: Prefs(
                    context.applicationContext.getSharedPreferences("miniplayer_prefs", Context.MODE_PRIVATE)
                ).also { instance = it }
            }
    }
}
