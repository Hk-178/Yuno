package com.yuno

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The player answer is a real IOS one, saved 2026-12-11 with the URLs shortened. */
class FallbackStreamsTest {

    private fun answer(): JSONObject =
        JSONObject(javaClass.getResource("/ios-player.json")!!.readText())

    @Test
    fun `picks the best h264 video and an mp4 audio`() {
        val alt = FallbackStreams.parse(answer())
        assertNotNull(alt)
        alt!!
        // 2160p is AV1 only here; H.264 tops out at 1080p (itag 137) and must win.
        assertEquals(1080, alt.height)
        assertTrue(alt.videoUrl.contains("itag=137"))
        assertEquals("video/mp4", alt.videoMime)
        assertEquals("audio/mp4", alt.audioMime)
        assertTrue(alt.audioUrl!!.contains("itag=139") || alt.audioUrl.contains("itag=140"))
    }

    @Test
    fun `an answer with no fetchable video gives nothing`() {
        val refused = JSONObject()
            .put("playabilityStatus", JSONObject().put("status", "LOGIN_REQUIRED"))
            .put("streamingData", JSONObject().put("adaptiveFormats", org.json.JSONArray()))
        assertNull(FallbackStreams.parse(refused))
    }

    @Test
    fun `formats without a url are skipped`() {
        val drm = JSONObject().put(
            "streamingData",
            JSONObject().put(
                "adaptiveFormats",
                org.json.JSONArray().put(
                    JSONObject().put("mimeType", "video/mp4").put("height", 1080),
                ),
            ),
        )
        assertNull(FallbackStreams.parse(drm))
    }
}
