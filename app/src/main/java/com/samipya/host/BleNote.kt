package com.samipya.host

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.util.Locale

internal object BleNote {
    const val MAX_BYTES = 480
    const val OFFER_BYTES = 6
    private const val HEADER_BYTES = OFFER_BYTES + 4
    private const val INSTANCE_OFFSET = 12
    private const val FRAME_BYTES = 20
    private const val VERSION: Byte = 1
    private val namespace = byteArrayOf(0x53, 0x61, 0x6d, 0x69, 0x70, 0x79, 0x61, 0x2d, 0x42, 0x4c)

    // The ranging field is uncalibrated. Discovery only matches the UID frame type and namespace.
    val filterPrefix get() = byteArrayOf(0, 0) + namespace
    val filterMask get() = ByteArray(INSTANCE_OFFSET) { if (it == 1) 0 else -1 }

    data class Received(val kind: QuickKind, val payload: QuickPayload)

    fun advertisement(offer: ByteArray): ByteArray {
        require(offer.size == OFFER_BYTES)
        return filterPrefix + offer + byteArrayOf(0, 0)
    }

    fun parseOffer(frame: ByteArray): ByteArray? {
        if (frame.size != FRAME_BYTES || frame[0] != 0.toByte() || frame[18] != 0.toByte() || frame[19] != 0.toByte() ||
            !frame.copyOfRange(2, INSTANCE_OFFSET).contentEquals(namespace)) return null
        return frame.copyOfRange(INSTANCE_OFFSET, INSTANCE_OFFSET + OFFER_BYTES)
    }

    fun code(offer: ByteArray) = offer.joinToString("") { "%02X".format(Locale.ROOT, it.toInt() and 255) }

    fun encode(offer: ByteArray, kind: QuickKind, payload: QuickPayload): ByteArray {
        require(offer.size == OFFER_BYTES)
        val body = payload.text.toByteArray(Charsets.UTF_8)
        require(body.size in 1..MAX_BYTES) { "Shorten the message to $MAX_BYTES UTF-8 bytes for Bluetooth." }
        return ByteBuffer.allocate(HEADER_BYTES + body.size).put(VERSION).put(offer).put(kind.wireId.toByte()).putShort(body.size.toShort()).put(body).array()
    }

    fun decode(offer: ByteArray, packet: ByteArray): Received {
        require(offer.size == OFFER_BYTES && packet.size in (HEADER_BYTES + 1)..(HEADER_BYTES + MAX_BYTES) && packet[0] == VERSION &&
            packet.copyOfRange(1, 1 + OFFER_BYTES).contentEquals(offer)) { "This offer changed or could not be read. Scan again." }
        val input = ByteBuffer.wrap(packet).apply { position(1 + OFFER_BYTES) }
        val type = input.get().toInt()
        val kind = QuickKind.entries.firstOrNull { it.wireId == type } ?: throw IllegalArgumentException("Unsupported message type.")
        val size = input.short.toInt()
        require(size == input.remaining()) { "The Bluetooth message was incomplete." }
        val text = try { Charsets.UTF_8.newDecoder().decode(input).toString() }
        catch (_: CharacterCodingException) { throw IllegalArgumentException("The Bluetooth message contained invalid text.") }
        return Received(kind, QuickPayload.from(kind, text))
    }
}
