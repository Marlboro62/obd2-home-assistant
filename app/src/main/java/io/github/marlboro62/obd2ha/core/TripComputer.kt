package io.github.marlboro62.obd2ha.core

/** Distance du trajet, calculée à partir de la vitesse lue. */
class TripComputer(private val readings: Readings, saved: String = "") {
    private var last = 0L
    private var km = 0.0
    private var spentH = 0.0
    /** Heure du départ. */
    private var begun = 0L

    init { saved.split(';').mapNotNull { it.toDoubleOrNull() }.takeIf { it.size >= 2 }?.let { s -> last = s[0].toLong(); km = s[1]; begun = (s.getOrNull(2) ?: s[0]).toLong(); spentH = s.getOrNull(3) ?: 0.0 } }

    /** De quoi reprendre le trajet plus tard, même si l'appli a été fermée. */
    fun state(): String = listOf(last.toDouble(), km, begun.toDouble(), spentH).joinToString(";")

    /** Le trajet continue après une coupure plus courte que [pauseMs] : un plein ou une course ne le remet pas à zéro. */
    fun resumable(now: Long, pauseMs: Long = 30 * 60_000) = now - last in 0 until pauseMs

    /** Dernière vitesse reçue : contact coupé, l'adaptateur peut répondre encore longtemps sans elle. */
    private var heard = 0L
    val end: Long get() = if (heard > 0) heard else last

    /** Le trajet pour le carnet, ou null s'il est trop court pour en être un. */
    fun ride(driver: String, codes: List<String>): Ride? = if (km < Ride.SHORT) null else Ride(begun, end, km, spentH * 60, driver, codes = codes)

    fun step(now: Long) {
        val speed = readings.get("kd")?.takeIf { it.value.isFinite() && now - it.at <= 15_000 }?.value
        // Un trou de lecture n'est pas comblé : on ne sait pas ce que la voiture a fait
        val hours = if (last == 0L || now - last > 10_000) 0.0 else (now - last) / 3_600_000.0
        last = now
        if (begun == 0L) begun = now
        if (speed != null) heard = now
        if (speed != null) spentH += hours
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
