package com.samipya.host

import java.net.URI

internal enum class QuickKind(val label: String, val hint: String, val scanHint: String) {
    NOTE("Note", "Type a short message", "A QR reader can display or copy this note."),
    PHONE("Phone number", "+91 98765 43210", "Scan to open the number in the phone app."),
    LINK("Link", "https://example.com", "Scan to open the link in the browser."),
    EMAIL("Email", "you@example.com", "Scan to open a draft in the default mail app.");
}

internal data class QuickPayload(val shareText: String, val qrText: String, val vCard: String? = null) {
    companion object {
        private val phone = Regex("\\+?[0-9]{3,15}")
        private val mailbox = Regex("[A-Za-z0-9._%+\\-]+@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)+")

        fun from(kind: QuickKind, raw: String): QuickPayload {
            val value = raw.trim()
            require(value.isNotEmpty()) { "Enter something to send." }
            return when (kind) {
                QuickKind.NOTE -> QuickPayload(value, value)
                QuickKind.PHONE -> {
                    val number = value.filterNot { it.isWhitespace() || it in "-.()" }
                    require(phone.matches(number)) { "Enter a phone number, with a country code if needed." }
                    val card = listOf("BEGIN:VCARD", "VERSION:3.0", "N:;$number;;;", "FN:$number", "TEL;TYPE=VOICE:$number", "END:VCARD", "")
                    QuickPayload(number, "tel:$number", card.joinToString("\r\n"))
                }
                QuickKind.LINK -> {
                    val address = runCatching { URI(if ("://" in value) value else "https://$value") }.getOrNull()
                    val scheme = address?.scheme?.lowercase()
                    require(address != null && address.host != null && address.userInfo == null && (scheme == "http" || scheme == "https")) {
                        "Enter a valid HTTP or HTTPS link."
                    }
                    QuickPayload(address.toASCIIString(), address.toASCIIString())
                }
                QuickKind.EMAIL -> {
                    require(mailbox.matches(value)) { "Enter one email address." }
                    val mailto = URI("mailto", value, null).toASCIIString()
                    QuickPayload(mailto, mailto)
                }
            }
        }
    }
}
