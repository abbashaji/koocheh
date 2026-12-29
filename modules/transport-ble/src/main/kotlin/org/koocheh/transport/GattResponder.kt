package org.koocheh.transport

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
import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Server half of a GATT link. Once a client subscribes, [onPeer] is launched
 * once for that connection with a two-way [PeerChannel]: client writes are
 * received, and sends go out as notifications.
 * Addresses are keyed in memory only for the life of a connection.
 */
@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
class GattResponder(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onPeer: suspend (PeerChannel) -> Unit,
) {
    private val peers = ConcurrentHashMap<String, ServerPeerChannel>()
    private val mtus = ConcurrentHashMap<String, Int>()
    private val notifyLock = Any()
    private var server: BluetoothGattServer? = null
    private lateinit var response: BluetoothGattCharacteristic

    private val callback = object : BluetoothGattServerCallback() {
        override fun onConnectionStateChange(d: BluetoothDevice, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                peers.remove(d.address)?.onDisconnected()
                mtus.remove(d.address)
            }
        }

        override fun onMtuChanged(d: BluetoothDevice, mtu: Int) { mtus[d.address] = mtu }

        override fun onDescriptorWriteRequest(
            d: BluetoothDevice, id: Int, desc: BluetoothGattDescriptor,
            prepared: Boolean, needsResponse: Boolean, offset: Int, value: ByteArray?,
        ) {
            if (needsResponse) server?.sendResponse(d, id, BluetoothGatt.GATT_SUCCESS, 0, null)
            if (desc.uuid == BleProtocol.CCCD_UUID &&
                value?.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == true
            ) {
                val peer = peerFor(d)
                if (peer.claimStart()) serve(peer)
            }
        }

        override fun onCharacteristicWriteRequest(
            d: BluetoothDevice, id: Int, c: BluetoothGattCharacteristic,
            prepared: Boolean, needsResponse: Boolean, offset: Int, value: ByteArray?,
        ) {
            // Frames are split to the MTU, so long (prepared) writes are never expected.
            val ok = !prepared && value != null && peerFor(d).onWrite(value)
            if (needsResponse) {
                val status = if (ok) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_FAILURE
                server?.sendResponse(d, id, status, 0, null)
            }
        }

        override fun onNotificationSent(d: BluetoothDevice, status: Int) {
            peers[d.address]?.onSent(status == BluetoothGatt.GATT_SUCCESS)
        }
    }

    fun start() {
        if (server != null) return
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val s = manager.openGattServer(context, callback) ?: return
        val service = BluetoothGattService(BleProtocol.APP_SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        service.addCharacteristic(BluetoothGattCharacteristic(
            BleProtocol.REQUEST_CHAR_UUID,
            BluetoothGattCharacteristic.PROPERTY_WRITE,
            BluetoothGattCharacteristic.PERMISSION_WRITE,
        ))
        response = BluetoothGattCharacteristic(
            BleProtocol.RESPONSE_CHAR_UUID,
            BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ,
        ).also {
            it.addDescriptor(BluetoothGattDescriptor(
                BleProtocol.CCCD_UUID,
                BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE,
            ))
        }
        service.addCharacteristic(response)
        server = s
        s.addService(service)
    }

    fun stop() {
        peers.values.forEach { it.close() }
        peers.clear()
        mtus.clear()
        server?.close()
        server = null
    }

    private fun peerFor(device: BluetoothDevice): ServerPeerChannel =
        peers.computeIfAbsent(device.address) {
            ServerPeerChannel(
                mtu = { mtus[device.address] ?: DEFAULT_MTU },
                notify = { notifyChunk(device, it) },
                disconnect = { server?.cancelConnection(device) },
                timeoutMs = TIMEOUT_MS,
            )
        }

    // The characteristic value is shared by all connections.
    private fun notifyChunk(device: BluetoothDevice, chunk: ByteArray): Boolean = synchronized(notifyLock) {
        response.value = chunk
        server?.notifyCharacteristicChanged(device, response, false) == true
    }

    private fun serve(peer: ServerPeerChannel) {
        scope.launch {
            try {
                onPeer(peer)
            } catch (e: CancellationException) {
                peer.close()
                throw e
            } catch (e: Exception) {
                // A failing peer must not take down the caller's scope.
                peer.close()
            }
        }
    }

    private companion object {
        const val DEFAULT_MTU = 23
        const val TIMEOUT_MS = 10_000L
    }
}
