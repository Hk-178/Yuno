package com.yuno

import android.Manifest
import android.app.DownloadManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.yuno.icons.YunoIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo

/** One file the video offers: a combined stream (picture and sound) or the sound alone. */
@Immutable
data class DownloadOption(
    val title: String,
    val detail: String,
    val url: String,
    val fileName: String,
    val mime: String,
)

/**
 * Downloads through Android's DownloadManager: the file lands in the phone's Downloads/Yuno
 * folder, the system shows the progress, and the file stays after the app closes.
 *
 * Only YouTube's combined streams come with sound. YouTube serves the higher heights as picture
 * only, and joining picture and sound needs a muxer the app does not have yet, so the list holds
 * the combined heights plus one sound-only file.
 */
object VideoDownloads {
    /** The downloads [id] offers. Blocking: call from IO. */
    suspend fun options(id: String): List<DownloadOption> = withContext(Dispatchers.IO) {
        val info = runCatching { BotCheck.retrying(id) { StreamCache.getOrLoad(id) } }.getOrNull()
            ?: return@withContext emptyList()
        build(info, id)
    }

    internal fun build(info: StreamInfo, id: String): List<DownloadOption> {
        val combined = info.videoStreams
            .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.height in 1..1080 }
            .groupBy { it.height }
            .mapNotNull { (_, same) ->
                same.sortedWith(
                    compareBy<org.schabi.newpipe.extractor.stream.VideoStream> { if (it.format == MediaFormat.MPEG_4) 0 else 1 }
                        .thenByDescending { it.fps },
                ).firstOrNull()
            }
            .sortedByDescending { it.height }
            .map { s ->
                DownloadOption(
                    title = "${s.height}p",
                    detail = "${containerName(s.format)} with sound",
                    url = s.content,
                    fileName = fileName(info.name, id, s.format),
                    mime = mimeOf(s.format),
                )
            }
        val sound = info.audioStreams
            .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            .sortedWith(
                compareBy<org.schabi.newpipe.extractor.stream.AudioStream> { if (it.format == MediaFormat.M4A) 0 else 1 }
                    .thenByDescending { it.averageBitrate },
            )
            .firstOrNull()
        val soundOnly = sound?.let {
            listOf(
                DownloadOption(
                    title = "Sound only",
                    detail = containerName(it.format) +
                        (if (it.averageBitrate > 0) " ${it.averageBitrate / 1000} kbps" else ""),
                    url = it.content,
                    fileName = fileName(info.name, id, it.format),
                    mime = mimeOf(it.format),
                ),
            )
        }.orEmpty()
        return combined + soundOnly
    }

    /** Hands [option] to the system's downloader; false if it could not start. */
    fun start(context: Context, option: DownloadOption): Boolean = runCatching {
        val request = DownloadManager.Request(Uri.parse(option.url))
            .setTitle(option.title)
            .setDescription(option.fileName)
            .setMimeType(option.mime)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .addRequestHeader("User-Agent", Net.USER_AGENT)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "Yuno/" + option.fileName)
        context.getSystemService(DownloadManager::class.java)?.enqueue(request)
        true
    }.getOrDefault(false)

    /** Android 9 and older need the storage permission to write the public Downloads folder. */
    fun needsPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < 29 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED

    private fun containerName(format: MediaFormat?): String = when (format) {
        MediaFormat.MPEG_4, MediaFormat.M4A -> "MP4"
        MediaFormat.WEBM, MediaFormat.WEBMA_OPUS -> "WebM"
        else -> "file"
    }

    private fun extension(format: MediaFormat?): String = when (format) {
        MediaFormat.WEBM, MediaFormat.WEBMA_OPUS -> "webm"
        MediaFormat.M4A -> "m4a"
        else -> "mp4"
    }

    private fun mimeOf(format: MediaFormat?): String = when (format) {
        MediaFormat.WEBM, MediaFormat.WEBMA_OPUS -> "video/webm"
        MediaFormat.M4A -> "audio/mp4"
        else -> "video/mp4"
    }

    internal fun fileName(title: String, id: String, format: MediaFormat?): String {
        val clean = title.replace(Regex("[^A-Za-z0-9 _.-]"), "_").trim().trim('.').take(70).ifBlank { "video" }
        return "$clean [$id].${extension(format)}"
    }
}

/** The download choices for the open video: heights with sound, then sound alone. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadSheet(state: PlayerState, onDismiss: () -> Unit) {
    val item = state.current ?: return
    val context = LocalContext.current
    val c = MaterialTheme.colorScheme
    var options by remember(item.id) { mutableStateOf<List<DownloadOption>?>(null) }

    fun startNow(option: DownloadOption) {
        if (VideoDownloads.start(context, option)) {
            Toast.makeText(context, "Downloading ${option.fileName}", Toast.LENGTH_SHORT).show()
            onDismiss()
        } else {
            Toast.makeText(context, "Could not start the download", Toast.LENGTH_SHORT).show()
        }
    }

    var waiting by remember { mutableStateOf<DownloadOption?>(null) }
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val option = waiting
        waiting = null
        if (granted && option != null) startNow(option)
        else if (!granted) Toast.makeText(context, "Storage permission is needed to save the file", Toast.LENGTH_SHORT).show()
    }
    fun choose(option: DownloadOption) {
        if (VideoDownloads.needsPermission(context)) {
            waiting = option
            askPermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else startNow(option)
    }

    LaunchedEffect(item.id) { options = VideoDownloads.options(item.id) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.surfaceContainerLow,
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            Text(
                "Download",
                fontFamily = RoundedHeavy, fontWeight = FontWeight.ExtraBold, fontSize = 21.sp,
                modifier = Modifier.padding(start = PageGutter, end = PageGutter, bottom = 2.dp),
            )
            Text(
                item.title,
                color = c.onSurfaceVariant, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = PageGutter, end = PageGutter, bottom = 10.dp),
            )
            val list = options
            when {
                list == null -> Row(
                    Modifier.fillMaxWidth().padding(horizontal = PageGutter, vertical = 24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(color = c.primary, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
                    Text("Getting YouTube's streams…", color = c.onSurfaceVariant, fontSize = 14.sp)
                }
                list.isEmpty() -> Text(
                    "No downloads for this video.",
                    color = c.onSurfaceVariant, fontSize = 14.sp,
                    modifier = Modifier.padding(horizontal = PageGutter, vertical = 24.dp),
                )
                else -> LazyColumn(Modifier.height(320.dp)) {
                    items(list, key = { it.fileName }) { option -> DownloadRow(option) { choose(option) } }
                    item { Spacer(Modifier.height(12.dp)) }
                }
            }
            Text(
                "Saved in your phone's Downloads/Yuno folder.",
                color = c.onSurfaceVariant, fontSize = 12.sp,
                modifier = Modifier.padding(start = PageGutter, end = PageGutter, top = 4.dp, bottom = 14.dp),
            )
        }
    }
}

@Composable
private fun DownloadRow(option: DownloadOption, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .pressable(onClick = onClick)
            .padding(horizontal = PageGutter, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(option.title, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
            Text(option.detail, color = c.onSurfaceVariant, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
        }
        Spacer(Modifier.width(12.dp))
        Box(Modifier.size(40.dp).clip(CircleShape).background(c.surfaceContainerHigh), contentAlignment = Alignment.Center) {
            Icon(YunoIcons.Download, contentDescription = "Download ${option.title}", tint = c.onSurface, modifier = Modifier.size(20.dp))
        }
    }
}
