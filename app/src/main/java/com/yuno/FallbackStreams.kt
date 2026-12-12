package com.yuno

import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * "Sign in to confirm you're not a bot" is decided per client *and* per address (see
 * [PlayerFallback]). The extractor asks as VISIONOS only, so when that one client is refused
 * the whole extraction fails even though another client often still answers on the same
 * network. [load] asks the other clients that still return whole-file links (2026-12-11:
 * IOS and ANDROID_VR said OK from a network where WEB and MWEB wanted a proof-of-origin
 * token, and TVHTML5_SIMPLY said YouTube no longer supports it).
 *
 * The links these clients give need no URL deciphering: each format carries a ready `url`.
 * They are played as whole files (video and audio apart), which is slower to seek than the
 * extractor's DASH route but needs no new protocol. A refusal is not cached: the next open
 * of the same video tries the extractor again first.
 */
object FallbackStreams {
    /** Videos remembered at once; each holds one answer's best links. */
    private const val MaxEntries = 8

    /**
     * [videoMime] and [audioMime] are bare MIME types ("video/mp4"): Media3 takes the
     * codecs from the file, not from the format string.
     */
    class Alt(
        val videoUrl: String,
        val videoMime: String,
        val height: Int,
        val audioUrl: String?,
        val audioMime: String,
    )

    private class Client(val name: String, val id: String, val version: String, val userAgent: String, val context: JSONObject)

    private val clients = listOf(
        Client(
            name = "IOS", id = "5", version = "20.10.4",
            userAgent = "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X)",
            context = JSONObject()
                .put("clientName", "IOS")
                .put("clientVersion", "20.10.4")
                .put("deviceMake", "Apple")
                .put("deviceModel", "iPhone16,2")
                .put("osName", "iPhone")
                .put("osVersion", "18.3.2.22D82")
                .put("hl", "en")
                .put("gl", "US"),
        ),
        Client(
            name = "ANDROID_VR", id = "28", version = "1.62.27",
            userAgent = "com.google.android.apps.youtube.vr.oculus/1.62.27 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
            context = JSONObject()
                .put("clientName", "ANDROID_VR")
                .put("clientVersion", "1.62.27")
                .put("deviceMake", "Oculus")
                .put("deviceModel", "Quest 3")
                .put("osName", "Android")
                .put("osVersion", "12L")
                .put("androidSdkVersion", 32)
                .put("hl", "en")
                .put("gl", "US"),
        ),
    )

    private val entries = object : LinkedHashMap<String, Alt>() {
        /** The answer that is least likely to be needed again goes first. */
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Alt>?) = size > MaxEntries
    }

    /** The links found for [videoId] by an earlier [load], if any. */
    fun get(videoId: String): Alt? = synchronized(entries) { entries[videoId] }

    /** The extractor fetched fresh links: what the fallback found for [videoId] is now stale. */
    fun clear(videoId: String) { synchronized(entries) { entries.remove(videoId) } }

    /** The phone changed network: every link is bound to the old address. */
    fun clearAll() { synchronized(entries) { entries.clear() } }

    /**
     * The playback tracking URLs from the first client that sends them (watch history).
     * The signed-in WEB player sometimes answers UNPLAYABLE and carries none; these clients
     * answer the same video where that one is refused.
     */
    fun tracking(videoId: String): JSONObject? {
        for (client in clients) {
            val answer = runCatching { ask(client, videoId) }.getOrNull() ?: continue
            answer.optJSONObject("playbackTracking")?.let { return it }
        }
        return null
    }

    /**
     * Asks each client in turn and keeps the first answer that has a video link. True when
     * one did; false when every client refused too (the caller then reports the bot check).
     */
    fun load(videoId: String): Boolean {
        for (client in clients) {
            val answer = runCatching { ask(client, videoId) }
                .onFailure { Log.w("Yuno", "fallback: ${client.name} request failed for $videoId", it) }
                .getOrNull() ?: continue
            val status = answer.optJSONObject("playabilityStatus")?.optString("status")
            if (status != "OK") {
                Log.w("Yuno", "fallback: ${client.name} said $status for $videoId (${answer.optJSONObject("playabilityStatus")?.optString("reason")})")
                continue
            }
            val alt = parse(answer) ?: continue
            synchronized(entries) { entries[videoId] = alt }
            Log.i("Yuno", "fallback: ${client.name} gave ${alt.height}p links for $videoId")
            return true
        }
        Log.w("Yuno", "fallback: no client had links for $videoId")
        return false
    }

    private fun ask(client: Client, videoId: String): JSONObject {
        val body = JSONObject()
            .put("context", JSONObject().put("client", client.context))
            .put("videoId", videoId)
            .put("contentCheckOk", true)
            .put("racyCheckOk", true)
        val request = okhttp3.Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .header("User-Agent", client.userAgent)
            .header("X-Goog-Api-Format-Version", "2")
            .header("X-YouTube-Client-Name", client.id)
            .header("X-YouTube-Client-Version", client.version)
            .build()
        Net.client.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "HTTP ${response.code}" }
            return JSONObject(response.body!!.string())
        }
    }

    /**
     * The best video and the first audio of an answer, or null when it has no fetchable
     * video. H.264 wins over AV1 and VP9 at the same height: older phones decode only it,
     * and these links cannot be re-picked later.
     */
    internal fun parse(answer: JSONObject): Alt? {
        val formats = answer.optJSONObject("streamingData")?.optJSONArray("adaptiveFormats") ?: return null
        var video: JSONObject? = null
        var audio: JSONObject? = null
        for (i in 0 until formats.length()) {
            val format = formats.optJSONObject(i) ?: continue
            if (format.optString("url").isEmpty()) continue
            val mime = format.optString("mimeType")
            when {
                mime.startsWith("video/mp4") -> if (better(video, format)) video = format
                mime.startsWith("audio/mp4") && audio == null -> audio = format
            }
        }
        val best = video ?: return null
        return Alt(
            videoUrl = best.getString("url"),
            videoMime = best.optString("mimeType").substringBefore(';').ifEmpty { "video/mp4" },
            height = best.optInt("height"),
            audioUrl = audio?.optString("url")?.takeIf { it.isNotEmpty() },
            audioMime = audio?.optString("mimeType")?.substringBefore(';')?.ifEmpty { null } ?: "audio/mp4",
        )
    }

    /** True when [format] should replace [current]: H.264 first, then the higher picture. */
    private fun better(current: JSONObject?, format: JSONObject): Boolean {
        if (current == null) return true
        val currentH264 = current.optString("mimeType").contains("avc1")
        val formatH264 = format.optString("mimeType").contains("avc1")
        if (currentH264 != formatH264) return formatH264
        return format.optInt("height") > current.optInt("height")
    }
}
