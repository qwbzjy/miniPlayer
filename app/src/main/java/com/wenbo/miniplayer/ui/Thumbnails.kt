package com.wenbo.miniplayer.ui

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.LruCache
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val thumbCache = LruCache<String, Bitmap>(64)

private fun loadThumb(ctx: Context, uri: Uri): Bitmap? {
    thumbCache.get(uri.toString())?.let { return it }
    val bmp = if (Build.VERSION.SDK_INT >= 29) {
        runCatching { ctx.contentResolver.loadThumbnail(uri, Size(336, 189), null) }.getOrNull()
    } else {
        null
    } ?: runCatching {
        val r = MediaMetadataRetriever()
        r.setDataSource(ctx, uri)
        val frame = r.frameAtTime
        r.release()
        frame
    }.getOrNull()
    if (bmp != null) thumbCache.put(uri.toString(), bmp)
    return bmp
}

/** 异步加载视频缩略图;失败(网络流/纯音频)时用音符占位 */
@Composable
fun VideoThumbnail(uri: Uri, modifier: Modifier = Modifier) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val bmp by produceState<ImageBitmap?>(initialValue = null, uri) {
        value = withContext(Dispatchers.IO) { loadThumb(ctx, uri)?.asImageBitmap() }
    }
    val img = bmp
    if (img != null) {
        Image(
            bitmap = img,
            contentDescription = "缩略图",
            modifier = modifier,
            contentScale = ContentScale.Crop,
        )
    } else {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            Icon(
                imageVector = Icons.Default.MusicNote,
                contentDescription = null,
                tint = Color.Gray,
                modifier = Modifier.fillMaxSize().padding(8.dp),
            )
        }
    }
}
