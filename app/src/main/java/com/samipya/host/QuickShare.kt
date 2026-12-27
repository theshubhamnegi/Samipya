package com.samipya.host

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.text.InputFilter
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt

class ShareFileProvider : FileProvider()

internal fun Activity.showQuickShare(showQr: (QuickKind, QuickPayload) -> Unit) {
    val inset = (20 * resources.displayMetrics.density).roundToInt()
    val kinds = QuickKind.entries
    val input = EditText(this).apply {
        hint = QuickKind.NOTE.hint
        minLines = 2
        maxLines = 4
        filters = arrayOf(InputFilter.LengthFilter(1_200))
    }
    val choices = Spinner(this).apply {
        id = View.generateViewId()
        adapter = ArrayAdapter(this@showQuickShare, android.R.layout.simple_spinner_item, kinds.map { it.label }).apply {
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
    val form = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(inset, inset / 2, inset, inset / 2)
        addView(input)
        addView(TextView(this@showQuickShare).apply { text = "Send as"; labelFor = choices.id })
        addView(choices, LinearLayout.LayoutParams(-1, -2))
        addView(TextView(this@showQuickShare).apply {
            text = "Choose Quick Share and select the recipient’s phone."
            setPadding(0, inset / 2, 0, 0)
        })
    }
    val dialog = AlertDialog.Builder(this).setTitle("Send nearby").setView(ScrollView(this).apply { addView(form) })
        .setNegativeButton("Cancel", null).setPositiveButton("Send", null).setNeutralButton("Show QR", null).create()
    fun withPayload(action: (QuickKind, QuickPayload) -> Unit) {
        val kind = kinds[choices.selectedItemPosition.coerceAtLeast(0)]
        try {
            action(kind, QuickPayload.from(kind, input.text.toString()))
        } catch (error: IllegalArgumentException) {
            input.error = error.message
        } catch (_: ActivityNotFoundException) {
            input.error = "No sharing app is available. You can show the QR instead."
        } catch (_: IOException) {
            input.error = "Could not prepare the contact file. You can show the QR instead."
        }
    }
    dialog.setOnShowListener {
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { withPayload { _, payload -> shareNearby(payload) } }
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            withPayload { kind, payload ->
                require(payload.qrText.toByteArray(Charsets.UTF_8).size <= 500) { "Shorten this item to show a readable QR." }
                showQr(kind, payload)
            }
        }
    }
    dialog.show()
}

private fun Activity.shareNearby(payload: QuickPayload) {
    val send = Intent(Intent.ACTION_SEND)
    if (payload.vCard == null) {
        send.type = "text/plain"
        send.putExtra(Intent.EXTRA_TEXT, payload.shareText)
    } else {
        val directory = File(cacheDir, "shared-contacts")
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Contact cache unavailable")
        val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1_000L
        directory.listFiles()?.filter { it.isFile && it.lastModified() < cutoff }?.forEach { it.delete() }
        val contact = File.createTempFile("Samipya-contact-", ".vcf", directory).apply { writeText(payload.vCard) }
        val uri = FileProvider.getUriForFile(this, "$packageName.shares", contact, "Contact ${payload.shareText}.vcf")
        send.type = "text/x-vcard"
        send.putExtra(Intent.EXTRA_STREAM, uri)
        send.clipData = ClipData.newRawUri("Contact", uri)
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    startActivity(Intent.createChooser(send, "Send nearby"))
}
