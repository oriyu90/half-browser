/*
 * RFB framebuffer decoders for Half-Browser.
 * Behaviour follows RFC 6143 and the bVNC/TigerVNC lineage
 * (iiordanov/remote-desktop-clients, GPL-3.0); see LICENSE in the repo root.
 */
package com.yukiorita.halfbrowser.vnc

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.IOException
import java.util.zip.Inflater

/** Destination for decoded rectangles. Implemented over a Bitmap in the session. */
interface Framebuffer {
    val width: Int
    val height: Int

    fun fillRect(x: Int, y: Int, w: Int, h: Int, argb: Int)
    fun putRow(x: Int, y: Int, w: Int, pixels: IntArray)
    fun copyRect(sx: Int, sy: Int, x: Int, y: Int, w: Int, h: Int)

    fun putBlock(x: Int, y: Int, w: Int, h: Int, pixels: IntArray) {
        for (row in 0 until h) {
            putRow(x, y + row, w, pixels.copyOfRange(row * w, row * w + w))
        }
    }
}

enum class DecodeResult { PIXELS, DESKTOP_SIZE, LAST_RECT }

/**
 * Decodes framebuffer rectangles for one connection. Pixel conversion is
 * driven by the *server's* pixel format (colour-map included), so any
 * server-side format works, not just the one we requested.
 */
class RfbDecoders(
    private val format: PixelFormat,
    private val fb: Framebuffer,
) {
    private val colourMap = IntArray(256)
    private val tightInflaters = arrayOfNulls<Inflater>(4)
    private val zrleStream = InflaterReader()
    private var hextileBg = 0xFF000000.toInt()
    private var hextileFg = 0xFF000000.toInt()

    // Reused scratch buffers (decoder runs on one thread).
    private var rowBuffer = IntArray(0)
    private var byteBuffer = ByteArray(0)

    fun setColourMap(firstColour: Int, colours: IntArray) {
        for ((i, argb) in colours.withIndex()) {
            val index = firstColour + i
            if (index in colourMap.indices) colourMap[index] = argb
        }
    }

    fun decodeRect(reader: RfbReader, x: Int, y: Int, w: Int, h: Int, encoding: Int): DecodeResult {
        return when (encoding) {
            RfbConnection.ENC_RAW -> {
                decodeRaw(reader, x, y, w, h); DecodeResult.PIXELS
            }
            RfbConnection.ENC_COPYRECT -> {
                val sx = reader.readU16(); val sy = reader.readU16()
                fb.copyRect(sx, sy, x, y, w, h); DecodeResult.PIXELS
            }
            RfbConnection.ENC_RRE -> {
                decodeRre(reader, x, y, w, h, corre = false); DecodeResult.PIXELS
            }
            RfbConnection.ENC_CORRE -> {
                decodeRre(reader, x, y, w, h, corre = true); DecodeResult.PIXELS
            }
            RfbConnection.ENC_HEXTILE -> {
                decodeHextile(reader, x, y, w, h); DecodeResult.PIXELS
            }
            RfbConnection.ENC_TIGHT -> {
                decodeTight(reader, x, y, w, h); DecodeResult.PIXELS
            }
            RfbConnection.ENC_ZRLE -> {
                decodeZrle(reader, x, y, w, h); DecodeResult.PIXELS
            }
            RfbConnection.PSEUDO_DESKTOP_SIZE, RfbConnection.PSEUDO_EXTENDED_DESKTOP_SIZE -> {
                DecodeResult.DESKTOP_SIZE
            }
            RfbConnection.PSEUDO_LAST_RECT -> DecodeResult.LAST_RECT
            else -> throw RfbException("Unsupported encoding $encoding")
        }
    }

    /** Reads a SetColourMapEntries body (after the message type is consumed). */
    fun readColourMapEntries(reader: RfbReader) {
        reader.readU8() // padding
        val first = reader.readU16()
        val count = reader.readU16()
        if (count > 4096) throw RfbException("Colour map too large: $count")
        val colours = IntArray(count)
        for (i in 0 until count) {
            val r = reader.readU16() * 255 / 65535
            val g = reader.readU16() * 255 / 65535
            val b = reader.readU16() * 255 / 65535
            colours[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        setColourMap(first, colours)
    }

    // ------------------------------------------------------------- pixels

    /** Tight pixels omit the padding byte of a 32-bpp format. */
    private val tightPixelBytes: Int
        get() = if (format.bitsPerPixel == 32) 3 else format.bytesPerPixel

    private fun assemble(bytes: ByteArray, count: Int): Int = assemble(bytes, 0, count)

    private fun assemble(bytes: ByteArray, offset: Int, count: Int): Int {
        var value = 0
        if (format.bigEndian) {
            for (i in 0 until count) value = (value shl 8) or (bytes[offset + i].toInt() and 0xFF)
        } else {
            for (i in count - 1 downTo 0) value = (value shl 8) or (bytes[offset + i].toInt() and 0xFF)
        }
        return value
    }

    private fun toArgb(value: Int): Int =
        if (format.trueColour) format.toArgb(value) else colourMap[value and 0xFF]

    private fun readPixelArgb(reader: RfbReader, tight: Boolean = false): Int {
        val count = if (tight) tightPixelBytes else format.bytesPerPixel
        val buffer = ByteArray(count)
        reader.readBytesInto(buffer, 0, count)
        return toArgb(assemble(buffer, count))
    }

    private fun readPixelArgbFrom(source: ByteReader, tight: Boolean = false): Int {
        val count = if (tight) tightPixelBytes else format.bytesPerPixel
        val buffer = ByteArray(count)
        source.readInto(buffer, 0, count)
        return toArgb(assemble(buffer, count))
    }

    private fun pixelRow(reader: RfbReader, w: Int, pixels: IntArray, tight: Boolean = false) {
        val count = if (tight) tightPixelBytes else format.bytesPerPixel
        val buffer = ByteArray(count * w)
        reader.readBytesInto(buffer, 0, buffer.size)
        for (i in 0 until w) {
            pixels[i] = toArgb(assemble(buffer, i * count, count))
        }
    }

    // -------------------------------------------------------------- Raw

    private fun decodeRaw(reader: RfbReader, x: Int, y: Int, w: Int, h: Int) {
        if (rowBuffer.size < w) rowBuffer = IntArray(w)
        val row = rowBuffer
        for (dy in 0 until h) {
            pixelRow(reader, w, row, tight = false)
            fb.putRow(x, y + dy, w, row.copyOf(w))
        }
    }

    // -------------------------------------------------------------- RRE

    private fun decodeRre(reader: RfbReader, x: Int, y: Int, w: Int, h: Int, corre: Boolean) {
        val nSubrects = reader.readS32()
        if (nSubrects < 0 || nSubrects > 1_000_000) throw RfbException("RRE subrect count $nSubrects")
        val background = readPixelArgb(reader)
        fb.fillRect(x, y, w, h, background)
        repeat(nSubrects) {
            val pixel = readPixelArgb(reader)
            val sx: Int; val sy: Int; val sw: Int; val sh: Int
            if (corre) {
                sx = x + reader.readU8(); sy = y + reader.readU8()
                sw = reader.readU8(); sh = reader.readU8()
            } else {
                sx = x + reader.readU16(); sy = y + reader.readU16()
                sw = reader.readU16(); sh = reader.readU16()
            }
            if (sw > 0 && sh > 0) fb.fillRect(sx, sy, sw, sh, pixel)
        }
    }

    // ---------------------------------------------------------- Hextile

    private fun decodeHextile(reader: RfbReader, x: Int, y: Int, w: Int, h: Int) {
        hextileBg = 0xFF000000.toInt()
        hextileFg = 0xFF000000.toInt()
        var ty = y
        while (ty < y + h) {
            val th = minOf(16, y + h - ty)
            var tx = x
            while (tx < x + w) {
                val tw = minOf(16, x + w - tx)
                decodeHextileTile(reader, tx, ty, tw, th)
                tx += tw
            }
            ty += th
        }
    }

    private fun decodeHextileTile(reader: RfbReader, tx: Int, ty: Int, tw: Int, th: Int) {
        val mask = reader.readU8()
        if (mask and 1 != 0) { // Raw
            if (rowBuffer.size < tw) rowBuffer = IntArray(tw)
            val row = rowBuffer
            for (dy in 0 until th) {
                pixelRow(reader, tw, row, tight = false)
                fb.putRow(tx, ty + dy, tw, row.copyOf(tw))
            }
            return
        }
        if (mask and 2 != 0) hextileBg = readPixelArgb(reader) // BackgroundSpecified
        fb.fillRect(tx, ty, tw, th, hextileBg)
        if (mask and 4 != 0) hextileFg = readPixelArgb(reader) // ForegroundSpecified
        if (mask and 8 == 0) return // AnySubrects
        val coloured = mask and 16 != 0
        val n = reader.readU8()
        repeat(n) {
            val pixel = if (coloured) readPixelArgb(reader) else hextileFg
            val xy = reader.readU8()
            val wh = reader.readU8()
            val sx = tx + ((xy shr 4) and 0xF)
            val sy = ty + (xy and 0xF)
            val sw = ((wh shr 4) and 0xF) + 1
            val sh = (wh and 0xF) + 1
            fb.fillRect(sx, sy, sw, sh, pixel)
        }
    }

    // ------------------------------------------------------------- Tight

    private fun readCompactLen(reader: RfbReader): Int {
        var b = reader.readU8()
        var len = b and 0x7F
        if (b and 0x80 != 0) {
            b = reader.readU8()
            len = len or ((b and 0x7F) shl 7)
            if (b and 0x80 != 0) {
                b = reader.readU8()
                len = len or (b shl 14)
            }
        }
        return len
    }

    private fun decodeTight(reader: RfbReader, x: Int, y: Int, w: Int, h: Int) {
        var control = reader.readU8()
        for (i in 0..3) {
            if (control and 1 != 0) tightInflaters[i] = null
            control = control shr 1
        }
        if (control > TIGHT_MAX_SUBENCODING) throw RfbException("Bad Tight sub-encoding $control")

        if (control == TIGHT_FILL) {
            val pixel = readPixelArgb(reader, tight = true)
            fb.fillRect(x, y, w, h, pixel)
            return
        }
        if (control == TIGHT_JPEG) {
            val length = readCompactLen(reader)
            if (length < 0 || length > 64 * 1024 * 1024) throw RfbException("Bad JPEG size $length")
            val bytes = reader.readBytes(length)
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, length)
                ?: throw RfbException("JPEG decode failed")
            try {
                val cw = minOf(w, bitmap.width)
                val ch = minOf(h, bitmap.height)
                val pixels = IntArray(cw * ch)
                bitmap.getPixels(pixels, 0, cw, 0, 0, cw, ch)
                fb.putBlock(x, y, cw, ch, pixels)
                if (cw < w || ch < h) {
                    fb.fillRect(x + cw, y, w - cw, h, 0xFF000000.toInt())
                    fb.fillRect(x, y + ch, w, h - ch, 0xFF000000.toInt())
                }
            } finally {
                bitmap.recycle()
            }
            return
        }

        var numColors = 0
        var useGradient = false
        var palette = IntArray(0)
        if (control and TIGHT_EXPLICIT_FILTER != 0) {
            val filterId = reader.readU8()
            when (filterId) {
                TIGHT_FILTER_PALETTE -> {
                    numColors = reader.readU8() + 1
                    palette = IntArray(numColors)
                    for (i in 0 until numColors) palette[i] = readPixelArgb(reader, tight = true)
                }
                TIGHT_FILTER_GRADIENT -> useGradient = true
                TIGHT_FILTER_COPY -> Unit
                else -> throw RfbException("Bad Tight filter $filterId")
            }
        }

        val rowSize = when {
            numColors == 2 -> (w + 7) / 8
            numColors > 0 -> w
            else -> w * tightPixelBytes
        }
        val dataSize = h * rowSize
        val data: ByteArray
        if (dataSize < TIGHT_MIN_TO_COMPRESS) {
            data = reader.readBytes(dataSize)
        } else {
            val compressedLength = readCompactLen(reader)
            if (compressedLength < 0 || compressedLength > 64 * 1024 * 1024) {
                throw RfbException("Bad Tight data size $compressedLength")
            }
            val compressed = reader.readBytes(compressedLength)
            val streamId = control and 0x03
            var inflater = tightInflaters[streamId]
            if (inflater == null || inflater.finished()) {
                inflater = Inflater()
                tightInflaters[streamId] = inflater
            }
            inflater.setInput(compressed)
            data = ByteArray(dataSize)
            inflateFully(inflater, data)
        }
        decodeTightData(x, y, w, h, data, palette, numColors, useGradient)
    }

    private fun inflateFully(inflater: Inflater, dst: ByteArray) {
        var offset = 0
        while (offset < dst.size) {
            val written = try {
                inflater.inflate(dst, offset, dst.size - offset)
            } catch (e: Exception) {
                throw RfbException("Tight inflate failed")
            }
            if (written == 0) {
                if (inflater.finished() || inflater.needsInput()) {
                    throw RfbException("Truncated Tight data")
                }
            }
            offset += written
        }
    }

    private fun decodeTightData(
        x: Int, y: Int, w: Int, h: Int,
        data: ByteArray, palette: IntArray, numColors: Int, useGradient: Boolean,
    ) {
        when {
            numColors == 2 -> {
                val rowBytes = (w + 7) / 8
                if (rowBuffer.size < w) rowBuffer = IntArray(w)
                val row = rowBuffer
                for (dy in 0 until h) {
                    for (dx in 0 until w) {
                        val byte = data[dy * rowBytes + dx / 8].toInt() and 0xFF
                        val bit = (byte shr (7 - (dx % 8))) and 1
                        row[dx] = palette[bit]
                    }
                    fb.putRow(x, y + dy, w, row.copyOf(w))
                }
            }
            numColors > 2 -> {
                if (rowBuffer.size < w) rowBuffer = IntArray(w)
                val row = rowBuffer
                for (dy in 0 until h) {
                    for (dx in 0 until w) {
                        row[dx] = palette[data[dy * w + dx].toInt() and 0xFF]
                    }
                    fb.putRow(x, y + dy, w, row.copyOf(w))
                }
            }
            useGradient -> decodeGradient(x, y, w, h, data)
            else -> {
                if (rowBuffer.size < w) rowBuffer = IntArray(w)
                val row = rowBuffer
                val bytes = tightPixelBytes
                for (dy in 0 until h) {
                    for (dx in 0 until w) {
                        val offset = (dy * w + dx) * bytes
                        row[dx] = toArgb(assemble(data, offset, bytes))
                    }
                    fb.putRow(x, y + dy, w, row.copyOf(w))
                }
            }
        }
    }

    private fun decodeGradient(x: Int, y: Int, w: Int, h: Int, buf: ByteArray) {
        // Classic Tight gradient filter: each byte is delta-coded against the
        // prediction from the pixel above and the pixel to the left. The
        // prediction runs on raw stream bytes (channel order is irrelevant
        // there); conversion to ARGB happens when reading the rebuilt row.
        if (tightPixelBytes != 3) throw RfbException("Gradient filter needs 32-bpp")
        val row = IntArray(w)
        val prevRow = ByteArray(w * 3)
        val thisRow = ByteArray(w * 3)
        val pix = ByteArray(3)
        for (dy in 0 until h) {
            for (c in 0..2) {
                pix[c] = (prevRow[c].toInt() + buf[dy * w * 3 + c].toInt()).toByte()
                thisRow[c] = pix[c]
            }
            row[0] = toArgb(assemble(thisRow, 0, 3))
            for (dx in 1 until w) {
                for (c in 0..2) {
                    var e = (prevRow[dx * 3 + c].toInt() and 0xFF) +
                        (pix[c].toInt() and 0xFF) -
                        (prevRow[(dx - 1) * 3 + c].toInt() and 0xFF)
                    if (e > 0xFF) e = 0xFF else if (e < 0) e = 0
                    pix[c] = (e + buf[(dy * w + dx) * 3 + c].toInt()).toByte()
                    thisRow[dx * 3 + c] = pix[c]
                }
                row[dx] = toArgb(assemble(thisRow, dx * 3, 3))
            }
            System.arraycopy(thisRow, 0, prevRow, 0, w * 3)
            fb.putRow(x, y + dy, w, row.copyOf(w))
        }
    }

    // -------------------------------------------------------------- ZRLE

    private fun decodeZrle(reader: RfbReader, x: Int, y: Int, w: Int, h: Int) {
        val length = reader.readS32()
        if (length < 0 || length > 64 * 1024 * 1024) throw RfbException("Bad ZRLE size $length")
        val compressed = reader.readBytes(length)
        zrleStream.feed(compressed)

        var ty = y
        while (ty < y + h) {
            val th = minOf(64, y + h - ty)
            var tx = x
            while (tx < x + w) {
                val tw = minOf(64, x + w - tx)
                decodeZrleTile(tx, ty, tw, th)
                tx += tw
            }
            ty += th
        }
    }

    private fun decodeZrleTile(tx: Int, ty: Int, tw: Int, th: Int) {
        val mode = zrleStream.readU8()
        val rle = mode and 128 != 0
        val palSize = mode and 127
        val palette = IntArray(palSize)
        for (i in 0 until palSize) {
            palette[i] = readPixelArgbFrom(zrleStream, tight = false)
        }
        if (palSize == 1) {
            fb.fillRect(tx, ty, tw, th, palette[0])
            return
        }
        val pixels = IntArray(tw * th)
        when {
            !rle && palSize == 0 -> {
                for (i in pixels.indices) pixels[i] = readPixelArgbFrom(zrleStream)
            }
            !rle -> {
                val bppp = when {
                    palSize > 16 -> 8
                    palSize > 4 -> 4
                    palSize > 2 -> 2
                    else -> 1
                }
                val mask = (1 shl bppp) - 1
                var ptr = 0
                for (row in 0 until th) {
                    var b = 0
                    var nbits = 0
                    var col = 0
                    while (col < tw) {
                        if (nbits == 0) {
                            b = zrleStream.readU8()
                            nbits = 8
                        }
                        nbits -= bppp
                        val index = (b shr nbits) and mask
                        pixels[ptr++] = palette[index]
                        col++
                    }
                }
            }
            palSize == 0 -> { // plain RLE
                var ptr = 0
                while (ptr < pixels.size) {
                    val pixel = readPixelArgbFrom(zrleStream)
                    var len = 1
                    var b: Int
                    do {
                        b = zrleStream.readU8()
                        len += b
                    } while (b == 255)
                    if (len > pixels.size - ptr) throw RfbException("ZRLE run overruns tile")
                    repeat(len) { pixels[ptr++] = pixel }
                }
            }
            else -> { // packed RLE
                var ptr = 0
                while (ptr < pixels.size) {
                    var index = zrleStream.readU8()
                    var len = 1
                    if (index and 128 != 0) {
                        var b: Int
                        do {
                            b = zrleStream.readU8()
                            len += b
                        } while (b == 255)
                        if (len > pixels.size - ptr) throw RfbException("ZRLE run overruns tile")
                    }
                    index = index and 127
                    val pixel = palette[index]
                    repeat(len) { pixels[ptr++] = pixel }
                }
            }
        }
        fb.putBlock(tx, ty, tw, th, pixels)
    }

    private interface ByteReader {
        fun readU8(): Int
        fun readInto(dst: ByteArray, offset: Int, count: Int)
    }

    /**
     * Continuous zlib inflater for ZRLE: one stream for the whole connection,
     * fed a fresh compressed chunk per rectangle. Leftover compressed bytes
     * stay inside the Inflater between rectangles (RFC 6143 §7.7.2).
     */
    private class InflaterReader : ByteReader {
        private val inflater = Inflater()
        private val chunks = ArrayDeque<ByteArray>()
        private var out = ByteArray(8192)
        private var outPos = 0
        private var outEnd = 0

        fun feed(chunk: ByteArray) {
            if (chunk.isNotEmpty()) chunks.addLast(chunk)
        }

        override fun readU8(): Int {
            ensure()
            return out[outPos++].toInt() and 0xFF
        }

        override fun readInto(dst: ByteArray, offset: Int, count: Int) {
            var written = 0
            while (written < count) {
                ensure()
                val available = outEnd - outPos
                val take = minOf(available, count - written)
                System.arraycopy(out, outPos, dst, offset + written, take)
                outPos += take
                written += take
            }
        }

        private fun ensure() {
            var guard = 0
            while (outPos >= outEnd) {
                if (++guard > 4096) throw IOException("ZRLE inflater made no progress")
                if (inflater.needsInput()) {
                    val next = chunks.removeFirstOrNull() ?: throw IOException("ZRLE data exhausted")
                    inflater.setInput(next)
                }
                outPos = 0
                outEnd = try {
                    inflater.inflate(out)
                } catch (e: Exception) {
                    throw RfbException("ZRLE inflate failed")
                }
                if (outEnd == 0 && inflater.finished()) {
                    throw IOException("ZRLE inflater finished unexpectedly")
                }
            }
        }
    }

    companion object {
        const val TIGHT_EXPLICIT_FILTER = 0x04
        const val TIGHT_FILL = 0x08
        const val TIGHT_JPEG = 0x09
        const val TIGHT_MAX_SUBENCODING = 0x09
        const val TIGHT_MIN_TO_COMPRESS = 12
        const val TIGHT_FILTER_COPY = 0
        const val TIGHT_FILTER_PALETTE = 1
        const val TIGHT_FILTER_GRADIENT = 2
    }
}
