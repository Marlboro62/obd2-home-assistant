package io.github.marlboro62.obd2ha.core

import java.util.Locale

/** Position à joindre à un envoi. */
data class Fix(val lat: Double, val lon: Double, val accuracy: Double, val altitude: Double?, val speedKmh: Double?, val bearing: Double?, val at: Long) {
    fun metersTo(o: Fix): Double {
        val x = Math.toRadians(o.lon - lon) * kotlin.math.cos(Math.toRadians((lat + o.lat) / 2))
        return 6_371_000 * kotlin.math.hypot(x, Math.toRadians(o.lat - lat))
    }
}

/** Sans voiture lue, la position part dès que le téléphone a bougé, sinon une fois par minute. */
class PositionPacer {
    private var last: Fix? = null
    private var sentAt = 0L

    fun due(fix: Fix, now: Long): Boolean = last.let { it == null || now - sentAt >= 60_000 || it.metersTo(fix) >= 15 }
    fun sent(fix: Fix, now: Long) { last = fix; sentAt = now }
}

/** Construit les envois pour l'intégration OBD2HA : `k…` valeur, `name.k…` nom, `unit.k…` unité. */
class Payload(private val profile: String) {
    private fun meta() = mutableListOf("profileName" to profile)

    /** Noms et unités des mesures : au premier envoi, puis quand Home Assistant les redemande. */
    fun names(groups: List<PidGroup>): List<Pair<String, String>> = meta() + describe(keys(groups))

    private fun keys(groups: List<PidGroup>): Map<String, Pid> = groups.flatMap { it.pids }.associateBy { it.key } + (Reader.VOLTAGE.key to Reader.VOLTAGE)

    /** Valeurs assez récentes, ou null s'il n'y a rien à envoyer. */
    fun values(groups: List<PidGroup>, readings: Readings, fix: Fix?, now: Long): List<Pair<String, String>>? {
        val out = meta()
        for ((key, p) in keys(groups)) {
            val r = readings.get(p) ?: continue
            if (now - r.at > MAX_AGE) continue
            if (r.value.isFinite()) out += key to number(r.value)
        }
        if (out.size == 1) return null
        if (fix != null && now - fix.at <= MAX_AGE) out += place(fix)
        return out
    }

    /** Position seule, quand la voiture n'est pas (encore) lue. */
    fun position(fix: Fix): List<Pair<String, String>> = meta() + place(fix)

    private fun place(fix: Fix) = buildList {
        add(StandardPids.KEY_LON to number(fix.lon))
        add(StandardPids.KEY_LAT to number(fix.lat))
        add(StandardPids.KEY_ACCURACY to number(fix.accuracy))
        fix.altitude?.let { add(StandardPids.KEY_ALTITUDE to number(it)) }
        fix.speedKmh?.let { add(StandardPids.KEY_GPS_SPEED to number(it)) }
        fix.bearing?.let { add(StandardPids.KEY_BEARING to number(it)) }
    }

    companion object {
        const val MAX_AGE = 30_000L

        /** Voiture à créer ou à retrouver dans Home Assistant, sans attendre de mesure. */
        fun sync(v: Vehicle): List<Pair<String, String>> =
            listOf("profileName" to v.name, "alert" to "1") + if (v.link == LinkType.DEMO) listOf("demo" to "new") else emptyList()

        /** À joindre à chaque envoi : Home Assistant ne mélange jamais une démo et une vraie voiture. */
        fun mark(v: Vehicle) = if (v.link == LinkType.DEMO) listOf("demo" to "1") else emptyList()

        private fun describe(keys: Map<String, Pid>) = keys.flatMap { (key, p) ->
            listOf("name.$key" to p.name, "unit.$key" to p.unit)
        }

        fun number(v: Double): String = when {
            !v.isFinite() -> "NaN"
            else -> String.format(Locale.US, "%.7f", v).trimEnd('0').let { if (it.endsWith('.')) it + "0" else it }
        }
    }
}
