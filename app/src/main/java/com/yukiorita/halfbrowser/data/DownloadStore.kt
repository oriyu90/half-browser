package com.yukiorita.halfbrowser.data

import android.content.Context
import com.yukiorita.halfbrowser.core.Codecs
import com.yukiorita.halfbrowser.core.DownloadRecord
import com.yukiorita.halfbrowser.core.DownloadRecordList
import com.yukiorita.halfbrowser.core.DownloadStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Persistent list of downloads (the rows shown by the downloads screen).
 * One JSON blob under one lock, same shape as [BookmarkRepository]; progress
 * updates are throttled by the engine before they reach here.
 */
class DownloadStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val lock = Any()
    private val _items = MutableStateFlow(load())
    val items: StateFlow<List<DownloadRecord>> = _items.asStateFlow()

    fun snapshot(): List<DownloadRecord> = _items.value

    fun find(id: String): DownloadRecord? = _items.value.firstOrNull { it.id == id }

    fun activeCount(): Int = _items.value.count { it.isActive }

    fun upsert(record: DownloadRecord) {
        mutate { current ->
            val updated = (listOf(record) + current.filterNot { it.id == record.id })
                .sortedByDescending { it.createdAt }
                .take(MAX_RECORDS)
            updated
        }
    }

    fun updateProgress(id: String, downloadedBytes: Long, totalBytes: Long) {
        mutate { current ->
            current.map { item ->
                if (item.id == id) {
                    item.copy(
                        downloadedBytes = downloadedBytes,
                        totalBytes = if (totalBytes > 0) totalBytes else item.totalBytes,
                        status = DownloadStatus.RUNNING,
                        updatedAt = System.currentTimeMillis(),
                    )
                } else {
                    item
                }
            }
        }
    }

    fun update(
        id: String,
        status: DownloadStatus? = null,
        downloadedBytes: Long? = null,
        totalBytes: Long? = null,
        savedUri: String? = null,
        errorReason: String? = null,
        fileName: String? = null,
        mimeType: String? = null,
    ) {
        mutate { current ->
            current.map { item ->
                if (item.id != id) item else item.copy(
                    status = status ?: item.status,
                    downloadedBytes = downloadedBytes ?: item.downloadedBytes,
                    totalBytes = totalBytes ?: item.totalBytes,
                    savedUri = savedUri ?: item.savedUri,
                    errorReason = errorReason ?: item.errorReason,
                    fileName = fileName ?: item.fileName,
                    mimeType = mimeType ?: item.mimeType,
                    updatedAt = System.currentTimeMillis(),
                )
            }
        }
    }

    fun remove(id: String) {
        mutate { current -> current.filterNot { it.id == id } }
    }

    fun clearFinished() {
        mutate { current -> current.filter { it.isActive } }
    }

    /** Names already taken on disk by this app's downloads (collision base). */
    fun existingFileNames(): Set<String> = _items.value.map { it.fileName }.toSet()

    private fun load(): List<DownloadRecord> {
        val raw = prefs.getString(KEY_ITEMS, null) ?: return emptyList()
        val decoded = runCatching {
            Codecs.json.decodeFromString(DownloadRecordList.serializer(), raw)
        }.getOrNull() ?: return emptyList()
        if (decoded.version !in 1..CURRENT_VERSION) return emptyList()
        // A row left RUNNING/QUEUED by a dead process is not running any more.
        return decoded.items
            .distinctBy { it.id }
            .filter { it.id.isNotBlank() && it.fileName.isNotBlank() }
            .map { item ->
                if (item.isActive) {
                    item.copy(status = DownloadStatus.FAILED, errorReason = "interrupted")
                } else {
                    item
                }
            }
            .take(MAX_RECORDS)
    }

    private fun mutate(transform: (List<DownloadRecord>) -> List<DownloadRecord>) {
        synchronized(lock) {
            val updated = transform(_items.value)
            if (updated == _items.value) return
            val encoded = runCatching {
                Codecs.json.encodeToString(
                    DownloadRecordList.serializer(),
                    DownloadRecordList(items = updated),
                )
            }.getOrDefault("")
            if (encoded.isNotBlank()) {
                prefs.edit().putString(KEY_ITEMS, encoded).apply()
            }
            _items.value = updated
        }
    }

    companion object {
        private const val PREFS_NAME = "halfbrowser_downloads"
        private const val KEY_ITEMS = "items_json"
        private const val CURRENT_VERSION = 1
        const val MAX_RECORDS = 200
    }
}
