package com.wenbo.miniplayer.core

import android.content.ContentUris
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.MediaStore

/** MediaStore 扫描:设备中的视频/音频列表 */
object MediaScanner {

    enum class Sort { NAME, DATE_DESC, SIZE_DESC }

    fun scanVideos(context: Context, sort: Sort): List<MediaEntry> {
        val base = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        return query(
            context, base,
            projection = arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.MIME_TYPE,
                MediaStore.Video.Media.DURATION,
                MediaStore.Video.Media.SIZE,
            ),
            selection = null,
            sortOrder = when (sort) {
                Sort.NAME -> "${MediaStore.Video.Media.DISPLAY_NAME} COLLATE NOCASE ASC"
                Sort.DATE_DESC -> "${MediaStore.Video.Media.DATE_MODIFIED} DESC"
                Sort.SIZE_DESC -> "${MediaStore.Video.Media.SIZE} DESC"
            },
            idColumn = MediaStore.Video.Media._ID,
            nameColumn = MediaStore.Video.Media.DISPLAY_NAME,
        ) { c, id, name ->
            val mime = str(c, MediaStore.Video.Media.MIME_TYPE)
            MediaEntry(
                uri = ContentUris.withAppendedId(base, id),
                title = name,
                durationMs = lng(c, MediaStore.Video.Media.DURATION),
                sizeBytes = lng(c, MediaStore.Video.Media.SIZE),
                isAudio = MediaEntry.guessIsAudio(name, mime),
            )
        }
    }

    fun scanAudios(context: Context, sort: Sort): List<MediaEntry> {
        val base = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        return query(
            context, base,
            projection = arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.DISPLAY_NAME,
                MediaStore.Audio.Media.MIME_TYPE,
                MediaStore.Audio.Media.DURATION,
                MediaStore.Audio.Media.SIZE,
                MediaStore.Audio.Media.ARTIST,
            ),
            selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0",
            sortOrder = when (sort) {
                Sort.NAME -> "${MediaStore.Audio.Media.DISPLAY_NAME} COLLATE NOCASE ASC"
                Sort.DATE_DESC -> "${MediaStore.Audio.Media.DATE_MODIFIED} DESC"
                Sort.SIZE_DESC -> "${MediaStore.Audio.Media.SIZE} DESC"
            },
            idColumn = MediaStore.Audio.Media._ID,
            nameColumn = MediaStore.Audio.Media.DISPLAY_NAME,
        ) { c, id, name ->
            val artist = str(c, MediaStore.Audio.Media.ARTIST)
            MediaEntry(
                uri = ContentUris.withAppendedId(base, id),
                title = name,
                artist = if (artist == MediaStore.UNKNOWN_STRING) null else artist,
                durationMs = lng(c, MediaStore.Audio.Media.DURATION),
                sizeBytes = lng(c, MediaStore.Audio.Media.SIZE),
                isAudio = true,
            )
        }
    }

    private inline fun query(
        context: Context,
        uri: Uri,
        projection: Array<String>,
        selection: String?,
        sortOrder: String,
        idColumn: String,
        nameColumn: String,
        mapper: (Cursor, Long, String) -> MediaEntry,
    ): List<MediaEntry> {
        val out = ArrayList<MediaEntry>()
        try {
            context.contentResolver.query(uri, projection, selection, null, sortOrder)?.use { c ->
                val idIdx = c.getColumnIndexOrThrow(idColumn)
                val nameIdx = c.getColumnIndexOrThrow(nameColumn)
                while (c.moveToNext()) {
                    val id = c.getLong(idIdx)
                    val name = c.getString(nameIdx) ?: "media_$id"
                    out.add(mapper(c, id, name))
                }
            }
        } catch (e: Exception) {
            // 权限缺失或 MediaStore 异常时返回已有结果
        }
        return out
    }

    private fun str(c: Cursor, col: String): String? {
        val i = c.getColumnIndex(col)
        return if (i >= 0 && !c.isNull(i)) c.getString(i) else null
    }

    private fun lng(c: Cursor, col: String): Long {
        val i = c.getColumnIndex(col)
        return if (i >= 0 && !c.isNull(i)) c.getLong(i) else 0L
    }
}
