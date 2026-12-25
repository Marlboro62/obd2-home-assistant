package io.github.marlboro62.obd2ha.core

import io.github.marlboro62.obd2ha.Edition

/** Consommation, coût, autonomie, turbo et puissance, calculés à partir des mesures lues et des caractéristiques de la voiture. */
class TripComputer(private val readings: Readings, saved: String = "") {
    private var last = 0L
    private var km = 0.0
    private var litres = 0.0
    private var litresKm = 0.0
    private var measured = false
    private var movingH = 0.0
    private var stillH = 0.0
    // Pas encore ajoutés aux compteurs de la voiture
    private var dueKm = 0.0
    private var dueL = 0.0
    private var dueFuelKm = 0.0
    private val speeds = ArrayDeque<Pair<Long, Double>>()

    init {
        saved.split(';').mapNotNull { it.toDoubleOrNull() }.takeIf { it.size == 7 }?.let { s ->
            last = s[0].toLong(); km = s[1]; litres = s[2]; litresKm = s[3]; measured = s[4] > 0; movingH = s[5]; stillH = s[6]
        }
    }

    /** De quoi reprendre le trajet plus tard, même si l'appli a été fermée. */
    fun state(): String = listOf(last.toDouble(), km, litres, litresKm, if (measured) 1.0 else 0.0, movingH, stillH).joinToString(";")

    /** Le trajet continue après une coupure plus courte que [pauseMs]. */
    fun resumable(now: Long, pauseMs: Long = 30 * 60_000) = now - last in 0 until pauseMs

    private fun read(key: String, now: Long, age: Long = 15_000): Double? = readings.get(key)?.takeIf { it.value.isFinite() && now - it.at <= age }?.value

    fun step(p: Profile, now: Long) {
        val speed = read("kd", now); val rpm = read("kc", now)
        val flow = flow(p, now, rpm)
        // Un trou de lecture n'est pas comblé : on ne sait pas ce que la voiture a fait
        val hours = if (last == 0L || now - last > 10_000) 0.0 else (now - last) / 3_600_000.0
        last = now
        val dKm = (speed ?: 0.0) * hours
        km += dKm; dueKm += dKm
        if (speed != null) { if (speed >= 3) movingH += hours else stillH += hours }
        if (flow != null) {
            val dL = flow * hours
            measured = true
            litres += dL; dueL += dL; litresKm += dKm; dueFuelKm += dKm
        }

        fun put(pid: Pid, v: Double?) { if (v != null || readings.get(pid) != null) readings.put(Reading(pid, v ?: Double.NaN, now)) }
        put(FLOW, flow)
        put(INSTANT, if (flow != null && speed != null && speed >= 5) flow / speed * 100 else null)
        put(TRIP_KM, if (speed != null || km > 0) km else null)
        put(TRIP_MOVING, if (speed != null || movingH > 0) movingH * 60 else null); put(TRIP_STILL, if (speed != null || stillH > 0) stillH * 60 else null)
        put(TRIP_L, litres.takeIf { measured })
        put(TRIP_AVG, if (measured && litresKm >= 0.5) litres / litresKm * 100 else null)
        put(TRIP_COST, p.price?.let { litres * it }?.takeIf { measured })
        put(TOTAL_KM, if (speed != null || km > 0) p.totalKm + dueKm else null)

        val level = level(p, now)
        val left = if (level != null && p.tankL != null) p.tankL * level / 100 else null
        put(LEFT, left)
        val allKm = p.fuelKm + dueFuelKm; val allL = p.fuelL + dueL
        put(RANGE, if (left != null && allKm >= 5 && allL > 0) left / (allL / allKm) else null)

        put(BOOST, read("kb", now)?.let { (it - (read("k33", now, 120_000) ?: 101.3)) / 100 + p.boostBar })
        val (torque, power) = torque(p, now, rpm)
        put(TORQUE, torque); put(POWER, power)
    }

    /** Ajoute ce qui a été parcouru et consommé depuis le dernier appel. */
    fun flush(p: Profile, now: Long): Profile {
        val next = p.copy(totalKm = p.totalKm + dueKm, fuelKm = p.fuelKm + dueFuelKm, fuelL = p.fuelL + dueL, level = level(p, now))
        dueKm = 0.0; dueL = 0.0; dueFuelKm = 0.0
        return next
    }

    private fun level(p: Profile, now: Long): Double? = read("k2f", now, 120_000)
        ?: p.level?.let { l -> if (p.tankL != null) (l - dueL / p.tankL * 100).coerceIn(0.0, 100.0) else l }

    /** Débit de carburant en L/h, ou null si les mesures ou les caractéristiques ne suffisent pas. */
    private fun flow(p: Profile, now: Long, rpm: Double?): Double? {
        read("k5e", now)?.let { return it * p.fuelFactor }
        if (p.fuel == Fuel.UNKNOWN || rpm == null) return null
        if (rpm < 1) return 0.0
        val air = read("k10", now) ?: run {
            val litres = p.engineL ?: return null
            // Un diesel aspire toujours un excès d'air variable : sans débitmètre, rien de fiable
            if (p.fuel == Fuel.DIESEL) return null
            val map = read("kb", now) ?: return null
            val kelvin = (read("kf", now, 120_000) ?: return null) + 273.15
            map * litres * rpm / 120 * p.volumetric / 100 / (0.287 * kelvin)
        }
        val lambda = read("k44", now)
        if (p.fuel == Fuel.DIESEL) {
            // Beaucoup de diesels répondent 1 sans mesurer : ce serait une consommation inventée
            if (lambda == null || lambda <= 1.05) return null
            return air * 3600 / (p.airPerL * lambda) * p.fuelFactor
        }
        val trim = 1 + ((read("k6", now) ?: 0.0) + (read("k7", now, 120_000) ?: 0.0)) / 100
        return air * 3600 / (p.airPerL * (lambda?.takeIf { it in 0.5..1.9 } ?: 1.0)) * trim * p.fuelFactor
    }

    /** Couple (Nm) et puissance (ch) : du calculateur s'il les donne, sinon estimés par l'accélération sur route plate. */
    private fun torque(p: Profile, now: Long, rpm: Double?): Pair<Double?, Double?> {
        val percent = read("k62", now); val reference = read("k63", now, 120_000)
        if (percent != null && reference != null && reference > 0 && rpm != null) {
            val nm = percent * reference / 100
            return nm to (nm * rpm / NM_RPM_PER_CH).coerceAtLeast(0.0)
        }
        val mass = p.weightKg ?: return null to null
        val s = readings.get("kd")?.takeIf { it.value.isFinite() && now - it.at <= 5_000 }
        if (s == null) { speeds.clear(); return null to null }
        if (speeds.lastOrNull()?.first != s.at) speeds += s.at to s.value / 3.6
        while (speeds.isNotEmpty() && now - speeds.first().first > 4_000) speeds.removeFirst()
        if (speeds.size < 3 || speeds.last().first - speeds.first().first < 1_500) return null to null
        // Pente moyenne : la vitesse OBD n'est donnée qu'au km/h près
        val t0 = speeds.first().first
        val mt = speeds.sumOf { (it.first - t0) / 1000.0 } / speeds.size; val v = speeds.sumOf { it.second } / speeds.size
        val acceleration = speeds.sumOf { ((it.first - t0) / 1000.0 - mt) * (it.second - v) } / speeds.sumOf { ((it.first - t0) / 1000.0 - mt).let { d -> d * d } }
        val watts = ((mass * acceleration + 0.5 * AIR * AREA * p.drag * v * v + mass * 9.81 * ROLLING) * v).coerceAtLeast(0.0)
        val ch = watts / 735.5
        return (if (rpm != null && rpm > 500) ch * NM_RPM_PER_CH / rpm else null) to ch
    }

    companion object {
        private const val NM_RPM_PER_CH = 7023.5
        private const val AIR = 1.2
        /** Surface frontale moyenne d'une voiture, en m². */
        private const val AREA = 2.2
        private const val ROLLING = 0.012

        private fun p(key: String, name: String, unit: String) = Pid(key, name, name, "", "", unit, custom = false)
        val INSTANT = p("kcalc_conso", "Consommation instantanée", "L/100 km")
        val FLOW = p("kcalc_debit", "Débit de carburant calculé", "L/h")
        val TRIP_AVG = p("kcalc_trajet_conso", "Consommation moyenne du trajet", "L/100 km")
        val TRIP_KM = p("kcalc_trajet_km", "Distance du trajet", "km")
        val TRIP_MOVING = p("kcalc_trajet_roule", "Temps roulé du trajet", "min")
        val TRIP_STILL = p("kcalc_trajet_arret", "Temps à l'arrêt du trajet", "min")
        /** Nombre de codes défaut, tenu à jour par la surveillance. */
        val FAULTS = p("kcalc_codes", "Codes défaut", "")
        val TRIP_L = p("kcalc_trajet_l", "Carburant du trajet", "L")
        val TRIP_COST = p("kcalc_trajet_cout", "Coût du trajet", "€")
        val LEFT = p("kcalc_reste", "Carburant restant", "L")
        val RANGE = p("kcalc_autonomie", "Autonomie estimée", "km")
        val TOTAL_KM = p("kcalc_total_km", "Distance cumulée avec OBD2HA", "km")
        val BOOST = p("kcalc_turbo", "Pression de turbo", "bar")
        val POWER = p("kcalc_puissance", "Puissance estimée", "ch")
        val TORQUE = p("kcalc_couple", "Couple estimé", "Nm")
        val ALL = listOf(INSTANT, FLOW, TRIP_AVG, TRIP_KM, TRIP_MOVING, TRIP_STILL, TRIP_L, TRIP_COST, LEFT, RANGE, TOTAL_KM, BOOST, POWER, TORQUE)

        /** Calculs possibles avec ce que la voiture donne et ce qui est renseigné, pour ne pas afficher de cases vides. */
        fun available(v: Vehicle, read: Set<String>): List<Pid> {
            if (Edition.lite) return if ("kd" in read) listOf(TRIP_KM) else emptyList()
            val p = v.profile
            val petrol = p.fuel != Fuel.UNKNOWN && p.fuel != Fuel.DIESEL
            val flow = "k5e" in read || "kc" in read && (
                petrol && ("k10" in read || p.engineL != null && "kb" in read && "kf" in read) || p.fuel == Fuel.DIESEL && "k10" in read && "k44" in read)
            val speed = "kd" in read
            val left = p.tankL != null && ("k2f" in read || p.level != null)
            return buildList {
                if (flow && speed) add(INSTANT)
                if (flow) add(FLOW)
                if (flow && speed) add(TRIP_AVG)
                if (speed) { add(TRIP_KM); add(TRIP_MOVING); add(TRIP_STILL) }
                if (flow) { add(TRIP_L); if (p.price != null) add(TRIP_COST) }
                if (left) add(LEFT)
                if (left && flow && speed) add(RANGE)
                if (speed) add(TOTAL_KM)
                if ("kb" in read) add(BOOST)
                if ("kc" in read && "k62" in read && "k63" in read) { add(POWER); add(TORQUE) }
                else if (speed && p.weightKg != null) { add(POWER); if ("kc" in read) add(TORQUE) }
            }
        }
    }
}
