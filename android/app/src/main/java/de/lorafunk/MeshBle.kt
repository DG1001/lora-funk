@file:Suppress("DEPRECATION")

package de.lorafunk

import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.Context
import android.os.Handler
import android.util.Log
import java.util.UUID

/**
 * Bluetooth-Verbindung zu einem Meshtastic-Board. Alles läuft auf dem Handler-Thread.
 * GATT erlaubt nur eine Operation gleichzeitig, deshalb die Warteschlange.
 */
@SuppressLint("MissingPermission")
class MeshBle(private val context: Context, private val handler: Handler, private val listener: Listener) {
    interface Listener {
        fun onReady()
        fun onPacket(data: ByteArray)
        fun onDisconnected(reason: String)
    }

    companion object {
        val SERVICE: UUID = UUID.fromString("6ba1b218-15a8-461f-9fa8-5dcae273eafd")
        private val TO_RADIO = UUID.fromString("f75c76d2-129e-4dad-a1dd-7866124401e7")
        private val FROM_RADIO = UUID.fromString("2c55e69e-4993-11ed-b878-0242ac120002")
        private val FROM_NUM = UUID.fromString("ed9da18c-a800-4f66-a670-aa7547e34453")
        private val CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private const val TAG = "MeshBle"
        private const val TIMEOUT_MS = 20_000L
    }

    private var gatt: BluetoothGatt? = null
    private var toRadio: BluetoothGattCharacteristic? = null
    private var fromRadio: BluetoothGattCharacteristic? = null
    private val writes = ArrayDeque<ByteArray>()
    private var readWanted = false
    private var busy = false
    private var ready = false

    private val timeout = Runnable { close("Zeitüberschreitung") }
    private fun armTimeout() { handler.removeCallbacks(timeout); handler.postDelayed(timeout, TIMEOUT_MS) }
    private fun clearTimeout() = handler.removeCallbacks(timeout)

    fun connect(device: BluetoothDevice) {
        release()
        armTimeout()
        gatt = device.connectGatt(
            context, false, callback, BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK, handler
        )
        if (gatt == null) close("Bluetooth nicht verfügbar")
    }

    fun send(data: ByteArray) { writes.addLast(data); next() }

    /** Holt alles ab, was das Board bereithält. */
    fun poll() { readWanted = true; next() }

    fun release() {
        clearTimeout()
        gatt?.let { it.disconnect(); it.close() }
        gatt = null; toRadio = null; fromRadio = null
        writes.clear(); readWanted = false; busy = false; ready = false
    }

    private fun close(reason: String) {
        if (gatt == null && !ready && reason != "Bluetooth nicht verfügbar") return
        Log.w(TAG, "Getrennt: $reason")
        release()
        listener.onDisconnected(reason)
    }

    private fun next() {
        val g = gatt ?: return
        if (busy || !ready) return
        val data = writes.firstOrNull()
        val started = when {
            data != null -> toRadio!!.let {
                it.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                it.value = data
                g.writeCharacteristic(it)
            }
            readWanted -> { readWanted = false; g.readCharacteristic(fromRadio) }
            else -> return
        }
        if (started) { busy = true; armTimeout() } else close("Bluetooth-Fehler")
    }

    private fun done() { busy = false; clearTimeout() }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (g !== gatt) return
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                armTimeout()
                if (!g.requestMtu(517)) g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) close("Verbindung getrennt ($status)")
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            // Kann auch später vom Board ausgelöst werden, dann nicht erneut suchen.
            if (g === gatt && toRadio == null) g.discoverServices()
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (g !== gatt || toRadio != null) return
            val service = g.getService(SERVICE)
            val num = service?.getCharacteristic(FROM_NUM)
            fromRadio = service?.getCharacteristic(FROM_RADIO)
            toRadio = service?.getCharacteristic(TO_RADIO)
            val cccd = num?.getDescriptor(CCCD)
            if (toRadio == null || fromRadio == null || cccd == null) return close("Kein Meshtastic-Board")
            g.setCharacteristicNotification(num, true)
            cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            armTimeout()
            if (!g.writeDescriptor(cccd)) close("Bluetooth-Fehler")
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            if (g !== gatt) return
            clearTimeout()
            if (status != BluetoothGatt.GATT_SUCCESS) return close("Kopplung prüfen ($status)")
            ready = true
            listener.onReady()
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (g !== gatt) return
            done()
            if (status != BluetoothGatt.GATT_SUCCESS) return close("Senden fehlgeschlagen ($status)")
            writes.removeFirstOrNull()
            poll()
        }

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (g !== gatt) return
            done()
            if (status != BluetoothGatt.GATT_SUCCESS) return close("Lesen fehlgeschlagen ($status)")
            val data = c.value?.copyOf()
            if (data != null && data.isNotEmpty()) {
                readWanted = true // solange lesen, bis das Board leer meldet
                listener.onPacket(data)
            }
            next()
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (g === gatt) poll()
        }
    }
}
