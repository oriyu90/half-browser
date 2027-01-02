package com.yukiorita.halfbrowser.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadRulesTest {

    @Test
    fun `file name comes from content disposition`() {
        assertEquals(
            "report.pdf",
            DownloadRules.guessFileName(
                "https://example.test/dl?id=42",
                "attachment; filename=\"report.pdf\"",
                "application/pdf",
            ),
        )
    }

    @Test
    fun `rfc5987 filename star wins and decodes utf8`() {
        val header = "attachment; filename*=UTF-8''%E8%B3%87%E6%96%99.pdf; filename=\"fallback.pdf\""
        assertEquals("資料.pdf", DownloadRules.contentDispositionFilename(header))
    }

    @Test
    fun `file name falls back to url segment`() {
        assertEquals(
            "archive.zip",
            DownloadRules.contentDispositionFilename(null) ?: DownloadRules.guessFileName(
                "https://example.test/files/archive.zip?token=abc#frag",
                null,
                "application/zip",
            ),
        )
    }

    @Test
    fun `extension is added from mime when missing`() {
        assertEquals(
            "download.pdf",
            DownloadRules.guessFileName("https://example.test/download?x=1", null, "application/pdf"),
        )
        assertEquals(
            "photo.jpg",
            DownloadRules.guessFileName("https://example.test/photo", null, "image/jpeg"),
        )
    }

    @Test
    fun `existing extension is kept`() {
        assertEquals(
            "data.csv",
            DownloadRules.guessFileName("https://example.test/data.csv", null, "text/csv"),
        )
    }

    @Test
    fun `sanitize strips paths illegal chars and leading dots`() {
        assertEquals("evil_name.txt", DownloadRules.sanitizeFileName("../../evil:name.txt"))
        assertEquals("download", DownloadRules.sanitizeFileName("..."))
        assertEquals("download", DownloadRules.sanitizeFileName(""))
        assertEquals("download", DownloadRules.sanitizeFileName(null))
        assertTrue(DownloadRules.sanitizeFileName("a".repeat(500) + ".txt").length <= 200)
    }

    @Test
    fun `collision resolves with numeric suffix`() {
        assertEquals(
            "report (1).pdf",
            DownloadRules.resolveCollision("report.pdf", setOf("report.pdf")),
        )
        assertEquals(
            "report (2).pdf",
            DownloadRules.resolveCollision("report.pdf", setOf("report.pdf", "report (1).pdf")),
        )
        assertEquals(
            "other.pdf",
            DownloadRules.resolveCollision("other.pdf", setOf("report.pdf")),
        )
    }

    @Test
    fun `data url base64 decodes`() {
        val payload = DownloadRules.decodeDataUrl("data:text/plain;base64,SGVsbG8sIFdvcmxkIQ==")
        assertEquals("text/plain", payload?.mimeType)
        assertEquals("Hello, World!", String(payload!!.bytes, Charsets.UTF_8))
    }

    @Test
    fun `data url percent encoded decodes`() {
        val payload = DownloadRules.decodeDataUrl("data:text/plain,Hello%20World")
        assertEquals("Hello World", String(payload!!.bytes, Charsets.UTF_8))
    }

    @Test
    fun `data url rejects garbage and non data urls`() {
        assertNull(DownloadRules.decodeDataUrl("https://example.test/x"))
        assertNull(DownloadRules.decodeDataUrl("data:text/plain;base64,%%%not-base64%%%"))
        assertNull(DownloadRules.decodeDataUrl("data:no-comma"))
    }

    @Test
    fun `scheme helpers`() {
        assertTrue(DownloadRules.isBlobUrl("blob:https://example.test/1234"))
        assertTrue(DownloadRules.isDataUrl("DATA:text/plain,hi"))
        assertTrue(DownloadRules.isWebUrl("HTTPS://example.test/"))
        assertTrue(!DownloadRules.isWebUrl("blob:https://example.test/1"))
    }

    @Test
    fun `url file name is percent decoded`() {
        assertEquals(
            "資料 1.pdf",
            DownloadRules.fileNameFromUrl("https://example.test/%E8%B3%87%E6%96%99%201.pdf?dl=1"),
        )
    }
}
