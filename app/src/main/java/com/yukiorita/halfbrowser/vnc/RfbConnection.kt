/*
 * VNC (RFB) client core for Half-Browser.
 *
 * Protocol behaviour follows RFC 6143 and the bVNC/TigerVNC lineage
 * (iiordanov/remote-desktop-clients, GPL-3.0):
 *   Copyright (C) 2012-2019 Iordan Iordanov
 *   Copyright (C) 2001-2004 HorizonLive.com, Inc.
 *   Copyright (C) 2001-2006 Constantin Kaplinsky
 *   Copyright (C) 2000 Tridia Corporation
 *   Copyright (C) 1999 AT&T Laboratories Cambridge
 * This file is licensed under the GNU General Public License v3; see the
 * LICENSE file in the repository root.
 */
package com.yukiorita.halfbrowser.vnc

import com.yukiorita.halfbrowser.core.VncColorDepth
import com.yukiorita.halfbrowser.core.VncProfile
import com.yukiorita.halfbrowser.core.VncSecurityMode
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

class RfbException(message: String) : Exception(message)

class RfbAuthFailedException(message: String) : Exception(message)

/** Raised when a TLS certificate is not trusted by the platform. */
class TlsUntrustedException(
    val fingerprintSha256: String,
    val subject: String,
) : Exception("untrusted TLS certificate")

/** X11/RFB pixel format (20 bytes on the wire). */
data class PixelFormat(
    val bitsPerPixel: Int,
    val depth: Int,
    val bigEndian: Boolean,
    val trueColour: Boolean,
    val redMax: Int,
    val greenMax: Int,
    val blueMax: Int,
    val redShift: Int,
    val greenShift: Int,
    val blueShift: Int,
) {
    val bytesPerPixel: Int get() = bitsPerPixel / 8

    fun toArgb(value: Int): Int {
        if (!trueColour) return value // caller resolves through the colour map
        fun channel(shifted: Int, max: Int): Int {
            if (max <= 0) return 0
            // Channel fields are max+1 bits wide for the usual 255/63/31 maxima;
            // masking with max keeps neighbouring channels out of the value.
            val mask = if (max and (max + 1) == 0) max else 0xFF
            val raw = shifted and mask
            return (raw * 255 / max).coerceIn(0, 255)
        }
        val r = channel(value shr redShift, redMax)
        val g = channel(value shr greenShift, greenMax)
        val b = channel(value shr blueShift, blueMax)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    fun writeTo(out: DataOutputStream) {
        out.writeByte(bitsPerPixel)
        out.writeByte(depth)
        out.writeByte(if (bigEndian) 1 else 0)
        out.writeByte(if (trueColour) 1 else 0)
        out.writeShort(redMax)
        out.writeShort(greenMax)
        out.writeShort(blueMax)
        out.writeByte(redShift)
        out.writeByte(greenShift)
        out.writeByte(blueShift)
        out.write(ByteArray(3))
    }

    companion object {
        fun requested(depth: VncColorDepth): PixelFormat = when (depth) {
            VncColorDepth.COLOR32 -> PixelFormat(
                bitsPerPixel = 32, depth = 24, bigEndian = false, trueColour = true,
                redMax = 255, greenMax = 255, blueMax = 255,
                redShift = 16, greenShift = 8, blueShift = 0,
            )
            VncColorDepth.COLOR16 -> PixelFormat(
                bitsPerPixel = 16, depth = 16, bigEndian = false, trueColour = true,
                redMax = 31, greenMax = 63, blueMax = 31,
                redShift = 11, greenShift = 5, blueShift = 0,
            )
        }
    }
}

data class ServerInit(
    val width: Int,
    val height: Int,
    val pixelFormat: PixelFormat,
    val name: String,
)

/**
 * Synchronous RFB connection: handshake, authentication, initialisation and
 * client-to-server messages. Framebuffer decoding lives in
 * [RfbDecoders]; [VncSession] drives both from coroutines.
 *
 * All writes are serialised on [writeLock] because pointer/key events and
 * framebuffer requests come from different threads (touch vs. read loop).
 */
class RfbConnection(
    private val profile: VncProfile,
    /** Called when TLS trust must be decided. Returning null means "use system trust". */
    private val tlsTrustDecider: ((fingerprintSha256: String) -> Boolean)? = null,
) {
    private var socket: Socket? = null
    private var input: DataInputStream? = null
    private var output: DataOutputStream? = null
    val writeLock = Any()

    var serverInit: ServerInit? = null
        private set

    var negotiatedSecurity: String = ""
        private set

    fun reader(): RfbReader = RfbReader(input ?: throw IOException("not connected"))

    fun connect(): ServerInit {
        val sock = Socket()
        socket = sock
        sock.tcpNoDelay = true
        sock.keepAlive = true
        sock.connect(InetSocketAddress(profile.host, profile.port), CONNECT_TIMEOUT_MS)
        var dis = DataInputStream(sock.getInputStream())
        var dos = DataOutputStream(sock.getOutputStream())
        val reader = RfbReader(dis)

        // --- Protocol version ---
        val serverVersion = reader.readAsciiLine(12)
        val minor = parseMinor(serverVersion)
        cachedMinor = minor
        val clientVersion = when {
            minor >= 8 -> "RFB 003.008\n"
            minor == 7 -> "RFB 003.007\n"
            else -> "RFB 003.003\n"
        }
        dos.write(clientVersion.toByteArray(Charsets.US_ASCII))
        dos.flush()

        // --- Security negotiation + authentication ---
        if (minor >= 7) {
            val count = reader.readU8()
            if (count == 0) {
                val reasonLen = reader.readS32()
                val reason = if (reasonLen in 1..65536) {
                    String(reader.readBytes(reasonLen), Charsets.UTF_8)
                } else {
                    ""
                }
                throw RfbException(reason.ifBlank { "Server rejected the connection" })
            }
            val offered = IntArray(count) { reader.readU8() }
            val chosen = selectSecurityType(offered)
                ?: throw RfbException("No compatible security type (offered: ${offered.joinToString()})")
            dos.writeByte(chosen)
            dos.flush()

            when (chosen) {
                SEC_VENCrypt -> {
                    val subtype = negotiateVeNCrypt(reader, dos)
                    negotiatedSecurity = "VeNCrypt/$subtype"
                    when (subtype) {
                        SUBTYPE_TLS_NONE, SUBTYPE_TLS_VNC, SUBTYPE_TLS_PLAIN,
                        SUBTYPE_X509_NONE, SUBTYPE_X509_VNC, SUBTYPE_X509_PLAIN -> {
                            val ack = reader.readU8()
                            if (ack != 0) throw RfbException("VeNCrypt TLS setup failed on the server")
                            wrapTls(sock, profile.host)
                            dis = DataInputStream(socketInput())
                            dos = DataOutputStream(socketOutput())
                            authenticate(dis, dos, reader = RfbReader(dis), subtypeAuth(subtype))
                        }
                        SUBTYPE_PLAIN -> authenticatePlain(dis, dos, RfbReader(dis))
                        else -> throw RfbException("Unsupported VeNCrypt subtype $subtype")
                    }
                }
                SEC_VNC -> {
                    negotiatedSecurity = "VNC"
                    authenticateVnc(dis, dos, RfbReader(dis))
                }
                SEC_NONE -> {
                    negotiatedSecurity = "None"
                    readSecurityResult(RfbReader(dis), minor)
                }
                else -> throw RfbException("Unsupported security type $chosen")
            }
            input = dis
            output = dos
        } else {
            // RFB 3.3: the server dictates the security type as a 32-bit int.
            val type = reader.readS32()
            negotiatedSecurity = when (type) {
                SEC_VNC -> {
                    authenticateVnc(dis, dos, reader)
                    "VNC"
                }
                SEC_NONE -> {
                    "None"
                }
                else -> throw RfbException("Unsupported RFB 3.3 security type $type")
            }
            input = dis
            output = dos
        }

        // --- Initialisation ---
        synchronized(writeLock) {
            output?.writeByte(1) // ClientInit: shared = 1
            output?.flush()
        }
        val r = reader()
        val width = r.readU16()
        val height = r.readU16()
        if (width <= 0 || height <= 0 || width > 16384 || height > 16384) {
            throw RfbException("Invalid desktop size ${width}x$height")
        }
        val format = readPixelFormat(r)
        val nameLen = r.readS32()
        if (nameLen !in 0..65536) throw RfbException("Invalid server name length")
        val name = String(r.readBytes(nameLen), Charsets.UTF_8)
        val init = ServerInit(width, height, format, name)
        serverInit = init
        return init
    }

    fun close() {
        runCatching { socket?.close() }
        socket = null
    }

    // ------------------------------------------------------------ Messages

    fun sendPixelFormat(format: PixelFormat) {
        synchronized(writeLock) {
            val out = output ?: throw IOException("not connected")
            out.writeByte(MSG_SET_PIXEL_FORMAT)
            out.write(ByteArray(3))
            format.writeTo(out)
            out.flush()
        }
    }

    /** Encodings advertised to the server, most preferred first. */
    fun advertisedEncodings(): IntArray = intArrayOf(
        ENC_TIGHT, ENC_ZRLE, ENC_HEXTILE, ENC_RRE, ENC_COPYRECT, ENC_RAW,
        PSEUDO_DESKTOP_SIZE, PSEUDO_EXTENDED_DESKTOP_SIZE, PSEUDO_LAST_RECT,
    )

    fun sendEncodings(encodings: IntArray) {
        synchronized(writeLock) {
            val out = output ?: throw IOException("not connected")
            out.writeByte(MSG_SET_ENCODINGS)
            out.write(ByteArray(2))
            out.writeShort(encodings.size)
            for (e in encodings) out.writeInt(e)
            out.flush()
        }
    }

    fun sendFramebufferUpdateRequest(x: Int, y: Int, w: Int, h: Int, incremental: Boolean) {
        synchronized(writeLock) {
            val out = output ?: throw IOException("not connected")
            out.writeByte(MSG_FRAMEBUFFER_UPDATE_REQUEST)
            out.writeByte(if (incremental) 1 else 0)
            out.writeShort(x)
            out.writeShort(y)
            out.writeShort(w)
            out.writeShort(h)
            out.flush()
        }
    }

    fun sendPointer(x: Int, y: Int, buttonMask: Int) {
        synchronized(writeLock) {
            val out = output ?: return
            out.writeByte(MSG_POINTER_EVENT)
            out.writeByte(buttonMask and 0xFF)
            out.writeShort(x.coerceIn(0, 65535))
            out.writeShort(y.coerceIn(0, 65535))
            out.flush()
        }
    }

    fun sendKey(keysym: Int, down: Boolean) {
        synchronized(writeLock) {
            val out = output ?: return
            out.writeByte(MSG_KEY_EVENT)
            out.writeByte(if (down) 1 else 0)
            out.writeShort(0)
            out.writeInt(keysym)
            out.flush()
        }
    }

    fun sendCutText(text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        synchronized(writeLock) {
            val out = output ?: return
            out.writeByte(MSG_CLIENT_CUT_TEXT)
            out.write(ByteArray(3))
            out.writeInt(bytes.size)
            out.write(bytes)
            out.flush()
        }
    }

    /** ExtendedDesktopSize request (message 251). Best-effort. */
    fun sendDesktopSizeRequest(width: Int, height: Int) {
        synchronized(writeLock) {
            val out = output ?: return
            out.writeByte(MSG_EXTENDED_DESKTOP_SIZE)
            out.writeByte(0)
            out.writeShort(width.coerceIn(1, 16384))
            out.writeShort(height.coerceIn(1, 16384))
            out.writeShort(1) // number of screens
            out.writeInt(0) // screen id
            out.writeShort(0)
            out.writeShort(0)
            out.writeShort(width.coerceIn(1, 16384))
            out.writeShort(height.coerceIn(1, 16384))
            out.writeInt(0) // flags
            out.flush()
        }
    }

    // ------------------------------------------------------------ Internals

    private fun readPixelFormat(r: RfbReader): PixelFormat = PixelFormat(
        bitsPerPixel = r.readU8(),
        depth = r.readU8(),
        bigEndian = r.readU8() != 0,
        trueColour = r.readU8() != 0,
        redMax = r.readU16(),
        greenMax = r.readU16(),
        blueMax = r.readU16(),
        redShift = r.readU8(),
        greenShift = r.readU8(),
        blueShift = r.readU8(),
    ).also { r.readBytes(3) } // padding

    private fun parseMinor(version: String): Int {
        // "RFB 003.008\n"
        val match = Regex("RFB\\s+(\\d+)\\.(\\d+)").find(version)
            ?: throw RfbException("Not an RFB server: ${version.trim()}")
        requireValidVersion(match)
        return match.groupValues[2].toIntOrNull() ?: 8
    }

    private fun requireValidVersion(match: MatchResult) {
        val major = match.groupValues[1].toIntOrNull() ?: -1
        if (major != 3 && major != 4 && major != 5 && major != 7) {
            throw RfbException("Unsupported RFB version ${match.value.trim()}")
        }
    }

    private fun selectSecurityType(offered: IntArray): Int? {
        val has = { t: Int -> offered.contains(t) }
        return when (profile.securityMode) {
            VncSecurityMode.AUTO -> when {
                has(SEC_VENCrypt) -> SEC_VENCrypt
                has(SEC_VNC) -> SEC_VNC
                has(SEC_NONE) -> SEC_NONE
                else -> null
            }
            VncSecurityMode.VNC_ONLY -> when {
                has(SEC_VNC) -> SEC_VNC
                has(SEC_VENCrypt) -> SEC_VENCrypt // VeNCrypt-Plain still ends in VNC auth
                else -> null
            }
            VncSecurityMode.ENCRYPTED_ONLY -> if (has(SEC_VENCrypt)) SEC_VENCrypt else null
            VncSecurityMode.NONE -> if (has(SEC_NONE)) SEC_NONE else null
        }
    }

    /** Returns the chosen VeNCrypt subtype number. */
    private fun negotiateVeNCrypt(reader: RfbReader, out: DataOutputStream): Int {
        // (major, minor) pairs terminated by (0, 0).
        var chosenMinor = -1
        var pairs = 0
        while (pairs++ < 32) {
            val major = reader.readU8()
            val minor = reader.readU8()
            if (major == 0 && minor == 0) break
            if (major == 0 && minor in 1..2 && minor > chosenMinor) chosenMinor = minor
        }
        if (chosenMinor < 0) throw RfbException("Server offers no supported VeNCrypt version")
        synchronized(writeLock) {
            out.writeByte(0)
            out.writeByte(chosenMinor)
            out.flush()
        }
        val result = reader.readU8()
        if (result != 0) throw RfbException("Server rejected the VeNCrypt version")

        val count = reader.readU8()
        if (count == 0) throw RfbException("Server offers no VeNCrypt subtypes")
        val subtypes = IntArray(count) { reader.readS32() }
        val preference = if (profile.password.isNotEmpty()) {
            intArrayOf(
                SUBTYPE_X509_VNC, SUBTYPE_TLS_VNC,
                SUBTYPE_X509_PLAIN, SUBTYPE_TLS_PLAIN,
                SUBTYPE_X509_NONE, SUBTYPE_TLS_NONE,
                SUBTYPE_PLAIN,
            )
        } else {
            intArrayOf(
                SUBTYPE_X509_NONE, SUBTYPE_TLS_NONE,
                SUBTYPE_X509_VNC, SUBTYPE_TLS_VNC,
                SUBTYPE_X509_PLAIN, SUBTYPE_TLS_PLAIN,
                SUBTYPE_PLAIN,
            )
        }
        val encryptedOnly = profile.securityMode == VncSecurityMode.ENCRYPTED_ONLY
        val chosen = preference.firstOrNull { candidate ->
            candidate in subtypes && (!encryptedOnly || candidate != SUBTYPE_PLAIN)
        } ?: throw RfbException("No compatible VeNCrypt subtype")
        synchronized(writeLock) {
            out.writeInt(chosen)
            out.flush()
        }
        return chosen
    }

    private fun subtypeAuth(subtype: Int): Int = when (subtype) {
        SUBTYPE_TLS_VNC, SUBTYPE_TLS_PLAIN, SUBTYPE_X509_VNC, SUBTYPE_X509_PLAIN -> subtype
        SUBTYPE_TLS_NONE, SUBTYPE_X509_NONE -> SUBTYPE_TLS_NONE
        else -> subtype
    }

    private fun wrapTls(plain: Socket, host: String) {
        val factory = sslSocketFactory()
        val ssl = factory.createSocket(plain, host, plain.port, true) as SSLSocket
        ssl.soTimeout = plain.soTimeout
        try {
            ssl.startHandshake()
        } catch (e: Exception) {
            // JSSE wraps trust-manager failures; surface our own type so the
            // session can ask the user about this specific certificate.
            var cause: Throwable? = e
            while (cause != null) {
                if (cause is TlsUntrustedException) throw cause
                cause = cause.cause
            }
            throw e
        }
        socket = ssl
    }

    private fun sslSocketFactory(): SSLSocketFactory {
        val context = SSLContext.getInstance("TLS")
        context.init(null, arrayOf(trustManager()), null)
        return context.socketFactory
    }

    private fun trustManager(): TrustManager {
        val platformFactory = javax.net.ssl.TrustManagerFactory.getInstance(
            javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm(),
        )
        platformFactory.init(null as java.security.KeyStore?)
        val system = platformFactory.trustManagers
            .filterIsInstance<X509TrustManager>().firstOrNull()
            ?: throw RfbException("No platform trust manager")
        return object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                system.checkClientTrusted(chain, authType)
            }

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                try {
                    system.checkServerTrusted(chain, authType)
                    return
                } catch (_: CertificateException) {
                    // Fall through to the profile pin / user decision below.
                }
                val leaf = chain?.firstOrNull() ?: throw CertificateException("no certificate")
                val fingerprint = fingerprintOf(leaf)
                val pinned = profile.trustedTlsFingerprintSha256
                if (fingerprint.isNotEmpty() && pinned.isNotEmpty() &&
                    fingerprint.equals(pinned, ignoreCase = true)
                ) {
                    return
                }
                if (profile.trustSelfSignedTls && tlsTrustDecider?.invoke(fingerprint) == true) {
                    return
                }
                throw TlsUntrustedException(fingerprint, leaf.subjectX500Principal.name)
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers
        }
    }

    private fun fingerprintOf(cert: X509Certificate): String {
        val digest = try {
            java.security.MessageDigest.getInstance("SHA-256").digest(cert.encoded)
        } catch (_: Exception) {
            return ""
        }
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun socketInput(): InputStream = socket?.getInputStream() ?: throw IOException("closed")
    private fun socketOutput(): OutputStream = socket?.getOutputStream() ?: throw IOException("closed")

    private fun authenticate(dis: DataInputStream, dos: DataOutputStream, reader: RfbReader, authKind: Int) {
        when (authKind) {
            SUBTYPE_TLS_NONE -> readSecurityResult(reader, minorOf())
            SUBTYPE_TLS_VNC -> authenticateVnc(dis, dos, reader)
            SUBTYPE_TLS_PLAIN -> authenticatePlain(dis, dos, reader)
            else -> readSecurityResult(reader, minorOf())
        }
    }

    private var cachedMinor: Int = 8

    private fun minorOf(): Int = cachedMinor

    private fun authenticatePlain(dis: DataInputStream, dos: DataOutputStream, reader: RfbReader) {
        // VeNCrypt Plain: username + password, each length-prefixed. Half-Browser
        // profiles carry a password only; send a blank-ish user like bVNC does.
        val user = " "
        val userBytes = user.toByteArray(Charsets.UTF_8)
        val passBytes = profile.password.toByteArray(Charsets.UTF_8)
        synchronized(writeLock) {
            dos.writeInt(userBytes.size)
            dos.writeInt(passBytes.size)
            dos.write(userBytes)
            dos.write(passBytes)
            dos.flush()
        }
        readSecurityResult(reader, minorOf())
    }

    private fun authenticateVnc(dis: DataInputStream, dos: DataOutputStream, reader: RfbReader) {
        val challenge = reader.readBytes(16)
        val password = profile.password
        if (password.isEmpty()) {
            throw RfbAuthFailedException("VNC password required")
        }
        val keyBytes = ByteArray(8)
        val raw = password.toByteArray(Charsets.UTF_8)
        val usable = minOf(raw.size, 8)
        for (i in 0 until usable) {
            keyBytes[i] = reverseBits(raw[i])
        }
        val cipher = Cipher.getInstance("DES/ECB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "DES"))
        val response = cipher.doFinal(challenge)
        synchronized(writeLock) {
            dos.write(response)
            dos.flush()
        }
        readSecurityResult(reader, minorOf())
    }

    private fun reverseBits(byte: Byte): Byte {
        var value = byte.toInt() and 0xFF
        var result = 0
        repeat(8) {
            result = (result shl 1) or (value and 1)
            value = value ushr 1
        }
        return result.toByte()
    }

    private fun readSecurityResult(reader: RfbReader, minor: Int) {
        val result = reader.readS32()
        when (result) {
            RESULT_OK -> Unit
            RESULT_FAILED -> {
                var reason = ""
                if (minor >= 8) {
                    val len = reader.readS32()
                    if (len in 1..65536) {
                        reason = String(reader.readBytes(len), Charsets.UTF_8)
                    }
                }
                throw RfbAuthFailedException(reason.ifBlank { "Authentication failed" })
            }
            RESULT_TOO_MANY -> throw RfbAuthFailedException("Too many authentication attempts")
            else -> throw RfbException("Unknown security result $result")
        }
    }

    companion object {
        const val CONNECT_TIMEOUT_MS = 15_000

        const val SEC_NONE = 1
        const val SEC_VNC = 2
        const val SEC_VENCrypt = 19

        const val SUBTYPE_PLAIN = 256
        const val SUBTYPE_TLS_NONE = 257
        const val SUBTYPE_TLS_VNC = 258
        const val SUBTYPE_TLS_PLAIN = 259
        const val SUBTYPE_X509_NONE = 260
        const val SUBTYPE_X509_VNC = 261
        const val SUBTYPE_X509_PLAIN = 262

        const val ENC_RAW = 0
        const val ENC_COPYRECT = 1
        const val ENC_RRE = 2
        const val ENC_CORRE = 3
        const val ENC_HEXTILE = 5
        const val ENC_TIGHT = 7
        const val ENC_ZRLE = 16
        const val PSEUDO_DESKTOP_SIZE = -223
        const val PSEUDO_EXTENDED_DESKTOP_SIZE = -308
        const val PSEUDO_LAST_RECT = -224

        const val MSG_SET_PIXEL_FORMAT = 0
        const val MSG_SET_ENCODINGS = 2
        const val MSG_FRAMEBUFFER_UPDATE_REQUEST = 3
        const val MSG_KEY_EVENT = 4
        const val MSG_POINTER_EVENT = 5
        const val MSG_CLIENT_CUT_TEXT = 6
        const val MSG_EXTENDED_DESKTOP_SIZE = 251

        const val RESULT_OK = 0
        const val RESULT_FAILED = 1
        const val RESULT_TOO_MANY = 2

        const val SERVER_MSG_FRAMEBUFFER_UPDATE = 0
        const val SERVER_MSG_SET_COLOUR_MAP_ENTRIES = 1
        const val SERVER_MSG_BELL = 2
        const val SERVER_MSG_CUT_TEXT = 3
    }
}

/** Big-endian exact-read helper over the socket stream. */
class RfbReader(private val input: DataInputStream) {
    fun readU8(): Int = input.readUnsignedByte()
    fun readU16(): Int = input.readUnsignedShort()
    fun readS32(): Int = input.readInt()

    fun readBytes(count: Int): ByteArray {
        val buffer = ByteArray(count)
        input.readFully(buffer)
        return buffer
    }

    fun readBytesInto(dst: ByteArray, offset: Int, count: Int) {
        input.readFully(dst, offset, count)
    }

    fun readAsciiLine(max: Int): String {
        val buffer = ByteArray(max)
        var read = 0
        while (read < max) {
            val b = input.read()
            if (b < 0) break
            buffer[read++] = b.toByte()
            if (b == '\n'.code) break
        }
        return String(buffer, 0, read, Charsets.US_ASCII)
    }
}
