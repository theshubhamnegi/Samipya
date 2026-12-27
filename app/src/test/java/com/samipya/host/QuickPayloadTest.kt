package com.samipya.host

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickPayloadTest {
    @Test fun phoneCreatesDialQrAndImportableContact() {
        val payload = QuickPayload.from(QuickKind.PHONE, " +91 (98765) 43210 ")
        assertEquals("tel:+919876543210", payload.qrText)
        assertTrue(payload.vCard.orEmpty().startsWith("BEGIN:VCARD\r\nVERSION:3.0\r\n"))
        assertTrue(payload.vCard.orEmpty().contains("TEL;TYPE=VOICE:+919876543210\r\n"))
        assertThrows(IllegalArgumentException::class.java) { QuickPayload.from(QuickKind.PHONE, "123\nEND:VCARD") }
    }

    @Test fun linkCreatesBrowserActionAndRejectsOtherSchemes() {
        val payload = QuickPayload.from(QuickKind.LINK, "example.com/meet?room=east#gate")
        assertEquals("https://example.com/meet?room=east#gate", payload.shareText)
        assertEquals(payload.shareText, payload.qrText)
        assertThrows(IllegalArgumentException::class.java) { QuickPayload.from(QuickKind.LINK, "file:///etc/passwd") }
        assertThrows(IllegalArgumentException::class.java) { QuickPayload.from(QuickKind.LINK, "https://person@example.com") }
        assertThrows(IllegalArgumentException::class.java) { QuickPayload.from(QuickKind.LINK, "//example.com/path://value") }
    }

    @Test fun emailCreatesComposeActionAndRejectsUriParameters() {
        val payload = QuickPayload.from(QuickKind.EMAIL, "hello+event@example.com")
        assertEquals("mailto:hello+event@example.com", payload.shareText)
        assertEquals(payload.shareText, payload.qrText)
        assertThrows(IllegalArgumentException::class.java) { QuickPayload.from(QuickKind.EMAIL, "hello@example.com?subject=Hi") }
    }

    @Test fun noteKeepsMultilineText() {
        val note = "Meet by the stairs.\nBring your ticket."
        val payload = QuickPayload.from(QuickKind.NOTE, note)
        assertEquals(note, payload.shareText)
        assertEquals(note, payload.qrText)
        assertThrows(IllegalArgumentException::class.java) { QuickPayload.from(QuickKind.NOTE, "   ") }
    }
}
