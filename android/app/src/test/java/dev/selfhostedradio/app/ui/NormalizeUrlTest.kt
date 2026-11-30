package dev.selfhostedradio.app.ui

import dev.selfhostedradio.app.ui.settings.SettingsViewModel.Companion.normalizeUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NormalizeUrlTest {
    @Test
    fun `fills in scheme and default port`() {
        assertEquals("http://192.168.1.10:8080", normalizeUrl("192.168.1.10"))
        assertEquals("http://radio.lan:8080", normalizeUrl(" radio.lan/ "))
    }

    @Test
    fun `keeps explicit port, scheme and path`() {
        assertEquals("http://radio.lan:9000", normalizeUrl("radio.lan:9000"))
        assertEquals("https://radio.example.com", normalizeUrl("https://radio.example.com"))
        assertEquals("http://h:8080/radio", normalizeUrl("http://h:8080/radio/"))
        assertEquals("http://[fd00::5]:8080", normalizeUrl("[fd00::5]"))
    }

    @Test
    fun `rejects junk`() {
        assertNull(normalizeUrl(""))
        assertNull(normalizeUrl("ftp://x"))
        assertNull(normalizeUrl("http://"))
    }
}
