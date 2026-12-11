package com.yuno

import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * A YouTube link tapped in another app (a browser, a chat) opens the video in Yuno. The system
 * asks which app opens youtube.com; picking Yuno with "Always" keeps it. The youtube.com domains
 * belong to Google, so Android cannot verify Yuno for them the way it verifies an app for its own
 * site: the first tap shows a chooser.
 */
object VideoLinks {
    /** A video a link asked for; the app opens it on the next composition. */
    var opening by mutableStateOf<VideoItem?>(null)

    private val ID = Regex("""^[A-Za-z0-9_-]{11}$""")
    private val YOUTUBE_HOSTS = setOf("youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com")

    /** The video a VIEW intent carries, or null. Clears it, so a re-created window does not replay it. */
    fun takeVideo(intent: Intent?): VideoItem? {
        if (intent?.action != Intent.ACTION_VIEW) return null
        val uri = intent.data ?: return null
        val id = videoId(uri) ?: return null
        intent.data = null
        return VideoItem(
            // The player loads the title and the rest from YouTube; only the id is known here.
            id = id,
            title = "",
            channel = "",
            channelUrl = null,
            thumbnail = ThumbnailUrlResolver.buildHighQualityYoutubeThumbnail(id),
            avatar = null,
            durationSec = 0, views = -1, uploaded = null,
        )
    }

    internal fun videoId(uri: Uri): String? {
        val host = uri.host?.lowercase() ?: return null
        val path = uri.pathSegments
        if (host == "youtu.be") return path.firstOrNull()?.takeIf { ID.matches(it) }
        if (host !in YOUTUBE_HOSTS) return null
        return when (path.firstOrNull()) {
            "watch" -> uri.getQueryParameter("v")?.takeIf { ID.matches(it) }
            "shorts", "live", "embed", "v" -> path.getOrNull(1)?.takeIf { ID.matches(it) }
            else -> null
        }
    }
}
