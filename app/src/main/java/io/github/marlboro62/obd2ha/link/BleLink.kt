package io.github.marlboro62.obd2ha.link

import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.Context
import android.os.Build
import io.github.marlboro62.obd2ha.core.AdapterTimeout
import io.github.marlboro62.obd2ha.core.PromptBuffer
import io.github.marlboro62.obd2ha.core.Transport
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * Adaptateur ELM327 en Bluetooth basse consommation : une caractéristique reçoit les commandes,
 * une autre notifie les réponses. Adapté d'OBD2 Reader (MIT, © 2026 zakwakian), voir LICENCES-TIERCES.md.
 */
@SuppressLint("MissingPermission")
class BleLink(private val context: Context, private val device: BluetoothDevice) : Transport {
    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var writer: BluetoothGattCharacteristic? = null
    @Volatile private var failure: String? = null
    @Volatile private var closed = false
    @Volatile private var services = CountDownLatch(1)
    @Volatile private var descriptor = CountDownLatch(1)
    @Volatile private var replies = PromptBuffer()
    private val ack = Semaphore(0)

    private inner class Callback : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (g !== gatt && gatt != null) return
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) g.discoverServices()
            else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) lost("Liaison Bluetooth perdue (code $status)")
        }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) = services.countDown()
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) = descriptor.countDown()
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) = ack.release()

        @Deprecated("Android 12 et avant")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) c.value?.let { replies.append(it) }
        }
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) = replies.append(value)
    }

    private fun lost(reason: String) {
        if (failure == null) failure = reason
        services.countDown(); descriptor.countDown(); ack.release(); replies.fail(failure!!)
    }

    override fun open() {
        // La pile Bluetooth d'Android échoue souvent au premier essai (code 133) : on réessaie une fois
        for (attempt in 1..2) {
            failure = null; services = CountDownLatch(1); descriptor = CountDownLatch(1); replies = PromptBuffer()
            gatt = device.connectGatt(context, false, Callback(), BluetoothDevice.TRANSPORT_LE) ?: throw IOException("Connexion Bluetooth impossible")
            if (services.await(15, TimeUnit.SECONDS) && failure == null) break
            release()
            if (closed) throw IOException("Déconnecté")
            if (attempt == 2) throw IOException("Adaptateur Bluetooth injoignable. Est-il branché et alimenté ?")
            Thread.sleep(600)
        }
        val g = gatt ?: throw IOException("Déconnecté")
        g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
        val (notify, write) = pick(g.services) ?: run { close(); throw IOException("Cet appareil n'est pas un adaptateur OBD2 reconnu") }
        writer = write
        g.setCharacteristicNotification(notify, true)
        notify.getDescriptor(uuid("2902"))?.let { d ->
            val value = if (notify.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(d, value)
            else @Suppress("DEPRECATION") run { d.value = value; g.writeDescriptor(d) }
            descriptor.await(5, TimeUnit.SECONDS)
        }
        failure?.let { close(); throw IOException(it) }
    }

    override fun exchange(command: String, timeoutMs: Long): String {
        val g = gatt ?: throw IOException("Adaptateur non connecté")
        val c = writer ?: throw IOException("Adaptateur non connecté")
        replies.prepare()
        ack.drainPermits()
        for (part in (command + "\r").toByteArray(Charsets.US_ASCII).toList().chunked(20)) {
            if (!write(g, c, part.toByteArray())) throw IOException("Écriture Bluetooth refusée")
            if (!ack.tryAcquire(3, TimeUnit.SECONDS)) throw AdapterTimeout(command)
            failure?.let { throw IOException(it) }
        }
        return replies.reply(command, timeoutMs)
    }

    private fun write(g: BluetoothGatt, c: BluetoothGattCharacteristic, bytes: ByteArray): Boolean {
        val type = if (c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        return if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(c, bytes, type) == BluetoothStatusCodes.SUCCESS
        else @Suppress("DEPRECATION") run { c.writeType = type; c.value = bytes; g.writeCharacteristic(c) }
    }

    override fun close() { closed = true; lost("Déconnecté"); release() }

    private fun release() {
        val g = gatt
        gatt = null; writer = null
        runCatching { g?.disconnect(); g?.close() }
    }

    private fun pick(list: List<BluetoothGattService>): Pair<BluetoothGattCharacteristic, BluetoothGattCharacteristic>? {
        fun has(c: BluetoothGattCharacteristic, mask: Int) = c.properties and mask != 0
        return list.filterNot { it.uuid in IGNORED }
            .sortedBy { s -> PREFERRED.indexOf(s.uuid).let { if (it < 0) Int.MAX_VALUE else it } }
            .firstNotNullOfOrNull { s ->
                val n = s.characteristics.firstOrNull { has(it, BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE) }
                val w = s.characteristics.firstOrNull { has(it, BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) }
                if (n != null && w != null) n to w else null
            }
    }

    private companion object {
        fun uuid(short: String): UUID = UUID.fromString("0000$short-0000-1000-8000-00805F9B34FB")
        val PREFERRED = listOf(uuid("FFF0"), uuid("FFE0"), uuid("18F0"), UUID.fromString("E7810A71-73AE-499D-8C15-FAA9AEF0C3F2"))
        val IGNORED = setOf(uuid("1800"), uuid("1801"), uuid("180A"), uuid("180F"))
    }
}
