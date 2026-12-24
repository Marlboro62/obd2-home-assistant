package io.github.marlboro62.obd2ha.core

import java.io.IOException

/** Liaison série avec un adaptateur ELM327. Méthodes bloquantes, hors du thread principal. */
interface Transport {
    fun open()

    /** Envoie [command] et renvoie tout jusqu'à l'invite « > ». */
    fun exchange(command: String, timeoutMs: Long): String
    fun close()
}

class AdapterTimeout(command: String) : IOException("L'adaptateur n'a pas répondu à $command")

/** La liaison marche, mais la voiture ne répond pas (contact coupé, protocole inconnu). */
class CarSilent(message: String) : Exception(message)

/** Accumule les octets reçus et rend la main à l'arrivée de l'invite « > ». */
class PromptBuffer(private val lateWaitMs: Long = 1000) {
    private val lock = Object()
    private val text = StringBuilder()
    private var late = false
    @Volatile private var failure: String? = null

    fun append(bytes: ByteArray, count: Int = bytes.size) = synchronized(lock) {
        for (i in 0 until count) {
            val c = bytes[i].toInt() and 0xFF
            if (c != 0) text.append(c.toChar())
        }
        if (text.length > MAX) failure = "L'adaptateur envoie des données en continu"
        lock.notifyAll()
    }

    fun fail(reason: String) = synchronized(lock) { if (failure == null) failure = reason; lock.notifyAll() }

    /** À appeler avant chaque commande : jette la réponse tardive d'une commande précédente. */
    fun prepare() = synchronized(lock) {
        if (late) { await(lateWaitMs); late = false }
        text.clear()
        failure?.let { throw IOException(it) }
    }

    fun reply(command: String, timeoutMs: Long): String = synchronized(lock) {
        if (!await(timeoutMs)) { late = true; throw AdapterTimeout(command) }
        val end = text.indexOf(">")
        text.substring(0, end).also { text.delete(0, end + 1) }
    }

    private fun await(ms: Long): Boolean {
        val end = System.nanoTime() + ms * 1_000_000
        while (text.indexOf(">") < 0) {
            failure?.let { throw IOException(it) }
            val left = (end - System.nanoTime()) / 1_000_000
            if (left <= 0) return false
            lock.wait(left)
        }
        return true
    }

    private companion object { const val MAX = 64 * 1024 }
}
