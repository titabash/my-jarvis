package dev.aurapilot

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import dev.aurapilot.link.BleFraming
import dev.aurapilot.link.Credentials
import dev.aurapilot.link.Identity
import dev.aurapilot.link.PairingSession
import dev.aurapilot.link.SetupController
import java.util.UUID
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * Bluetooth setup for the Muse app on a phone. Android advertises only the adapter's own name, so the glasses are
 * renamed while setup is open and get their name back when it closes. Callers hold the Bluetooth permissions.
 */
@SuppressLint("MissingPermission")
class PairingServer(
    private val context: Context, identity: Identity, sdkToken: String?, online: () -> Boolean,
    provision: (Credentials) -> String?, private val onClosed: (paired: Boolean, error: String?) -> Unit,
) {
    private val adapter = context.getSystemService(BluetoothManager::class.java).adapter
    private val main = Handler(Looper.getMainLooper())
    private val name = identity.bleName
    private val sent = Semaphore(0)
    private var server: BluetoothGattServer? = null
    private val tx = BluetoothGattCharacteristic(TX, BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
        BluetoothGattCharacteristic.PERMISSION_READ).apply {
        addDescriptor(BluetoothGattDescriptor(CCCD, BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE))
    }
    /** The phone doing setup: the first that writes here. Other Bluetooth devices also show up as connections. */
    @Volatile private var phone: BluetoothDevice? = null
    @Volatile private var mtu = 23
    @Volatile private var closed = false
    private val controller = SetupController(
        PairingSession(identity, BuildConfig.VERSION_NAME, sdkToken), identity.nodeId, online, provision,
        ::send, { phone?.let { server?.cancelConnection(it) } }, { main.postDelayed({ close(true, null) }, 1_500) })

    fun open() {
        val advertiser = adapter?.takeIf { it.isEnabled }?.bluetoothLeAdvertiser
            ?: return close(false, context.getString(R.string.bluetooth_off))
        prefs(context).run { if (!contains(OLD_NAME)) edit().putString(OLD_NAME, adapter.name).commit() }
        adapter.name = name
        server = context.getSystemService(BluetoothManager::class.java).openGattServer(context, gatt)
            ?: return close(false, context.getString(R.string.bluetooth_closed))
        val rx = BluetoothGattCharacteristic(RX, BluetoothGattCharacteristic.PROPERTY_WRITE or
            BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE, BluetoothGattCharacteristic.PERMISSION_WRITE)
        server!!.addService(BluetoothGattService(SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY).apply {
            addCharacteristic(rx); addCharacteristic(tx)
        })
        main.postDelayed({ close(false, context.getString(R.string.pairing_timeout)) }, WINDOW_MS)
        advertiseWhenRenamed(advertiser, SystemClock.uptimeMillis() + 3_000)
    }

    private fun advertiseWhenRenamed(advertiser: android.bluetooth.le.BluetoothLeAdvertiser, until: Long) {
        if (closed) return
        if (adapter.name != name && SystemClock.uptimeMillis() < until) {
            main.postDelayed({ advertiseWhenRenamed(advertiser, until) }, 100)
            return
        }
        advertiser.startAdvertising(
            AdvertiseSettings.Builder().setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH).setConnectable(true).build(),
            // The Muse app looks for this marker too: test company id 0xFFFF, then flags, 0 for "not set up yet".
            AdvertiseData.Builder().addServiceUuid(ParcelUuid(SERVICE)).addManufacturerData(0xFFFF, byteArrayOf(0)).build(),
            AdvertiseData.Builder().setIncludeDeviceName(true).build(), advertising)
    }

    private val advertising = object : AdvertiseCallback() {
        override fun onStartFailure(errorCode: Int) = close(false, context.getString(R.string.bluetooth_advertising, errorCode))
    }

    fun close(paired: Boolean = false, error: String? = null) {
        if (closed) return
        closed = true
        main.removeCallbacksAndMessages(null)
        controller.close()
        runCatching { adapter?.bluetoothLeAdvertiser?.stopAdvertising(advertising) }
        server?.close()
        restoreName(context)
        onClosed(paired, error)
    }

    /** Runs on the controller's thread; one packet at a time, as Android requires. */
    private fun send(message: ByteArray) {
        val device = phone ?: return
        for (packet in BleFraming.split(message, mtu)) {
            sent.drainPermits()
            val status = server?.notifyCharacteristicChanged(device, tx, false, packet)
            if (status != 0 || !sent.tryAcquire(3, TimeUnit.SECONDS)) return
        }
    }

    private val gatt = object : BluetoothGattServerCallback() {
        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_DISCONNECTED && device == phone) {
                phone = null; mtu = 23; sent.release(); controller.onDisconnect()
            }
        }
        override fun onMtuChanged(device: BluetoothDevice, value: Int) { mtu = value }
        override fun onNotificationSent(device: BluetoothDevice, status: Int) = sent.release()

        private fun claim(device: BluetoothDevice): Boolean {
            if (phone == null) phone = device
            return phone == device
        }
        private fun answer(device: BluetoothDevice, id: Int, ok: Boolean, value: ByteArray? = null) {
            server?.sendResponse(device, id, if (ok) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_FAILURE, 0, value)
        }
        override fun onCharacteristicWriteRequest(device: BluetoothDevice, requestId: Int, characteristic: BluetoothGattCharacteristic,
                                                  preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray) {
            val ok = characteristic.uuid == RX && !preparedWrite && offset == 0 && claim(device)
            if (responseNeeded) answer(device, requestId, ok, value)
            if (ok) controller.onWrite(value)
        }
        override fun onDescriptorWriteRequest(device: BluetoothDevice, requestId: Int, descriptor: BluetoothGattDescriptor,
                                              preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray) {
            val ok = claim(device)
            if (responseNeeded) answer(device, requestId, ok, value)
        }
        override fun onDescriptorReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, descriptor: BluetoothGattDescriptor) =
            answer(device, requestId, true, if (device == phone) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else byteArrayOf(0, 0))
        override fun onCharacteristicReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, characteristic: BluetoothGattCharacteristic) =
            answer(device, requestId, true, ByteArray(0))
    }

    companion object {
        private val SERVICE = UUID.fromString("7fdd3d1c-38ea-46cf-8b46-314ecf5f240c")
        private val RX = UUID.fromString("4d593029-28a2-4a6e-a1f0-3c2d5e8f9b01")
        private val TX = UUID.fromString("d75dc4ca-7b2b-4e9c-8f0a-1d2e3f4a5b6c")
        private val CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private const val WINDOW_MS = 300_000L
        private const val OLD_NAME = "bluetooth_name"
        private fun prefs(context: Context) = context.getSharedPreferences("pairing", Context.MODE_PRIVATE)

        /** Also called when the app starts, in case it died while setup was open. */
        @Synchronized fun restoreName(context: Context) {
            val old = prefs(context).getString(OLD_NAME, null) ?: return
            val adapter = context.getSystemService(BluetoothManager::class.java).adapter ?: return
            if (runCatching { adapter.setName(old) }.getOrDefault(false)) prefs(context).edit().remove(OLD_NAME).apply()
        }
    }
}
