package io.github.marlboro62.obd2ha.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale

/** Trajet terminé. [id] est son heure de départ : repris après une pause, il remplace son premier compte au lieu de s'y ajouter. */
data class Ride(
    val id: Long, val end: Long, val km: Double, val minutes: Double, val driver: String = "",
    /** Distance dont la consommation est connue. */
    val fuelKm: Double = 0.0, val litres: Double? = null, val cost: Double? = null,
    /** Codes défaut apparus pendant le trajet. */
    val codes: List<String> = emptyList(),
) {
    val tally get() = Tally(km, fuelKm, litres ?: 0.0, cost ?: 0.0, minutes, 1)

    /** « 13,1 km en 24 min » */
    val title: String get() = "${Fr.number(km, 1)} km en ${Fr.duration(minutes)}"
    val text: String get() = listOfNotNull(
        driver.ifEmpty { null }?.let { "Au volant : $it" },
        litres?.takeIf { it > 0 }?.let { "${Fr.number(it, 2)} L" + if (fuelKm >= 1) " (${Fr.number(it / fuelKm * 100, 1)} L/100 km)" else "" },
        cost?.takeIf { it > 0 }?.let { "${Fr.number(it, 2)} €" },
        when (codes.size) { 0 -> "Aucun nouveau code défaut"; 1 -> "Nouveau code défaut : ${codes[0]}"; else -> "Nouveaux codes défaut : ${codes.joinToString()}" },
    ).joinToString(" · ")

    companion object { /** En km : en dessous, la voiture a seulement été déplacée. */ const val SHORT = 0.3 }
}

/** Somme de trajets. */
data class Tally(val km: Double = 0.0, val fuelKm: Double = 0.0, val litres: Double = 0.0, val cost: Double = 0.0, val minutes: Double = 0.0, val rides: Int = 0) {
    operator fun plus(o: Tally) = Tally(km + o.km, fuelKm + o.fuelKm, litres + o.litres, cost + o.cost, minutes + o.minutes, rides + o.rides)
    operator fun minus(o: Tally) = Tally(less(km, o.km), less(fuelKm, o.fuelKm), less(litres, o.litres), less(cost, o.cost), less(minutes, o.minutes), maxOf(rides - o.rides, 0))
    private fun less(a: Double, b: Double) = (a - b).let { if (it < 1e-6) 0.0 else it }
    val average: Double? get() = if (fuelKm >= 1 && litres > 0) litres / fuelKm * 100 else null

    internal fun json() = JSONArray(listOf(km, fuelKm, litres, cost, minutes).map { Math.round(it * 1000) / 1000.0 } + rides)

    companion object {
        internal fun of(a: JSONArray) = Tally(a.optDouble(0, 0.0), a.optDouble(1, 0.0), a.optDouble(2, 0.0), a.optDouble(3, 0.0), a.optDouble(4, 0.0), a.optInt(5))
    }
}

/** mois (« 2026-12 ») -> conducteur -> somme. */
typealias Months = Map<String, Map<String, Tally>>

internal fun Months.add(other: Months): Months = (keys + other.keys).associateWith { m ->
    val a = this[m].orEmpty(); val b = other[m].orEmpty()
    (a.keys + b.keys).associateWith { (a[it] ?: Tally()) + (b[it] ?: Tally()) }
}

/** Entretien à prévoir, tous les [everyKm] km ou tous les [everyMonths] mois, le premier atteint. */
data class Care(
    val id: String, val name: String, val everyKm: Int? = null, val everyMonths: Int? = null,
    val lastKm: Double? = null, /** Jour du dernier, « 2026-12-29 ». */ val lastDay: String = "",
    /** Heure de la dernière modification : entre deux téléphones, la plus récente l'emporte. */
    val at: Long = 0, val gone: Boolean = false,
) {
    fun due(odo: Double?, today: LocalDate): Due {
        val km = if (everyKm != null && lastKm != null && odo != null) lastKm + everyKm - odo else null
        val day = runCatching { LocalDate.parse(lastDay) }.getOrNull()
        val days = if (everyMonths != null && day != null) ChronoUnit.DAYS.between(today, day.plusMonths(everyMonths.toLong())) else null
        return Due(this, km, days)
    }

    companion object {
        /** Intervalles courants, à corriger d'après le carnet de la voiture. */
        val IDEAS = listOf(Triple("Vidange", 15_000, 12), Triple("Pneus", 40_000, null), Triple("Freins", 30_000, 24), Triple("Contrôle technique", null, 24), Triple("Liquide de frein", null, 24), Triple("Courroie de distribution", 120_000, 72))
    }
}

/** Ce qui reste avant un entretien ; null quand on ne peut pas le savoir. */
data class Due(val care: Care, val km: Double?, val days: Long?) {
    val known get() = km != null || days != null
    val late get() = (km ?: 1.0) <= 0 || (days ?: 1) <= 0
    val soon get() = !late && ((km ?: 1e9) <= 1_000 || (days ?: 9_999) <= 30)
    /** Jours qui restent environ, à 40 km par jour : sert à classer. */
    val rank: Double get() = minOf((km ?: 1e9) / 40, days?.toDouble() ?: 1e9)
    val text: String get() = when {
        !known -> if (care.everyKm != null && care.lastKm != null) "Indique le kilométrage de la voiture" else "Indique quand il a été fait"
        late -> "À faire" + listOfNotNull(km?.takeIf { it <= -1 }?.let { "dépassé de ${Fr.number(-it)} km" }, days?.takeIf { it < 0 }?.let { "dépassé de ${Fr.days(-it)}" }).joinToString(" et ").let { if (it.isEmpty()) "" else " : $it" }
        else -> "Dans " + listOfNotNull(km?.let { "${Fr.number(it)} km" }, days?.let(Fr::days)).joinToString(" ou ")
    }
}

/** Tension de la batterie à un démarrage. */
data class Start(val at: Long, /** Moteur arrêté depuis au moins une heure, contact mis. */ val rest: Double? = null, /** Au plus bas, pendant le lancement. */ val crank: Double? = null, /** Moteur tournant : ce que donne l'alternateur. */ val charge: Double? = null)

enum class Health(val label: String) { UNKNOWN("Pas encore mesurée"), GOOD("Bonne"), WATCH("À surveiller"), WEAK("Faible") }

/** Kilométrage du compteur, lu ou saisi. [base] : ce qu'il faut ajouter aux kilomètres comptés pour le retrouver. */
data class Odo(val at: Long, val value: Double, val base: Double)

/** Carnet d'une voiture : bilan par conducteur, batterie, entretien et dernier trajet. */
data class Book(
    /** Compté par ce téléphone. */
    val km: Double = 0.0, val months: Months = emptyMap(),
    /** Compté par les autres, reçu de Home Assistant. */
    val otherKm: Double = 0.0, val otherMonths: Months = emptyMap(),
    val last: Ride? = null,
    val starts: List<Start> = emptyList(),
    val cares: List<Care> = emptyList(),
    val odo: Odo? = null,
    /** Entretiens déjà rappelés sur ce téléphone : numéro -> jour. */
    val told: Map<String, String> = emptyMap(),
    /** Dernier démarrage pour lequel la batterie a été signalée. */
    val batteryTold: Long = 0,
) {
    val all: Months get() = months.add(otherMonths)
    val odometer: Double? get() = odo?.let { it.base + km + otherKm }

    fun add(r: Ride, zone: ZoneId = ZoneId.systemDefault()): Book {
        val old = last?.takeIf { it.id == r.id }
        // Un trajet d'avant le dernier est déjà compté
        if (old == null && last != null && r.id < last.id) return this
        // Le même, coupé avant la fin par une fermeture de l'appli
        if (old != null && r.km < old.km) return this
        val month = YearMonth.from(Instant.ofEpochMilli(r.id).atZone(zone)).toString()
        fun change(m: Months, who: String, f: (Tally) -> Tally): Months {
            val now = m[month].orEmpty(); val next = f(now[who] ?: Tally())
            return m + (month to if (next.rides == 0) now - who else now + (who to next))
        }
        var m = months
        if (old != null) m = change(m, old.driver) { it - old.tally }
        m = change(m, r.driver) { it + r.tally }
        val codes = (old?.codes.orEmpty() + r.codes).distinct()
        return copy(km = km + r.km - (old?.km ?: 0.0), months = m.toSortedMap().entries.toList().takeLast(KEEP).associate { it.toPair() }, last = r.copy(codes = codes))
    }

    fun start(s: Start): Book = copy(starts = (starts.filter { it.at != s.at } + s).sortedBy { it.at }.takeLast(30))

    private val rests get() = starts.mapNotNull { it.rest }
    val health: Health get() {
        val recent = rests.takeLast(3).sorted().ifEmpty { return Health.UNKNOWN }
        val rest = recent[(recent.size - 1) / 2]; val crank = starts.takeLast(3).mapNotNull { it.crank }.minOrNull() ?: 12.0
        return when { rest < 11.9 || crank < 8.5 -> Health.WEAK; rest < 12.3 || crank < 9.6 || lazy -> Health.WATCH; else -> Health.GOOD }
    }
    /** L'alternateur ne semble pas charger, plusieurs fois de suite. */
    private val lazy get() = starts.mapNotNull { it.charge }.takeLast(3).let { c -> c.size >= 2 && c.all { it < 12.9 } }
    val batteryText: String get() = when (health) {
        Health.UNKNOWN -> "Mesurée au prochain démarrage à froid, si l'appli est lancée avant le moteur."
        Health.GOOD -> "Rien à signaler."
        else -> if (lazy) "Elle semble peu chargée en roulant : fais contrôler l'alternateur. Certaines voitures récentes baissent cette tension exprès."
        else if (health == Health.WEAK) "Risque de panne au démarrage : recharge-la et fais-la tester." else "Recharge-la ou roule plus longtemps, puis regarde si elle remonte."
    }
    /** À signaler : deux démarrages de suite, pour ne pas alerter sur une seule mesure. */
    val batteryAlert get() = health == Health.WEAK && starts.size >= 2 && starts.last().at != batteryTold && starts.takeLast(2).all { (it.rest ?: 13.0) < 12.0 || (it.crank ?: 12.0) < 9.0 }

    /** Compteur lu dans la voiture ou saisi. Une différence de moins d'un kilomètre ne change rien. */
    fun odo(value: Double, now: Long): Book = if (odometer?.let { kotlin.math.abs(it - value) < 1 } == true) this else copy(odo = Odo(now, value, value - km - otherKm))

    fun dues(today: LocalDate): List<Due> = cares.filter { !it.gone }.map { it.due(odometer, today) }.sortedBy { it.rank }
    fun care(c: Care): Book = copy(cares = if (cares.any { it.id == c.id }) cares.map { if (it.id == c.id) c else it } else cares + c)

    /** Entretiens à rappeler maintenant : une fois par semaine au plus pour chacun. */
    fun reminders(today: LocalDate): List<Due> = dues(today).filter { d -> (d.late || d.soon) && told[d.care.id]?.let { runCatching { LocalDate.parse(it) }.getOrNull() }?.let { ChronoUnit.DAYS.between(it, today) in 0..6 } != true }

    /** Voiture reprise d'une sauvegarde sur un autre téléphone : ce qui y est compté appartient au téléphone d'avant. */
    fun handOver(): Book = copy(km = 0.0, months = emptyMap(), otherKm = km + otherKm, otherMonths = all, told = emptyMap())

    /** Joint à un envoi : ce que ce téléphone a compté, et ce qu'il sait de la voiture. */
    fun ask(): String = JSONObject().put("km", round(km)).put("months", json(months)).put("cares", JSONArray(cares.map(::json)))
        .putOpt("odo", odo?.let(::json)).putOpt("trip", last?.let(::json))
        .putOpt("battery", starts.lastOrNull()?.let { json(it).put("level", health.name.lowercase()).put("text", batteryText) }).toString()

    /** Reprend ce que Home Assistant sait des autres téléphones. */
    fun hear(answer: String): Book = try {
        val o = JSONObject(answer)
        val theirs = items(o.optJSONArray("cares")).map(::care)
        val known = (cares + theirs).groupBy { it.id }.values.map { same -> same.maxBy { it.at } }
        val far = o.optJSONObject("odo")?.let(::odo)
        copy(otherKm = o.optDouble("km", 0.0), otherMonths = months(o.optJSONObject("months")), cares = known, odo = if (far != null && far.at >= (odo?.at ?: 0)) far else odo)
    } catch (e: JSONException) { this }

    fun json(): JSONObject = JSONObject().put("km", km).put("months", json(months)).put("otherKm", otherKm).put("otherMonths", json(otherMonths))
        .putOpt("last", last?.let(::json)).put("starts", JSONArray(starts.map(::json))).put("cares", JSONArray(cares.map(::json)))
        .putOpt("odo", odo?.let(::json)).put("told", JSONObject(told)).put("batteryTold", batteryTold)

    companion object {
        /** Mois gardés. */
        const val KEEP = 13
        private fun round(v: Double) = Math.round(v * 1000) / 1000.0
        private fun JSONObject.number(k: String) = optDouble(k).takeIf { it.isFinite() }
        private fun items(a: JSONArray?) = if (a == null) emptyList() else (0 until a.length()).map { a.getJSONObject(it) }

        private fun json(m: Months) = JSONObject().apply { for ((month, who) in m) put(month, JSONObject().apply { for ((d, t) in who) put(d, t.json()) }) }
        private fun months(o: JSONObject?): Months = o?.keys()?.asSequence()?.associateWith { m -> o.getJSONObject(m).let { w -> w.keys().asSequence().associateWith { Tally.of(w.getJSONArray(it)) } } }.orEmpty()

        private fun json(r: Ride) = JSONObject().put("id", r.id).put("end", r.end).put("km", round(r.km)).put("min", round(r.minutes)).put("driver", r.driver).put("fuelKm", round(r.fuelKm))
            .putOpt("l", r.litres?.let(::round)).putOpt("cost", r.cost?.let(::round)).put("codes", r.codes.joinToString(","))
        private fun ride(o: JSONObject) = Ride(o.optLong("id"), o.optLong("end"), o.optDouble("km", 0.0), o.optDouble("min", 0.0), o.optString("driver"), o.optDouble("fuelKm", 0.0), o.number("l"), o.number("cost"), o.optString("codes").split(',').filter { it.isNotEmpty() })

        private fun json(s: Start) = JSONObject().put("at", s.at).putOpt("rest", s.rest?.let(::round)).putOpt("crank", s.crank?.let(::round)).putOpt("charge", s.charge?.let(::round))
        private fun start(o: JSONObject) = Start(o.optLong("at"), o.number("rest"), o.number("crank"), o.number("charge"))

        private fun json(c: Care) = JSONObject().put("id", c.id).put("name", c.name).putOpt("everyKm", c.everyKm).putOpt("everyMonths", c.everyMonths).putOpt("lastKm", c.lastKm?.let(::round)).put("lastDay", c.lastDay).put("at", c.at).put("gone", c.gone)
        private fun care(o: JSONObject) = Care(o.getString("id"), o.optString("name"), o.optInt("everyKm").takeIf { it > 0 }, o.optInt("everyMonths").takeIf { it > 0 }, o.number("lastKm"), o.optString("lastDay"), o.optLong("at"), o.optBoolean("gone"))

        private fun json(d: Odo) = JSONObject().put("at", d.at).put("value", round(d.value)).put("base", round(d.base))
        private fun odo(o: JSONObject) = Odo(o.optLong("at"), o.optDouble("value", 0.0), o.optDouble("base", 0.0))

        fun read(o: JSONObject?): Book = if (o == null) Book() else try {
            Book(
                o.optDouble("km", 0.0), months(o.optJSONObject("months")), o.optDouble("otherKm", 0.0), months(o.optJSONObject("otherMonths")),
                o.optJSONObject("last")?.let(::ride), items(o.optJSONArray("starts")).map(::start),
                items(o.optJSONArray("cares")).map(::care), o.optJSONObject("odo")?.let(::odo),
                o.optJSONObject("told")?.let { t -> t.keys().asSequence().associateWith { t.optString(it) } }.orEmpty(), o.optLong("batteryTold"),
            )
        } catch (e: JSONException) { Book() }

        private val ODO = Regex("^(kilom[ée]trage|odom[èe]tre)", RegexOption.IGNORE_CASE)
        private val PART = Regex("trajet|vidange|depuis|avant|restant|autonomie|partiel|effacement", RegexOption.IGNORE_CASE)
        /** Mesure qui donne le kilométrage du compteur, si la voiture en a une. */
        fun odometer(pids: List<Pid>): Pid? = pids.find { it.unit == "km" && ODO.containsMatchIn(it.name.trim()) && !PART.containsMatchIn(it.name) }
    }
}

/** Suit la tension autour d'un démarrage. Rend le démarrage à noter dès qu'on en sait plus, sinon null. */
class StartWatch {
    private var seen = 0L
    private var at = 0L
    private var ranAt = 0L
    private var runs = 0L
    private val off = mutableListOf<Double>()
    private val on = mutableListOf<Double>()
    private var low: Double? = null
    private var done = false

    /** [lastRide] : fin du dernier trajet connu. */
    fun step(volts: Reading?, rpm: Double?, lastRide: Long, now: Long): Start? {
        if (volts == null || !volts.value.isFinite() || volts.value !in 5.0..18.0 || volts.at == seen || now - volts.at > 10_000) return null
        // Longtemps sans nouvelles, ou moteur arrêté depuis une heure : c'est un autre démarrage
        if (now - seen > PAUSE || ranAt > 0 && now - ranAt > PAUSE) { off.clear(); on.clear(); low = null; at = now; runs = 0; ranAt = 0; done = false }
        seen = volts.at
        val v = volts.value
        if (rpm != null && rpm >= 500) {
            ranAt = now
            if (runs == 0L) runs = now
            if (done || now - runs < 60_000) return null
            on += v
            if (on.size < 5) return null
            done = true
            return start().takeIf { it.rest != null || it.charge != null }
        }
        // Moteur coupé depuis peu : la batterie n'est pas au repos
        if (runs > 0 || now - maxOf(ranAt, lastRide) < PAUSE) return null
        val rest = rest()
        if (rest != null && v < rest - 0.7) { if (v < (low ?: 99.0)) { low = v; return start() }; return null }
        if (rpm == null || rpm > 50) return null
        off += v; if (off.size > 40) off.removeAt(0)
        return if (off.size == 3 || off.size % 20 == 0) start() else null
    }

    private fun rest() = off.takeIf { it.size >= 3 }?.sorted()?.let { it[it.size / 2] }
    private fun start() = Start(at, rest(), low, on.takeIf { it.isNotEmpty() }?.average())

    private companion object { const val PAUSE = 3_600_000L }
}

/** Nombres et durées comme on les écrit en français. */
object Fr {
    fun number(v: Double, digits: Int = 0): String = String.format(Locale.FRANCE, "%,.${digits}f", v).replace('\u202f', ' ').replace('\u00a0', ' ')
    fun duration(minutes: Double): String = Math.round(minutes).let { m -> if (m < 60) "$m min" else "${m / 60} h ${"%02d".format(m % 60)}" }
    fun days(d: Long): String = if (d < 60) "$d jour${if (d > 1) "s" else ""}" else "${d / 30} mois"
    private val MONTHS = listOf("janvier", "février", "mars", "avril", "mai", "juin", "juillet", "août", "septembre", "octobre", "novembre", "décembre")
    /** « 2026-12 » devient « décembre 2026 ». */
    fun month(m: String): String = runCatching { YearMonth.parse(m) }.getOrNull()?.let { "${MONTHS[it.monthValue - 1]} ${it.year}" } ?: m
    /** « 2026-12-29 » devient « 29/12/2026 ». */
    fun day(d: String): String = runCatching { LocalDate.parse(d) }.getOrNull()?.let { "%02d/%02d/%d".format(it.dayOfMonth, it.monthValue, it.year) } ?: ""
    /** Jour saisi « 29/12/2026 », ou null. */
    fun parseDay(s: String): LocalDate? = Regex("""^\s*(\d{1,2})[/. -](\d{1,2})[/. -](\d{4})\s*$""").find(s)?.destructured?.let { (d, m, y) -> runCatching { LocalDate.of(y.toInt(), m.toInt(), d.toInt()) }.getOrNull() }
}
