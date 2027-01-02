package com.yukiorita.halfbrowser.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.yukiorita.halfbrowser.HalfBrowserApplication

/** Handles the "cancel" action on download progress notifications. */
class DownloadActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != DownloadEngine.ACTION_CANCEL) return
        val id = intent.getStringExtra(DownloadEngine.EXTRA_ID) ?: return
        runCatching {
            (context.applicationContext as? HalfBrowserApplication)
                ?.container
                ?.downloads
                ?.cancel(id)
        }
    }
}
