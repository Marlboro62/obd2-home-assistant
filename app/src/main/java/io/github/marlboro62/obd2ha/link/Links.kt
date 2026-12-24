package io.github.marlboro62.obd2ha.link

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import io.github.marlboro62.obd2ha.core.*
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID
import kotlin.concurrent.thread

object Links {
    fun create(context: Context, v: Vehicle): Transport = when (v.link) {
        LinkType.DEMO -> DemoAdapter()
        LinkType.WIFI -> WifiLink(v.address)
        LinkType.CLASSIC -> ClassicLink(device(context, v.address))
        LinkType.BLE -> BleLink(context, device(context, v.address))
    }

    private fun device(context: Context, address: String): BluetoothDevice {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: throw IOException("Pas de Bluetooth sur cet appareil")
        if (!adapter.isEnabled) throw IOException("Le Bluetooth est coupé")
        return try { adapter.getRemoteDevice(address) } catch (e: IllegalArgumentException) { throw IOException("Adresse Bluetooth invalide") }
    }
}

/** Flux d'octets (Bluetooth classique, Wi-Fi) : un fil lit en continu et remplit le tampon. */
abstract class StreamLink : Transport {
    private var buffer = PromptBuffer()
    @Volatile private var out: OutputStream? = null

    protected fun attach(input: InputStream, output: OutputStream) {
        val b = PromptBuffer().also { buffer = it }
        out = output
        thread(isDaemon = true, name = "obd-lecture") {
            val chunk = ByteArray(512)
            try {
                while (true) {
                    val n = input.read(chunk)
                    if (n < 0) break
                    b.append(chunk, n)
                }
            } catch (ignored: IOException) {
            }
            b.fail("Liaison avec l'adaptateur perdue")
        }
    }

    override fun exchange(command: String, timeoutMs: Long): String {
        val o = out ?: throw IOException("Adaptateur non connecté")
        buffer.prepare()
        o.write((command + "\r").toByteArray(Charsets.US_ASCII)); o.flush()
        return buffer.reply(command, timeoutMs)
    }

    override fun close() { out = null; buffer.fail("Déconnecté") }
}

class WifiLink(private val address: String) : StreamLink() {
    private val socket = Socket()
    override fun open() {
        val host = address.substringBeforeLast(':')
        val port = address.substringAfterLast(':', "").toIntOrNull()?.takeIf { it in 1..65535 } ?: throw IOException("Adresse Wi-Fi invalide (ex. 192.168.0.10:35000)")
        try {
            socket.connect(InetSocketAddress(host, port), 6000)
        } catch (e: IOException) {
            close(); throw IOException("Adaptateur Wi-Fi injoignable à $address")
        }
        socket.tcpNoDelay = true
        attach(socket.getInputStream(), socket.getOutputStream())
    }
    override fun close() { super.close(); runCatching { socket.close() } }
}

@SuppressLint("MissingPermission") // autorisation vérifiée avant le démarrage du service
class ClassicLink(private val device: BluetoothDevice) : StreamLink() {
    @Volatile private var socket: BluetoothSocket? = null
    @Volatile private var closed = false

    override fun open() {
        try {
            connect(device.createRfcommSocketToServiceRecord(SPP))
        } catch (first: IOException) {
            if (closed) throw IOException("Déconnecté")
            runCatching { socket?.close() }
            // Beaucoup de clones ELM327 n'acceptent que le canal 1 direct
            try {
                val m = device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
                connect(m.invoke(device, 1) as BluetoothSocket)
            } catch (second: Exception) {
                close(); throw IOException("Adaptateur Bluetooth injoignable. Est-il branché et alimenté ?")
            }
        }
        val s = socket ?: throw IOException("Déconnecté")
        attach(s.inputStream, s.outputStream)
    }

    private fun connect(s: BluetoothSocket) { socket = s; s.connect(); if (closed) { s.close(); throw IOException("Déconnecté") } }
    override fun close() { closed = true; super.close(); runCatching { socket?.close() } }

    private companion object { val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB") }
}
