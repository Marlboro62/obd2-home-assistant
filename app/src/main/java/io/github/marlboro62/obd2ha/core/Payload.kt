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
    fun names(groups: List<PidGroup>): List<Pair<String, String>> = meta().apply {
        for ((key, p) in keys(groups) + (Reader.VOLTAGE.key to Reader.VOLTAGE)) {
            add("name.$key" to p.name)
            if (p.unit.isNotEmpty()) add("unit.$key" to p.unit)
        }
    }

    /** Valeurs assez récentes, ou null s'il n'y a rien à envoyer. */
    fun values(groups: List<PidGroup>, readings: Readings, fix: Fix?, now: Long): List<Pair<String, String>>? {
        val out = meta()
        for ((key, p) in keys(groups) + (Reader.VOLTAGE.key to Reader.VOLTAGE)) {
            val r = readings.get(p) ?: continue
            if (r.value.isFinite() && now - r.at <= MAX_AGE) out += key to number(r.value)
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

        /** Une clé par mesure : un code constructeur peut en porter plusieurs (les quatre pneus). */
        fun keys(groups: List<PidGroup>): Map<String, Pid> = buildMap {
            for (p in groups.flatMap { it.pids }) {
                val base = if (p.custom) (p.key.lowercase() + "_" + slug(p.shortName)).take(55) else p.key
                var key = base; var n = 2
                while (key in this) key = "${base}_${n++}"
                put(key, p)
            }
        }

        private fun slug(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "").lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "_").trim('_').ifEmpty { "x" }

        fun number(v: Double): String = when {
            !v.isFinite() -> "NaN"
            else -> String.format(Locale.US, "%.7f", v).trimEnd('0').let { if (it.endsWith('.')) it + "0" else it }
        }
    }
}
