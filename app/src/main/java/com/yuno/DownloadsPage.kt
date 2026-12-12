package com.yuno

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.yuno.icons.SfIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** A file Yuno saved: its name, where it is, and how big it is. */
@Immutable
data class SavedDownload(
    val name: String,
    val uri: String,
    val size: Long,
    val addedAt: Long,
    val mime: String,
    val path: String? = null,
    /** The video's picture on this phone, when there is one. */
    val art: String? = null,
)

/** What the Downloads page lists: the files in the phone's Downloads/Yuno folder. */
object SavedDownloads {
    /** Blocking: call from IO. Newest first. */
    fun list(context: Context): List<SavedDownload> =
        (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) fromMediaStore(context) else fromFolder())
            .map { item -> item.copy(art = DownloadArt.file(context, item.name).takeIf { it.isFile }?.path) }

    /** Opens a saved file in whatever app plays it. */
    fun open(context: Context, item: SavedDownload) {
        if (item.uri.isEmpty()) return
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(Uri.parse(item.uri), item.mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    /** Removes a saved file and its picture from the phone. Blocking: call from IO. */
    fun delete(context: Context, item: SavedDownload): Boolean {
        DownloadArt.delete(context, item.name)
        if (item.uri.isNotEmpty()) {
            return runCatching { context.contentResolver.delete(Uri.parse(item.uri), null, null) > 0 }
                .getOrDefault(false)
        }
        return item.path?.let { runCatching { File(it).delete() }.getOrDefault(false) } == true
    }

    private fun fromMediaStore(context: Context): List<SavedDownload> {
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.MIME_TYPE,
        )
        val selection = "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
        val args = arrayOf(Environment.DIRECTORY_DOWNLOADS + "/Yuno%")
        val out = mutableListOf<SavedDownload>()
        runCatching {
            context.contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, projection, selection, args,
                "${MediaStore.MediaColumns.DATE_ADDED} DESC",
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(0)
                    out += SavedDownload(
                        name = cursor.getString(1) ?: "download",
                        uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id).toString(),
                        size = cursor.getLong(2),
                        addedAt = cursor.getLong(3),
                        mime = cursor.getString(4) ?: "video/mp4",
                    )
                }
            }
        }
        return out
    }

    /** Android 9 and older: the folder itself (no content URI, so the row is not tappable). */
    private fun fromFolder(): List<SavedDownload> {
        val folder = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Yuno")
        return folder.listFiles().orEmpty()
            .filter { it.isFile }
            .sortedByDescending { it.lastModified() }
            .map {
                SavedDownload(
                    name = it.name,
                    uri = "",
                    size = it.length(),
                    addedAt = it.lastModified() / 1000,
                    mime = when (it.extension.lowercase(Locale.US)) {
                        "m4a" -> "audio/mp4"
                        "webm" -> if (it.name.startsWith("sound")) "audio/webm" else "video/webm"
                        else -> "video/mp4"
                    },
                    path = it.absolutePath,
                )
            }
    }
}

/**
 * The Downloads page: the download running now (with Cancel), then every file Yuno saved on
 * this phone. Opened from Library.
 */
@Composable
fun DownloadsScreen(contentPadding: PaddingValues) {
    val context = LocalContext.current
    val c = MaterialTheme.colorScheme
    var files by remember { mutableStateOf<List<SavedDownload>?>(null) }
    var reload by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(reload, VideoDownloads.busy) {
        files = withContext(Dispatchers.IO) { SavedDownloads.list(context) }
    }
    // A download that just ended brings its file into the list.
    LaunchedEffect(VideoDownloads.message) {
        if (VideoDownloads.message != null && !VideoDownloads.busy) reload++
    }

    // A pushed page has the back button in the bar above it, so the title starts under
    // the bar (as the Settings pages do) instead of on the bar's row.
    LazyColumn(contentPadding = contentPadding.withTop(topBarHeight() + TopBarContentGap)) {
        item(key = "title") {
            LargePageTitle("Downloads", fontSize = LargePageTitleCompactFontSize, barAligned = false)
        }

        val progress = VideoDownloads.progress
        if (progress != null) {
            item(key = "running") {
                Column(Modifier.fillMaxWidth().padding(horizontal = PageGutter, vertical = 6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            VideoDownloads.status ?: "Downloading…",
                            color = c.onSurfaceVariant, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            "Cancel",
                            color = c.primary, fontSize = 14.sp, fontWeight = FontWeight.ExtraBold,
                            modifier = Modifier
                                .pressable(enabled = VideoDownloads.status != "Cancelling…") { VideoDownloads.cancel() }
                                .padding(vertical = 6.dp, horizontal = 4.dp),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth(), color = c.primary)
                    VideoDownloads.transferred?.let { (done, total) ->
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "${fileSize(done)} of ${fileSize(total)}",
                            color = c.onSurfaceVariant, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        }

        VideoDownloads.message?.let { text ->
            item(key = "message") {
                Text(
                    text,
                    color = if (text.startsWith("Download failed")) c.error else c.onSurfaceVariant,
                    fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = PageGutter, end = PageGutter, top = 6.dp, bottom = 6.dp),
                )
            }
        }

        item(key = "note") {
            Text(
                "Saved in this phone's Downloads/Yuno folder. Tap a file to play it. Swipe it left or right to delete it.",
                color = c.onSurfaceVariant, fontSize = 12.sp,
                modifier = Modifier.padding(start = PageGutter, end = PageGutter, top = 8.dp, bottom = 6.dp),
            )
        }

        val list = files
        when {
            list == null -> item(key = "loading") {
                Text(
                    "Looking for saved files…",
                    color = c.onSurfaceVariant, fontSize = 14.sp,
                    modifier = Modifier.padding(horizontal = PageGutter, vertical = 16.dp),
                )
            }
            // Nothing saved: a faded download glyph and a short line sit in the middle of
            // the page. With files there, only the cards show.
            list.isEmpty() -> item(key = "empty") {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .fillParentMaxHeight(0.6f)
                        .padding(horizontal = PageGutter),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        SfIcons.Download,
                        contentDescription = null,
                        tint = c.onSurfaceVariant.copy(alpha = 0.4f),
                        modifier = Modifier.size(56.dp),
                    )
                    Spacer(Modifier.height(14.dp))
                    Text(
                        "Nothing downloaded yet",
                        color = c.onSurfaceVariant,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.ExtraBold,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Open a video, tap Download, then pick a height or Sound only.",
                        color = c.onSurfaceVariant.copy(alpha = 0.75f),
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            else -> items(list, key = { it.uri.ifEmpty { it.name } }) { file ->
                SavedDownloadRow(
                    file,
                    onOpen = { runCatching { SavedDownloads.open(context, file) } },
                    onDelete = {
                        scope.launch {
                            withContext(Dispatchers.IO) { SavedDownloads.delete(context, file) }
                            reload++
                        }
                    },
                )
            }
        }
        item(key = "bottom") { Spacer(Modifier.height(24.dp)) }
    }
}

/**
 * One saved file, in a card of its own: picture, name and size. A sideways swipe moves the
 * card over a red block; past [SWIPE_DELETE_DP] the card asks before it deletes, and a shorter
 * swipe springs back. No play icon and no delete icon sit on the card.
 */
private val SWIPE_DELETE_DP = 88.dp
private val DownloadCardShape = RoundedCornerShape(20.dp)

@Composable
private fun SavedDownloadRow(file: SavedDownload, onOpen: () -> Unit, onDelete: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val offset = remember { Animatable(0f) }
    val distance = with(LocalDensity.current) { SWIPE_DELETE_DP.toPx() }
    var asking by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxWidth().padding(horizontal = PageGutter, vertical = 5.dp)) {
        // The red block sits under the card, so it only shows where the card has moved away.
        Box(
            Modifier.matchParentSize().clip(DownloadCardShape).background(c.errorContainer),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Delete", color = c.onErrorContainer, fontWeight = FontWeight.ExtraBold, fontSize = 13.sp)
                Text("Delete", color = c.onErrorContainer, fontWeight = FontWeight.ExtraBold, fontSize = 13.sp)
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset(offset.value.roundToInt(), 0) }
                .clip(DownloadCardShape)
                .background(c.surfaceContainerLow)
                .pointerInput(file.uri.ifEmpty { file.name }) {
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            if (abs(offset.value) >= distance) asking = true
                            scope.launch { offset.animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow)) }
                        },
                        onDragCancel = { scope.launch { offset.animateTo(0f) } },
                        onHorizontalDrag = { _, drag -> scope.launch { offset.snapTo(offset.value + drag) } },
                    )
                }
                .pressable(enabled = !asking, onClick = onOpen)
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val art = file.art
            if (art != null) {
                AsyncImage(
                    model = File(art),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(width = 96.dp, height = 54.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(c.surfaceContainerHigh),
                )
            } else {
                Box(Modifier.size(width = 96.dp, height = 54.dp).clip(RoundedCornerShape(12.dp)).background(c.surfaceContainerHigh), contentAlignment = Alignment.Center) {
                    Icon(SfIcons.Download, contentDescription = null, tint = c.onSurfaceVariant, modifier = Modifier.size(24.dp))
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f).padding(end = 6.dp)) {
                Text(
                    file.name.substringBeforeLast('.'),
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    lineHeight = 19.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    fileSize(file.size) + " · " + SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date(file.addedAt * 1000)),
                    color = c.onSurfaceVariant, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                )
            }
        }
    }

    if (asking) {
        ConfirmDeleteDialog(
            name = file.name.substringBeforeLast('.'),
            onKeep = { asking = false },
            onDelete = {
                asking = false
                onDelete()
            },
        )
    }
}

/**
 * The delete question: a rounded card in the middle of the screen, a plain Keep pill and a
 * bright Delete pill that pops out of the page.
 */
@Composable
private fun ConfirmDeleteDialog(name: String, onKeep: () -> Unit, onDelete: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Dialog(
        onDismissRequest = onKeep,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = true),
    ) {
        Box(Modifier.fillMaxSize().padding(horizontal = 32.dp), contentAlignment = Alignment.Center) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(28.dp))
                .background(c.surfaceContainerHigh)
                .padding(24.dp),
        ) {
            Text(
                "Delete this download?",
                fontFamily = RoundedHeavy, fontWeight = FontWeight.ExtraBold, fontSize = 20.sp,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "“$name” leaves this phone. You can download it again from the video.",
                color = c.onSurfaceVariant, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium,
            )
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    Modifier
                        .weight(1f)
                        .pressable(pressedScale = 0.96f, onClick = onKeep)
                        .height(46.dp)
                        .clip(CircleShape)
                        .background(c.surfaceContainerHighest),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("Keep", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                }
                Box(
                    Modifier
                        .weight(1f)
                        .pressable(pressedScale = 0.96f, lift = true, onClick = onDelete)
                        .height(46.dp)
                        .clip(CircleShape)
                        .background(c.onBackground),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("Delete", color = c.background, fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
                }
            }
        }
        }
    }
}

/** The Library row that opens the Downloads page. */
@Composable
fun DownloadsEntry(onOpen: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = PageGutter, vertical = 4.dp)
            .pressable(onClick = onOpen)
            .clip(RoundedCornerShape(22.dp))
            .background(c.surfaceContainerLow)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(c.primaryContainer), contentAlignment = Alignment.Center) {
            Icon(SfIcons.Download, contentDescription = null, tint = c.onPrimaryContainer, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text("Downloads", fontWeight = FontWeight.ExtraBold, fontSize = 15.sp)
            Text("Videos and sound saved on this phone", color = c.onSurfaceVariant, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        }
    }
}


