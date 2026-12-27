package com.samipya.host

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class BleNoteTest {
    private val offer = byteArrayOf(1, 2, 3, 4, 5, 6)

    @Test fun eddystoneUidUsesTheOfficialFrameOffsets() {
        val frame = BleNote.advertisement(offer)
        assertEquals(20, frame.size)
        assertEquals(0, frame[0].toInt())
        assertArrayEquals(offer, frame.copyOfRange(12, 18))
        assertArrayEquals(byteArrayOf(0, 0), frame.copyOfRange(18, 20))
        assertArrayEquals(offer, BleNote.parseOffer(frame))
        assertEquals("010203040506", BleNote.code(offer))
    }

    @Test fun uidFilterRejectsOtherBeaconsAndFrameTypes() {
        val valid = BleNote.advertisement(offer)
        assertNull(BleNote.parseOffer(valid.copyOf().apply { this[2] = 0 }))
        assertNull(BleNote.parseOffer(valid.copyOf().apply { this[0] = 0x10 }))
        assertNull(BleNote.parseOffer(valid.copyOf(18)))
        assertArrayEquals(offer, BleNote.parseOffer(valid.copyOf().apply { this[1] = -20 }))
    }

    @Test fun typedPayloadsRoundTripAndStayBoundToTheAdvertisedOffer() {
        val values = mapOf(QuickKind.NOTE to "Meet by the stairs.\nनमस्ते", QuickKind.PHONE to "+91 98765 43210",
            QuickKind.LINK to "example.com", QuickKind.EMAIL to "me@example.com")
        values.forEach { (kind, raw) ->
            val payload = QuickPayload.from(kind, raw)
            val packet = BleNote.encode(offer, kind, payload)
            assertEquals(BleNote.Received(kind, payload), BleNote.decode(offer, packet))
            assertThrows(IllegalArgumentException::class.java) { BleNote.decode(ByteArray(6), packet) }
            assertThrows(IllegalArgumentException::class.java) { BleNote.decode(offer, packet.copyOf(packet.size - 1)) }
        }
    }

    @Test fun payloadUsesAByteLimitAndRejectsInvalidUtf8() {
        val text = "🙂".repeat(120)
        val valid = BleNote.encode(offer, QuickKind.NOTE, QuickPayload.from(QuickKind.NOTE, text))
        assertEquals(text, BleNote.decode(offer, valid).payload.text)
        assertThrows(IllegalArgumentException::class.java) { BleNote.encode(offer, QuickKind.NOTE, QuickPayload.from(QuickKind.NOTE, text + "a")) }
        assertThrows(IllegalArgumentException::class.java) { BleNote.decode(offer, valid.copyOf().apply { this[10] = 0xFF.toByte() }) }
    }
}
