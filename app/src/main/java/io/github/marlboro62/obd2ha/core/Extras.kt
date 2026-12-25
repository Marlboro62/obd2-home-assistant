package io.github.marlboro62.obd2ha.core

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Unités d'affichage. L'envoi vers Home Assistant garde toujours les unités d'origine. */
data class Units(val miles: Boolean = false, val fahrenheit: Boolean = false, val pressure: String = "") {
    fun convert(value: Double, unit: String): Pair<Double, String> = when {
        miles && unit == "km/h" -> value * MILE to "mph"
        miles && unit == "km" -> value * MILE to "mi"
        fahrenheit && unit == "°C" -> value * 1.8 + 32 to "°F"
        pressure in KPA && unit in KPA && unit != pressure -> value * KPA.getValue(unit) / KPA.getValue(pressure) to pressure
        else -> value to unit
    }

    companion object {
        fun isPressure(unit: String) = unit in KPA
        private const val MILE = 0.621371192
        private val KPA = mapOf("kPa" to 1.0, "bar" to 100.0, "psi" to 6.894757, "mbar" to 0.1, "hPa" to 0.1)
    }
}

data class Alarm(
    val id: String,
    val vehicleId: String,
    /** Identifiant de la mesure, voir [Readings.id]. */
    val pidId: String,
    val label: String,
    val unit: String,
    val above: Boolean = true,
    val threshold: Double,
    val enabled: Boolean = true,
)

/** Déclenche une alarme au franchissement du seuil, pas à chaque lecture, et au plus une fois par minute. */
class AlarmWatch {
    private val active = mutableSetOf<String>()
    private val last = mutableMapOf<String, Long>()

    fun check(alarms: List<Alarm>, vehicleId: String, now: Long, value: (String) -> Reading?): List<Pair<Alarm, Double>> = alarms.mapNotNull { a ->
        if (!a.enabled || a.vehicleId != vehicleId) return@mapNotNull null
        val r = value(a.pidId)?.takeIf { it.value.isFinite() && now - it.at < Payload.MAX_AGE } ?: return@mapNotNull null
        val beyond = if (a.above) r.value > a.threshold else r.value < a.threshold
        if (!beyond) { active -= a.id; return@mapNotNull null }
        if (a.id in active || now - (last[a.id] ?: Long.MIN_VALUE / 2) < 60_000) return@mapNotNull null
        active += a.id; last[a.id] = now
        a to r.value
    }
}

/** Un trajet dans un fichier CSV : une ligne par relevé, une colonne par mesure. */
class TripLog(dir: File, vehicle: String, private val pids: List<Pid>, start: Long, pauseMs: Long = 0) {
    private val name = vehicle.replace(Regex("[^\\p{L}\\p{N}_-]"), "_")
    private val header = (listOf("Heure", "Latitude", "Longitude") + pids.map { if (it.unit.isEmpty()) it.name else "${it.name} (${it.unit})" }).joinToString(",") { TorqueCsv.quote(it) }
    /** Après un court arrêt, la suite s'ajoute au même fichier si les mesures sont les mêmes. */
    private val previous = dir.listFiles().orEmpty().filter { it.name.startsWith(name + "_") && DATE.matches(it.name.removePrefix(name + "_")) }
        .maxByOrNull { it.lastModified() }?.takeIf { f -> start - f.lastModified() in 0 until pauseMs && f.useLines { it.firstOrNull() } == header }
    val file = previous ?: File(dir.apply { mkdirs() }, "${name}_${SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.US).format(Date(start))}.csv")
    private val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    private var begun = previous != null

    fun add(readings: Readings, fix: Fix?, now: Long) {
        val values = pids.map { p -> readings.get(p)?.takeIf { it.value.isFinite() && now - it.at < Payload.MAX_AGE }?.let { Payload.number(it.value) }.orEmpty() }
        if (values.all { it.isEmpty() }) return
        val place = fix?.takeIf { now - it.at < Payload.MAX_AGE }
        if (!begun) {
            begun = true
            file.appendText(header + "\r\n")
        }
        val row = listOf(time.format(Date(now)), place?.lat?.let(Payload::number).orEmpty(), place?.lon?.let(Payload::number).orEmpty()) + values
        file.appendText(row.joinToString(",") + "\r\n")
    }

    private companion object { val DATE = Regex("\\d{4}-\\d{2}-\\d{2}_\\d{6}\\.csv") }
}

/** Garde le journal lisible : deux échanges par commande, puis seulement ceux où la réponse change de nature. */
class ExchangeFilter(private val log: (String) -> Unit) : (String) -> Unit {
    private val seen = mutableMapOf<String, Pair<Int, Boolean>>()

    override fun invoke(line: String) {
        val command = line.substringBefore(" :")
        val failed = FAILURES.any { it in line.substringAfter(" :") }
        val (count, before) = seen[command] ?: (0 to failed)
        seen[command] = count + 1 to failed
        if (count < 2 || before != failed) log(line)
    }

    private companion object { val FAILURES = listOf("NO DATA", "pas de réponse", "(vide)", "ERROR", "STOPPED", "UNABLE", " 7F", "?") }
}
