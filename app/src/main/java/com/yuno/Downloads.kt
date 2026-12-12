package com.yuno

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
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
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.MediaFormatUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.muxer.BufferInfo
import androidx.media3.muxer.Mp4Muxer
import com.yuno.icons.YunoIcons
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.schabi.newpipe.extractor.MediaFormat as StreamFormat
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.VideoStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch

/** The user pressed Cancel. Cleaned up like any other failure, with its own message. */
internal class DownloadCancelled : java.io.IOException("cancelled")

/** One entry of the download list: a video height (with sound once joined) or the sound alone. */
@Immutable
data class DownloadOption(val title: String, val detail: String, val height: Int?)

/**
 * Downloads through the app itself, so a video and its sound can be joined into one file:
 *
 * 1. YouTube serves high heights as picture only and the sound as a separate file. Both are
 *    downloaded, then joined into one MP4 with Media3's Mp4Muxer (the same way Flow does it).
 *    H.264, HEVC, VP9 and AV1 video with AAC sound go in, so 4K is possible.
 * 2. When YouTube already has a combined stream at that height, it is saved as it comes.
 * 3. The sound alone is saved as M4A.
 *
 * The file is named after the video, and lands in the phone's Downloads/Yuno folder.
 */
object VideoDownloads {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    /** Takes the result line away again, so it never sits on the page for good. */
    private var messageJob: Job? = null
    /** Every request in flight, so [cancel] can stop all of them at once. */
    private val calls: MutableSet<okhttp3.Call> = java.util.Collections.synchronizedSet(mutableSetOf())
    /** Connections used for one file. YouTube gives one connection only a part of the speed. */
    private const val PARTS = 4
    /** A file under this size comes down on one connection; a split would not pay off. */
    private const val PARALLEL_MIN = 3L * 1024 * 1024
    /** Set by [cancel]; every step of the download checks it. */
    @Volatile private var cancelled = false

    /** 0..1 while a download runs; null when none does. */
    var progress by mutableStateOf<Float?>(null)
        private set
    /** What the running download is doing, for the sheet. */
    var status by mutableStateOf<String?>(null)
        private set
    /** The last result: the saved file's name, or what went wrong. */
    var message by mutableStateOf<String?>(null)
        private set
    /** Bytes done and total of the transfer running now, for the size line. */
    var transferred by mutableStateOf<Pair<Long, Long>?>(null)
        private set

    val busy: Boolean get() = job?.isActive == true

    /** The downloads [id] offers. Blocking: call from IO. */
    suspend fun options(id: String): List<DownloadOption> = withContext(Dispatchers.IO) {
        val info = runCatching { BotCheck.retrying(id) { StreamCache.getOrLoad(id) } }.getOrNull()
            ?: return@withContext emptyList()
        build(info)
    }

    internal fun build(info: StreamInfo): List<DownloadOption> {
        val heights = (info.videoStreams.asSequence() + info.videoOnlyStreams.asSequence())
            .filter { it.isUrl && it.height in 1..4320 }
            .map { it.height }
            .distinct()
            .sortedDescending()
            .toList()
        val rows = heights.map { h -> DownloadOption("${h}p", "MP4 with sound", h) }
        return rows + DownloadOption("Sound only", "M4A audio", null)
    }

    fun start(context: Context, id: String, title: String, option: DownloadOption) {
        if (busy) return
        val app = context.applicationContext
        message = null
        cancelled = false
        progress = 0f
        transferred = null
        status = "Starting…"
        job = scope.launch {
            val result = runCatching { save(app, id, title, option) { p, s -> progress = p; status = s } }
            progress = null
            status = null
            transferred = null
            result.getOrNull()?.let { name -> DownloadArt.save(app, name, id) }
            showMessage(
                result.fold(
                    onSuccess = { "Saved $it" },
                    onFailure = {
                        if (cancelled) "Download cancelled"
                        else "Download failed: ${it.message ?: "unknown error"}"
                    },
                ),
            )
        }
    }

    /**
     * Shows [text] as the last result for a few seconds, then takes it away: a line that says
     * "Saved …" has no meaning once the file is gone, or a day later.
     */
    private fun showMessage(text: String) {
        message = text
        messageJob?.cancel()
        messageJob = scope.launch {
            delay(4_000)
            message = null
        }
    }

    /** Stops the running download and deletes its part files. */
    fun cancel() {
        if (!busy) return
        cancelled = true
        status = "Cancelling…"
        calls.toList().forEach { it.cancel() }
    }

    private fun save(
        context: Context,
        id: String,
        title: String,
        option: DownloadOption,
        onProgress: (Float, String) -> Unit,
    ): String {
        fun step(p: Float, s: String) {
            if (cancelled) throw DownloadCancelled()
            onProgress(p, s)
        }
        val info = BotCheck.retryingBlocking(id) { StreamCache.getOrLoad(id) }
        val dir = File(context.cacheDir, "download").apply { mkdirs() }
        try {
            step(0f, "Preparing…")
            val sound = pickSound(info)
            if (option.height == null) {
                val track = sound ?: error("no sound track")
                val ext = extension(track.format)
                val file = File(dir, "sound.$ext")
                download(track.content, file) { f, done, total ->
                    transferred = done to total
                    step(f * 0.9f, "Downloading sound…")
                }
                step(0.97f, "Saving…")
                return publish(context, file, fileName(title, ext), if (ext == "m4a") "audio/mp4" else "audio/webm")
            }
            val video = pickVideo(info, option.height) ?: error("no ${option.height}p stream")
            if (info.videoStreams.any { it.content == video.content }) {
                // YouTube already gives this height with sound: save it as it comes.
                val ext = extension(video.format)
                val file = File(dir, "video.$ext")
                download(video.content, file) { f, done, total ->
                    transferred = done to total
                    step(f * 0.9f, "Downloading…")
                }
                step(0.97f, "Saving…")
                return publish(context, file, fileName(title, ext), if (ext == "webm") "video/webm" else "video/mp4")
            }
            val track = sound ?: error("no sound track to join")
            val videoFile = File(dir, "video.in")
            val soundFile = File(dir, "sound.in")
            download(video.content, videoFile) { f, done, total ->
                transferred = done to total
                step(f * 0.5f, "Downloading video…")
            }
            download(track.content, soundFile) { f, done, total ->
                transferred = done to total
                step(0.5f + f * 0.2f, "Downloading sound…")
            }
            val joined = File(dir, "joined.mp4")
            Mp4Join.join(videoFile, soundFile, joined) { f -> step(0.7f + f * 0.25f, "Joining sound and video…") }
            step(0.97f, "Saving…")
            return publish(context, joined, fileName(title, "mp4"), "video/mp4")
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun pickVideo(info: StreamInfo, height: Int): VideoStream? {
        fun rank(format: StreamFormat?) = when (format) {
            StreamFormat.MPEG_4 -> 0
            StreamFormat.WEBM -> 1
            else -> 2
        }
        val only = info.videoOnlyStreams.filter { it.isUrl && it.height == height }
        val muxed = info.videoStreams.filter { it.isUrl && it.height == height }
        return (only.sortedBy { rank(it.format) }.firstOrNull())
            ?: muxed.sortedBy { rank(it.format) }.firstOrNull()
    }

    /** AAC first: an MP4 can hold it, so the sound joins any video height. */
    private fun pickSound(info: StreamInfo): AudioStream? =
        info.audioStreams
            .filter { it.isUrl }
            .sortedWith(
                compareBy<AudioStream> { if (it.format == StreamFormat.M4A) 0 else 1 }
                    .thenBy { if (it.audioTrackType == null || it.audioTrackType == AudioTrackType.ORIGINAL) 0 else 1 }
                    .thenByDescending { it.averageBitrate },
            )
            .firstOrNull()

    /**
     * Saves [url] into [target]. A big file is cut into [PARTS] ranges that come down at the
     * same time: YouTube slows one connection down, so the split is much faster (Flow does
     * the same). A small file, or one whose size the server hides, comes down on one.
     */
    private fun download(url: String, target: File, onFraction: (Float, Long, Long) -> Unit) {
        if (cancelled) throw DownloadCancelled()
        val length = remoteLength(url) ?: 0L
        if (length < PARALLEL_MIN) {
            fetch(url, null, target, onFraction)
            return
        }
        val partSize = length / PARTS
        val dir = File(target.parentFile, target.name + ".parts").apply { mkdirs() }
        try {
            val files = (0 until PARTS).map { File(dir, "part$it") }
            val got = LongArray(PARTS)
            val lock = Any()
            val all = CountDownLatch(PARTS)
            var failure: Throwable? = null
            files.forEachIndexed { i, file ->
                val start = i * partSize
                val end = if (i == PARTS - 1) length - 1 else start + partSize - 1
                Thread {
                    try {
                        fetch(url, start..end, file) { _, done, _ ->
                            synchronized(lock) {
                                got[i] = done
                                val sum = got.sum()
                                onFraction((sum / length.toFloat()).coerceIn(0f, 1f), sum, length)
                            }
                        }
                    } catch (t: Throwable) {
                        synchronized(lock) { if (failure == null) failure = t }
                    } finally {
                        all.countDown()
                    }
                }.start()
            }
            all.await()
            failure?.let { throw it }
            target.outputStream().use { out ->
                files.forEach { file -> file.inputStream().use { it.copyTo(out) } }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    /** Total size in bytes, read from a one-byte range request; null when the server hides it. */
    private fun remoteLength(url: String): Long? {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", Net.USER_AGENT)
            .header("Range", "bytes=0-0")
            .build()
        val http = Net.client.newCall(request)
        calls += http
        try {
            http.execute().use { response ->
                if (response.code != 206) return null
                val header = response.header("Content-Range") ?: return null
                return header.substringAfter('/', "").trim().toLongOrNull()
            }
        } catch (e: java.io.IOException) {
            if (cancelled) throw DownloadCancelled()
            return null
        } finally {
            calls -= http
        }
    }

    /** One connection: the whole file, or the bytes in [range]. */
    private fun fetch(url: String, range: LongRange?, target: File, onFraction: (Float, Long, Long) -> Unit) {
        if (cancelled) throw DownloadCancelled()
        val builder = Request.Builder().url(url).header("User-Agent", Net.USER_AGENT)
        if (range != null) builder.header("Range", "bytes=${range.first}-${range.last}")
        val http = Net.client.newCall(builder.build())
        calls += http
        try {
            http.execute().use { response ->
                if (!response.isSuccessful) error("HTTP ${response.code}")
                // A range the server ignores would write the whole file, so refuse it.
                if (range != null && response.code != 206) error("the server did not send part of the file")
                val body = response.body ?: error("empty answer")
                val total = range?.let { it.last - it.first + 1 } ?: body.contentLength()
                body.byteStream().use { input ->
                    target.outputStream().use { output ->
                        val buffer = ByteArray(128 * 1024)
                        var done = 0L
                        var lastPercent = -1
                        while (true) {
                            if (cancelled) throw DownloadCancelled()
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            done += read
                            if (total > 0) {
                                val percent = (done * 100 / total).toInt().coerceIn(0, 100)
                                if (percent != lastPercent) {
                                    lastPercent = percent
                                    onFraction(percent / 100f, done, total)
                                }
                            }
                        }
                    }
                }
            }
        } catch (e: java.io.IOException) {
            if (cancelled) throw DownloadCancelled()
            throw e
        } finally {
            calls -= http
        }
    }

    /** Writes [source] into the public Downloads/Yuno folder under [name]; returns the name. */
    private fun publish(context: Context, source: File, name: String, mime: String): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            publishModern(context, source, name, mime)
        } else {
            val folder = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Yuno")
            folder.mkdirs()
            val target = File(folder, name)
            source.copyTo(target, overwrite = true)
            MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf(mime), null)
        }
        return name
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun publishModern(context: Context, source: File, name: String, mime: String) {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Yuno")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("could not create the file")
        try {
            resolver.openOutputStream(uri)?.use { out -> source.inputStream().use { it.copyTo(out) } }
                ?: error("could not write the file")
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    private fun extension(format: StreamFormat?): String = when (format) {
        StreamFormat.M4A -> "m4a"
        StreamFormat.WEBM, StreamFormat.WEBMA_OPUS -> "webm"
        else -> "mp4"
    }

    /** The video's own name, at most 90 characters, then the id so two videos never clash. */
    internal fun fileName(title: String, extension: String, id: String? = null): String {
        val clean = title.replace(Regex("[^A-Za-z0-9 _.-]"), "_").trim().trim('.').take(90).ifBlank { "video" }
        val idPart = id?.takeIf { it.isNotBlank() }?.let { " [$it]" }.orEmpty()
        return "$clean$idPart.$extension"
    }

    /** Android 9 and older need the storage permission to write the public Downloads folder. */
    fun needsPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < 29 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
}

/**
 * Joins a picture-only video file and a sound file into one MP4, without re-encoding: every
 * sample is copied in timestamp order. Works for H.264, HEVC, VP9 and AV1 video with AAC sound
 * (Media3's Mp4Muxer), so a 4K picture keeps its 4K size.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal object Mp4Join {
    private const val END_OF_STREAM = -1L
    private val SUPPORTED_VIDEO = setOf(MimeTypes.VIDEO_H264, MimeTypes.VIDEO_H265, MimeTypes.VIDEO_VP9, MimeTypes.VIDEO_AV1)

    private class Input(val extractor: MediaExtractor, val format: MediaFormat, val video: Boolean) {
        var track = C.INDEX_UNSET
        var done = false
        val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else C.TIME_UNSET
    }

    fun join(videoFile: File, soundFile: File, out: File, onProgress: (Float) -> Unit) {
        val inputs = listOf(open(videoFile, video = true), open(soundFile, video = false))
        var finished = false
        try {
            FileOutputStream(out).use { stream ->
                @Suppress("DEPRECATION")
                val muxer = Mp4Muxer.Builder(stream).build()
                var closed = false
                try {
                    inputs.forEach { input -> input.track = muxer.addTrack(MediaFormatUtil.createFormatFromMediaFormat(input.format)) }
                    copy(inputs, muxer, onProgress)
                    muxer.close()
                    closed = true
                } finally {
                    if (!closed) runCatching { muxer.close() }
                }
            }
            finished = true
        } finally {
            inputs.forEach { runCatching { it.extractor.release() } }
            if (!finished) out.delete()
        }
    }

    private fun open(file: File, video: Boolean): Input {
        if (!file.isFile || file.length() == 0L) error("missing or empty file: ${file.name}")
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            val prefix = if (video) "video/" else "audio/"
            val index = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith(prefix) == true
            } ?: error("no ${prefix}track in ${file.name}")
            val format = extractor.getTrackFormat(index)
            val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
            if (video && mime !in SUPPORTED_VIDEO) error("video codec $mime cannot go into an MP4")
            if (!video && mime != MimeTypes.AUDIO_AAC) error("sound codec $mime cannot go into an MP4")
            extractor.selectTrack(index)
            extractor.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            return Input(extractor, format, video)
        } catch (e: Exception) {
            extractor.release()
            throw e
        }
    }

    private fun copy(inputs: List<Input>, muxer: Mp4Muxer, onProgress: (Float) -> Unit) {
        val totalUs = inputs.maxOf { it.durationUs }.takeIf { it > 0 }
        var buffer = ByteBuffer.allocateDirect(1 shl 20)
        var lastPercent = -1
        while (true) {
            var next: Input? = null
            var timeUs = Long.MAX_VALUE
            for (input in inputs) {
                if (input.done) continue
                val sampleTime = input.extractor.sampleTime
                if (sampleTime == END_OF_STREAM) input.done = true
                else if (next == null || sampleTime < timeUs) {
                    next = input
                    timeUs = sampleTime
                }
            }
            if (next == null) return
            val extractor = next.extractor
            val needed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                extractor.sampleSize
            } else {
                MediaFormatUtil.getInteger(next.format, MediaFormat.KEY_MAX_INPUT_SIZE, 8 shl 20).toLong()
            }
            if (needed > buffer.capacity()) buffer = ByteBuffer.allocateDirect((needed + needed / 4).toInt())
            buffer.clear()
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) {
                next.done = true
                continue
            }
            buffer.position(0).limit(size)
            val flags = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) C.BUFFER_FLAG_KEY_FRAME else 0
            muxer.writeSampleData(next.track, buffer, BufferInfo(timeUs, size, flags))
            extractor.advance()
            if (totalUs != null) {
                val percent = (timeUs * 100 / totalUs).toInt().coerceIn(0, 99)
                if (percent != lastPercent) {
                    lastPercent = percent
                    onProgress(percent / 100f)
                }
            }
        }
    }
}

/**
 * The picture of each saved file, kept in the app's own folder as `<name>.jpg`. The Downloads
 * page shows it, so a saved list is readable without the network.
 */
internal object DownloadArt {
    private fun dir(context: Context): File = File(context.filesDir, "download_art").apply { mkdirs() }

    /** The picture's file name: the video file's name without its extension, made safe. */
    private fun key(name: String): String =
        name.substringBeforeLast('.').replace(Regex("[^A-Za-z0-9 _.-]"), "_")

    /** Where the picture of [name] is, or would be. */
    fun file(context: Context, name: String): File = File(dir(context), key(name) + ".jpg")

    /** Fetches the video's picture from YouTube and keeps it. Blocking: call from IO. */
    fun save(context: Context, name: String, id: String) {
        runCatching {
            val request = Request.Builder()
                .url("https://i.ytimg.com/vi/$id/mqdefault.jpg")
                .header("User-Agent", Net.USER_AGENT)
                .build()
            Net.client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return
                val body = response.body ?: return
                val target = file(context, name)
                target.outputStream().use { out -> body.byteStream().use { it.copyTo(out) } }
            }
        }
    }

    fun delete(context: Context, name: String) {
        runCatching { file(context, name).delete() }
    }
}

/** Bytes as people read them: "850 KB", "12.3 MB", "1.20 GB". */
internal fun fileSize(bytes: Long): String = when {
    bytes <= 0 -> "0 KB"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    bytes < 1024L * 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024))
    else -> String.format(java.util.Locale.US, "%.2f GB", bytes / (1024.0 * 1024 * 1024))
}

/** The download choices for the open video: every height, then the sound alone. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadSheet(state: PlayerState, onDismiss: () -> Unit) {
    val item = state.current ?: return
    val context = LocalContext.current
    val c = MaterialTheme.colorScheme
    var options by remember(item.id) { mutableStateOf<List<DownloadOption>?>(null) }
    var waiting by remember { mutableStateOf<DownloadOption?>(null) }

    fun begin(option: DownloadOption) = VideoDownloads.start(context, item.id, item.title, option)

    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val option = waiting
        waiting = null
        if (granted && option != null) begin(option)
    }
    fun choose(option: DownloadOption) {
        if (VideoDownloads.busy) return
        if (VideoDownloads.needsPermission(context)) {
            waiting = option
            askPermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else begin(option)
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
                maxLines = 2,
                modifier = Modifier.padding(start = PageGutter, end = PageGutter, bottom = 10.dp),
            )
            val progress = VideoDownloads.progress
            val status = VideoDownloads.status
            if (progress != null) {
                Column(Modifier.fillMaxWidth().padding(horizontal = PageGutter, vertical = 8.dp)) {
                    Text(status ?: "Downloading…", color = c.onSurfaceVariant, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth(), color = c.primary)
                    VideoDownloads.transferred?.let { (done, total) ->
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "${fileSize(done)} of ${fileSize(total)}",
                            color = c.onSurfaceVariant, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Cancel",
                        color = c.primary, fontSize = 14.sp, fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier
                            .align(Alignment.End)
                            .pressable(enabled = status != "Cancelling…") { VideoDownloads.cancel() }
                            .padding(vertical = 8.dp, horizontal = 4.dp),
                    )
                }
            } else {
                VideoDownloads.message?.let { text ->
                    Text(
                        text,
                        color = if (text.startsWith("Download failed")) c.error else c.onSurfaceVariant,
                        fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(start = PageGutter, end = PageGutter, bottom = 8.dp),
                    )
                }
            }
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
                else -> LazyColumn(Modifier.height(340.dp)) {
                    items(list, key = { it.title }) { option ->
                        DownloadRow(option, enabled = !VideoDownloads.busy) { choose(option) }
                    }
                    item { Spacer(Modifier.height(12.dp)) }
                }
            }
            Text(
                "Saved in your phone's Downloads/Yuno folder, named after the video.",
                color = c.onSurfaceVariant, fontSize = 12.sp,
                modifier = Modifier.padding(start = PageGutter, end = PageGutter, top = 4.dp, bottom = 14.dp),
            )
        }
    }
}

@Composable
private fun DownloadRow(option: DownloadOption, enabled: Boolean, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .pressable(enabled = enabled, onClick = onClick)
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
