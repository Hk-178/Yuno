package com.yuno

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Why the account's history does not move on this phone (Derek, 2026-12-11: his phone syncs,
 * a friend's does not, same app and same network). The app sends the same two messages the web
 * player sends: the "this video started" ping (which puts it in History) and the watch-time
 * pings. Both need a tracking URL from the signed-in player answer. This runs each step once
 * and writes down what YouTube answered, so a phone that fails can say why instead of nothing.
 * Shared from Settings › About. No cookie values, no account name: only counts and codes.
 */
object HistoryCheck {
    /** A public video, used when this phone has played nothing yet. */
    private const val SAMPLE_VIDEO = "dQw4w9WgXcQ"

    suspend fun run(): String = withContext(Dispatchers.IO) {
        val out = StringBuilder()
        out.appendLine("**Yuno ${BuildConfig.VERSION_NAME}** · history check ${stamp()}")
        out.appendLine("Signed in: ${if (Account.signedIn) "yes" else "no"}")
        out.appendLine("Web client version: ${Account.clientVersion()}")
        out.appendLine("Visitor id: ${if (Account.visitorData() != null) "present" else "missing"} · cookies: ${Account.cookieHeader().split(';').count { it.isNotBlank() }}")
        out.appendLine()
        if (!Account.signedIn) {
            out.appendLine("Sign in, then run the check again.")
            return@withContext out.toString()
        }

        val videoId = WatchHistory.videos.firstOrNull()?.id ?: SAMPLE_VIDEO
        out.appendLine("Video used: $videoId")
        out.appendLine()

        // 1. The player answer: this is where the tracking URLs come from.
        val player = runCatching { InnerTube.post("player", JSONObject().put("videoId", videoId)) }
        val root = player.getOrNull()
        if (root == null) {
            out.appendLine("1. Player answer: failed — ${player.exceptionOrNull()?.message}")
            out.appendLine("   Without this answer the app can report nothing, so History stays still.")
            return@withContext out.toString()
        }
        val status = root.optJSONObject("playabilityStatus")
        out.appendLine("1. Player answer: ${status?.optString("status") ?: "no status"}")
        status?.optString("reason")?.takeIf { it.isNotBlank() }?.let { out.appendLine("   reason: \"$it\"") }
        val tracking = root.optJSONObject("playbackTracking")
        val startUrl = tracking?.optJSONObject("videostatsPlaybackUrl")?.optString("baseUrl")?.ifBlank { null }
        val watchUrl = tracking?.optJSONObject("videostatsWatchtimeUrl")?.optString("baseUrl")?.ifBlank { null }
        out.appendLine("   tracking URLs: start ${if (startUrl != null) "yes" else "no"}, watch time ${if (watchUrl != null) "yes" else "no"}")
        if (startUrl == null && watchUrl == null) {
            out.appendLine("   YouTube gave no tracking URL, so no start ping and no watch time go out.")
            out.appendLine("   A refresh of the web client version and a second try happen on the next play.")
            return@withContext out.toString()
        }

        // 2. The start ping, exactly as a play sends it.
        startUrl?.let { base ->
            val code = runCatching { ping(base, "ver=2&cpn=HistoryCheck0001") }.getOrElse { "failed — ${it.message}" }
            out.appendLine("2. Start ping: $code")
            if (code != 204 && code != 200) out.appendLine("   YouTube refused the start ping: this video did not join History.")
        }

        // 3. One watch-time ping with 10 s played.
        watchUrl?.let { base ->
            val query = "ver=2&cpn=HistoryCheck0001&cmt=10.000&st=0.000&et=10.000&state=paused" +
                "&rt=10.000&rtn=10.000&rti=10&lact=1000&volume=100&muted=0&fs=0" +
                "&hl=en_US&cr=US&c=WEB&cver=${Account.clientVersion()}&final=1"
            val code = runCatching { ping(base, query) }.getOrElse { "failed — ${it.message}" }
            out.appendLine("3. Watch-time ping: $code")
        }
        out.appendLine()

        // 4. What the app reads back from the account.
        out.appendLine("4. History page (what the Library shows): " + feedLine(runCatching { InnerTube.browse("FEhistory") }))
        out.appendLine("5. Home feed (signed in): " + feedLine(runCatching { InnerTube.home() }))
        out.toString()
    }

    private fun feedLine(result: Result<FeedPage>): String {
        val page = result.getOrNull() ?: return "failed — ${result.exceptionOrNull()?.message}"
        val chips = page.chips.size
        return "${page.videos.size} videos, more pages: ${if (page.next != null) "yes" else "no"}, chips: $chips"
    }

    /** The ping as [Account] sends it; returns the HTTP code. */
    private fun ping(base: String, query: String): Int {
        val request = Request.Builder()
            .url(base + (if ('?' in base) "&" else "?") + query)
            .header("User-Agent", Net.USER_AGENT)
            .header("Cookie", Account.cookieHeader())
            .header("Referer", Account.ORIGIN + "/")
            .build()
        Net.client.newCall(request).execute().use { r ->
            Account.absorbSetCookies(r.headers("Set-Cookie"))
            return r.code
        }
    }

    private fun stamp() = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
}
