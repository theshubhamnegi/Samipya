package com.samipya.host

import java.net.URI

internal enum class QuickKind(val wireId: Int, val label: String, val hint: String, val scanHint: String) {
    NOTE(1, "Note", "Type a short message", "A QR reader can display or copy this note."),
    PHONE(2, "Phone number", "+91 98765 43210", "Scan to open the number in the phone app."),
    LINK(3, "Link", "https://example.com", "Scan to open the link in the browser."),
    EMAIL(4, "Email", "you@example.com", "Scan to open a draft in the default mail app.");
}

internal data class QuickPayload(val text: String, val qrText: String) {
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
                    QuickPayload(number, "tel:$number")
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
                    QuickPayload(value, mailto)
                }
            }
        }
    }
}
