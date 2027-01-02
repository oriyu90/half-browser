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

/** bVNC-compatible pointer input modes. */
enum class VncInputMode {
    /** Relative movement with acceleration (bVNC TOUCHPAD_MODE). */
    TOUCHPAD,

    /** Absolute movement; two-finger swipe scrolls; fling pans when zoomed. */
    DIRECT_SWIPE_PAN,

    /** Absolute movement; long-press pans when zoomed. */
    DIRECT_DRAG_PAN,

    /** One-thumb operation with an action cluster on long-press. */
    SINGLE_HANDED,
}

/** bVNC-compatible scaling modes. */
enum class VncScalingMode {
    /** Pinch zoom + pan (bVNC Zoomable), the default. */
    ZOOMABLE,

    /** Always fit the whole desktop (bVNC FitToScreen); pinch disabled. */
    FIT_TO_SCREEN,

    /** 1:1 pixels (bVNC OneToOne). */
    ONE_TO_ONE,
}

@Serializable
data class VncInputDefaults(
    /** Legacy flag kept so older stored profiles still decode. */
    val touchpadMode: Boolean = true,
    val inputMode: VncInputMode = VncInputMode.TOUCHPAD,
    val scalingMode: VncScalingMode = VncScalingMode.ZOOMABLE,
    val sensitivityPercent: Int = 100,
    val autoReconnect: Boolean = true,
    val clipboardSync: Boolean = true,
    /** Hardware/system Back sends Escape to the server (bVNC behaviour). */
    val backAsEscape: Boolean = true,
    /** Ignore pointer/keyboard input (still allows pan/zoom gestures). */
    val viewOnly: Boolean = false,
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
