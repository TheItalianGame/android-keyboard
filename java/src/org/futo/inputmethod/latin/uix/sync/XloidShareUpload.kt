package org.futo.inputmethod.latin.uix.sync

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.OpenableColumns
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.futo.inputmethod.latin.R
import org.futo.inputmethod.latin.uix.getSettingBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min

/** One shared file on its way to the relay, with its progress in a notification. */
internal class XloidShareUpload private constructor(
    private val context: Context,
    private val uri: Uri
) {
    sealed interface State {
        /** [total] is null while it is unknown; [finishing] means every byte has been sent. */
        data class Running(val sent: Long, val total: Long?, val finishing: Boolean = false) : State
        object Done : State
        object Cancelled : State
        data class Failed(val message: String) : State
    }

    private val mutableState = MutableStateFlow<State>(State.Running(0L, null))
    val state: StateFlow<State> get() = mutableState

    private val notificationId = NextNotificationId.getAndIncrement()
    private val notifications =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private var lastNotifiedAt = 0L
    private var fileName = "shared-file"
    private var mime = "application/octet-stream"
    private var size: Long? = null

    @Volatile private var cancelled = false
    @Volatile private var connection: HttpURLConnection? = null
    private var job: Job? = null

    private lateinit var shareUrl: String
    private lateinit var relayToken: String

    fun cancel() {
        cancelled = true
        // Blocking network writes only stop when their connection is closed.
        Thread { connection?.disconnect() }.start()
        job?.cancel()
    }

    private fun start() {
        job = UploadScope.launch {
            val wakeLock = (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "xloidflare:share")
            wakeLock.acquire(WakeLockMs)
            val result = try {
                createChannel()
                notifyProgress("Preparing…", 0, indeterminate = true)
                val link = openFile().use { upload(it) }
                withContext(Dispatchers.Main) { copyLink(link) }
                State.Done
            } catch (e: Exception) {
                if (cancelled || e is CancellationException) {
                    State.Cancelled
                } else {
                    Log.w(Tag, "Share failed", e)
                    State.Failed(e.message ?: "unknown error")
                }
            } finally {
                if (wakeLock.isHeld) wakeLock.release()
            }
            finish(result)
        }
    }

    private fun finish(result: State) {
        Active.remove(notificationId)
        mutableState.value = result
        val message = when (result) {
            State.Done -> "Link copied and sent"
            State.Cancelled -> "Upload cancelled"
            is State.Failed -> "Share failed: ${result.message}"
            is State.Running -> return
        }
        if (result == State.Cancelled) {
            notifications.cancel(notificationId)
        } else {
            // Success clears itself; a failure stays until it is dismissed.
            show(
                builder(message)
                    .setAutoCancel(true)
                    .setTimeoutAfter(if (result == State.Done) DoneNoticeMs else 0L)
            )
        }
        CoroutineScope(Dispatchers.Main).launch {
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }

    private fun openFile(): InputStream {
        val resolver = context.contentResolver
        mime = resolver.getType(uri) ?: mime
        var name: String? = null
        resolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIndex >= 0) name = cursor.getString(nameIndex)
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (sizeIndex >= 0) size = cursor.getLong(sizeIndex).takeIf { it > 0L }
            }
        }
        fileName = name?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: fileName
        return resolver.openInputStream(uri) ?: throw IllegalArgumentException("could not open file")
    }

    private suspend fun upload(source: InputStream): String {
        val base = context.getSettingBlocking(XloidClipboardSyncRoomUrl)
            .replace("wss://", "https://")
            .replace("ws://", "http://")
            .trimEnd('/')
        val pairId = URLEncoder.encode(context.getSettingBlocking(XloidClipboardSyncPairId), "UTF-8")
        shareUrl = "$base/$pairId/share"
        relayToken = context.getSettingBlocking(XloidClipboardSyncRelayToken)

        size?.let { return uploadInParts(source, it) }

        // The app that shared the file did not say how large it is, so measure a copy.
        val temp = File.createTempFile("xloid-share-", ".tmp", context.cacheDir)
        try {
            temp.outputStream().use { output ->
                val buffer = ByteArray(BufferBytes)
                var total = 0L
                while (true) {
                    checkCancelled()
                    val read = source.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > MaxFileBytes) throw IllegalArgumentException("file is over 3 GB")
                    output.write(buffer, 0, read)
                }
            }
            if (temp.length() == 0L) throw IllegalArgumentException("empty file")
            return temp.inputStream().use { uploadInParts(it, temp.length()) }
        } finally {
            temp.delete()
        }
    }

    private suspend fun uploadInParts(source: InputStream, total: Long): String {
        if (total > MaxFileBytes) throw IllegalArgumentException("file is over 3 GB")
        report(0L, total)

        val start = postJson(
            "start",
            JSONObject().put("name", fileName).put("mime", mime).put("bytes", total)
        )
        val upload = JSONObject()
            .put("id", start.getString("id"))
            .put("uploadId", start.getString("uploadId"))
            .put("name", start.getString("name"))

        try {
            val parts = JSONArray()
            val buffer = ByteArray(min(PartBytes.toLong(), total).toInt())
            var sent = 0L
            while (sent < total) {
                checkCancelled()
                val length = source.readFully(buffer, min(buffer.size.toLong(), total - sent).toInt())
                if (length == 0) break
                parts.put(putPartWithRetry(upload, parts.length() + 1, buffer, length, sent, total))
                sent += length
            }
            if (sent != total) throw IOException("the file ended early ($sent of $total bytes)")

            report(total, total, finishing = true)
            checkCancelled()
            return postJson(
                "complete",
                JSONObject(upload.toString()).put("mime", mime).put("bytes", total).put("parts", parts)
            ).getString("url")
        } catch (e: Exception) {
            connection = null
            try {
                postJson("abort", upload)
            } catch (_: Exception) {
            }
            throw e
        }
    }

    private suspend fun putPartWithRetry(
        upload: JSONObject, number: Int, bytes: ByteArray, length: Int, sentBefore: Long, total: Long
    ): JSONObject {
        var attempt = 1
        while (true) {
            try {
                return putPart(upload, number, bytes, length, sentBefore, total)
            } catch (e: IOException) {
                checkCancelled()
                if (attempt >= PartAttempts) throw e
                Log.w(Tag, "Part $number failed on attempt $attempt, retrying", e)
                delay(1_500L * attempt)
                attempt++
            }
        }
    }

    private fun putPart(
        upload: JSONObject, number: Int, bytes: ByteArray, length: Int, sentBefore: Long, total: Long
    ): JSONObject {
        val query = listOf("id", "uploadId", "name").joinToString("&") {
            "$it=${URLEncoder.encode(upload.getString(it), "UTF-8")}"
        }
        val http = open("part?$query&partNumber=$number", "PUT", "application/octet-stream", length)
        http.outputStream.use { output ->
            var offset = 0
            while (offset < length) {
                checkCancelled()
                val count = min(BufferBytes, length - offset)
                output.write(bytes, offset, count)
                offset += count
                report(sentBefore + offset, total)
            }
        }
        val response = readResponse(http)
        return JSONObject()
            .put("partNumber", response.getInt("partNumber"))
            .put("etag", response.getString("etag"))
    }

    private fun postJson(command: String, body: JSONObject): JSONObject {
        val bytes = body.toString().toByteArray(Charsets.UTF_8)
        val http = open(command, "POST", "application/json", bytes.size)
        http.outputStream.use { it.write(bytes) }
        return readResponse(http)
    }

    private fun open(command: String, method: String, contentType: String, length: Int): HttpURLConnection {
        val http = URL("$shareUrl/$command").openConnection() as HttpURLConnection
        connection = http
        http.requestMethod = method
        http.doOutput = true
        http.connectTimeout = 15_000
        http.readTimeout = 120_000
        http.setFixedLengthStreamingMode(length)
        http.setRequestProperty("Authorization", "Bearer $relayToken")
        http.setRequestProperty("Content-Type", contentType)
        http.setRequestProperty("X-Device-Id", XloidClipboardSync.getOrCreateDeviceId(context))
        return http
    }

    private fun readResponse(http: HttpURLConnection): JSONObject {
        val code = http.responseCode
        if (code in 200..299) {
            return JSONObject(http.inputStream.bufferedReader().use { it.readText() })
        }
        val error = http.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty().take(200)
        // Server trouble may pass, so it is retried like a network error; a refusal is not.
        if (code >= 500) throw IOException("HTTP $code $error")
        throw IllegalStateException("HTTP $code $error")
    }

    private fun checkCancelled() {
        if (cancelled) throw CancellationException("cancelled")
    }

    private fun report(sent: Long, total: Long, finishing: Boolean = false) {
        mutableState.value = State.Running(sent, total, finishing)

        val now = System.currentTimeMillis()
        if (!finishing && now - lastNotifiedAt < NotifyEveryMs) return
        lastNotifiedAt = now
        notifyProgress(progressText(sent, total, finishing), percent(sent, total), finishing)
    }

    private fun notifyProgress(text: String, percent: Int, indeterminate: Boolean) = show(
        builder(text)
            .setProgress(100, percent, indeterminate)
            .setOngoing(true)
            .addAction(0, "Cancel", XloidClipboardSyncService.cancelShareIntent(context, notificationId))
    )

    private fun builder(text: String) = NotificationCompat.Builder(context, ChannelId)
        .setSmallIcon(R.drawable.ic_xloidflare_notification)
        .setContentTitle(fileName)
        .setContentText(text)
        .setSilent(true)
        .setOnlyAlertOnce(true)

    private fun show(notification: NotificationCompat.Builder) {
        try {
            notifications.notify(notificationId, notification.build())
        } catch (e: RuntimeException) {
            Log.w(Tag, "Could not show upload progress", e)
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        notifications.createNotificationChannel(
            NotificationChannel(ChannelId, "File sharing", NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun copyLink(link: String) {
        XloidClipboardSync.markLocalTextApplied(link)
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Xloidflare synced share link", link))
    }

    companion object {
        private const val Tag = "XloidShareUpload"
        private const val ChannelId = "XLOID_FILE_SHARE"
        private const val MaxFileBytes = 3L * 1024L * 1024L * 1024L
        private const val PartBytes = 16 * 1024 * 1024
        private const val BufferBytes = 64 * 1024
        private const val PartAttempts = 4
        private const val NotifyEveryMs = 700L
        private const val DoneNoticeMs = 10_000L
        private val Active = ConcurrentHashMap<Int, XloidShareUpload>()
        private const val WakeLockMs = 2L * 60L * 60L * 1000L
        private val NextNotificationId = AtomicInteger(48200)
        private val UploadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        fun begin(context: Context, uri: Uri): XloidShareUpload =
            XloidShareUpload(context.applicationContext, uri).also {
                Active[it.notificationId] = it
                it.start()
            }

        fun cancel(uploadId: Int) {
            Active[uploadId]?.cancel()
        }

        fun percent(sent: Long, total: Long?): Int =
            if (total == null || total <= 0L) 0 else (sent * 100L / total).toInt().coerceIn(0, 100)

        fun progressText(sent: Long, total: Long?, finishing: Boolean): String = when {
            finishing -> "Finishing…"
            total == null -> "Preparing…"
            else -> "${percent(sent, total)}%  ·  ${megabytes(sent)} of ${megabytes(total)} MB"
        }

        private fun megabytes(bytes: Long): String =
            String.format(java.util.Locale.getDefault(), "%.1f", bytes / (1024.0 * 1024.0))

        internal fun InputStream.readFully(buffer: ByteArray, length: Int): Int {
            var offset = 0
            while (offset < length) {
                val read = read(buffer, offset, length - offset)
                if (read < 0) break
                offset += read
            }
            return offset
        }
    }
}
