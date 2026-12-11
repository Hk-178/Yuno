package com.yuno

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

/** A timestamp in a text, e.g. "1:23" or "1:02:03", with the range it takes in that text. */
internal data class Stamp(val start: Int, val end: Int, val ms: Long)

/** A web link in a text. */
internal data class LinkSpan(val start: Int, val end: Int, val url: String)

// One or two parts before the seconds: "1:23", "12:34", "1:02:03".
private val STAMP = Regex("""\d{1,2}(?::\d{1,2}){1,2}""")
private val URL = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)
private val URL_TAIL = ".,;:!?)]}'\""

/**
 * The timestamps in [text] that a tap can seek to: the seconds part has two digits, the value is
 * over zero, and the digits stand alone (not part of a longer number or a word).
 */
internal fun findTimestamps(text: String): List<Stamp> {
    val found = ArrayList<Stamp>()
    for (m in STAMP.findAll(text)) {
        val raw = m.value
        // The seconds part must be exactly two digits; "1:2" is not a timestamp.
        if (raw.substringAfterLast(':').length != 2) continue
        val before = text.getOrNull(m.range.first - 1)
        val after = text.getOrNull(m.range.last + 1)
        if (before != null && (before.isLetterOrDigit() || before == ':')) continue
        if (after != null && (after.isLetterOrDigit() || after == ':')) continue
        val parts = raw.split(':').map { it.toIntOrNull() ?: return found }
        if (parts.any { it > 59 }) continue
        var ms = 0L
        for (p in parts) ms = ms * 60 + p
        ms *= 1000
        if (ms > 0) found += Stamp(m.range.first, m.range.last + 1, ms)
    }
    return found
}

/** The web links in [text], with punctuation that belongs to the sentence left out. */
internal fun findLinks(text: String): List<LinkSpan> {
    val found = ArrayList<LinkSpan>()
    for (m in URL.findAll(text)) {
        var end = m.range.last + 1
        while (end > m.range.first && text[end - 1] in URL_TAIL) end--
        // A closing bracket only belongs to the link when it opened inside it.
        while (end > m.range.first && text[end - 1] == ')' &&
            text.substring(m.range.first, end).count { it == '(' } < text.substring(m.range.first, end).count { it == ')' }
        ) end--
        if (end - m.range.first <= "https://".length) continue
        found += LinkSpan(m.range.first, end, text.substring(m.range.first, end))
    }
    return found
}

/**
 * [text] with zero-width spaces after the slashes and separators of very long words, so a long
 * link wraps instead of running off the end of the line. The result also maps every index back
 * to the same index of [text].
 */
internal fun softBreaks(text: String): Pair<String, IntArray> {
    val out = StringBuilder(text.length + text.length / 16)
    val back = IntArray(text.length + 1)
    var run = 0
    for (i in text.indices) {
        val ch = text[i]
        back[i] = out.length
        if (ch.isWhitespace()) run = 0 else run++
        out.append(ch)
        if (run > 24 && ch in "/?&=%-_.") out.append('\u200B')
    }
    back[text.length] = out.length
    return out.toString() to back
}

/**
 * [text] with tappable timestamps and links. A timestamp calls [onSeek] with its time; a link
 * opens in the browser, or calls [onOpenUrl] when given.
 */
@Composable
fun RichText(
    text: String,
    modifier: Modifier = Modifier,
    onSeek: ((Long) -> Unit)? = null,
    onOpenUrl: ((String) -> Unit)? = null,
    color: Color = Color.Unspecified,
    fontSize: TextUnit = TextUnit.Unspecified,
    lineHeight: TextUnit = TextUnit.Unspecified,
    fontWeight: FontWeight? = null,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
) {
    val linkColor = MaterialTheme.colorScheme.primary
    val uriHandler = LocalUriHandler.current
    val seek = rememberUpdatedState(onSeek)
    val open = rememberUpdatedState(onOpenUrl ?: { url: String -> runCatching { uriHandler.openUri(url) } })
    val annotated = remember(text, linkColor) {
        val stamps = findTimestamps(text)
        val links = findLinks(text)
        if (stamps.isEmpty() && links.isEmpty()) AnnotatedString(text)
        else {
            val (display, back) = softBreaks(text)
            buildAnnotatedString {
                append(display)
                links.forEach { l ->
                    val start = back[l.start]
                    val end = back[l.end]
                    addStyle(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline), start, end)
                    addLink(LinkAnnotation.Clickable("url:${l.url}") { open.value(l.url) }, start, end)
                }
                stamps.filter { s -> links.none { l -> s.start < l.end && s.end > l.start } }.forEach { s ->
                    val start = back[s.start]
                    val end = back[s.end]
                    addStyle(SpanStyle(color = linkColor, fontWeight = FontWeight.SemiBold), start, end)
                    seek.value?.let { call -> addLink(LinkAnnotation.Clickable("t=${s.ms}") { call(s.ms) }, start, end) }
                }
            }
        }
    }
    Text(
        text = annotated,
        modifier = modifier,
        color = color,
        fontSize = fontSize,
        lineHeight = lineHeight,
        fontWeight = fontWeight,
        maxLines = maxLines,
        overflow = overflow,
    )
}
