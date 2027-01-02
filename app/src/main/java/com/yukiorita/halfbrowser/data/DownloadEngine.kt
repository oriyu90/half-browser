package com.yukiorita.halfbrowser.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import java.util.Base64
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import com.yukiorita.halfbrowser.R
import com.yukiorita.halfbrowser.core.DownloadRecord
import com.yukiorita.halfbrowser.core.DownloadRules
import com.yukiorita.halfbrowser.core.DownloadStatus
import com.yukiorita.halfbrowser.core.SiteContent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.HttpsURLConnection

/**
 * In-app download engine (ADR-0024).
 *
 * Replaces the old `DownloadManager` hand-off, which could not send the
 * WebView's cookies/User-Agent, could not honour this app's certificate pins
 * (self-signed sites — the app's main use case), and refused `blob:`/`data:`
 * URLs entirely. Everything here is ordinary streaming on `Dispatchers.IO`
 * with redirect/Range/Basic-auth handling, written to the public Downloads
 * collection via MediaStore (API 29+) or the app's external files dir below.
 */
class DownloadEngine(
    private val context: Context,
    private val store: DownloadStore,
    private val trust: TrustRepository,
    private val credentials: CredentialStore,
    private val userAgentProvider: () -> String,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<String, Job>()
    private val cancelled = ConcurrentHashMap.newKeySet<String>()
    private val connections = ConcurrentHashMap<String, HttpURLConnection>()
    private val activeBlobUrls = ConcurrentHashMap.newKeySet<String>()

    // ------------------------------------------------------------------ API

    fun enqueueHttp(
        url: String,
        refererUrl: String,
        fileName: String,
        mimeType: String?,
    ): DownloadRecord {
        val host = runCatching { URL(url).host }.getOrDefault("").lowercase()
        val record = DownloadRecord(
            id = UUID.randomUUID().toString(),
            fileName = DownloadRules.sanitizeFileName(fileName),
            mimeType = mimeType?.substringBefore(';')?.trim()?.ifBlank { null }
                ?: DownloadRules.mimeForExtension(fileName)
                ?: "application/octet-stream",
            sourceHost = host,
            sourceUrl = url,
            refererUrl = refererUrl,
            createdAt = System.currentTimeMillis(),
            updatedAt = System.currentTimeMillis(),
        )
        store.upsert(record)
        startHttp(record, resume = false)
        return record
    }

    fun enqueueInlineBytes(
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
        sourceHost: String,
    ): DownloadRecord {
        val record = DownloadRecord(
            id = UUID.randomUUID().toString(),
            fileName = DownloadRules.sanitizeFileName(fileName),
            mimeType = mimeType.ifBlank { "application/octet-stream" },
            sourceHost = sourceHost,
            totalBytes = bytes.size.toLong(),
            createdAt = System.currentTimeMillis(),
            updatedAt = System.currentTimeMillis(),
        )
        store.upsert(record)
        jobs[record.id] = scope.launch {
            var sink: DownloadSink? = null
            try {
                store.update(record.id, status = DownloadStatus.RUNNING)
                sink = openSink(record.fileName, record.mimeType, existingUri = "")
                store.update(record.id, savedUri = sink.uriString, fileName = sink.displayName)
                sink.openStream(append = false).use { out -> out.write(bytes) }
                sink.finish()
                store.update(
                    record.id,
                    status = DownloadStatus.COMPLETED,
                    downloadedBytes = bytes.size.toLong(),
                    errorReason = "",
                )
                notifyFinished(record.copy(fileName = sink.displayName, status = DownloadStatus.COMPLETED, savedUri = sink.uriString))
            } catch (throwable: Throwable) {
                if (isCancelled(record.id, throwable)) {
                    sink?.discard()
                    store.update(record.id, status = DownloadStatus.CANCELLED, errorReason = "cancelled")
                } else {
                    sink?.discard()
                    store.update(record.id, status = DownloadStatus.FAILED, errorReason = "io")
                }
            } finally {
                jobs.remove(record.id)
                cancelled.remove(record.id)
            }
        }
        return record
    }

    /**
     * Downloads a `blob:` URL by pulling the bytes out of the page in chunks
     * through a temporary JavaScript bridge. The bridge is removed as soon as
     * the download ends and rejects anything without this download's token.
     */
    fun enqueueBlob(
        webView: WebView,
        blobUrl: String,
        fileName: String,
        mimeType: String?,
        sourceHost: String,
    ): DownloadRecord {
        val record = DownloadRecord(
            id = UUID.randomUUID().toString(),
            fileName = DownloadRules.sanitizeFileName(fileName),
            mimeType = mimeType?.substringBefore(';')?.trim()?.ifBlank { null }
                ?: DownloadRules.mimeForExtension(fileName)
                ?: "application/octet-stream",
            sourceHost = sourceHost,
            createdAt = System.currentTimeMillis(),
            updatedAt = System.currentTimeMillis(),
        )
        store.upsert(record)
        // The same blob click can reach the listener twice; don't download twice.
        if (!activeBlobUrls.add(blobUrl)) {
            store.update(record.id, status = DownloadStatus.CANCELLED, errorReason = "duplicate")
            return record
        }
        jobs[record.id] = scope.launch {
            val events = Channel<BlobEvent>(capacity = 64)
            val token = UUID.randomUUID().toString()
            BlobBridgeRegistry.register(token, events)
            var sink: DownloadSink? = null
            var written = 0L
            var lastProgressMs = 0L
            try {
                store.update(record.id, status = DownloadStatus.RUNNING)
                sink = openSink(record.fileName, record.mimeType, existingUri = "")
                store.update(record.id, savedUri = sink.uriString, fileName = sink.displayName)
                sink.openStream(append = false).use { out ->
                    withContext(Dispatchers.Main) {
                        runCatching {
                            webView.evaluateJavascript(blobScript(token, blobUrl), null)
                        }
                    }
                    for (event in events) {
                        if (isCancelled(record.id, null)) {
                            throw DownloadCancelled()
                        }
                        when (event) {
                            is BlobEvent.Chunk -> {
                                out.write(event.bytes)
                                written += event.bytes.size
                                val now = System.currentTimeMillis()
                                if (now - lastProgressMs > 200) {
                                    lastProgressMs = now
                                    store.updateProgress(record.id, written, event.totalBytes)
                                }
                                if (written > DownloadRules.MAX_INLINE_BYTES) {
                                    throw DownloadFailed("too_large")
                                }
                            }
                            is BlobEvent.Done -> {
                                store.updateProgress(record.id, written, event.totalBytes)
                                if (event.mimeType.isNotBlank()) {
                                    store.update(record.id, mimeType = event.mimeType)
                                }
                                break
                            }
                            is BlobEvent.Error -> throw DownloadFailed("blob:${event.reason.take(80)}")
                        }
                    }
                }
                sink.finish()
                store.update(
                    record.id,
                    status = DownloadStatus.COMPLETED,
                    downloadedBytes = written,
                    errorReason = "",
                )
                notifyFinished(record.copy(fileName = sink.displayName, status = DownloadStatus.COMPLETED, savedUri = sink.uriString))
            } catch (throwable: Throwable) {
                val gone = sink ?: store.find(record.id)?.let { openSinkOrNull(it) }
                if (isCancelled(record.id, throwable)) {
                    gone?.discard()
                    store.update(record.id, status = DownloadStatus.CANCELLED, errorReason = "cancelled")
                } else {
                    gone?.discard()
                    store.update(
                        record.id,
                        status = DownloadStatus.FAILED,
                        errorReason = (throwable as? DownloadFailed)?.reason ?: "blob",
                    )
                }
            } finally {
                activeBlobUrls.remove(blobUrl)
                BlobBridgeRegistry.unregister(token)
                jobs.remove(record.id)
                cancelled.remove(record.id)
            }
        }
        return record
    }

    fun cancel(id: String) {
        cancelled.add(id)
        connections.remove(id)?.let { runCatching { it.disconnect() } }
        jobs[id]?.cancel()
        // If the job already finished but the row is still active, settle it.
        val current = store.find(id)
        if (current != null && current.isActive && jobs[id] == null) {
            store.update(id, status = DownloadStatus.CANCELLED, errorReason = "cancelled")
            cancelNotification(id)
        }
    }

    fun retry(id: String) {
        val current = store.find(id) ?: return
        if (current.isActive) return
        store.update(id, status = DownloadStatus.QUEUED, errorReason = "")
        if (DownloadRules.isWebUrl(current.sourceUrl)) {
            startHttp(current, resume = true)
        } else {
            store.update(id, status = DownloadStatus.FAILED, errorReason = "no_source")
        }
    }

    fun deleteRecord(id: String, deleteFile: Boolean) {
        cancel(id)
        val current = store.find(id)
        if (deleteFile && current != null && current.savedUri.isNotBlank()) {
            deleteSaved(current.savedUri)
        }
        store.remove(id)
        cancelNotification(id)
    }

    fun clearFinished() {
        store.snapshot().filter { !it.isActive }.forEach { cancelNotification(it.id) }
        store.clearFinished()
    }

    // ------------------------------------------------------------- HTTP core

    private fun startHttp(record: DownloadRecord, resume: Boolean) {
        jobs[record.id] = scope.launch {
            var sink: DownloadSink? = null
            var connection: HttpURLConnection? = null
            try {
                store.update(record.id, status = DownloadStatus.RUNNING, errorReason = "")
                val resumeFrom = if (resume) record.downloadedBytes.coerceAtLeast(0) else 0L
                sink = openSink(record.fileName, record.mimeType, existingUri = if (resume) record.savedUri else "")
                var downloaded = if (resume && sink.canAppend) resumeFrom else 0L
                store.update(record.id, savedUri = sink.uriString, fileName = sink.displayName)

                val outcome = openResponse(
                    id = record.id,
                    startUrl = record.sourceUrl,
                    referer = record.refererUrl,
                    resumeFrom = downloaded,
                ) { opened -> connection = opened }
                val conn = outcome.connection
                connection = conn
                connections[record.id] = conn

                val total = outcome.totalBytes
                if (outcome.mimeType.isNotBlank()) {
                    store.update(record.id, mimeType = outcome.mimeType)
                }
                val append = outcome.append && downloaded > 0
                if (!append) downloaded = 0L

                var lastProgressMs = 0L
                conn.inputStream.use { input ->
                    sink.openStream(append = append).use { out ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            if (isCancelled(record.id, null)) throw DownloadCancelled()
                            val read = input.read(buffer)
                            if (read < 0) break
                            out.write(buffer, 0, read)
                            downloaded += read
                            val now = System.currentTimeMillis()
                            if (now - lastProgressMs > 200) {
                                lastProgressMs = now
                                store.updateProgress(record.id, downloaded, total)
                                notifyProgress(record.id, sink.displayName, downloaded, total)
                            }
                        }
                        out.flush()
                    }
                }
                sink.finish()
                store.update(
                    record.id,
                    status = DownloadStatus.COMPLETED,
                    downloadedBytes = downloaded,
                    totalBytes = total,
                    errorReason = "",
                )
                notifyFinished(
                    record.copy(
                        fileName = sink.displayName,
                        status = DownloadStatus.COMPLETED,
                        savedUri = sink.uriString,
                        downloadedBytes = downloaded,
                        totalBytes = total,
                    ),
                )
            } catch (throwable: Throwable) {
                if (isCancelled(record.id, throwable)) {
                    store.update(record.id, status = DownloadStatus.CANCELLED, errorReason = "cancelled")
                    cancelNotification(record.id)
                } else {
                    store.update(
                        record.id,
                        status = DownloadStatus.FAILED,
                        errorReason = failureReason(throwable),
                    )
                    // Keep a partial file only when resuming is possible;
                    // a zero-byte failure would leave an orphan pending entry.
                    if ((store.find(record.id)?.downloadedBytes ?: 0L) <= 0L) {
                        sink?.discard()
                        store.update(record.id, savedUri = "")
                    }
                    notifyFailed(record, failureReason(throwable))
                }
            } finally {
                runCatching { connection?.disconnect() }
                connections.remove(record.id)
                jobs.remove(record.id)
                cancelled.remove(record.id)
            }
        }
    }

    private class ResponseOutcome(
        val connection: HttpURLConnection,
        val append: Boolean,
        val totalBytes: Long,
        val mimeType: String,
    )

    private fun openResponse(
        id: String,
        startUrl: String,
        referer: String,
        resumeFrom: Long,
        onOpened: (HttpURLConnection) -> Unit,
    ): ResponseOutcome {
        var currentUrl = startUrl
        var authHeader: String? = null
        var authTried = false
        var rangeFrom = resumeFrom
        var redirects = 0
        while (true) {
            if (cancelled.contains(id)) throw DownloadCancelled()
            val url = URL(currentUrl)
            val scheme = url.protocol.lowercase()
            val port = if (url.port > 0) url.port else if (scheme == "https") 443 else 80
            val connection = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                requestMethod = "GET"
                setRequestProperty("User-Agent", userAgentProvider())
                setRequestProperty("Accept", "*/*")
                if (referer.isNotBlank()) setRequestProperty("Referer", referer)
                cookieFor(currentUrl)?.let { setRequestProperty("Cookie", it) }
                if (rangeFrom > 0) setRequestProperty("Range", "bytes=$rangeFrom-")
                authHeader?.let { setRequestProperty("Authorization", it) }
                if (this is HttpsURLConnection) {
                    val pin = runCatching { trust.find(url.host, port) }.getOrNull()
                    PinnedSsl.applyTo(this, pin)
                }
            }
            onOpened(connection)
            val code = connection.responseCode
            when (code) {
                301, 302, 303, 307, 308 -> {
                    val location = connection.getHeaderField("Location")
                    runCatching { connection.disconnect() }
                    if (location.isNullOrBlank() || redirects >= MAX_REDIRECTS) {
                        throw DownloadFailed("http_$code")
                    }
                    redirects++
                    val next = runCatching { URL(url, location).toString() }
                        .getOrNull() ?: throw DownloadFailed("http_$code")
                    // Never carry credentials to a different host.
                    val nextHost = runCatching { URL(next).host }.getOrDefault("")
                    if (!nextHost.equals(url.host, ignoreCase = true)) {
                        authHeader = null
                        authTried = false
                    }
                    currentUrl = next
                    continue
                }
                401, 407 -> {
                    val authenticate = connection.getHeaderField("WWW-Authenticate")
                    runCatching { connection.disconnect() }
                    if (authTried || scheme != "https") throw DownloadFailed("http_$code")
                    val realm = SiteContent.basicRealm(authenticate)
                    val credential = credentials.find(scheme, url.host, port, realm)
                        ?: credentials.findFirstForHost(url.host, port)
                        ?: SessionAuthCache.find(scheme, url.host, port, realm)
                        ?: throw DownloadFailed("http_$code")
                    val token = Base64.getEncoder().encodeToString(
                        "${credential.username}:${credential.password}".toByteArray(Charsets.UTF_8),
                    )
                    authHeader = "Basic $token"
                    authTried = true
                    continue
                }
                206 -> {
                    val total = parseTotalFromContentRange(
                        connection.getHeaderField("Content-Range"),
                    ) ?: (resumeFrom + connection.contentLengthLong.coerceAtLeast(0))
                    return ResponseOutcome(
                        connection = connection,
                        append = rangeFrom > 0,
                        totalBytes = if (total > 0) total else -1,
                        mimeType = connection.contentType?.substringBefore(';')?.trim().orEmpty(),
                    )
                }
                in 200..299 -> {
                    // Server ignored Range: restart from the beginning.
                    rangeFrom = 0
                    val length = connection.contentLengthLong
                    return ResponseOutcome(
                        connection = connection,
                        append = false,
                        totalBytes = if (length > 0) length else -1,
                        mimeType = connection.contentType?.substringBefore(';')?.trim().orEmpty(),
                    )
                }
                else -> {
                    runCatching { connection.disconnect() }
                    throw DownloadFailed("http_$code")
                }
            }
        }
    }

    private fun parseTotalFromContentRange(value: String?): Long? {
        if (value.isNullOrBlank()) return null
        val total = value.substringAfterLast('/').trim()
        return total.toLongOrNull()?.takeIf { it > 0 }
    }

    private fun failureReason(throwable: Throwable): String = when (throwable) {
        is DownloadCancelled -> "cancelled"
        is DownloadFailed -> throwable.reason
        is java.io.IOException -> "network"
        else -> "error"
    }

    private fun isCancelled(id: String, throwable: Throwable?): Boolean {
        if (throwable is DownloadCancelled) return true
        if (cancelled.contains(id)) return true
        return throwable is kotlinx.coroutines.CancellationException
    }

    // --------------------------------------------------------------- Sinks

    private fun openSink(displayName: String, mimeType: String, existingUri: String): DownloadSink {
        if (existingUri.isNotBlank()) {
            val existing = sinkForUri(existingUri, displayName, mimeType)
            if (existing != null && existing.canAppend) return existing
        }
        val unique = uniqueFileName(displayName)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStoreSink(appContext, unique, mimeType)
        } else {
            FileSink(appContext, unique)
        }.also { it.ensureCreated() }
    }

    private fun openSinkOrNull(record: DownloadRecord): DownloadSink? =
        runCatching { openSink(record.fileName, record.mimeType, record.savedUri) }.getOrNull()

    private fun sinkForUri(uri: String, displayName: String, mimeType: String): DownloadSink? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && uri.startsWith("content://")) {
            return MediaStoreSink(appContext, displayName, mimeType, existingUri = Uri.parse(uri))
        }
        if (uri.startsWith("file://")) {
            val file = runCatching { File(Uri.parse(uri).path.orEmpty()) }.getOrNull()
            if (file != null) return FileSink(appContext, file)
        }
        return null
    }

    private fun uniqueFileName(name: String): String {
        val taken = store.existingFileNames().toMutableSet()
        taken.addAll(diskFileNames())
        if (name !in taken) return name
        return DownloadRules.resolveCollision(name, taken)
    }

    private fun diskFileNames(): Set<String> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return mediaStoreFileNames()
        }
        val names = mutableSetOf<String>()
        runCatching {
            downloadDir()?.listFiles()?.forEach { names.add(it.name) }
        }
        return names
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun mediaStoreFileNames(): Set<String> {
        val names = mutableSetOf<String>()
        runCatching {
            val uri = MediaStore.Downloads.EXTERNAL_CONTENT_URI
            val projection = arrayOf(MediaStore.MediaColumns.DISPLAY_NAME)
            appContext.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                val index = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    if (index >= 0) cursor.getString(index)?.let { names.add(it) }
                }
            }
        }
        return names
    }

    private fun downloadDir(): File? {
        val dir = appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
        return dir?.apply { runCatching { mkdirs() } }
    }

    private fun deleteSaved(uriString: String) {
        runCatching {
            val uri = Uri.parse(uriString)
            if (uri.scheme == "content") {
                appContext.contentResolver.delete(uri, null, null)
            } else if (uri.scheme == "file") {
                uri.path?.let { File(it).delete() }
            }
        }
    }

    private fun cookieFor(url: String): String? {
        // CookieManager is happiest on the main thread; wait briefly for it.
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
        }
        val latch = java.util.concurrent.CountDownLatch(1)
        var value: String? = null
        Handler(Looper.getMainLooper()).post {
            value = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
            latch.countDown()
        }
        runCatching { latch.await(1, java.util.concurrent.TimeUnit.SECONDS) }
        return value
    }

    // ---------------------------------------------------------- Notifications

    private fun ensureChannel() {
        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            appContext.getString(R.string.downloads_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        )
        manager.createNotificationChannel(channel)
    }

    private fun notificationId(id: String): Int = (id.hashCode() and 0x7fffffff) % 90000 + 10000

    private fun notifyProgress(id: String, fileName: String, downloaded: Long, total: Long) {
        ensureChannel()
        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return
        val builder = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_halfbrowser)
            .setContentTitle(fileName)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
        if (total > 0) {
            val percent = (downloaded * 100 / total).toInt().coerceIn(0, 100)
            builder.setProgress(100, percent, false)
                .setContentText(appContext.getString(R.string.downloads_notif_downloading, percent))
        } else {
            builder.setProgress(0, 0, true)
        }
        builder.addAction(
            android.R.drawable.ic_menu_close_clear_cancel,
            appContext.getString(R.string.action_cancel),
            cancelPendingIntent(id),
        )
        runCatching { manager.notify(notificationId(id), builder.build()) }
    }

    private fun notifyFinished(record: DownloadRecord) {
        ensureChannel()
        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return
        val builder = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_halfbrowser)
            .setContentTitle(record.fileName)
            .setContentText(appContext.getString(R.string.downloads_notif_completed))
            .setAutoCancel(true)
            .setSilent(true)
        openIntentFor(record)?.let { intent ->
            val pending = PendingIntent.getActivity(
                appContext, notificationId(record.id), intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.setContentIntent(pending)
        }
        runCatching { manager.notify(notificationId(record.id), builder.build()) }
    }

    private fun notifyFailed(record: DownloadRecord, @Suppress("UNUSED_PARAMETER") reason: String) {
        ensureChannel()
        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return
        val builder = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_halfbrowser)
            .setContentTitle(record.fileName)
            .setContentText(appContext.getString(R.string.downloads_notif_failed))
            .setAutoCancel(true)
            .setSilent(true)
        val retryIntent = Intent(ACTION_OPEN_DOWNLOADS).apply {
            setClassName(appContext, "com.yukiorita.halfbrowser.MainActivity")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val pending = PendingIntent.getActivity(
            appContext, notificationId(record.id) + 1, retryIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        builder.setContentIntent(pending)
        runCatching { manager.notify(notificationId(record.id), builder.build()) }
    }

    private fun cancelPendingIntent(id: String): PendingIntent {
        val intent = Intent(ACTION_CANCEL).apply {
            setClassName(appContext, "com.yukiorita.halfbrowser.data.DownloadActionReceiver")
            putExtra(EXTRA_ID, id)
        }
        return PendingIntent.getBroadcast(
            appContext, notificationId(id), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun cancelNotification(id: String) {
        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return
        runCatching { manager.cancel(notificationId(id)) }
    }

    private fun openIntentFor(record: DownloadRecord): Intent? {
        if (record.savedUri.isBlank()) return null
        return runCatching {
            val uri = Uri.parse(record.savedUri)
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, record.mimeType)
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
        }.getOrNull()
    }

    companion object {
        const val ACTION_CANCEL = "com.yukiorita.halfbrowser.DOWNLOAD_CANCEL"
        const val ACTION_OPEN_DOWNLOADS = "com.yukiorita.halfbrowser.OPEN_DOWNLOADS"
        const val EXTRA_ID = "download_id"
        private const val CHANNEL_ID = "downloads"
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 60_000
        private const val MAX_REDIRECTS = 6

        fun openIntent(context: Context, record: DownloadRecord): Intent? {
            if (record.savedUri.isBlank()) return null
            val uri = Uri.parse(record.savedUri)
            val grantUri = if (uri.scheme == "file") {
                runCatching {
                    FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        File(uri.path.orEmpty()),
                    )
                }.getOrNull() ?: uri
            } else {
                uri
            }
            return Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(grantUri, record.mimeType)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }

        fun shareIntent(context: Context, record: DownloadRecord): Intent? {
            if (record.savedUri.isBlank()) return null
            val uri = Uri.parse(record.savedUri)
            val grantUri = if (uri.scheme == "file") {
                runCatching {
                    FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        File(uri.path.orEmpty()),
                    )
                }.getOrNull() ?: return null
            } else {
                uri
            }
            return Intent(Intent.ACTION_SEND).apply {
                type = record.mimeType
                putExtra(Intent.EXTRA_STREAM, grantUri)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }

    // ------------------------------------------------------------- Blob path

    internal sealed interface BlobEvent {
        data class Chunk(val bytes: ByteArray, val totalBytes: Long) : BlobEvent
        data class Done(val totalBytes: Long, val mimeType: String) : BlobEvent
        data class Error(val reason: String) : BlobEvent
    }

    /**
     * Routes JavaScript bridge callbacks to the in-flight blob download that
     * owns the token. The bridge object itself is registered once when the
     * WebView is created (registering it at download time races the
     * browser-process injection — the JS would run before the interface
     * becomes visible in the page).
     */
    internal object BlobBridgeRegistry {
        private val handlers = ConcurrentHashMap<String, Channel<BlobEvent>>()

        fun register(token: String, events: Channel<BlobEvent>) {
            handlers[token] = events
        }

        fun unregister(token: String) {
            handlers.remove(token)
        }

        @JavascriptInterface
        fun chunk(token: String, base64: String, totalBytes: Long, offset: Long) {
            val bytes = runCatching {
                Base64.getMimeDecoder().decode(base64)
            }.getOrDefault(ByteArray(0))
            handlers[token]?.trySend(BlobEvent.Chunk(bytes, totalBytes))
        }

        @JavascriptInterface
        fun done(token: String, totalBytes: Long, mimeType: String) {
            handlers[token]?.trySend(BlobEvent.Done(totalBytes, mimeType))
        }

        @JavascriptInterface
        fun error(token: String, reason: String) {
            handlers[token]?.trySend(BlobEvent.Error(reason))
        }
    }

    private fun blobScript(token: String, blobUrl: String): String {
        val urlJson = JSONObject.quote(blobUrl)
        val tokenJson = JSONObject.quote(token)
        val chunkSize = DownloadRules.BLOB_CHUNK_BYTES
        return """
        (function(){
          var B = window.__HBDownload;
          if(!B){ return; }
          var TOK = $tokenJson;
          var send = function(blob, off){
            var slice = blob.slice(off, off + $chunkSize);
            var reader = new FileReader();
            reader.onload = function(){
              var result = String(reader.result || '');
              var comma = result.indexOf(',');
              var data = comma >= 0 ? result.slice(comma + 1) : result;
              B.chunk(TOK, data, blob.size, off);
              var next = off + slice.size;
              if (next < blob.size) { send(blob, next); }
              else { B.done(TOK, blob.size, blob.type || ''); }
            };
            reader.onerror = function(){ B.error(TOK, 'read'); };
            reader.readAsDataURL(slice);
          };
          fetch($urlJson).then(function(r){ return r.blob(); }).then(function(b){ 
            if (b.size === 0) { B.done(TOK, 0, b.type || ''); }
            else { send(b, 0); }
          }).catch(function(e){ B.error(TOK, String(e)); });
        })();
        """.trimIndent()
    }

    private class DownloadCancelled : Exception("cancelled")
    private class DownloadFailed(val reason: String) : Exception(reason)
}

/** A writable download target (MediaStore entry or plain file). */
internal interface DownloadSink {
    val displayName: String
    val uriString: String
    val canAppend: Boolean

    fun ensureCreated()
    fun openStream(append: Boolean): OutputStream
    fun finish()
    fun discard()
}

@RequiresApi(Build.VERSION_CODES.Q)
private class MediaStoreSink(
    private val context: Context,
    override val displayName: String,
    private val mimeType: String,
    private val existingUri: Uri? = null,
) : DownloadSink {

    private var uri: Uri? = existingUri

    override val uriString: String get() = uri?.toString().orEmpty()
    override val canAppend: Boolean get() = uri != null

    override fun ensureCreated() {
        if (uri != null) return
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("mediastore insert failed")
    }

    override fun openStream(append: Boolean): OutputStream {
        val target = uri ?: throw IOException("no mediastore uri")
        val mode = if (append) "wa" else "wt"
        return context.contentResolver.openOutputStream(target, mode)
            ?: throw IOException("cannot open mediastore entry")
    }

    override fun finish() {
        val target = uri ?: return
        val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        runCatching { context.contentResolver.update(target, values, null, null) }
    }

    override fun discard() {
        val target = uri ?: return
        runCatching { context.contentResolver.delete(target, null, null) }
        uri = null
    }
}

private class FileSink(
    private val context: Context,
    private val file: File,
) : DownloadSink {

    constructor(context: Context, displayName: String) : this(
        context,
        File(
            (context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                ?: context.filesDir).apply { mkdirs() },
            displayName,
        ),
    )

    // For an existing file we keep its real name instead of the requested one.
    override val displayName: String get() = file.name
    override val uriString: String get() = Uri.fromFile(file).toString()
    override val canAppend: Boolean get() = file.exists()

    override fun ensureCreated() {
        file.parentFile?.mkdirs()
        if (!file.exists()) file.createNewFile()
    }

    override fun openStream(append: Boolean): OutputStream =
        FileOutputStream(file, append)

    override fun finish() = Unit

    override fun discard() {
        runCatching { file.delete() }
    }
}
