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
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.view.Gravity
import android.view.View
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
import java.util.UUID
import kotlin.math.roundToInt

class MainActivity : Activity() {
    private var selected: String? = null
    private var chatPeer: String? = null
    private var chatDraft = ""
    private var chatView: ChatView? = null
    private val ble by lazy { BleNearby(this) }
    private var bleDialog: AlertDialog? = null
    private var pendingBle: Pair<Boolean, () -> Unit>? = null
    private var lobbyPeople: List<RoomStore.Person> = emptyList()
    private val ui = Handler(Looper.getMainLooper())
    private val liveRefresh = object : Runnable {
        override fun run() {
            val store = Hosting.store
            val roomId = selected
            if (store != null && roomId != null) {
                if (chatView != null) updateChat(store, roomId)
                else if (store.hostRooms().firstOrNull { it.id == roomId }?.people.orEmpty() != lobbyPeople) render()
            }
            ui.postDelayed(this, 1_000)
        }
    }
    private val refresh = { render() }
    private val ink = Color.rgb(28, 47, 34)
    private val green = Color.rgb(39, 85, 61)
    private val surfaceColor = Color.rgb(244, 244, 237)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selected = savedInstanceState?.getString("room")
        chatPeer = savedInstanceState?.getString("peer")
        chatDraft = savedInstanceState?.getString("draft").orEmpty()
        render()
    }

    override fun onResume() {
        super.onResume()
        Hosting.listener = refresh
        render()
        ui.postDelayed(liveRefresh, 1_000)
    }

    override fun onPause() {
        if (Hosting.listener === refresh) Hosting.listener = null
        ui.removeCallbacks(liveRefresh)
        super.onPause()
    }

    override fun onStop() {
        bleDialog?.dismiss()
        bleDialog = null
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("room", selected)
        outState.putString("peer", chatPeer)
        outState.putString("draft", chatView?.draft?.text?.toString() ?: chatDraft)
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
        if (requestCode == BLE_PERMISSION) {
            val pending = pendingBle ?: return
            pendingBle = null
            if (blePermissions(pending.first).all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) {
                withBle(pending.first, pending.second)
            } else Toast.makeText(this, "Allow the requested Bluetooth permissions to continue.", Toast.LENGTH_LONG).show()
            return
        }
        if (requestCode != HOTSPOT_PERMISSION) return
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) Hosting.start(this)
        else Toast.makeText(this, "Allow the requested Wi-Fi permission in Settings to host.", Toast.LENGTH_LONG).show()
    }

    private fun blePermissions(sender: Boolean): List<String> = buildList {
        if (Build.VERSION.SDK_INT >= 31) {
            add(Manifest.permission.BLUETOOTH_CONNECT)
            add(if (sender) Manifest.permission.BLUETOOTH_ADVERTISE else Manifest.permission.BLUETOOTH_SCAN)
        }
        if (!sender) add(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    private fun withBle(sender: Boolean, action: () -> Unit) {
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)) {
            Toast.makeText(this, "This phone doesn’t support Bluetooth LE.", Toast.LENGTH_LONG).show()
            return
        }
        val missing = blePermissions(sender).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) {
            pendingBle = sender to action
            val requested = if (Manifest.permission.ACCESS_FINE_LOCATION in missing) missing + Manifest.permission.ACCESS_COARSE_LOCATION else missing
            requestPermissions(requested.toTypedArray(), BLE_PERMISSION)
        } else if (!ble.enabled) {
            Toast.makeText(this, "Turn on Bluetooth in Quick Settings and try again.", Toast.LENGTH_LONG).show()
        } else if (!sender && Build.VERSION.SDK_INT < 31 && !locationEnabled()) {
            Toast.makeText(this, "Turn on Location in Quick Settings to scan on this Android version.", Toast.LENGTH_LONG).show()
        } else action()
    }

    private fun locationEnabled(): Boolean {
        val manager = getSystemService(LocationManager::class.java) ?: return false
        return if (Build.VERSION.SDK_INT >= 28) manager.isLocationEnabled
        else manager.isProviderEnabled(LocationManager.GPS_PROVIDER) || manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    }

    private fun render() {
        if (Hosting.state != Hosting.State.STOPPED) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val store = Hosting.store
        val roomId = selected
        val peer = chatPeer
        if (store != null && roomId != null && peer != null) {
            showChat(store, roomId, peer)
            return
        }
        chatView = null
        chatPeer = null
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(30))
        }
        val scroll = ScrollView(this).apply {
            setBackgroundColor(surfaceColor)
            addView(root)
            fitSystemBars(this)
        }
        setContentView(scroll)
        root.label(getString(R.string.app_name), 38, true)
        root.action("Send nearby", true) {
            bleDialog = showBleSender(ble, { withBle(true, it) }) { kind, payload -> qrDialog(kind.label, payload.qrText, kind.scanHint) }
        }
        root.action("Receive nearby") {
            bleDialog = showBleReceiver(ble) { withBle(false, it) }
        }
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
        val current = rooms.firstOrNull { it.id == selected }
        lobbyPeople = current?.people.orEmpty()
        root.label("Hosting on ${network.name}", 17, true)
        root.label("Guests join Wi-Fi once, then scan the room QR to open chat in Safari or Chrome.")
        root.action("1. Wi-Fi QR", true) {
            qrDialog("1. Join Wi-Fi", network.wifiQr,
                "Network: ${network.name}\n${network.password?.let { "Password: $it\n" }.orEmpty()}On the guest phone, stay connected if Wi-Fi says it has no internet.",
                next = current?.let { room -> { showRoomQr(network, room) } })
        }
        if (current != null) root.action("2. Open chat QR · ${current.title}", true) { showRoomQr(network, current) }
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
        current?.let { room ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = fill(Color.WHITE, 18)
            }
            root.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })
            card.label(room.title, 24, true)
            card.label("Chat with guests", 20, true)
            if (room.people.isEmpty()) card.label("Waiting for a guest to open the chat QR on their phone.")
            room.people.forEach { person ->
                card.action("Chat with ${person.name} · ${if (person.online) "Online" else "Away"}", true) {
                    chatPeer = person.id
                    chatDraft = ""
                    render()
                }
            }
            room.card?.let { card.label(listOf(it.place, it.time, it.note).filter(String::isNotBlank).joinToString(" · ")) }
            card.action(if (room.card == null) "Pin meetup details" else "Edit meetup details") { editCard(store, room) }
            if (room.card != null) card.action("Remove pinned details") { change { store.pin(room.id, null) } }
            card.action("Rotate invite") { change { store.rotate(room.id) } }
            card.action("End room") { confirm("End ${room.title}?", "This closes all chats in this room.", "End room") { store.close(room.id) } }
        }
        root.action("Stop hosting") { confirm("Stop hosting?", "This closes every room and turns off the hotspot.", "Stop hosting") { Hosting.stop() } }
    }

    private fun showRoomQr(network: Hosting.Network, room: RoomStore.HostRoom) {
        if (room.inviteUntil <= System.currentTimeMillis()) {
            change { Hosting.store?.rotate(room.id) }
            Hosting.store?.hostRooms()?.firstOrNull { it.id == room.id }?.let { showRoomQr(network, it) }
            return
        }
        val url = "${network.origin}/join#invite=${room.invite}"
        qrDialog("2. Open chat for ${room.title}", url,
            "On the guest phone, scan this second QR and tap the link to open chat in Safari or Chrome. It works on your Samipya Wi-Fi.", url)
    }

    private data class ChatView(val draft: EditText, val messages: LinearLayout, val scroll: ScrollView, val title: TextView,
                                var rendered: List<RoomStore.Message>? = null)

    private fun showChat(store: RoomStore, roomId: String, peerId: String) {
        val thread = runCatching { store.hostThread(roomId, peerId) }.getOrNull()
        if (thread == null) { leaveChat(); return }
        val savedDraft = chatView?.draft?.text?.toString() ?: chatDraft
        val frame = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(surfaceColor) }
        fitSystemBars(frame)
        val header = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(4)) }
        frame.addView(header)
        header.action("Back to ${thread.roomTitle}") { leaveChat() }
        val title = TextView(this).apply { setTextColor(ink); textSize = 23f; setTypeface(typeface, Typeface.BOLD) }
        header.addView(title)
        val messages = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(12)) }
        val scroll = ScrollView(this).apply { addView(messages) }
        frame.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val composer = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(6), dp(16), dp(10)) }
        val draft = field("Write a message", savedDraft, 1_000).apply { setSingleLine(false); maxLines = 4 }
        composer.addView(draft, LinearLayout.LayoutParams(0, -2, 1f))
        composer.addView(Button(this).apply {
            text = "Send"; isAllCaps = false; setTextColor(Color.WHITE); background = fill(green, 12)
            setOnClickListener {
                if (draft.text.isNotBlank()) {
                    try {
                        store.sendFromHost(roomId, peerId, UUID.randomUUID().toString(), draft.text.toString())
                        draft.text.clear()
                        updateChat(store, roomId)
                    } catch (error: RoomProblem) { draft.error = error.message }
                }
            }
        }, LinearLayout.LayoutParams(dp(76), dp(48)).apply { marginStart = dp(8) })
        frame.addView(composer)
        header.action("Remove guest") {
            confirm("Remove ${thread.person.name}?", "This guest loses access to ${thread.roomTitle}.", "Remove") { store.remove(roomId, peerId) }
        }
        chatView = ChatView(draft, messages, scroll, title)
        setContentView(frame)
        updateChat(store, roomId)
    }

    private fun updateChat(store: RoomStore, roomId: String) {
        val view = chatView ?: return
        val peer = chatPeer ?: return
        val thread = runCatching { store.hostThread(roomId, peer) }.getOrNull()
        if (thread == null) { leaveChat(); return }
        val title = "${thread.person.name} · ${if (thread.person.online) "Online" else "Away"}"
        if (view.title.text != title) view.title.text = title
        if (view.rendered == thread.messages) return
        val atBottom = view.rendered == null || !view.scroll.canScrollVertically(1)
        view.rendered = thread.messages
        view.messages.removeAllViews()
        if (thread.messages.isEmpty()) view.messages.label("Send the first message.")
        thread.messages.forEach { message ->
            val mine = message.senderId == RoomStore.HOST_ID
            view.messages.addView(TextView(this).apply {
                text = message.text
                textSize = 16f
                setTextColor(ink)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                maxWidth = (resources.displayMetrics.widthPixels * 0.78f).toInt()
                background = fill(if (mine) Color.rgb(225, 238, 223) else Color.WHITE, 12)
            }, LinearLayout.LayoutParams(-2, -2).apply {
                gravity = if (mine) Gravity.END else Gravity.START
                bottomMargin = dp(6)
            })
        }
        if (atBottom) view.scroll.post { view.scroll.scrollTo(0, view.messages.height) }
    }

    private fun leaveChat() {
        chatPeer = null
        chatView = null
        chatDraft = ""
        render()
    }

    private fun fitSystemBars(view: View) {
        if (Build.VERSION.SDK_INT >= 30) view.setOnApplyWindowInsetsListener { target, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            target.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
    }

    private fun editCard(store: RoomStore, room: RoomStore.HostRoom) {
        val place = field("Place", room.card?.place, 80)
        val time = field("Time", room.card?.time, 40)
        val note = field("Note", room.card?.note, 240)
        editDialog("Pin meetup details", listOf(place, time, note), "Save") {
            store.pin(room.id, RoomStore.Card(place.text.toString().trim(), time.text.toString().trim(), note.text.toString().trim()))
        }
    }

    private fun qrDialog(title: String, value: String, hint: String, url: String? = null, next: (() -> Unit)? = null) {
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
        val dialog = AlertDialog.Builder(this).setTitle(title).setView(content)
        if (next == null) dialog.setPositiveButton("Done", null)
        else dialog.setPositiveButton("Next: chat QR") { _, _ -> next() }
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

    companion object {
        private const val HOTSPOT_PERMISSION = 17
        private const val BLE_PERMISSION = 18
    }
}
