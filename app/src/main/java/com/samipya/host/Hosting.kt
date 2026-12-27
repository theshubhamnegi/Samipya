package com.samipya.host

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.Executors

internal object Hosting {
    enum class State { STOPPED, STARTING, READY }

    data class Network(val name: String, val password: String?, val origin: String) {
        private fun escape(value: String) = buildString {
            value.forEach { char ->
                if (char in "\\;,:\"") append('\\')
                append(char)
            }
        }

        val wifiQr: String
            get() = "WIFI:T:${if (password == null) "nopass" else "WPA"};S:${escape(name)};" +
                (password?.let { "P:${escape(it)};" } ?: "") + ";"
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null
    private var server: GuestServer? = null
    private var generation = 0

    var listener: (() -> Unit)? = null
    var state = State.STOPPED
        private set
    var error: String? = null
        private set
    var network: Network? = null
        private set
    var store: RoomStore? = null
        private set

    @SuppressLint("MissingPermission") // The applicable runtime permission is checked before starting.
    fun start(context: Context) {
        if (state != State.STOPPED) return
        val app = context.applicationContext
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES
        else Manifest.permission.ACCESS_FINE_LOCATION
        if (app.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            stop("Allow the requested Wi-Fi permission in Settings and try again.")
            return
        }
        val wifi = app.getSystemService(WifiManager::class.java)
        if (wifi == null) {
            stop("This device does not provide Wi-Fi hotspot controls.")
            return
        }
        val run = ++generation
        val before = addresses().toSet()
        state = State.STARTING
        error = null
        listener?.invoke()
        main.postDelayed({
            if (run == generation && state == State.STARTING) stop("The local hotspot timed out. Check Wi-Fi and try again.")
        }, 25_000)
        try {
            wifi.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
                override fun onStarted(hotspot: WifiManager.LocalOnlyHotspotReservation) {
                    if (run != generation) {
                        hotspot.close()
                        return
                    }
                    reservation = hotspot
                    val (ssid, password) = credentials(hotspot)
                    if (ssid.isNullOrBlank()) {
                        stop("Android did not provide Wi-Fi details for this hotspot.")
                        return
                    }
                    openServer(app, run, before, ssid, password)
                }

                override fun onFailed(reason: Int) {
                    if (run == generation) stop("Android could not start the local hotspot (code $reason). Turn off other hotspot sessions and try again.")
                }

                override fun onStopped() {
                    if (run == generation) stop("Android stopped the local hotspot. Start a new hosting session to reconnect.")
                }
            }, main)
        } catch (_: SecurityException) {
            stop("Allow nearby Wi-Fi access in Settings and try again.")
        } catch (_: IllegalStateException) {
            stop("Android could not start the hotspot. Check Wi-Fi and try again.")
        }
    }

    fun stop(message: String? = null) {
        ++generation
        val oldServer = server
        server = null
        if (oldServer != null) worker.execute { oldServer.stop() }
        reservation?.close()
        reservation = null
        store = null
        network = null
        state = State.STOPPED
        error = message
        listener?.invoke()
    }

    private fun openServer(app: Context, run: Int, before: Set<Address>, ssid: String, password: String?, attempt: Int = 0) {
        if (generation != run) return
        val addresses = addresses()
        val candidate = addresses.filter { it !in before && it.wifiLike }.singleOrNull()
            ?: addresses.filter { it.hotspotLike }.singleOrNull()
        if (candidate == null) {
            if (attempt < 20) main.postDelayed({ openServer(app, run, before, ssid, password, attempt + 1) }, 400)
            else stop("Could not find the local hotspot address. Disconnect from other Wi-Fi networks, then try again.")
            return
        }
        worker.execute {
            val rooms = RoomStore()
            rooms.create("Samipya Room")
            try {
                val guestServer = GuestServer(candidate.ip, PORT, rooms) { file ->
                    app.assets.open("guest/$file").use { it.readBytes() }
                }
                try {
                    guestServer.start(5_000, true)
                } catch (error: Exception) {
                    guestServer.stop()
                    throw error
                }
                main.post {
                    if (run != generation) worker.execute { guestServer.stop() }
                    else {
                        store = rooms
                        network = Network(ssid, password, "http://${candidate.ip}:$PORT")
                        server = guestServer
                        state = State.READY
                        listener?.invoke()
                    }
                }
            } catch (_: Exception) {
                main.post { if (run == generation) stop("Could not start the room server on this Wi-Fi network. Try starting the hotspot again.") }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun credentials(hotspot: WifiManager.LocalOnlyHotspotReservation): Pair<String?, String?> {
        return if (Build.VERSION.SDK_INT >= 30) {
            hotspot.softApConfiguration.let { it.ssid to it.passphrase }
        } else {
            hotspot.wifiConfiguration?.let { it.SSID?.removeSurrounding("\"") to it.preSharedKey?.removeSurrounding("\"") }
                ?: (null to null)
        }
    }

    private data class Address(val name: String, val ip: String) {
        val hotspotLike get() = name.startsWith("ap") || name.startsWith("softap") || name.startsWith("swlan")
        val wifiLike get() = hotspotLike || name.startsWith("wlan") || name.startsWith("wifi")
    }

    private fun addresses(): List<Address> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }.flatMap { network ->
            network.inetAddresses.toList().filterIsInstance<Inet4Address>().filter { it.isSiteLocalAddress }.mapNotNull {
                it.hostAddress?.let { ip -> Address(network.name, ip) }
            }
        }
    }.getOrDefault(emptyList())

    private const val PORT = 8080
}
