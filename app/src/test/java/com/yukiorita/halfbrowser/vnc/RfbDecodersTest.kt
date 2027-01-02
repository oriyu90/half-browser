package com.yukiorita.halfbrowser.vnc

import com.yukiorita.halfbrowser.core.VncColorDepth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.zip.Deflater

private class FakeFramebuffer(
    override val width: Int,
    override val height: Int,
) : Framebuffer {
    val pixels = IntArray(width * height)

    override fun fillRect(x: Int, y: Int, w: Int, h: Int, argb: Int) {
        for (dy in y until (y + h).coerceAtMost(height)) {
            for (dx in x until (x + w).coerceAtMost(width)) {
                if (dx >= 0 && dy >= 0) pixels[dy * width + dx] = argb
            }
        }
    }

    override fun putRow(x: Int, y: Int, w: Int, row: IntArray) {
        if (y !in 0 until height) return
        for (dx in 0 until w) {
            val px = x + dx
            if (px in 0 until width && dx < row.size) pixels[y * width + px] = row[dx]
        }
    }

    override fun copyRect(sx: Int, sy: Int, x: Int, y: Int, w: Int, h: Int) {
        val snapshot = pixels.copyOf()
        for (dy in 0 until h) {
            for (dx in 0 until w) {
                val tx = x + dx
                val ty = y + dy
                val sxp = sx + dx
                val syp = sy + dy
                if (tx in 0 until width && ty in 0 until height &&
                    sxp in 0 until width && syp in 0 until height
                ) {
                    pixels[ty * width + tx] = snapshot[syp * width + sxp]
                }
            }
        }
    }
}

class RfbDecodersTest {

    private fun readerOf(bytes: ByteArray): RfbReader =
        RfbReader(DataInputStream(ByteArrayInputStream(bytes)))

    private fun argb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    /** Writes one 32-bpp LE pixel (BB GG RR 00). */
    private fun writePixel32(out: DataOutputStream, r: Int, g: Int, b: Int) {
        out.writeByte(b); out.writeByte(g); out.writeByte(r); out.writeByte(0)
    }

    /** Writes one Tight pixel (BB GG RR). */
    private fun writeTightPixel(out: DataOutputStream, r: Int, g: Int, b: Int) {
        out.writeByte(b); out.writeByte(g); out.writeByte(r)
    }

    private fun format32() = PixelFormat.requested(VncColorDepth.COLOR32)

    @Test
    fun `pixel format 16bpp conversion`() {
        val f = PixelFormat.requested(VncColorDepth.COLOR16)
        assertEquals(argb(255, 255, 255), f.toArgb(0xFFFF))
        assertEquals(argb(255, 0, 0), f.toArgb(0xF800))
        assertEquals(argb(0, 255, 0), f.toArgb(0x07E0))
        assertEquals(argb(0, 0, 255), f.toArgb(0x001F))
    }

    @Test
    fun `raw rect decodes`() {
        val out = ByteArrayOutputStream()
        val dos = DataOutputStream(out)
        writePixel32(dos, 0x30, 0x20, 0x10)
        writePixel32(dos, 0xFF, 0x00, 0x00)
        val fb = FakeFramebuffer(4, 2)
        val decoders = RfbDecoders(format32(), fb)
        val result = decoders.decodeRect(readerOf(out.toByteArray()), 1, 1, 2, 1, RfbConnection.ENC_RAW)
        assertEquals(DecodeResult.PIXELS, result)
        assertEquals(argb(0x30, 0x20, 0x10), fb.pixels[1 * 4 + 1])
        assertEquals(argb(0xFF, 0, 0), fb.pixels[1 * 4 + 2])
    }

    @Test
    fun `copyrect copies`() {
        val out = ByteArrayOutputStream()
        val dos = DataOutputStream(out)
        dos.writeShort(0); dos.writeShort(0)
        val fb = FakeFramebuffer(4, 2)
        fb.fillRect(0, 0, 2, 1, argb(10, 20, 30))
        val decoders = RfbDecoders(format32(), fb)
        decoders.decodeRect(readerOf(out.toByteArray()), 2, 1, 2, 1, RfbConnection.ENC_COPYRECT)
        assertEquals(argb(10, 20, 30), fb.pixels[1 * 4 + 2])
        assertEquals(argb(10, 20, 30), fb.pixels[1 * 4 + 3])
    }

    @Test
    fun `rre background and subrect`() {
        val out = ByteArrayOutputStream()
        val dos = DataOutputStream(out)
        dos.writeInt(1)
        writePixel32(dos, 0, 0, 0) // background black
        writePixel32(dos, 255, 255, 255) // subrect white
        dos.writeShort(1); dos.writeShort(1); dos.writeShort(2); dos.writeShort(1)
        val fb = FakeFramebuffer(8, 4)
        val decoders = RfbDecoders(format32(), fb)
        decoders.decodeRect(readerOf(out.toByteArray()), 0, 0, 4, 2, RfbConnection.ENC_RRE)
        assertEquals(argb(0, 0, 0), fb.pixels[0])
        assertEquals(argb(255, 255, 255), fb.pixels[1 * 8 + 1])
        assertEquals(argb(255, 255, 255), fb.pixels[1 * 8 + 2])
        assertEquals(argb(0, 0, 0), fb.pixels[1 * 8 + 3])
    }

    @Test
    fun `hextile background specified with fg subrect`() {
        val out = ByteArrayOutputStream()
        val dos = DataOutputStream(out)
        // one tile 4x2: BackgroundSpecified(2) | ForegroundSpecified(4) | AnySubrects(8)
        dos.writeByte(2 or 4 or 8)
        writePixel32(dos, 10, 0, 0) // bg
        writePixel32(dos, 0, 20, 0) // fg
        dos.writeByte(1) // one subrect
        dos.writeByte(0x01) // sx=0, sy=1
        dos.writeByte(0x10) // sw=2, sh=1
        val fb = FakeFramebuffer(4, 2)
        val decoders = RfbDecoders(format32(), fb)
        decoders.decodeRect(readerOf(out.toByteArray()), 0, 0, 4, 2, RfbConnection.ENC_HEXTILE)
        assertEquals(argb(10, 0, 0), fb.pixels[0])
        assertEquals(argb(0, 20, 0), fb.pixels[1 * 4 + 0])
        assertEquals(argb(0, 20, 0), fb.pixels[1 * 4 + 1])
        assertEquals(argb(10, 0, 0), fb.pixels[1 * 4 + 3])
    }

    @Test
    fun `tight fill`() {
        val out = ByteArrayOutputStream()
        val dos = DataOutputStream(out)
        dos.writeByte(0x80) // sub-encoding 8 (Fill) in high nibble
        writeTightPixel(dos, 1, 2, 3)
        val fb = FakeFramebuffer(4, 2)
        val decoders = RfbDecoders(format32(), fb)
        decoders.decodeRect(readerOf(out.toByteArray()), 0, 0, 4, 2, RfbConnection.ENC_TIGHT)
        assertTrue(fb.pixels.all { it == argb(1, 2, 3) })
    }

    @Test
    fun `tight palette mono`() {
        val out = ByteArrayOutputStream()
        val dos = DataOutputStream(out)
        dos.writeByte(0x40) // explicit filter, stream 0
        dos.writeByte(1) // palette filter
        dos.writeByte(1) // numColors = 2
        writeTightPixel(dos, 0, 0, 0)
        writeTightPixel(dos, 255, 255, 255)
        dos.writeByte(0b10101010)
        val fb = FakeFramebuffer(8, 1)
        val decoders = RfbDecoders(format32(), fb)
        decoders.decodeRect(readerOf(out.toByteArray()), 0, 0, 8, 1, RfbConnection.ENC_TIGHT)
        val expected = listOf(
            argb(255, 255, 255), argb(0, 0, 0), argb(255, 255, 255), argb(0, 0, 0),
            argb(255, 255, 255), argb(0, 0, 0), argb(255, 255, 255), argb(0, 0, 0),
        )
        assertEquals(expected, fb.pixels.toList())
    }

    @Test
    fun `tight zlib raw`() {
        val pixels = listOf(
            Triple(255, 0, 0), Triple(0, 255, 0), Triple(0, 0, 255), Triple(9, 8, 7),
        )
        val rawOut = ByteArrayOutputStream()
        val rawDos = DataOutputStream(rawOut)
        pixels.forEach { (r, g, b) -> writeTightPixel(rawDos, r, g, b) }
        val compressed = deflate(rawOut.toByteArray())

        val out = ByteArrayOutputStream()
        val dos = DataOutputStream(out)
        dos.writeByte(0x00) // stream 0, copy filter (implicit), zlib
        dos.writeByte(compressed.size) // compact length (< 128)
        dos.write(compressed)
        val fb = FakeFramebuffer(4, 1)
        val decoders = RfbDecoders(format32(), fb)
        decoders.decodeRect(readerOf(out.toByteArray()), 0, 0, 4, 1, RfbConnection.ENC_TIGHT)
        val expected = pixels.map { (r, g, b) -> argb(r, g, b) }
        assertEquals(expected, fb.pixels.toList())
    }

    @Test
    fun `zrle solid and raw tiles share one zlib stream`() {
        // One continuous deflater, sync-flushed per rectangle (as servers do).
        val deflater = Deflater()
        fun chunk(data: ByteArray): ByteArray {
            deflater.setInput(data)
            val buf = ByteArray(1024)
            val n = deflater.deflate(buf, 0, buf.size, Deflater.SYNC_FLUSH)
            return buf.copyOf(n)
        }
        // Rect 1: 2x1 solid tile: mode=1 (palette size 1), one cpixel (red).
        val rect1Data = ByteArrayOutputStream().also { bos ->
            val d = DataOutputStream(bos)
            d.writeByte(1)
            writePixel32(d, 255, 0, 0)
        }.toByteArray()
        // Rect 2: 2x1 raw tile: mode=0, two cpixels (green, blue).
        val rect2Data = ByteArrayOutputStream().also { bos ->
            val d = DataOutputStream(bos)
            d.writeByte(0)
            writePixel32(d, 0, 255, 0)
            writePixel32(d, 0, 0, 255)
        }.toByteArray()
        val c1 = chunk(rect1Data)
        val c2 = chunk(rect2Data)
        deflater.end()

        val stream = ByteArrayOutputStream()
        val dos = DataOutputStream(stream)
        dos.writeInt(c1.size); dos.write(c1)
        dos.writeInt(c2.size); dos.write(c2)

        val fb = FakeFramebuffer(4, 1)
        val decoders = RfbDecoders(format32(), fb)
        val reader = readerOf(stream.toByteArray())
        decoders.decodeRect(reader, 0, 0, 2, 1, RfbConnection.ENC_ZRLE)
        decoders.decodeRect(reader, 2, 0, 2, 1, RfbConnection.ENC_ZRLE)
        assertEquals(argb(255, 0, 0), fb.pixels[0])
        assertEquals(argb(255, 0, 0), fb.pixels[1])
        assertEquals(argb(0, 255, 0), fb.pixels[2])
        assertEquals(argb(0, 0, 255), fb.pixels[3])
    }

    private fun deflate(data: ByteArray): ByteArray {
        val deflater = Deflater()
        deflater.setInput(data)
        deflater.finish()
        val buf = ByteArray(4096)
        val n = deflater.deflate(buf)
        deflater.end()
        return buf.copyOf(n)
    }
}
