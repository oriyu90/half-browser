package com.yukiorita.halfbrowser.data

import com.yukiorita.halfbrowser.core.AuthAttemptTracker
import com.yukiorita.halfbrowser.core.StoredCredential
import java.util.concurrent.ConcurrentHashMap

/**
 * Process-memory cache of HTTP-auth credentials the user entered in this
 * app session, mirroring what a desktop browser keeps in its auth cache.
 *
 * Nothing here is persisted: entries die with the process. The download
 * engine consults this after the encrypted [CredentialStore] so a file
 * behind the sign-in the user just completed in the browser downloads
 * instead of failing with 401 — without forcing the user to tick
 * "save this sign-in" (which remains the only path to disk storage).
 */
object SessionAuthCache {

    private val entries = ConcurrentHashMap<String, StoredCredential>()

    fun put(scheme: String, host: String, port: Int, realm: String, username: String, password: String) {
        if (username.isBlank()) return
        val key = AuthAttemptTracker.keyOf(scheme, host, port, realm)
        entries[key] = StoredCredential(
            host = host.lowercase(),
            realm = realm,
            username = username,
            password = password,
            scheme = scheme.lowercase(),
            port = port,
        )
    }

    fun find(scheme: String, host: String, port: Int, realm: String): StoredCredential? {
        // Exact realm first, then any realm for the same host (servers often
        // 401 a download URL with a slightly different realm string).
        entries[AuthAttemptTracker.keyOf(scheme, host, port, realm)]?.let { return it }
        val prefix = AuthAttemptTracker.keyOf(scheme, host, port, "")
        return entries.entries.firstOrNull { it.key.startsWith(prefix) }?.value
    }

    fun clear() {
        entries.clear()
    }
}
