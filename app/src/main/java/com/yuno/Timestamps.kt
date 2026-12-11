package com.yuno

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

/** A timestamp in a text, e.g. "1:23" or "1:02:03", with the range it takes in that text. */
internal data class Stamp(val start: Int, val end: Int, val ms: Long)

// One or two parts before the seconds: "1:23", "12:34", "1:02:03".
private val STAMP = Regex("""\d{1,2}(?::\d{1,2}){1,2}""")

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

/** [text] with every timestamp in the link colour; a tap on one calls [onSeek] with its time. */
@Composable
fun TimestampText(
    text: String,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    fontSize: TextUnit = TextUnit.Unspecified,
    lineHeight: TextUnit = TextUnit.Unspecified,
    fontWeight: FontWeight? = null,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
) {
    val linkColor = MaterialTheme.colorScheme.primary
    val seek = rememberUpdatedState(onSeek)
    val annotated = remember(text, linkColor) {
        val stamps = findTimestamps(text)
        if (stamps.isEmpty()) AnnotatedString(text)
        else buildAnnotatedString {
            append(text)
            stamps.forEach { s ->
                addStyle(SpanStyle(color = linkColor, fontWeight = FontWeight.SemiBold), s.start, s.end)
                addLink(LinkAnnotation.Clickable("t=${s.ms}") { seek.value(s.ms) }, s.start, s.end)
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
