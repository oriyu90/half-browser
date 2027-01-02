package com.yukiorita.halfbrowser.core

import java.net.URLDecoder
import java.util.Base64
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/**
 * Pure rules for downloads: file-name derivation, sanitising, collision
 * handling and `data:` URL decoding. Kept free of Android framework types
 * (Base64 is the only Android call and only used for data URLs) so the JVM
 * tests cover the behaviour that decides *what* gets saved where.
 */
object DownloadRules {

    const val MAX_FILE_NAME_LENGTH = 200
    /** Upper bound for an in-memory `blob:`/`data:` payload (JS chunk path). */
    const val MAX_INLINE_BYTES: Long = 512L * 1024 * 1024
    /** Chunk size for the blob fetch loop in the page. */
    const val BLOB_CHUNK_BYTES = 256 * 1024

    private val ILLEGAL_CHARS = Regex("[\\\\/:*?\"<>|\\u0000-\\u001F\\u007F]")

    fun isBlobUrl(url: String): Boolean = url.startsWith("blob:", ignoreCase = true)

    fun isDataUrl(url: String): Boolean = url.startsWith("data:", ignoreCase = true)

    /** http(s) only: credentials and cookies are never attached to other schemes. */
    fun isWebUrl(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

    fun guessFileName(url: String?, contentDisposition: String?, mimeType: String?): String {
        val fromHeader = contentDispositionFilename(contentDisposition)
        val fromUrl = fileNameFromUrl(url)
        val base = sanitizeFileName(fromHeader ?: fromUrl ?: "download")
        return ensureExtension(base, mimeType)
    }

    /** RFC 6266: `filename*` (charset-marked) wins over plain `filename`. */
    fun contentDispositionFilename(header: String?): String? {
        if (header.isNullOrBlank()) return null
        filenameStarRegex.find(header)?.let { match ->
            val raw = match.groupValues[1].trim().removeSurrounding("\"")
            val decoded = decodeRfc5987(raw)
            if (decoded.isNotBlank()) return decoded
        }
        filenameRegex.find(header)?.let { match ->
            val raw = match.groupValues[1].trim().removeSurrounding("\"")
            val decoded = runCatching {
                URLDecoder.decode(raw, "UTF-8")
            }.getOrDefault(raw)
            if (decoded.isNotBlank()) return decoded
        }
        return null
    }

    private val filenameRegex = Regex("filename\\s*=\\s*(\"[^\"]+\"|[^;]+)", RegexOption.IGNORE_CASE)
    private val filenameStarRegex =
        Regex("filename\\*\\s*=\\s*(\"[^\"]+\"|[^;]+)", RegexOption.IGNORE_CASE)

    private fun decodeRfc5987(value: String): String {
        // Form: charset'lang'percent-encoded
        val firstQuote = value.indexOf('\'')
        val secondQuote = if (firstQuote >= 0) value.indexOf('\'', firstQuote + 1) else -1
        if (firstQuote < 0 || secondQuote < 0) return value
        val charsetName = value.substring(0, firstQuote).ifBlank { "UTF-8" }
        val encoded = value.substring(secondQuote + 1)
        val charset = runCatching { Charset.forName(charsetName) }.getOrDefault(StandardCharsets.UTF_8)
        val bytes = percentDecodeToBytes(encoded)
        return String(bytes, charset)
    }

    private fun percentDecodeToBytes(value: String): ByteArray {
        val out = mutableListOf<Byte>()
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '%' && i + 2 < value.length) {
                val hex = value.substring(i + 1, i + 3)
                val parsed = hex.toIntOrNull(16)
                if (parsed != null) {
                    out.add(parsed.toByte())
                    i += 3
                    continue
                }
            }
            out.addAll(c.toString().toByteArray(StandardCharsets.UTF_8).toList())
            i++
        }
        return out.toByteArray()
    }

    fun fileNameFromUrl(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val withoutQuery = url.substringBefore('?').substringBefore('#')
        val segment = withoutQuery.substringAfterLast('/').ifBlank { return null }
        val decoded = runCatching { percentDecodeToBytes(segment).toString(StandardCharsets.UTF_8) }
            .getOrDefault(segment)
        return decoded.ifBlank { null }
    }

    fun sanitizeFileName(raw: String?): String {
        // Strip any directory part a hostile server might smuggle in first,
        // then neutralise illegal characters in the remaining file name.
        var name = raw.orEmpty().substringAfterLast('/').substringAfterLast('\\')
        name = name.replace(ILLEGAL_CHARS, "_").trim()
        // Leading dots/spaces create hidden or extension-only files.
        name = name.trimStart('.', ' ').ifBlank { "download" }
        if (name.length > MAX_FILE_NAME_LENGTH) {
            val ext = extensionOf(name)
            val stemLength = (MAX_FILE_NAME_LENGTH - ext.length - 1).coerceAtLeast(1)
            name = if (ext.isNotBlank()) {
                name.substringBeforeLast('.').take(stemLength) + "." + ext
            } else {
                name.take(MAX_FILE_NAME_LENGTH)
            }
        }
        return name.ifBlank { "download" }
    }

    fun extensionOf(name: String): String {
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || dot == name.lastIndex) return ""
        val ext = name.substring(dot + 1)
        return if (ext.length in 1..10 && ext.all { it.isLetterOrDigit() }) ext else ""
    }

    fun ensureExtension(name: String, mimeType: String?): String {
        if (extensionOf(name).isNotBlank()) return name
        val ext = extensionForMime(mimeType) ?: return name
        return "$name.$ext"
    }

    fun extensionForMime(mimeType: String?): String? {
        val mime = mimeType?.substringBefore(';')?.trim()?.lowercase() ?: return null
        return MIME_EXTENSIONS[mime]
    }

    /** `report.pdf` -> `report (1).pdf`, `report (2).pdf`, ... until unused. */
    fun resolveCollision(name: String, existing: Collection<String>): String {
        if (name !in existing) return name
        val ext = extensionOf(name)
        val stem = if (ext.isNotBlank()) name.substringBeforeLast('.') else name
        for (index in 1..999) {
            val candidate = if (ext.isNotBlank()) "$stem ($index).$ext" else "$stem ($index)"
            if (candidate !in existing) return candidate
        }
        return name
    }

    data class InlinePayload(val mimeType: String, val bytes: ByteArray) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is InlinePayload) return false
            return mimeType == other.mimeType && bytes.contentEquals(other.bytes)
        }

        override fun hashCode(): Int = 31 * mimeType.hashCode() + bytes.contentHashCode()
    }

    /**
     * Decodes a `data:` URL. Supports base64 and percent-encoded payloads.
     * Returns null for malformed input or payloads beyond [MAX_INLINE_BYTES].
     */
    fun decodeDataUrl(url: String): InlinePayload? {
        if (!isDataUrl(url)) return null
        val comma = url.indexOf(',')
        if (comma < 0) return null
        val meta = url.substring(5, comma)
        val data = url.substring(comma + 1)
        val isBase64 = meta.endsWith(";base64", ignoreCase = true)
        val mime = meta.substringBefore(';').ifBlank { "application/octet-stream" }
        val bytes = if (isBase64) {
            runCatching { Base64.getMimeDecoder().decode(data) }.getOrNull() ?: return null
        } else {
            percentDecodeToBytes(data)
        }
        if (bytes.size > MAX_INLINE_BYTES) return null
        return InlinePayload(mime, bytes)
    }

    fun mimeForExtension(name: String): String? {
        val ext = extensionOf(name).lowercase()
        if (ext.isBlank()) return null
        return EXTENSION_MIMES[ext]
    }

    private val MIME_EXTENSIONS = mapOf(
        "application/pdf" to "pdf",
        "application/zip" to "zip",
        "application/x-zip-compressed" to "zip",
        "application/gzip" to "gz",
        "application/x-tar" to "tar",
        "application/json" to "json",
        "application/xml" to "xml",
        "text/plain" to "txt",
        "text/html" to "html",
        "text/csv" to "csv",
        "text/calendar" to "ics",
        "image/jpeg" to "jpg",
        "image/png" to "png",
        "image/gif" to "gif",
        "image/webp" to "webp",
        "image/svg+xml" to "svg",
        "image/heic" to "heic",
        "video/mp4" to "mp4",
        "video/webm" to "webm",
        "video/quicktime" to "mov",
        "audio/mpeg" to "mp3",
        "audio/ogg" to "ogg",
        "audio/wav" to "wav",
        "audio/x-wav" to "wav",
        "application/msword" to "doc",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to "docx",
        "application/vnd.ms-excel" to "xls",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to "xlsx",
        "application/vnd.ms-powerpoint" to "ppt",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation" to "pptx",
        "application/octet-stream" to "bin",
        "application/x-debian-package" to "deb",
        "application/vnd.android.package-archive" to "apk",
    )

    private val EXTENSION_MIMES = MIME_EXTENSIONS.entries.associate { (mime, ext) -> ext to mime }
}
