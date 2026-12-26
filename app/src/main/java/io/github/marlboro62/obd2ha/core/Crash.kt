package io.github.marlboro62.obd2ha.core

import kotlin.math.abs
import kotlin.math.sqrt

/** Choc suivi d'un arrêt : heure, vitesse juste avant (km/h) et force du choc (g). */
data class Impact(val at: Long, val speed: Double, val g: Double)

/**
 * Reconnaît un accident : un choc fort alors que la voiture roulait, puis plus aucun mouvement pendant dix secondes.
 * Un téléphone qui tombe ou un nid-de-poule ne suffit pas : la voiture continue de rouler.
 */
class CrashWatch(private val limit: Double = LIMIT) {
    private class Speed(val at: Long, val kmh: Double)
    private class Shock(val at: Long, val speed: Double, var g: Double)

    private val car = ArrayDeque<Speed>()
    private val gps = ArrayDeque<Speed>()
    private var shock: Shock? = null
    private var calm = 0.0; private var calmAt = 0L

    /** Vitesse lue sur la voiture, ou donnée par le GPS. Une valeur déjà vue est ignorée. */
    @Synchronized fun speed(fromCar: Boolean, at: Long, kmh: Double) {
        val list = if (fromCar) car else gps
        if (!kmh.isFinite() || list.isNotEmpty() && at <= list.last().at) return
        list += Speed(at, kmh)
        while (at - list.first().at > KEEP) list.removeFirst()
    }

    /** Accélération brute du téléphone, pesanteur comprise (m/s²). */
    @Synchronized fun shake(x: Double, y: Double, z: Double, now: Long) {
        val g = abs(sqrt(x * x + y * y + z * z) / G - 1)
        val dt = now - calmAt; calmAt = now
        calm = if (dt !in 0..1_000) g else calm + (g - calm) * dt / 2_000.0
        if (g < limit) return
        val s = shock
        // La vitesse de la voiture l'emporte : celle du GPS peut sauter à l'arrêt
        val before = (before(car, now) ?: before(gps, now) ?: 0.0)
        if (before >= FAST && (s == null || before >= s.speed / 2)) shock = Shock(now, maxOf(before, s?.takeIf { now - it.at < 5_000 }?.speed ?: 0.0), maxOf(g, s?.takeIf { now - it.at < 5_000 }?.g ?: 0.0))
        else if (s != null && now - s.at < 5_000) s.g = maxOf(s.g, g)
    }

    private fun before(list: ArrayDeque<Speed>, now: Long) = list.filter { now - it.at in 0..5_000 }.maxOfOrNull { it.kmh }

    /** À appeler plusieurs fois par seconde ; renvoie l'accident une seule fois. */
    @Synchronized fun step(now: Long): Impact? {
        val s = shock ?: return null
        val age = now - s.at
        if (age < 6_000) return null
        val last = listOf(car, gps).mapNotNull { l -> l.lastOrNull()?.takeIf { it.at > s.at + 1_000 && now - it.at <= 5_000 }?.kmh }.maxOrNull()
        if (last != null && last > STOPPED) { shock = null; return null }
        if (age < 10_000) return null
        // Plus aucune vitesse : adaptateur arraché et GPS perdu. Une voiture qui roule fait encore vibrer le téléphone
        if (last == null && (calm > 0.05 || now - calmAt > 2_000)) { if (age > 20_000) shock = null; return null }
        shock = null
        return Impact(s.at, s.speed, s.g)
    }

    companion object {
        const val LIMIT = 4.0
        private const val G = 9.81
        private const val FAST = 25.0
        private const val STOPPED = 8.0
        private const val KEEP = 10_000L
    }
}

/** Accident à signaler, ou essai. */
data class Crash(
    val id: String, val car: String, val demo: Boolean, val test: Boolean, val at: Long,
    val speed: Double? = null, val g: Double? = null, val lat: Double? = null, val lon: Double? = null,
) {
    private fun head(kind: String) = listOf("profileName" to car, "crash" to kind, "crash_id" to id) +
        (if (demo) listOf("demo" to "1") else emptyList()) + (if (test) listOf("crash_test" to "1") else emptyList())

    fun alert(): List<Pair<String, String>> = head("alert") + ("crash_at" to "${at / 1000}") + listOfNotNull(
        speed?.let { "crash_speed" to Payload.number(it) }, g?.let { "crash_g" to Payload.number(it) },
        lat?.let { "crash_lat" to Payload.number(it) }, lon?.let { "crash_lon" to Payload.number(it) },
    )

    /** « Je vais bien ». [sent] : l'alerte était bien arrivée. */
    fun fine(sent: Boolean): List<Pair<String, String>> = head("fine") + if (sent) listOf("crash_sent" to "1") else emptyList()
}
