package com.yukiorita.halfbrowser.core

import kotlinx.serialization.Serializable

enum class DownloadStatus {
    QUEUED,
    RUNNING,
    COMPLETED,
    FAILED,
    CANCELLED,
}

/**
 * One row in the downloads list. [savedUri] is a `content://` MediaStore URI
 * (API 29+) or a `file://` path below API 29 — always stored as the string the
 * platform already produced, so opening never needs a permission round-trip.
 */
@Serializable
data class DownloadRecord(
    val id: String,
    val fileName: String,
    val mimeType: String = "application/octet-stream",
    /** Host the download came from (display only; never a credential). */
    val sourceHost: String = "",
    /** Original URL when it is safe to keep (http/https). Empty for blob/data. */
    val sourceUrl: String = "",
    val refererUrl: String = "",
    /** -1 when the server did not say. */
    val totalBytes: Long = -1L,
    val downloadedBytes: Long = 0L,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val savedUri: String = "",
    /** Short machine reason for FAILED rows; mapped to a localised string in UI. */
    val errorReason: String = "",
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
) {
    val isActive: Boolean get() = status == DownloadStatus.QUEUED || status == DownloadStatus.RUNNING

    /** 0..1 progress, or null when total size is unknown. */
    val progress: Float?
        get() = if (totalBytes > 0) {
            (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
        } else {
            null
        }
}

@Serializable
data class DownloadRecordList(
    val version: Int = 1,
    val items: List<DownloadRecord> = emptyList(),
)
