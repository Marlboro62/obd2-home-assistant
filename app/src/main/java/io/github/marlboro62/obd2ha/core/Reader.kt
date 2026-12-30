package io.github.marlboro62.obd2ha.core

import java.util.concurrent.ConcurrentHashMap

data class Reading(val pid: Pid, val value: Double, val at: Long)

/** Dernières valeurs lues, partagées entre la lecture, l'envoi et l'écran. */
class Readings {
    private val map = ConcurrentHashMap<String, Reading>()
    @Volatile var version = 0L; private set

    private val extremes = ConcurrentHashMap<String, Pair<Double, Double>>()
    private val past = ConcurrentHashMap<String, ArrayDeque<Reading>>()

    fun put(r: Reading) {
        val id = id(r.pid)
        map[id] = r; version++
        // Une valeur par seconde au plus : de quoi tracer la dernière minute
        if (r.value.isFinite()) extremes.merge(id, r.value to r.value) { a, b -> minOf(a.first, b.first) to maxOf(a.second, b.second) }
        if (r.value.isFinite()) past.getOrPut(id) { ArrayDeque() }.let { q ->
            synchronized(q) { if (q.isEmpty() || r.at - q.last().at >= 1000) { q.addLast(r); if (q.size > 60) q.removeFirst() } }
        }
    }

    /** Dernières valeurs, de la plus ancienne à la plus récente. */
    fun history(pid: Pid): List<Double> = past[id(pid)]?.let { q -> synchronized(q) { q.map { it.value } } }.orEmpty()
    fun get(pid: Pid): Reading? = map[id(pid)]
    fun get(id: String): Reading? = map[id]
    /** Plus petite et plus grande valeurs depuis le départ. */
    fun extremes(pid: Pid): Pair<Double, Double>? = extremes[id(pid)]
    /** [all] : oublie aussi les extrêmes, pour un nouveau trajet. */
    fun clear(all: Boolean = true) { map.clear(); past.clear(); if (all) extremes.clear(); version++ }

    companion object {
        fun id(p: Pid) = p.key
    }
}

/** PID lus par une même requête. */
class PidGroup(val pids: List<Pid>) {
    val request = pids[0].request
    val slow = pids.all { it.slow }
    internal var due = 0L
    internal var misses = 0
}

/** Lit en boucle les PID d'un véhicule sur un adaptateur déjà initialisé. */
class Reader(
    private val elm: ElmClient,
    vehicle: Vehicle,
    supported: Set<Int>,
    private val readings: Readings,
    private val slowMs: Long = 10_000,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    val groups: List<PidGroup> = plan(vehicle, supported, elm.protocol)
    private var voltageDue = 0L
    private var silent = 0

    /** Un tour de lecture. Renvoie false s'il n'y avait rien à lire. */
    fun turn(stop: () -> Boolean = { false }): Boolean {
        var did = false
        if (clock() >= voltageDue) {
            // Moteur arrêté, plus souvent : le creux du lancement dure une seconde
            voltageDue = clock() + if ((readings.get("kc")?.value ?: 999.0) < 500) 500 else 5000
            elm.voltage()?.let { readings.put(Reading(VOLTAGE, it, clock())) }
            did = true
        }
        for (g in groups) {
            if (stop()) return true
            if (clock() < g.due) continue
            did = true
            val data = elm.read(g.request)
            val at = clock()
            if (data == null) {
                // Pas de réponse à répétition : on espace les essais pour ne pas ralentir le reste
                if (++g.misses >= 3) g.due = at + 60_000
                if (++silent >= 12) { silent = 0; if (!elm.alive()) throw CarSilent("La voiture ne répond plus (contact coupé ?)") }
                continue
            }
            silent = 0
            g.misses = 0
            g.due = if (g.slow) at + slowMs else at
            for (p in g.pids) {
                p.formula?.eval(data)?.takeIf { !StandardPids.missing(p, it) }?.let { readings.put(Reading(p, it, at)) }
            }
        }
        return did
    }

    companion object {
        val VOLTAGE = Pid(StandardPids.KEY_VOLTAGE, "Tension (adaptateur OBD)", "", "", "V")

        /** Les mesures Peugeot passent à la fin : un seul changement d'adresse par tour. */
        fun plan(vehicle: Vehicle, supported: Set<Int>, protocol: String = ""): List<PidGroup> =
            (StandardPids.ALL.filter { StandardPids.number(it) in supported && it.key !in vehicle.disabledStandard } +
                if (vehicle.peugeot && protocol == "6") PeugeotPids.ALL else emptyList()).groupBy { it.request }.values.map { PidGroup(it) }
    }
}
