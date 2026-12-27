package com.samipya.host

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.InputFilter
import android.view.Gravity
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlin.math.roundToInt

class MainActivity : Activity() {
    private var selected: String? = null
    private val refresh = { render() }
    private val ink = Color.rgb(28, 47, 34)
    private val green = Color.rgb(39, 85, 61)
    private val surfaceColor = Color.rgb(244, 244, 237)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selected = savedInstanceState?.getString("room")
        render()
    }

    override fun onResume() {
        super.onResume()
        Hosting.listener = refresh
        render()
    }

    override fun onPause() {
        if (Hosting.listener === refresh) Hosting.listener = null
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("room", selected)
    }

    private fun startHosting() {
        val permissions = if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        val required = permissions.first()
        if (checkSelfPermission(required) == PackageManager.PERMISSION_GRANTED) Hosting.start(this)
        else requestPermissions(permissions, HOTSPOT_PERMISSION)
    }

    @Deprecated("Platform permission callback")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != HOTSPOT_PERMISSION) return
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) Hosting.start(this)
        else Toast.makeText(this, "Allow the requested Wi-Fi permission in Settings to host.", Toast.LENGTH_LONG).show()
    }

    private fun render() {
        if (Hosting.state != Hosting.State.STOPPED) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(30))
        }
        val scroll = ScrollView(this).apply {
            setBackgroundColor(surfaceColor)
            addView(root)
            if (Build.VERSION.SDK_INT >= 30) setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        }
        setContentView(scroll)
        root.label(getString(R.string.app_name), 38, true)
        when (Hosting.state) {
            Hosting.State.STOPPED -> {
                root.label("Host nearby chat", 22, true)
                root.label("Start your local Wi-Fi, then show guests the QR codes. Keep this screen open while hosting.")
                Hosting.error?.let { root.label(it) }
                root.action("Start hosting", true, ::startHosting)
            }
            Hosting.State.STARTING -> {
                root.label("Starting local Wi-Fi…", 22, true)
                root.action("Cancel") { Hosting.stop() }
            }
            Hosting.State.READY -> showRooms(root)
        }
    }

    private fun showRooms(root: LinearLayout) {
        val store = Hosting.store ?: return
        val network = Hosting.network ?: return
        val rooms = store.hostRooms()
        selected = selected?.takeIf { id -> rooms.any { it.id == id } } ?: rooms.firstOrNull()?.id
        root.label("Hosting on ${network.name}", 17, true)
        root.action("Show Wi-Fi QR", true) { qrDialog("1. Join Wi-Fi", network.wifiQr, "Network: ${network.name}\n${network.password?.let { "Password: $it\n" }.orEmpty()}Stay connected if your phone says there is no internet.") }
        root.label("Rooms", 25, true)
        rooms.forEach { room ->
            root.action("${room.title} · ${room.people.size} guests", room.id == selected) {
                selected = room.id
                render()
            }
        }
        root.action("Create room") {
            val name = field("Room name", limit = 48)
            editDialog("Create room", listOf(name), "Create") { selected = store.create(name.text.toString()) }
        }
        rooms.firstOrNull { it.id == selected }?.let { room ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = fill(Color.WHITE, 18)
            }
            root.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })
            card.label(room.title, 24, true)
            val joinUrl = "${network.origin}/join#invite=${room.invite}"
            if (room.inviteUntil > System.currentTimeMillis()) {
                card.action("Show room QR", true) { qrDialog("2. Open ${room.title}", joinUrl, "Guests already on your Wi-Fi can start here.", joinUrl) }
            } else card.label("Invite expired. Rotate it to admit more guests.")
            card.action("Rotate invite") { change { store.rotate(room.id) } }
            room.card?.let { card.label(listOf(it.place, it.time, it.note).filter(String::isNotBlank).joinToString(" · ")) }
            card.action(if (room.card == null) "Pin meetup details" else "Edit meetup details") { editCard(store, room) }
            if (room.card != null) card.action("Remove pinned details") { change { store.pin(room.id, null) } }
            card.label("People", 20, true)
            if (room.people.isEmpty()) card.label("No guests have joined yet.")
            room.people.forEach { person ->
                card.action("${person.name} · ${if (person.online) "Online" else "Away"}") {
                    confirm("Remove ${person.name}?", "This guest loses access to ${room.title}.", "Remove") { store.remove(room.id, person.id) }
                }
            }
            card.action("Refresh people") { render() }
            card.action("End room") { confirm("End ${room.title}?", "This closes all chats in this room.", "End room") { store.close(room.id) } }
        }
        root.action("Stop hosting") { confirm("Stop hosting?", "This closes every room and turns off the hotspot.", "Stop hosting") { Hosting.stop() } }
    }

    private fun editCard(store: RoomStore, room: RoomStore.HostRoom) {
        val place = field("Place", room.card?.place, 80)
        val time = field("Time", room.card?.time, 40)
        val note = field("Note", room.card?.note, 240)
        editDialog("Pin meetup details", listOf(place, time, note), "Save") {
            store.pin(room.id, RoomStore.Card(place.text.toString().trim(), time.text.toString().trim(), note.text.toString().trim()))
        }
    }

    private fun qrDialog(title: String, value: String, hint: String, url: String? = null) {
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(18), dp(8), dp(18), dp(12)) }
        val size = minOf(dp(238), resources.displayMetrics.widthPixels - dp(80)).coerceAtLeast(128)
        val matrix = QRCodeWriter().encode(value, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.CHARACTER_SET to "UTF-8"))
        val pixels = IntArray(matrix.width * matrix.height) { index ->
            if (matrix[index % matrix.width, index / matrix.width]) Color.BLACK else Color.WHITE
        }
        content.addView(ImageView(this).apply {
            setImageBitmap(Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888))
            contentDescription = title
        }, LinearLayout.LayoutParams(size, size))
        content.label(hint)
        url?.let { content.label(it, 13) }
        val dialog = AlertDialog.Builder(this).setTitle(title).setView(content).setPositiveButton("Done", null)
        if (url != null) dialog.setNeutralButton("Copy URL") { _, _ ->
            getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Room invite", url))
        }
        dialog.show()
    }

    private fun confirm(title: String, message: String, action: String, callback: () -> Unit) {
        AlertDialog.Builder(this).setTitle(title).setMessage(message).setNegativeButton("Cancel", null)
            .setPositiveButton(action) { _, _ -> change(callback) }.show()
    }

    private fun editDialog(title: String, fields: List<EditText>, action: String, callback: () -> Unit) {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            fields.forEach { addView(it) }
        }
        val dialog = AlertDialog.Builder(this).setTitle(title).setView(content)
            .setNegativeButton("Cancel", null).setPositiveButton(action, null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                try {
                    callback()
                    dialog.dismiss()
                    render()
                } catch (error: RoomProblem) {
                    fields.firstOrNull()?.error = error.message
                }
            }
        }
        dialog.show()
    }

    private fun field(hint: String, value: String? = null, limit: Int) = EditText(this).apply {
        this.hint = hint
        setSingleLine()
        filters = arrayOf(InputFilter.LengthFilter(limit))
        setText(value.orEmpty())
    }

    private fun change(action: () -> Unit) {
        try { action() } catch (error: RoomProblem) { Toast.makeText(this, error.message, Toast.LENGTH_LONG).show() }
        render()
    }

    private fun LinearLayout.label(text: String, size: Int = 16, bold: Boolean = false) {
        addView(TextView(this@MainActivity).apply {
            this.text = text
            textSize = size.toFloat()
            setTextColor(ink)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8); bottomMargin = dp(5) })
    }

    private fun LinearLayout.action(title: String, primary: Boolean = false, callback: () -> Unit) {
        addView(Button(this@MainActivity).apply {
            text = title
            isAllCaps = false
            setTextColor(if (primary) Color.WHITE else ink)
            background = fill(if (primary) green else Color.rgb(226, 235, 225), 12)
            minHeight = dp(48)
            setOnClickListener { callback() }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(7) })
    }

    private fun fill(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
    private fun dp(value: Int) = (resources.displayMetrics.density * value).roundToInt()

    companion object { private const val HOTSPOT_PERMISSION = 17 }
}
