/*
 * VNC session management for Half-Browser (GPL-3.0; see LICENSE).
 * Behaviour follows RFC 6143 and the bVNC/TigerVNC lineage.
 */
package com.yukiorita.halfbrowser.vnc

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import com.yukiorita.halfbrowser.core.VncProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

enum class VncConnectionState {
    CONNECTING,
    TLS_PROMPT,
    CONNECTED,
    RECONNECTING,
    DISCONNECTED,
    ERROR,
}

data class VncUiState(
    val state: VncConnectionState = VncConnectionState.CONNECTING,
    val errorMessage: String? = null,
    val serverName: String = "",
    val desktopWidth: Int = 0,
    val desktopHeight: Int = 0,
    val securityLabel: String = "",
    /** Bumped after every decoded framebuffer batch; UI redraws on change. */
    val frameVersion: Int = 0,
    val tlsFingerprint: String = "",
    val tlsSubject: String = "",
    val reconnectAttempt: Int = 0,
)

/** Bitmap-backed [Framebuffer]; safe to decode on IO while the UI draws. */
class BitmapFramebuffer(initialWidth: Int, initialHeight: Int) : Framebuffer {
    @Volatile
    var bitmap: Bitmap = Bitmap.createBitmap(
        initialWidth.coerceAtLeast(1), initialHeight.coerceAtLeast(1), Bitmap.Config.ARGB_8888,
    )
        private set

    private val paint = Paint().apply { style = Paint.Style.FILL }
    private val canvasLock = Any()

    override val width: Int get() = bitmap.width
    override val height: Int get() = bitmap.height

    fun resize(w: Int, h: Int) {
        val cw = w.coerceIn(1, 16384)
        val ch = h.coerceIn(1, 16384)
        val next = Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888)
        // Preserve the overlapping region so a resize does not flash black.
        synchronized(canvasLock) {
            val old = bitmap
            val copyW = minOf(old.width, cw)
            val copyH = minOf(old.height, ch)
            if (copyW > 0 && copyH > 0) {
                val canvas = Canvas(next)
                canvas.drawBitmap(old, Rect(0, 0, copyW, copyH), Rect(0, 0, copyW, copyH), null)
            }
            bitmap = next
        }
    }

    override fun fillRect(x: Int, y: Int, w: Int, h: Int, argb: Int) {
        if (w <= 0 || h <= 0) return
        val bx = x.coerceIn(0, width)
        val by = y.coerceIn(0, height)
        val bw = minOf(w, width - bx)
        val bh = minOf(h, height - by)
        if (bw <= 0 || bh <= 0) return
        paint.color = argb
        synchronized(canvasLock) {
            Canvas(bitmap).drawRect(bx.toFloat(), by.toFloat(), (bx + bw).toFloat(), (by + bh).toFloat(), paint)
        }
    }

    override fun putRow(x: Int, y: Int, w: Int, pixels: IntArray) {
        if (x < 0 || y < 0 || y >= height || x >= width || w <= 0) return
        val count = minOf(w, width - x, pixels.size)
        synchronized(canvasLock) {
            bitmap.setPixels(pixels, 0, count, x, y, count, 1)
        }
    }

    override fun putBlock(x: Int, y: Int, w: Int, h: Int, pixels: IntArray) {
        if (w <= 0 || h <= 0 || pixels.size < w * h) return
        val bx = x.coerceIn(0, width)
        val by = y.coerceIn(0, height)
        val bw = minOf(w, width - bx)
        val bh = minOf(h, height - by)
        if (bw <= 0 || bh <= 0) return
        synchronized(canvasLock) {
            if (bw == w) {
                bitmap.setPixels(pixels, 0, w, bx, by, bw, bh)
            } else {
                for (row in 0 until bh) {
                    bitmap.setPixels(pixels, row * w, bw, bx, by + row, bw, 1)
                }
            }
        }
    }

    override fun copyRect(sx: Int, sy: Int, x: Int, y: Int, w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        val bw = minOf(w, width - x.coerceAtLeast(0), width - sx.coerceAtLeast(0))
        val bh = minOf(h, height - y.coerceAtLeast(0), height - sy.coerceAtLeast(0))
        if (bw <= 0 || bh <= 0) return
        synchronized(canvasLock) {
            val snapshot = Bitmap.createBitmap(bitmap, sx, sy, bw, bh)
            try {
                val canvas = Canvas(bitmap)
                canvas.drawBitmap(snapshot, x.toFloat(), y.toFloat(), null)
            } finally {
                snapshot.recycle()
            }
        }
    }
}

/**
 * Owns one VNC connection: connect/authenticate, the framebuffer read loop,
 * reconnect with backoff, and input senders used by the touch/keyboard UI.
 */
class VncSession(
    private val profile: VncProfile,
    /** Invoked (on IO) when the user accepts a self-signed TLS certificate. */
    private val onTlsCertificateAccepted: (fingerprintSha256: String) -> Unit = {},
    /** Server clipboard text received (handled by the UI layer). */
    private val onServerCutText: (String) -> Unit = {},
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var connection: RfbConnection? = null

    private val _uiState = MutableStateFlow(VncUiState())
    val uiState: StateFlow<VncUiState> = _uiState.asStateFlow()

    private val _framebuffer = MutableStateFlow<BitmapFramebuffer?>(null)
    val framebuffer: StateFlow<BitmapFramebuffer?> = _framebuffer.asStateFlow()

    private var tlsAnswer: CompletableFuture<Boolean>? = null
    @Volatile
    private var userClosed = false

    fun start() {
        if (job?.isActive == true) return
        userClosed = false
        ensureSendLoop()
        job = scope.launch { connectLoop() }
    }

    fun disconnect() {
        userClosed = true
        tlsAnswer?.complete(false)
        job?.cancel()
        sendJob?.cancel()
        sendJob = null
        closeConnection()
        _uiState.value = _uiState.value.copy(
            state = VncConnectionState.DISCONNECTED,
            errorMessage = null,
        )
    }

    /** Answer a TLS prompt shown by the UI. */
    fun answerTlsPrompt(trusted: Boolean) {
        tlsAnswer?.complete(trusted)
    }

    // Socket writes must never run on the main thread (NetworkOnMainThread):
    // input is queued FIFO and flushed by one IO coroutine, which also keeps
    // pointer/key ordering intact.
    private val sendQueue = kotlinx.coroutines.channels.Channel<() -> Unit>(
        kotlinx.coroutines.channels.Channel.UNLIMITED,
    )

    private var sendJob: Job? = null

    private fun ensureSendLoop() {
        if (sendJob?.isActive == true) return
        sendJob = scope.launch {
            for (op in sendQueue) {
                runCatching(op)
            }
        }
    }

    fun sendPointer(x: Int, y: Int, buttonMask: Int) {
        sendQueue.trySend { connection?.sendPointer(x, y, buttonMask) }
    }

    fun sendKey(keysym: Int, down: Boolean) {
        sendQueue.trySend { connection?.sendKey(keysym, down) }
    }

    /** Sends a keysym as a full press (down+up) for on-screen keys. */
    fun tapKey(keysym: Int) {
        sendKey(keysym, true)
        sendKey(keysym, false)
    }

    fun sendText(text: String) {
        for (ch in text) {
            val keysym = com.yukiorita.halfbrowser.core.VncKeys.keysymForChar(ch) ?: continue
            tapKey(keysym)
        }
    }

    fun sendCutText(text: String) {
        sendQueue.trySend { connection?.sendCutText(text) }
    }

    fun requestDesktopSize(width: Int, height: Int) {
        sendQueue.trySend { connection?.sendDesktopSizeRequest(width, height) }
    }

    private suspend fun connectLoop() {
        var attempt = 0
        val maxAttempts = if (profile.input.autoReconnect) MAX_RECONNECTS else 0
        while (!userClosed) {
            try {
                _uiState.value = _uiState.value.copy(
                    state = if (attempt == 0) {
                        VncConnectionState.CONNECTING
                    } else {
                        VncConnectionState.RECONNECTING
                    },
                    reconnectAttempt = attempt,
                    errorMessage = null,
                )
                val conn = RfbConnection(
                    profile = profile,
                    tlsTrustDecider = { fingerprint ->
                        askTlsTrust(fingerprint)
                    },
                )
                connection = conn
                val init = withContext(Dispatchers.IO) { conn.connect() }
                val requested = PixelFormat.requested(profile.colorDepth)
                val fb = BitmapFramebuffer(init.width, init.height)
                _framebuffer.value = fb
                _uiState.value = _uiState.value.copy(
                    state = VncConnectionState.CONNECTED,
                    serverName = init.name,
                    desktopWidth = init.width,
                    desktopHeight = init.height,
                    securityLabel = conn.negotiatedSecurity,
                    reconnectAttempt = 0,
                )
                conn.sendPixelFormat(requested)
                conn.sendEncodings(conn.advertisedEncodings())
                conn.sendFramebufferUpdateRequest(0, 0, init.width, init.height, incremental = false)
                val decoders = RfbDecoders(requested, fb)
                readLoop(conn, decoders, fb)
                // readLoop only returns on disconnect request.
                break
            } catch (throwable: Throwable) {
                closeConnection()
                if (userClosed) break
                val message = shortReason(throwable)
                if (attempt >= maxAttempts) {
                    _uiState.value = _uiState.value.copy(
                        state = VncConnectionState.ERROR,
                        errorMessage = message,
                    )
                    break
                }
                attempt++
                _uiState.value = _uiState.value.copy(
                    state = VncConnectionState.RECONNECTING,
                    reconnectAttempt = attempt,
                    errorMessage = message,
                )
                delay(backoffMs(attempt))
            }
        }
        if (!userClosed && _uiState.value.state != VncConnectionState.ERROR) {
            _uiState.value = _uiState.value.copy(state = VncConnectionState.DISCONNECTED)
        }
    }

    private fun askTlsTrust(fingerprint: String): Boolean {
        val future = CompletableFuture<Boolean>()
        tlsAnswer = future
        _uiState.value = _uiState.value.copy(
            state = VncConnectionState.TLS_PROMPT,
            tlsFingerprint = fingerprint,
        )
        val trusted = runCatching {
            future.get(180, TimeUnit.SECONDS)
        }.getOrDefault(false)
        tlsAnswer = null
        _uiState.value = _uiState.value.copy(state = VncConnectionState.CONNECTING)
        if (trusted) {
            onTlsCertificateAccepted(fingerprint)
        }
        return trusted
    }

    private suspend fun readLoop(conn: RfbConnection, decoders: RfbDecoders, fb: BitmapFramebuffer) {
        val reader = conn.reader()
        while (!userClosed) {
            val messageType = reader.readU8()
            when (messageType) {
                RfbConnection.SERVER_MSG_FRAMEBUFFER_UPDATE -> {
                    reader.readU8() // padding
                    val nRects = reader.readU16()
                    var resized = false
                    rects@ for (i in 0 until nRects) {
                        val x = reader.readU16()
                        val y = reader.readU16()
                        val w = reader.readU16()
                        val h = reader.readU16()
                        val encoding = reader.readS32()
                        when (decoders.decodeRect(reader, x, y, w, h, encoding)) {
                            DecodeResult.DESKTOP_SIZE -> {
                                fb.resize(w, h)
                                _uiState.value = _uiState.value.copy(
                                    desktopWidth = w, desktopHeight = h,
                                )
                                resized = true
                            }
                            DecodeResult.LAST_RECT -> break@rects
                            DecodeResult.PIXELS -> Unit
                        }
                    }
                    _uiState.value = _uiState.value.copy(
                        frameVersion = _uiState.value.frameVersion + 1,
                        desktopWidth = fb.width,
                        desktopHeight = fb.height,
                    )
                    if (!userClosed) {
                        conn.sendFramebufferUpdateRequest(
                            0, 0, fb.width, fb.height, incremental = true,
                        )
                    }
                    if (resized) {
                        conn.sendEncodings(conn.advertisedEncodings())
                    }
                }
                RfbConnection.SERVER_MSG_SET_COLOUR_MAP_ENTRIES -> decoders.readColourMapEntries(reader)
                RfbConnection.SERVER_MSG_BELL -> Unit // bell: nothing to show on a phone
                RfbConnection.SERVER_MSG_CUT_TEXT -> {
                    reader.readBytes(3)
                    val length = reader.readS32()
                    if (length in 0..1_048_576) {
                        val text = String(reader.readBytes(length), Charsets.UTF_8)
                        if (profile.input.clipboardSync && text.isNotEmpty()) {
                            runCatching { onServerCutText(text) }
                        }
                    } else if (length > 0) {
                        // Skip an oversized clipboard blob without dying.
                        var remaining = length
                        val scratch = ByteArray(8192)
                        while (remaining > 0) {
                            val take = minOf(remaining, scratch.size)
                            reader.readBytesInto(scratch, 0, take)
                            remaining -= take
                        }
                    }
                }
                else -> throw RfbException("Unknown server message $messageType")
            }
        }
    }

    private fun closeConnection() {
        runCatching { connection?.close() }
        connection = null
    }

    /** Short, user-presentable connection failure reason (no stack text). */
    private fun shortReason(throwable: Throwable): String {
        var cause: Throwable = throwable
        while (cause.cause != null && cause.cause !== cause) {
            // Unwrap one level of JSSE/runtime wrapping to find the root.
            if (cause.cause is java.io.IOException ||
                cause.cause is RfbException ||
                cause.cause is RfbAuthFailedException
            ) {
                // keep the outer message for auth failures
                if (cause is RfbAuthFailedException) break
            }
            cause = cause.cause!!
            if (cause is java.io.IOException) break
        }
        return when (cause) {
            is java.net.ConnectException -> "Connection refused"
            is java.net.SocketTimeoutException -> "Connection timed out"
            is java.net.UnknownHostException -> "Unknown host"
            is RfbAuthFailedException -> cause.message ?: "Authentication failed"
            is TlsUntrustedException -> "Untrusted certificate"
            is RfbException -> cause.message ?: "Connection failed"
            is java.io.IOException -> "Network error"
            else -> (cause.message ?: cause.javaClass.simpleName)
                .replace(Regex("://[^\\s]+"), "://…")
                .split("\n").firstOrNull().orEmpty()
                .take(120)
                .ifBlank { "Connection failed" }
        }
    }

    private fun backoffMs(attempt: Int): Long =
        minOf(1000L shl (attempt - 1).coerceAtLeast(0), 8000L)

    companion object {
        const val MAX_RECONNECTS = 5
    }
}
