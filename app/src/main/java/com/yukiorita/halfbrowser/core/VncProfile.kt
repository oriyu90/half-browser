package com.yukiorita.halfbrowser.core

import kotlinx.serialization.Serializable

/** How the client picks a security type (see ADR-0023). UI labels live in strings. */
enum class VncSecurityMode {
    /** Prefer VeNCrypt (TLS) when offered, then VNC auth, then None. */
    AUTO,

    /** VNC challenge-response only (no TLS). */
    VNC_ONLY,

    /** VeNCrypt/TLS only; fail if the server does not offer it. */
    ENCRYPTED_ONLY,

    /** No authentication (server must offer None). */
    NONE,
}

/** Requested pixel format bit depth. 16-bit suits slow links (bVNC style). */
enum class VncColorDepth {
    COLOR32,
    COLOR16,
}

@Serializable
data class VncInputDefaults(
    val touchpadMode: Boolean = true,
    val sensitivityPercent: Int = 100,
    val autoReconnect: Boolean = true,
    val clipboardSync: Boolean = true,
)

/**
 * A saved VNC connection. The password is a secret: profiles (password
 * included) live in the encrypted [com.yukiorita.halfbrowser.data.VncStore]
 * and are excluded from backup/device-transfer like VPN profiles.
 * The home tile label is derived as `{name}+VNC`.
 */
@Serializable
data class VncProfile(
    val id: String,
    val name: String,
    val host: String,
    val port: Int = 5900,
    val password: String = "",
    val securityMode: VncSecurityMode = VncSecurityMode.AUTO,
    val colorDepth: VncColorDepth = VncColorDepth.COLOR32,
    /** Accept a self-signed TLS certificate after showing its fingerprint once. */
    val trustSelfSignedTls: Boolean = false,
    val trustedTlsFingerprintSha256: String = "",
    val input: VncInputDefaults = VncInputDefaults(),
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
) {
    /** Home tile / title label, e.g. `MyPC+VNC`. */
    val displayName: String
        get() = if (name.isBlank()) host else name

    val tileLabel: String
        get() = "$displayName+VNC"
}

@Serializable
data class VncProfileList(
    val version: Int = 1,
    val items: List<VncProfile> = emptyList(),
)
