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
        fun id(p: Pid) = if (p.custom) "${p.header}|${p.request}|${p.shortName}" else p.key
    }
}

/** PID lus par une même requête. */
class PidGroup(val pids: List<Pid>) {
    val request = pids[0].request
    val header = pids[0].header
    val startDiagnostic = pids.firstOrNull { it.startDiagnostic.isNotEmpty() }?.startDiagnostic.orEmpty()
    val slow = pids.all { it.slow }
    internal var due = 0L
    internal var misses = 0
}

/** Lit en boucle les PID d'un véhicule sur un adaptateur déjà initialisé. */
class Reader(
    private val elm: ElmClient,
    private val vehicle: Vehicle,
    supported: Set<Int>,
    private val readings: Readings,
    private val slowMs: Long = 10_000,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    val groups: List<PidGroup> = plan(vehicle, supported)
    private var voltageDue = 0L
    private var silent = 0

    /** Un tour de lecture. Renvoie false s'il n'y avait rien à lire. */
    fun turn(stop: () -> Boolean = { false }): Boolean {
        var did = false
        if (clock() >= voltageDue) {
            voltageDue = clock() + 5000
            elm.voltage()?.let { readings.put(Reading(VOLTAGE, it, clock())) }
            did = true
        }
        for (g in groups) {
            if (stop()) return true
            if (clock() < g.due) continue
            did = true
            val data = elm.read(g.request, g.header, g.startDiagnostic)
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
                val v = p.formula?.eval(data)?.let { if (p.key == "kd" && !p.custom) it * vehicle.profile.speedFactor else it }?.takeIf(p::accepts)
                // Un code partagé garde toujours toutes ses valeurs, sinon l'ordre serait décalé dans Home Assistant
                if (v != null || (p.custom && g.pids.size > 1)) readings.put(Reading(p, v ?: Double.NaN, at))
            }
        }
        return did
    }

    companion object {
        val VOLTAGE = Pid(StandardPids.KEY_VOLTAGE, "Tension (adaptateur OBD)", "Tension", "", "", "V", custom = false)

        fun plan(vehicle: Vehicle, supported: Set<Int>): List<PidGroup> {
            val standard = StandardPids.ALL.filter { StandardPids.number(it) in supported && it.key !in vehicle.disabledStandard }
            val custom = vehicle.pids.filter { it.problem() == null }.groupBy { it.request to it.header }.values
                .filter { g -> g.any { it.enabled } }
            // Regroupés par calculateur : chaque changement d'adresse coûte plusieurs commandes
            return (standard.groupBy { it.request }.values + custom).map { PidGroup(it) }
                .sortedBy { if (it.header.isEmpty() || it.header == "7E0") "" else it.header }
        }
    }
}
