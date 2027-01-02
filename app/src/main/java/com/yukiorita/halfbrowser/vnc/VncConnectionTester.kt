/*
 * VNC connection test (GPL-3.0; see LICENSE).
 * Performs a full handshake + authentication against a draft profile and
 * reports the negotiated security type, then disconnects. Used by the
 * profile editor's "Test connection" button.
 */
package com.yukiorita.halfbrowser.vnc

import com.yukiorita.halfbrowser.core.VncProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object VncConnectionTester {
    /** Returns a short human-readable result: `VeNCrypt/TLS+VNC / 1920x1080`. */
    suspend fun test(profile: VncProfile): String = withContext(Dispatchers.IO) {
        val connection = RfbConnection(profile)
        try {
            val init = connection.connect()
            "${connection.negotiatedSecurity} / ${init.width}x${init.height} / ${init.name}"
        } catch (throwable: Throwable) {
            throw throwable
        } finally {
            connection.close()
        }
    }
}
