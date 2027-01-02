package com.yukiorita.halfbrowser.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VncKeysTest {

    @Test
    fun `function keys map to F1-F12 keysyms`() {
        assertEquals(0xFFBE, VncKeys.keysymForKeyCode(VncKeys.KEYCODE_F1))
        assertEquals(0xFFC9, VncKeys.keysymForKeyCode(VncKeys.KEYCODE_F12))
        assertEquals(0xFFC2, VncKeys.functionKey(VncKeys.KEYCODE_F5))
        assertNull(VncKeys.functionKey(VncKeys.KEYCODE_A))
    }

    @Test
    fun `letters digits and punctuation map to base keysyms`() {
        assertEquals(0x61, VncKeys.keysymForKeyCode(VncKeys.KEYCODE_A))
        assertEquals(0x7A, VncKeys.keysymForKeyCode(VncKeys.KEYCODE_A + 25))
        assertEquals(0x30, VncKeys.keysymForKeyCode(VncKeys.KEYCODE_0))
        assertEquals(0x39, VncKeys.keysymForKeyCode(VncKeys.KEYCODE_0 + 9))
        assertEquals(0x2D, VncKeys.keysymForKeyCode(VncKeys.KEYCODE_MINUS))
        assertEquals(0x20, VncKeys.keysymForKeyCode(VncKeys.KEYCODE_SPACE))
    }

    @Test
    fun `navigation and editing keys map to X11 keysyms`() {
        assertEquals(VncKeys.XK_ESCAPE, VncKeys.keysymForKeyCode(VncKeys.KEYCODE_ESCAPE))
        assertEquals(VncKeys.XK_TAB, VncKeys.keysymForKeyCode(VncKeys.KEYCODE_TAB))
        assertEquals(VncKeys.XK_BACKSPACE, VncKeys.keysymForKeyCode(VncKeys.KEYCODE_DEL))
        assertEquals(VncKeys.XK_DELETE, VncKeys.keysymForKeyCode(VncKeys.KEYCODE_FORWARD_DEL))
        assertEquals(VncKeys.XK_RETURN, VncKeys.keysymForKeyCode(VncKeys.KEYCODE_ENTER))
        assertEquals(VncKeys.XK_UP, VncKeys.keysymForKeyCode(VncKeys.KEYCODE_DPAD_UP))
        assertEquals(VncKeys.XK_LEFT, VncKeys.keysymForKeyCode(VncKeys.KEYCODE_DPAD_LEFT))
        assertEquals(VncKeys.XK_PRIOR, VncKeys.keysymForKeyCode(VncKeys.KEYCODE_PAGE_UP))
        assertEquals(VncKeys.XK_NEXT, VncKeys.keysymForKeyCode(VncKeys.KEYCODE_PAGE_DOWN))
        assertEquals(VncKeys.XK_HOME, VncKeys.keysymForKeyCode(VncKeys.KEYCODE_HOME))
        assertEquals(VncKeys.XK_END, VncKeys.keysymForKeyCode(VncKeys.KEYCODE_END))
    }

    @Test
    fun `modifiers are recognised`() {
        assertTrue(VncKeys.isModifierKeyCode(VncKeys.KEYCODE_CTRL_LEFT))
        assertTrue(VncKeys.isModifierKeyCode(VncKeys.KEYCODE_ALT_RIGHT))
        assertTrue(VncKeys.isModifierKeyCode(VncKeys.KEYCODE_META_LEFT))
        assertTrue(VncKeys.isModifierKeyCode(VncKeys.KEYCODE_SHIFT_RIGHT))
        assertEquals(VncKeys.XK_CONTROL_L, VncKeys.keysymForKeyCode(VncKeys.KEYCODE_CTRL_LEFT))
        assertEquals(VncKeys.XK_ALT_L, VncKeys.keysymForKeyCode(VncKeys.KEYCODE_ALT_LEFT))
        assertEquals(VncKeys.XK_SUPER_R, VncKeys.keysymForKeyCode(VncKeys.KEYCODE_META_RIGHT))
    }

    @Test
    fun `unicode to keysym follows X11 convention`() {
        assertEquals(0x61, VncKeys.unicodeToKeysym('a'.code))
        assertEquals(0xE9, VncKeys.unicodeToKeysym(0xE9)) // é in Latin-1 range
        assertEquals(0x01003042, VncKeys.unicodeToKeysym(0x3042)) // あ
        assertNull(VncKeys.unicodeToKeysym(0))
        assertNull(VncKeys.unicodeToKeysym(-1))
    }

    @Test
    fun `scan codes map to keysyms`() {
        assertEquals(VncKeys.XK_ESCAPE, VncKeys.keysymForScanCode(1))
        assertEquals(VncKeys.XK_CONTROL_L, VncKeys.keysymForScanCode(29))
        assertEquals(0xFFBE, VncKeys.keysymForScanCode(59))
        assertEquals(0xFFC9, VncKeys.keysymForScanCode(88))
        assertEquals(VncKeys.XK_UP, VncKeys.keysymForScanCode(103))
        assertNull(VncKeys.keysymForScanCode(9999))
    }

    @Test
    fun `profile tile label appends plus VNC`() {
        val profile = VncProfile(id = "1", name = "MyPC", host = "192.168.1.10")
        assertEquals("MyPC+VNC", profile.tileLabel)
        val unnamed = VncProfile(id = "2", name = "", host = "192.168.1.10")
        assertEquals("192.168.1.10+VNC", unnamed.tileLabel)
    }
}
