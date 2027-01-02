package com.yukiorita.halfbrowser.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.yukiorita.halfbrowser.core.Codecs
import com.yukiorita.halfbrowser.core.VncProfile
import com.yukiorita.halfbrowser.core.VncProfileList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Encrypted storage for VNC profiles. A profile carries the server password,
 * so it is stored exactly like VPN profiles: AES-256-GCM behind the Android
 * Keystore, excluded from backup/device-transfer, never logged, and a failed
 * write never advances the in-memory list.
 */
class VncStore(context: Context) {

    private val appContext = context.applicationContext
    private val prefs: SharedPreferences? = runCatching {
        val masterKey = MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            appContext,
            FILE_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }.onFailure {
        Log.w(TAG, "Encrypted storage unavailable; VNC profiles will not be persisted")
    }.getOrNull()

    private val memory = mutableMapOf<String, String>()
    private val lock = Any()

    private val _profiles = MutableStateFlow(load())
    val profiles: StateFlow<List<VncProfile>> = _profiles.asStateFlow()

    private val _lastWriteFailed = MutableStateFlow(false)
    val lastWriteFailed: StateFlow<Boolean> = _lastWriteFailed.asStateFlow()

    val isPersistent: Boolean get() = prefs != null

    fun snapshot(): List<VncProfile> = _profiles.value

    fun find(id: String): VncProfile? = _profiles.value.firstOrNull { it.id == id }

    fun add(profile: VncProfile): VncProfile? {
        synchronized(lock) {
            val current = _profiles.value
            if (current.size >= MAX_PROFILES) return null
            if (current.any { it.id == profile.id }) return null
            val updated = current + profile
            if (!persist(updated)) return null
            _profiles.value = updated
            return profile
        }
    }

    fun update(profile: VncProfile): Boolean {
        synchronized(lock) {
            val current = _profiles.value
            if (current.none { it.id == profile.id }) return false
            val updated = current.map { if (it.id == profile.id) profile else it }
            if (!persist(updated)) return false
            _profiles.value = updated
            return true
        }
    }

    fun delete(id: String): Boolean {
        synchronized(lock) {
            val current = _profiles.value
            val updated = current.filterNot { it.id == id }
            if (updated.size == current.size) return false
            if (!persist(updated)) return false
            _profiles.value = updated
            return true
        }
    }

    private fun load(): List<VncProfile> {
        val raw = readRaw() ?: return emptyList()
        val decoded = runCatching {
            Codecs.json.decodeFromString(VncProfileList.serializer(), raw)
        }.getOrNull() ?: return emptyList()
        if (decoded.version !in 1..CURRENT_VERSION) return emptyList()
        return decoded.items
            .distinctBy { it.id }
            .filter { it.id.isNotBlank() && it.host.isNotBlank() }
            .map { item ->
                item.copy(
                    name = item.name.trim().take(80),
                    host = item.host.trim().take(255),
                    port = item.port.coerceIn(1, 65535),
                )
            }
            .take(MAX_PROFILES)
    }

    private fun readRaw(): String? {
        val store = prefs ?: return synchronized(lock) { memory[KEY_PROFILES] }
        return runCatching { store.getString(KEY_PROFILES, null) }
            .onFailure { Log.w(TAG, "VNC profile read failed") }
            .getOrNull()
    }

    private fun persist(profiles: List<VncProfile>): Boolean {
        val encoded = runCatching {
            Codecs.json.encodeToString(VncProfileList.serializer(), VncProfileList(items = profiles))
        }.getOrNull()
        if (encoded == null) {
            _lastWriteFailed.value = true
            return false
        }
        val store = prefs
        if (store == null) {
            memory[KEY_PROFILES] = encoded
            _lastWriteFileReset()
            return true
        }
        val ok = runCatching {
            store.edit().putString(KEY_PROFILES, encoded).commit()
        }.onFailure { Log.w(TAG, "VNC profile write failed") }.getOrDefault(false)
        if (!ok) {
            _lastWriteFailed.value = true
            Log.w(TAG, "VNC profile write failed (commit returned false)")
        } else {
            _lastWriteFailed.value = false
        }
        return ok
    }

    private fun _lastWriteFileReset() {
        _lastWriteFailed.value = false
    }

    companion object {
        private const val TAG = "VncStore"
        private const val FILE_NAME = "halfbrowser_vnc"
        private const val KEY_PROFILES = "vnc_profiles"
        private const val CURRENT_VERSION = 1
        const val MAX_PROFILES = 32
    }
}
