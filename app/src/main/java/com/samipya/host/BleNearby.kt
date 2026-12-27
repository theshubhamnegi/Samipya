package com.samipya.host

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import java.security.SecureRandom
import java.util.UUID

// MainActivity checks the applicable runtime permissions before each operation.
@SuppressLint("MissingPermission")
internal class BleNearby(context: Context) {
    data class Offer(val device: BluetoothDevice, val token: ByteArray) {
        val code get() = BleNote.code(token)
        val key get() = "${device.address}:$code"
    }

    private val app = context.applicationContext
    private val manager = app.getSystemService(BluetoothManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var generation = 0
    private var timeout: Runnable? = null
    private var scan: Pair<BluetoothLeScanner, ScanCallback>? = null
    private var advertisement: Pair<BluetoothLeAdvertiser, AdvertiseCallback>? = null
    private var server: BluetoothGattServer? = null
    private var client: BluetoothGatt? = null

    val enabled get() = manager?.adapter?.isEnabled == true

    fun advertise(kind: QuickKind, payload: QuickPayload, update: (String, Boolean) -> Unit) {
        val token = ByteArray(BleNote.OFFER_BYTES).also(SecureRandom()::nextBytes)
        val packet = BleNote.encode(token, kind, payload)
        close()
        val run = generation
        val advertiser = manager?.adapter?.bluetoothLeAdvertiser ?: run {
            update("This phone cannot broadcast over Bluetooth LE. You can show the QR instead.", false)
            return
        }
        val settings = AdvertiseSettings.Builder().setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setConnectable(true).setTimeout(60_000).build()
        val data = AdvertiseData.Builder().addServiceUuid(EDDYSTONE).addServiceData(EDDYSTONE, BleNote.advertisement(token)).build()
        val advertising = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings) = post(run) {
                update("Broadcasting ${BleNote.code(token)} for 60 seconds. Anyone nearby with Samipya can receive it.", true)
                expire(run, 60_000) { update("Broadcast ended. Tap Broadcast again to resend.", false) }
            }

            override fun onStartFailure(errorCode: Int) = post(run) {
                close()
                update("Bluetooth could not start broadcasting (code $errorCode).", false)
            }
        }
        val mtuByDevice = mutableMapOf<String, Int>()
        val callback = object : BluetoothGattServerCallback() {
            override fun onServiceAdded(status: Int, service: BluetoothGattService) = post(run) {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    advertisement = advertiser to advertising
                    try { advertiser.startAdvertising(settings, data, advertising) }
                    catch (_: SecurityException) { close(); update("Allow Bluetooth access and try again.", false) }
                } else {
                    close()
                    update("Bluetooth could not set up the message (code $status).", false)
                }
            }

            override fun onMtuChanged(device: BluetoothDevice, mtu: Int) = post(run) { mtuByDevice[device.address] = mtu }

            override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) = post(run) {
                if (newState == BluetoothProfile.STATE_DISCONNECTED) mtuByDevice.remove(device.address)
            }

            override fun onCharacteristicReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, characteristic: BluetoothGattCharacteristic) = post(run) {
                val status = when {
                    characteristic.uuid != MESSAGE -> BluetoothGatt.GATT_READ_NOT_PERMITTED
                    offset !in 0..packet.size -> BluetoothGatt.GATT_INVALID_OFFSET
                    else -> BluetoothGatt.GATT_SUCCESS
                }
                val length = (mtuByDevice[device.address] ?: 23) - 1
                val bytes = if (status == BluetoothGatt.GATT_SUCCESS) packet.copyOfRange(offset, minOf(packet.size, offset + length)) else null
                runCatching { server?.sendResponse(device, requestId, status, offset, bytes) }
            }
        }
        val service = BluetoothGattService(SERVICE.uuid, BluetoothGattService.SERVICE_TYPE_PRIMARY).apply {
            addCharacteristic(BluetoothGattCharacteristic(MESSAGE, BluetoothGattCharacteristic.PROPERTY_READ, BluetoothGattCharacteristic.PERMISSION_READ))
        }
        update("Starting Bluetooth broadcast…", true)
        expire(run, 10_000) { update("Bluetooth didn’t start. Try again or show the QR.", false) }
        try {
            server = manager?.openGattServer(app, callback)
            if (server?.addService(service) == true) return
            close()
            update("Bluetooth could not open a message service on this phone.", false)
        } catch (_: SecurityException) {
            close()
            update("Allow Bluetooth access and try again.", false)
        }
    }

    fun scan(found: (Offer) -> Unit, ended: (String) -> Unit) {
        close()
        val run = generation
        val scanner = manager?.adapter?.bluetoothLeScanner ?: run { ended("Turn on Bluetooth and scan again."); return }
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) = post(run) {
                val frame = result.scanRecord?.getServiceData(EDDYSTONE) ?: return@post
                val token = BleNote.parseOffer(frame) ?: return@post
                if (result.isConnectable) found(Offer(result.device, token))
            }

            override fun onScanFailed(errorCode: Int) = post(run) {
                close()
                ended("Bluetooth scanning failed (code $errorCode). Try scanning again.")
            }
        }
        val filter = ScanFilter.Builder().setServiceData(EDDYSTONE, BleNote.filterPrefix, BleNote.filterMask).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        try {
            scan = scanner to callback
            scanner.startScan(listOf(filter), settings, callback)
            expire(run, 30_000) { ended("Scan finished. Tap Scan again for fresh offers.") }
        } catch (_: SecurityException) {
            close()
            ended("Allow Bluetooth access and try scanning again.")
        }
    }

    @Suppress("DEPRECATION") // The old read callback is required on Android 8 through 12.
    fun receive(offer: Offer, complete: (Result<BleNote.Received>) -> Unit) {
        close()
        val run = generation
        var discovering = false
        fun finish(result: Result<BleNote.Received>) {
            close()
            complete(result)
        }
        fun fail(message: String) = finish(Result.failure(IllegalStateException(message)))
        fun discover(gatt: BluetoothGatt) {
            if (discovering) return
            discovering = true
            if (!gatt.discoverServices()) fail("Couldn’t find the sender’s Bluetooth service.")
        }
        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) = post(run) {
                if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                    fail("The sender disconnected. Ask them to broadcast again.")
                } else if (newState == BluetoothProfile.STATE_CONNECTED && !gatt.requestMtu(517)) discover(gatt)
            }

            override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) = post(run) { discover(gatt) }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) = post(run) {
                val characteristic = gatt.getService(SERVICE.uuid)?.getCharacteristic(MESSAGE)
                if (status != BluetoothGatt.GATT_SUCCESS || characteristic == null || !gatt.readCharacteristic(characteristic)) {
                    fail("This Bluetooth offer is no longer available.")
                }
            }

            override fun onCharacteristicRead(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
                finishRead(value.copyOf(), status)
            }

            @Deprecated("Android versions below API 33 report the value through the characteristic")
            override fun onCharacteristicRead(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
                if (Build.VERSION.SDK_INT < 33) finishRead(characteristic.value?.copyOf(), status)
            }

            private fun finishRead(value: ByteArray?, status: Int) = post(run) {
                if (status == BluetoothGatt.GATT_SUCCESS && value != null) finish(runCatching { BleNote.decode(offer.token, value) })
                else fail("Couldn’t read the Bluetooth message. Try again.")
            }
        }
        expire(run, 15_000) { complete(Result.failure(IllegalStateException("Bluetooth timed out. Ask the sender to broadcast again."))) }
        try {
            client = offer.device.connectGatt(app, false, callback, BluetoothDevice.TRANSPORT_LE)
            if (client == null) fail("Couldn’t connect to the sender.")
        } catch (_: SecurityException) {
            fail("Allow Bluetooth access and try again.")
        }
    }

    fun close() {
        generation++
        timeout?.let(main::removeCallbacks)
        timeout = null
        scan?.let { (scanner, callback) -> runCatching { scanner.stopScan(callback) } }
        scan = null
        advertisement?.let { (advertiser, callback) -> runCatching { advertiser.stopAdvertising(callback) } }
        advertisement = null
        client?.let { runCatching { it.close() } }
        client = null
        server?.let { runCatching { it.close() } }
        server = null
    }

    private fun post(run: Int, action: () -> Unit) { main.post { if (run == generation) action() } }

    private fun expire(run: Int, delay: Long, action: () -> Unit) {
        timeout?.let(main::removeCallbacks)
        timeout = Runnable { if (run == generation) { close(); action() } }.also { main.postDelayed(it, delay) }
    }

    companion object {
        private val EDDYSTONE = ParcelUuid(UUID.fromString("0000feaa-0000-1000-8000-00805f9b34fb"))
        private val SERVICE = ParcelUuid(UUID.fromString("047d3327-126b-4f1a-92a3-57b519b321cb"))
        private val MESSAGE = UUID.fromString("dfa41039-abd1-4da7-b95d-f865f38e11fa")
    }
}
