package io.github.marlboro62.obd2ha.core

/** Distance du trajet, calculée à partir de la vitesse lue. */
class TripComputer(private val readings: Readings, saved: String = "") {
    private var last = 0L
    private var km = 0.0

    init { saved.split(';').mapNotNull { it.toDoubleOrNull() }.takeIf { it.size >= 2 }?.let { s -> last = s[0].toLong(); km = s[1] } }

    /** De quoi reprendre le trajet plus tard, même si l'appli a été fermée. */
    fun state(): String = listOf(last.toDouble(), km).joinToString(";")

    /** Le trajet continue après une coupure plus courte que [pauseMs] : un plein ou une course ne le remet pas à zéro. */
    fun resumable(now: Long, pauseMs: Long = 30 * 60_000) = now - last in 0 until pauseMs

    fun step(now: Long) {
        val speed = readings.get("kd")?.takeIf { it.value.isFinite() && now - it.at <= 15_000 }?.value
        // Un trou de lecture n'est pas comblé : on ne sait pas ce que la voiture a fait
        val hours = if (last == 0L || now - last > 10_000) 0.0 else (now - last) / 3_600_000.0
        last = now
        km += (speed ?: 0.0) * hours
        if (speed != null || km > 0) readings.put(Reading(TRIP_KM, km, now))
    }

    companion object {
        val TRIP_KM = Pid("kcalc_trajet_km", "Distance du trajet", "", "", "km")
        /** Nombre de codes défaut, tenu à jour par la surveillance. */
        val FAULTS = Pid("kcalc_codes", "Codes défaut", "", "", "")

        fun available(read: Set<String>): List<Pid> = if ("kd" in read) listOf(TRIP_KM) else emptyList()
    }
}
