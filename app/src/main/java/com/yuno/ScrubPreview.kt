package com.yuno

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.schabi.newpipe.extractor.stream.Frameset
import kotlin.math.min

/**
 * Storyboard sprites for scrub previews. Parsed from the same [StreamInfo] NewPipe already
 * fetched for playback ([Frameset] + signed URLs), not a separate InnerTube call.
 */
object ScrubStoryboards {
    private const val TAG = "Yuno"
    /** Storyboards kept for the scrub previews; an older video's sheet is one fetch away. */
    private const val KEPT_FRAME_SETS = 24
    /** Decoded sprite sheets kept at once, by pixel bytes: the picked level is a few hundred KB each. */
    private const val KEPT_SPRITE_BYTES = 12 * 1024 * 1024

    // Both bounded: before, every video scrubbed in a session kept its sheet for the whole
    // process, and a long session ran the heap out (GitHub #32: OOM at 512 MB).
    private val framesets = LruCache<String, Frameset>(KEPT_FRAME_SETS)
    private val sprites = object : LruCache<String, Bitmap>(KEPT_SPRITE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }

    /** Drops the decoded sheets (memory pressure). They reload on the next scrub. */
    fun trim() {
        sprites.evictAll()
        framesets.evictAll()
    }

    suspend fun preload(videoId: String) {
        withContext(Dispatchers.IO) { resolveFrameset(videoId) }
    }

    suspend fun frameBitmap(
        @Suppress("UNUSED_PARAMETER") context: Context,
        videoId: String,
        positionMs: Long,
    ): Bitmap? = withContext(Dispatchers.IO) {
        val set = resolveFrameset(videoId) ?: return@withContext null
        val b = set.getFrameBoundsAt(positionMs)
        val url = set.urls.getOrNull(b[0]) ?: return@withContext null
        val sprite = sprites.get(url) ?: fetchBitmap(url)?.also { sprites.put(url, it) } ?: return@withContext null
        val left = b[1].coerceIn(0, sprite.width - 1)
        val top = b[2].coerceIn(0, sprite.height - 1)
        val right = b[3].coerceIn(left + 1, sprite.width)
        val bottom = b[4].coerceIn(top + 1, sprite.height)
        val w = min(right - left, set.frameWidth)
        val h = min(bottom - top, set.frameHeight)
        if (w <= 0 || h <= 0) return@withContext null
        Bitmap.createBitmap(sprite, left, top, w, h)
    }

    private fun resolveFrameset(videoId: String): Frameset? {
        framesets.get(videoId)?.let { return it }
        val info = runCatching {
            StreamCache.get(videoId) ?: StreamCache.getOrLoad(videoId)
        }.getOrNull()
        val sets = info?.previewFrames ?: emptyList()
        if (sets.isEmpty()) {
            Log.i(TAG, "scrub preview: no storyboard frames for $videoId")
            return null
        }
        val byArea = sets.sortedBy { it.frameWidth * it.frameHeight }
        // One step above the tiny default (48×27 → 80×45 on most videos); fall back if only one level.
        val pick = byArea.getOrNull(1) ?: byArea.firstOrNull() ?: return null
        framesets.put(videoId, pick)
        Log.i(
            TAG,
            "scrub preview: ${pick.frameWidth}×${pick.frameHeight}, " +
                "${pick.totalCount} frames / ${pick.durationPerFrame}ms for $videoId",
        )
        return pick
    }

    private fun fetchBitmap(url: String): Bitmap? {
        val bytes = runCatching {
            Net.client.newCall(
                Request.Builder().url(url).header("User-Agent", Net.USER_AGENT).build(),
            ).execute().use { r -> if (r.isSuccessful) r.body?.bytes() else null }
        }.getOrNull() ?: return null
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }
}

@Composable
fun ScrubVideoPreview(
    videoId: String?,
    positionMs: Long,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current.applicationContext
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(videoId, positionMs) {
        bitmap = if (videoId == null) null else ScrubStoryboards.frameBitmap(context, videoId, positionMs)
    }
    val frame = bitmap
    if (frame != null) {
        Image(
            frame.asImageBitmap(),
            contentDescription = null,
            modifier = modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
        )
    } else {
        // Leave the paused video frame visible underneath — never plaster the card thumbnail here.
        Box(modifier.fillMaxSize())
    }
}
