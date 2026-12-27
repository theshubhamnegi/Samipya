package com.samipya.host

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import android.text.InputFilter
import android.view.View
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import kotlin.math.roundToInt

internal fun Activity.showBleSender(ble: BleNearby, withPermission: (() -> Unit) -> Unit,
                                     showQr: (QuickKind, QuickPayload) -> Unit): AlertDialog {
    val kinds = QuickKind.entries
    val input = EditText(this).apply {
        hint = QuickKind.NOTE.hint
        minLines = 2
        maxLines = 4
        filters = arrayOf(InputFilter.LengthFilter(1_200))
    }
    val choices = Spinner(this).apply {
        id = View.generateViewId()
        adapter = ArrayAdapter(this@showBleSender, android.R.layout.simple_spinner_item, kinds.map { it.label }).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                input.hint = kinds[position].hint
                input.error = null
            }
        }
    }
    val status = TextView(this).apply { text = "On the other phone, open Samipya → Receive nearby. Only broadcast what you want nearby people to read." }
    val form = bleForm().apply {
        addView(input)
        addView(TextView(this@showBleSender).apply { text = "Send as"; labelFor = choices.id })
        addView(choices, LinearLayout.LayoutParams(-1, -2))
        addView(status)
    }
    val dialog = AlertDialog.Builder(this).setTitle("Send nearby · Bluetooth")
        .setView(ScrollView(this).apply { addView(form) }).setNegativeButton("Close", null)
        .setPositiveButton("Broadcast", null).setNeutralButton("Show QR", null).create()
    var broadcasting = false
    fun payload(action: (QuickKind, QuickPayload) -> Unit) {
        val kind = kinds[choices.selectedItemPosition.coerceAtLeast(0)]
        try { action(kind, QuickPayload.from(kind, input.text.toString())) }
        catch (error: IllegalArgumentException) { input.error = error.message }
    }
    dialog.setOnShowListener {
        val broadcast = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        fun update(message: String, active: Boolean) {
            broadcasting = active
            status.text = message
            broadcast.text = if (active) "Stop" else "Broadcast"
            input.isEnabled = !active
            choices.isEnabled = !active
            if (active) dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else dialog.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        broadcast.setOnClickListener {
            if (broadcasting) {
                ble.close()
                update("Broadcast stopped.", false)
            } else payload { kind, value ->
                if (value.text.toByteArray(Charsets.UTF_8).size > BleNote.MAX_BYTES) {
                    input.error = "Shorten the message to ${BleNote.MAX_BYTES} UTF-8 bytes for Bluetooth."
                } else withPermission { if (dialog.isShowing) ble.advertise(kind, value, ::update) }
            }
        }
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            payload { kind, value ->
                require(value.qrText.toByteArray(Charsets.UTF_8).size <= 500) { "Shorten this item to show a readable QR." }
                showQr(kind, value)
            }
        }
    }
    dialog.setOnDismissListener { ble.close() }
    dialog.show()
    return dialog
}

internal fun Activity.showBleReceiver(ble: BleNearby, withPermission: (() -> Unit) -> Unit): AlertDialog {
    val form = bleForm()
    val status = TextView(this).apply { text = "Scan for someone broadcasting from Samipya." }
    val offers = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    form.addView(status)
    form.addView(offers)
    val dialog = AlertDialog.Builder(this).setTitle("Receive nearby · Bluetooth")
        .setView(ScrollView(this).apply { addView(form) }).setNegativeButton("Close", null)
        .setPositiveButton("Scan", null).create()
    val seen = mutableSetOf<String>()

    fun showMessage(received: BleNote.Received) {
        val (kind, payload) = received
        offers.removeAllViews()
        status.text = kind.label
        offers.addView(TextView(this).apply { text = payload.text; setTextIsSelectable(true); textSize = 18f })
        offers.addView(bleButton("Copy") {
            getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(kind.label, payload.text))
            status.text = "Copied ${kind.label.lowercase()}."
        })
        fun open(intent: Intent) {
            try { startActivity(intent) }
            catch (_: ActivityNotFoundException) { status.text = "No app can open this item. You can copy it." }
        }
        val uri = Uri.parse(payload.qrText)
        when (kind) {
            QuickKind.NOTE -> Unit
            QuickKind.PHONE -> {
                offers.addView(bleButton("Open dialer") { open(Intent(Intent.ACTION_DIAL, uri)) })
                offers.addView(bleButton("Save contact") {
                    open(Intent(Intent.ACTION_INSERT, ContactsContract.Contacts.CONTENT_URI)
                        .putExtra(ContactsContract.Intents.Insert.PHONE, payload.text))
                })
            }
            QuickKind.LINK -> offers.addView(bleButton("Open in browser") { open(Intent(Intent.ACTION_VIEW, uri)) })
            QuickKind.EMAIL -> offers.addView(bleButton("Compose email") { open(Intent(Intent.ACTION_SENDTO, uri)) })
        }
    }

    dialog.setOnShowListener {
        val scan = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        scan.setOnClickListener {
            withPermission permission@{
                if (!dialog.isShowing) return@permission
                offers.removeAllViews()
                seen.clear()
                status.text = "Looking for nearby offers…"
                scan.isEnabled = false
                dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                ble.scan(found = { offer ->
                    if (seen.add(offer.key) && seen.size <= 24) {
                        status.text = "Tap the offer code shown on the sender’s phone."
                        offers.addView(bleButton("Receive ${offer.code}") {
                            offers.removeAllViews()
                            status.text = "Receiving over Bluetooth…"
                            scan.isEnabled = false
                            dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                            ble.receive(offer) { result ->
                                dialog.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                                scan.text = "Scan again"
                                scan.isEnabled = true
                                result.onSuccess(::showMessage).onFailure { status.text = it.message ?: "Couldn’t receive this item." }
                            }
                        })
                    }
                }, ended = { message ->
                    dialog.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    status.text = message
                    scan.isEnabled = true
                    scan.text = "Scan again"
                })
            }
        }
    }
    dialog.setOnDismissListener { ble.close() }
    dialog.show()
    return dialog
}

private fun Activity.bleButton(title: String, action: () -> Unit) = Button(this).apply {
    text = title
    isAllCaps = false
    setOnClickListener { action() }
}

private fun Activity.bleForm() = LinearLayout(this).apply {
    val padding = (resources.displayMetrics.density * 20).roundToInt()
    orientation = LinearLayout.VERTICAL
    setPadding(padding, padding / 2, padding, padding / 2)
}
