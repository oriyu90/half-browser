package com.yukiorita.halfbrowser.ui.downloads

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.FileDownloadOff
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Description
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yukiorita.halfbrowser.AppContainer
import com.yukiorita.halfbrowser.R
import com.yukiorita.halfbrowser.core.DownloadRecord
import com.yukiorita.halfbrowser.core.DownloadStatus
import com.yukiorita.halfbrowser.data.DownloadEngine
import java.text.DateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsScreen(
    container: AppContainer,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val records by container.downloadsStore.items.collectAsStateWithLifecycle()
    var deleteTarget by remember { mutableStateOf<DownloadRecord?>(null) }
    var deleteFileToo by remember { mutableStateOf(true) }

    fun open(record: DownloadRecord) {
        val intent = DownloadEngine.openIntent(context, record) ?: return
        runCatching { context.startActivity(intent) }
    }

    fun share(record: DownloadRecord) {
        val intent = DownloadEngine.shareIntent(context, record) ?: return
        runCatching { context.startActivity(Intent.createChooser(intent, null)) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.downloads_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_back),
                        )
                    }
                },
                actions = {
                    if (records.any { !it.isActive }) {
                        TextButton(onClick = { container.downloads.clearFinished() }) {
                            Text(stringResource(R.string.downloads_clear_finished))
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        if (records.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(32.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        Icons.Filled.FileDownloadOff,
                        contentDescription = null,
                        modifier = Modifier.size(48.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(16.dp))
                    Text(
                        text = stringResource(R.string.downloads_empty_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.downloads_empty_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentPadding = PaddingValues(vertical = 8.dp),
            ) {
                items(records, key = { it.id }) { record ->
                    DownloadRow(
                        record = record,
                        onOpen = { open(record) },
                        onShare = { share(record) },
                        onCancel = { container.downloads.cancel(record.id) },
                        onRetry = { container.downloads.retry(record.id) },
                        onDelete = {
                            deleteTarget = record
                            deleteFileToo = record.savedUri.isNotBlank()
                        },
                    )
                    HorizontalDivider()
                }
            }
        }
    }

    deleteTarget?.let { record ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text(stringResource(R.string.downloads_delete_title)) },
            text = {
                Text(
                    stringResource(
                        if (deleteFileToo) R.string.downloads_delete_file_message
                        else R.string.downloads_delete_record_message,
                        record.fileName,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        container.downloads.deleteRecord(record.id, deleteFileToo)
                        deleteTarget = null
                    },
                ) {
                    Text(stringResource(R.string.action_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

@Composable
private fun DownloadRow(
    record: DownloadRecord,
    onOpen: () -> Unit,
    onShare: () -> Unit,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                iconForMime(record.mimeType),
                contentDescription = null,
                modifier = Modifier.size(28.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = record.fileName,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = metaLine(record),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (record.isActive) {
            val progress = record.progress
            if (progress != null) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
        if (record.status == DownloadStatus.FAILED) {
            Text(
                text = stringResource(errorReasonText(record.errorReason)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
            when {
                record.isActive -> {
                    IconButton(onClick = onCancel) {
                        Icon(
                            Icons.Filled.Cancel,
                            contentDescription = stringResource(R.string.action_cancel),
                        )
                    }
                }
                record.status == DownloadStatus.COMPLETED -> {
                    if (record.savedUri.isNotBlank()) {
                        IconButton(onClick = onOpen) {
                            Icon(
                                Icons.Filled.OpenInNew,
                                contentDescription = stringResource(R.string.downloads_open),
                            )
                        }
                        IconButton(onClick = onShare) {
                            Icon(
                                Icons.Filled.Share,
                                contentDescription = stringResource(R.string.action_share),
                            )
                        }
                    }
                }
                record.status == DownloadStatus.FAILED -> {
                    IconButton(onClick = onRetry) {
                        Icon(
                            Icons.Filled.Refresh,
                            contentDescription = stringResource(R.string.action_retry),
                        )
                    }
                }
            }
            if (!record.isActive) {
                IconButton(onClick = onDelete) {
                    Icon(
                        Icons.Filled.Delete,
                        contentDescription = stringResource(R.string.action_delete),
                    )
                }
            }
        }
    }
}

@Composable
private fun metaLine(record: DownloadRecord): String {
    val locale = Locale.getDefault()
    val sizeText = when {
        record.totalBytes > 0 -> formatBytes(record.downloadedBytes, locale) +
            " / " + formatBytes(record.totalBytes, locale)
        record.downloadedBytes > 0 -> formatBytes(record.downloadedBytes, locale)
        else -> ""
    }
    val date = remember(record.createdAt) {
        if (record.createdAt > 0) {
            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                .format(Date(record.createdAt))
        } else {
            ""
        }
    }
    val statusText = stringResource(
        when (record.status) {
            DownloadStatus.QUEUED -> R.string.downloads_status_queued
            DownloadStatus.RUNNING -> R.string.downloads_status_running
            DownloadStatus.COMPLETED -> R.string.downloads_status_completed
            DownloadStatus.FAILED -> R.string.downloads_status_failed
            DownloadStatus.CANCELLED -> R.string.downloads_status_cancelled
        },
    )
    return listOf(record.sourceHost, sizeText, statusText, date)
        .filter { it.isNotBlank() }
        .joinToString(" · ")
}

private fun formatBytes(bytes: Long, locale: Locale): String {
    if (bytes < 1024) return "$bytes B"
    val units = arrayOf("KiB", "MiB", "GiB", "TiB")
    var value = bytes.toDouble() / 1024.0
    var unit = units[0]
    for (i in units.indices) {
        unit = units[i]
        if (value < 1024 || i == units.lastIndex) break
        value /= 1024.0
    }
    return String.format(locale, "%.1f %s", value, unit)
}

private fun errorReasonText(reason: String): Int = when {
    reason == "network" -> R.string.downloads_error_network
    reason == "cancelled" -> R.string.downloads_error_cancelled
    reason == "interrupted" -> R.string.downloads_error_interrupted
    reason == "no_source" -> R.string.downloads_error_no_source
    reason == "too_large" -> R.string.downloads_error_too_large
    reason == "io" -> R.string.downloads_error_io
    reason.startsWith("http_") -> R.string.downloads_error_http
    reason.startsWith("blob") -> R.string.downloads_error_blob
    else -> R.string.downloads_error_generic
}

private fun iconForMime(mimeType: String): ImageVector = when {
    mimeType.startsWith("image/") -> Icons.Filled.Image
    mimeType.startsWith("video/") -> Icons.Filled.Videocam
    mimeType.startsWith("audio/") -> Icons.Filled.MusicNote
    mimeType == "application/pdf" -> Icons.Filled.Description
    else -> Icons.Filled.DownloadDone
}

