package com.yukiorita.halfbrowser.core

/**
 * Android key codes (numeric values mirror `android.view.KeyEvent`) mapped to
 * X11 keysyms for RFB KeyEvents. Numeric constants keep this file free of
 * Android imports so the JVM tests exercise the table directly — the UI layer
 * passes `KeyEvent.keyCode` straight in.
 *
 * Behaviour notes (matching bVNC):
 *  - Printable keys with no Ctrl/Alt/Meta go through the IME-composed unicode
 *    character ([unicodeToKeysym]).
 *  - With a modifier held, keys resolve through this table so Ctrl+A sends
 *    keysym `a` plus a separate Ctrl key-down (the server applies the modifier).
 */
object VncKeys {
    // Android key codes used below.
    const val KEYCODE_A = 29
    const val KEYCODE_0 = 7
    const val KEYCODE_SPACE = 62
    const val KEYCODE_ENTER = 66
    const val KEYCODE_DEL = 67
    const val KEYCODE_MINUS = 69
    const val KEYCODE_EQUALS = 70
    const val KEYCODE_LEFT_BRACKET = 71
    const val KEYCODE_RIGHT_BRACKET = 72
    const val KEYCODE_SEMICOLON = 74
    const val KEYCODE_APOSTROPHE = 75
    const val KEYCODE_SLASH = 76
    const val KEYCODE_BACKSLASH = 73
    const val KEYCODE_COMMA = 55
    const val KEYCODE_PERIOD = 56
    const val KEYCODE_TAB = 61
    const val KEYCODE_ESCAPE = 111
    const val KEYCODE_FORWARD_DEL = 112
    const val KEYCODE_INSERT = 124
    const val KEYCODE_PAGE_UP = 92
    const val KEYCODE_PAGE_DOWN = 93
    const val KEYCODE_HOME = 122
    const val KEYCODE_END = 123
    const val KEYCODE_MOVE_HOME = 121
    const val KEYCODE_MOVE_END = 88
    const val KEYCODE_DPAD_UP = 19
    const val KEYCODE_DPAD_DOWN = 20
    const val KEYCODE_DPAD_LEFT = 21
    const val KEYCODE_DPAD_RIGHT = 22
    const val KEYCODE_NUMPAD_0 = 144
    const val KEYCODE_NUMPAD_1 = 145
    const val KEYCODE_NUMPAD_2 = 146
    const val KEYCODE_NUMPAD_3 = 147
    const val KEYCODE_NUMPAD_4 = 148
    const val KEYCODE_NUMPAD_5 = 149
    const val KEYCODE_NUMPAD_6 = 150
    const val KEYCODE_NUMPAD_7 = 151
    const val KEYCODE_NUMPAD_8 = 152
    const val KEYCODE_NUMPAD_9 = 153
    const val KEYCODE_NUMPAD_DOT = 158
    const val KEYCODE_NUMPAD_SLASH = 154
    const val KEYCODE_NUMPAD_ASTERISK = 155
    const val KEYCODE_NUMPAD_MINUS = 156
    const val KEYCODE_NUMPAD_PLUS = 157
    const val KEYCODE_NUMPAD_ENTER = 160
    const val KEYCODE_F1 = 131
    const val KEYCODE_F2 = 132
    const val KEYCODE_F3 = 133
    const val KEYCODE_F4 = 134
    const val KEYCODE_F5 = 135
    const val KEYCODE_F6 = 136
    const val KEYCODE_F7 = 137
    const val KEYCODE_F8 = 138
    const val KEYCODE_F9 = 139
    const val KEYCODE_F10 = 140
    const val KEYCODE_F11 = 141
    const val KEYCODE_F12 = 142
    const val KEYCODE_SHIFT_LEFT = 59
    const val KEYCODE_SHIFT_RIGHT = 60
    const val KEYCODE_ALT_LEFT = 57
    const val KEYCODE_ALT_RIGHT = 58
    const val KEYCODE_CTRL_LEFT = 113
    const val KEYCODE_CTRL_RIGHT = 114
    const val KEYCODE_META_LEFT = 117
    const val KEYCODE_META_RIGHT = 118
    const val KEYCODE_CAPS_LOCK = 115
    const val KEYCODE_GRAVE = 68
    const val KEYCODE_BACK = 4

    // X11 keysyms.
    const val XK_BACKSPACE = 0xFF08
    const val XK_TAB = 0xFF09
    const val XK_RETURN = 0xFF0D
    const val XK_ESCAPE = 0xFF1B
    const val XK_HOME = 0xFF50
    const val XK_LEFT = 0xFF51
    const val XK_UP = 0xFF52
    const val XK_RIGHT = 0xFF53
    const val XK_DOWN = 0xFF54
    const val XK_PRIOR = 0xFF55
    const val XK_NEXT = 0xFF56
    const val XK_END = 0xFF57
    const val XK_INSERT = 0xFF63
    const val XK_DELETE = 0xFFFF
    const val XK_SHIFT_L = 0xFFE1
    const val XK_SHIFT_R = 0xFFE2
    const val XK_CONTROL_L = 0xFFE3
    const val XK_CONTROL_R = 0xFFE4
    const val XK_CAPS_LOCK = 0xFFE5
    const val XK_META_L = 0xFFE7
    const val XK_META_R = 0xFFE8
    /** Android META (Windows/Command) keys map to Super in bVNC. */
    const val XK_SUPER_L = 0xFFEB
    const val XK_SUPER_R = 0xFFEC
    const val XK_ALT_L = 0xFFE9
    const val XK_ALT_R = 0xFFEA

    fun functionKey(keyCode: Int): Int? = when (keyCode) {
        in KEYCODE_F1..KEYCODE_F12 -> 0xFFBE + (keyCode - KEYCODE_F1)
        else -> null
    }

    fun isModifierKeyCode(keyCode: Int): Boolean = keyCode in MODIFIER_KEYCODES

    private val MODIFIER_KEYCODES = setOf(
        KEYCODE_SHIFT_LEFT, KEYCODE_SHIFT_RIGHT,
        KEYCODE_ALT_LEFT, KEYCODE_ALT_RIGHT,
        KEYCODE_CTRL_LEFT, KEYCODE_CTRL_RIGHT,
        KEYCODE_META_LEFT, KEYCODE_META_RIGHT,
    )

    /**
     * Resolves a physical key to a keysym for modifier combinations and
     * non-printable keys. Returns null for keys that should go via unicode.
     */
    fun keysymForKeyCode(keyCode: Int): Int? {
        // Letters A-Z (29..54) -> a-z
        if (keyCode in KEYCODE_A..(KEYCODE_A + 25)) {
            return 0x61 + (keyCode - KEYCODE_A)
        }
        // Digits 0-9 (7..16)
        if (keyCode in KEYCODE_0..(KEYCODE_0 + 9)) {
            return 0x30 + (keyCode - KEYCODE_0)
        }
        // Numpad digits
        if (keyCode in KEYCODE_NUMPAD_0..(KEYCODE_NUMPAD_0 + 9)) {
            return 0x30 + (keyCode - KEYCODE_NUMPAD_0)
        }
        return when (keyCode) {
            KEYCODE_SPACE -> 0x20
            KEYCODE_ENTER, KEYCODE_NUMPAD_ENTER -> XK_RETURN
            KEYCODE_DEL -> XK_BACKSPACE
            KEYCODE_FORWARD_DEL -> XK_DELETE
            KEYCODE_INSERT -> XK_INSERT
            KEYCODE_TAB -> XK_TAB
            KEYCODE_ESCAPE -> XK_ESCAPE
            KEYCODE_HOME, KEYCODE_MOVE_HOME -> XK_HOME
            KEYCODE_END, KEYCODE_MOVE_END -> XK_END
            KEYCODE_PAGE_UP -> XK_PRIOR
            KEYCODE_PAGE_DOWN -> XK_NEXT
            KEYCODE_DPAD_UP -> XK_UP
            KEYCODE_DPAD_DOWN -> XK_DOWN
            KEYCODE_DPAD_LEFT -> XK_LEFT
            KEYCODE_DPAD_RIGHT -> XK_RIGHT
            KEYCODE_SHIFT_LEFT -> XK_SHIFT_L
            KEYCODE_SHIFT_RIGHT -> XK_SHIFT_R
            KEYCODE_CTRL_LEFT -> XK_CONTROL_L
            KEYCODE_CTRL_RIGHT -> XK_CONTROL_R
            KEYCODE_ALT_LEFT -> XK_ALT_L
            KEYCODE_ALT_RIGHT -> XK_ALT_R
            KEYCODE_META_LEFT -> XK_SUPER_L
            KEYCODE_META_RIGHT -> XK_SUPER_R
            KEYCODE_CAPS_LOCK -> XK_CAPS_LOCK
            KEYCODE_MINUS -> 0x2D
            KEYCODE_EQUALS -> 0x3D
            KEYCODE_LEFT_BRACKET -> 0x5B
            KEYCODE_RIGHT_BRACKET -> 0x5D
            KEYCODE_SEMICOLON -> 0x3B
            KEYCODE_APOSTROPHE -> 0x27
            KEYCODE_SLASH, KEYCODE_NUMPAD_SLASH -> 0x2F
            KEYCODE_BACKSLASH -> 0x5C
            KEYCODE_COMMA -> 0x2C
            KEYCODE_PERIOD, KEYCODE_NUMPAD_DOT -> 0x2E
            KEYCODE_GRAVE -> 0x60
            KEYCODE_NUMPAD_ASTERISK -> 0x2A
            KEYCODE_NUMPAD_MINUS -> 0x2D
            KEYCODE_NUMPAD_PLUS -> 0x2B
            else -> functionKey(keyCode)
        }
    }

    /**
     * Unicode code point to keysym following the X11 convention:
     * U+0000..U+00FF map to the Latin-1 keysym of the same value, beyond that
     * the keysym is `0x01000000 + codepoint` (servers translate this back).
     */
    fun unicodeToKeysym(codePoint: Int): Int? {
        if (codePoint <= 0) return null
        if (codePoint in 0x20..0xFF) return codePoint
        if (codePoint in 0x100..0x10FFFF) return 0x01000000 + codePoint
        return null
    }

    fun keysymForChar(ch: Char): Int? = unicodeToKeysym(ch.code)

    /**
     * Linux evdev scan codes (as reported by `KeyEvent.getScanCode()`) for
     * keyboards that report KEYCODE_UNKNOWN. Values follow the standard
     * input event codes used by bVNC's SCAN_* table.
     */
    fun keysymForScanCode(scanCode: Int): Int? = when (scanCode) {
        1 -> XK_ESCAPE
        29 -> XK_CONTROL_L
        97 -> XK_CONTROL_R
        in 59..68 -> 0xFFBE + (scanCode - 59) // F1..F10
        87 -> 0xFFC8 // F11
        88 -> 0xFFC9 // F12
        102 -> XK_HOME
        103 -> XK_UP
        105 -> XK_LEFT
        106 -> XK_RIGHT
        108 -> XK_DOWN
        109 -> XK_PRIOR
        104 -> XK_NEXT
        110 -> XK_HOME
        111 -> XK_DELETE
        119 -> XK_DELETE
        118 -> XK_INSERT
        127 -> XK_PRIOR
        153 -> XK_NEXT
        else -> null
    }

    /** F1..F12 keysyms for the on-screen key row. */
    val FUNCTION_KEYS: List<Int> = (0xFFBE..0xFFC9).toList()
}
