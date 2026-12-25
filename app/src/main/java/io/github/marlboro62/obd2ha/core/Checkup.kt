package io.github.marlboro62.obd2ha.core

/** Mesures gardées par la voiture au moment où un défaut est apparu. */
data class FreezeFrame(val code: String, val values: List<Pair<Pid, Double>>)

/** Un contrôle antipollution de la voiture, terminé ou non depuis le dernier effacement des codes. */
data class Check(val name: String, val done: Boolean)

object Readiness {
    private val COMMON = listOf("Ratés d'allumage", "Circuit de carburant", "Composants")
    private val SPARK = listOf("Catalyseur", "Chauffage du catalyseur", "Vapeurs d'essence", "Air secondaire", "Filtre à particules essence", "Sondes O2", "Chauffage des sondes O2", "EGR ou calage variable")
    private val DIESEL = listOf("Catalyseur d'hydrocarbures", "Traitement des NOx", "", "Pression de turbo", "", "Capteur d'échappement", "Filtre à particules", "EGR ou calage variable")

    /** Réponse à 0101 : quatre octets. Vide si la voiture ne donne pas cet état. */
    fun decode(d: IntArray): List<Check> {
        if (d.size < 4) return emptyList()
        val names = if (d[1] and 8 != 0) DIESEL else SPARK
        return COMMON.mapIndexedNotNull { i, n -> if (d[1] shr i and 1 == 1) Check(n, d[1] shr (i + 4) and 1 == 0) else null } +
            names.mapIndexedNotNull { i, n -> if (n.isNotEmpty() && d[2] shr i and 1 == 1) Check(n, d[3] shr i and 1 == 0) else null }
    }
}

/** Calculateur qui répond, et ses codes confirmés s'il les donne. */
data class Ecu(val address: String, val name: String, val codes: List<String> = emptyList())

data class Identity(val vin: String?, val ecus: List<Ecu>)

object Vin {
    private val VALID = Regex("[A-HJ-NPR-Z0-9]{17}")
    /** Un seul message en CAN ; cinq morceaux numérotés et complétés par des zéros sur une ligne K. */
    fun decode(data: List<IntArray>): String? =
        data.flatMap { it.drop(1) }.filter { it in 0x21..0x7E }.map { it.toChar() }.joinToString("").takeLast(17).takeIf(VALID::matches)
}

/** Relit les codes quand quelque chose a changé, sans ralentir la lecture des mesures. */
class FaultMonitor(private val every: Long = 180_000) {
    private var due = 0L
    private var last: Pair<Int, List<String>>? = null

    /** La première fois, un peu après la connexion : les mesures passent d'abord. */
    fun due(now: Long): Boolean { if (due == 0L) due = now + FIRST; return now >= due }

    /** Codes de la voiture, ou null si rien n'a bougé depuis la dernière fois. */
    fun check(elm: ElmClient, now: Long): FaultReport? {
        due = now + every
        val quick = elm.glance()
        if (quick != null && quick == last) return null
        val r = elm.faults()
        last = quick.takeIf { r.complete }
        return r
    }

    private companion object { const val FIRST = 10_000L }
}

/** Suit la montée en température du moteur. */
class WarmWatch {
    enum class Event { WARM, HARD }
    private var cold = false
    private var since = 0L
    private var warned = Long.MIN_VALUE / 2

    fun step(temp: Double?, rpm: Double?, limit: Double, now: Long): Event? {
        if (temp == null) { since = 0; return null }
        if (temp < COLD) cold = true
        if (cold && temp >= WARM) { cold = false; since = 0; return Event.WARM }
        if (temp >= COLD || rpm == null || rpm <= limit) { since = 0; return null }
        if (since == 0L) since = now
        if (now - since < 1_500 || now - warned < 120_000) return null
        warned = now
        return Event.HARD
    }

    companion object {
        const val COLD = 60.0
        const val WARM = 80.0

        fun coolant(pids: List<Pid>): Pid? = pids.find { it.key == "k5" && !it.custom }
            ?: pids.find { it.unit == "°C" && Board.plain(it.name).let { n -> "refroidissement" in n || Regex("\\beau\\b").containsMatchIn(n) } }

        /** Régime à ne pas dépasser moteur froid. */
        fun limit(p: Profile) = p.maxRpm?.times(0.5) ?: if (p.fuel == Fuel.DIESEL) 2500.0 else 3000.0
    }
}

/** Chronomètre : départ arrêté, reprise et freinage, d'après la vitesse de la voiture. */
class Sprint {
    /** Dernier temps et meilleur temps, en secondes, par épreuve. */
    val last = linkedMapOf<String, Double>()
    val best = linkedMapOf<String, Double>()
    private var prev: Pair<Long, Double>? = null
    private var start: Double? = null
    private var peak = 0.0
    private var meters = 0.0
    private var from80: Double? = null
    private var from100: Double? = null

    private fun note(name: String, s: Double) { last[name] = s; best[name] = minOf(best[name] ?: s, s) }

    fun add(at: Long, v: Double) {
        val (t0, v0) = prev ?: run { prev = at to v; return }
        if (at <= t0) return
        prev = at to v
        if (at - t0 > 2_000) { start = null; from80 = null; from100 = null; return }
        fun cross(x: Double) = t0 + (at - t0) * (x - v0) / (v - v0)
        fun up(x: Double) = v0 < x && v >= x
        if (v0 < 1 && v >= 1) { start = t0.toDouble(); peak = v; meters = 0.0 }
        if (v < 1) start = null
        peak = maxOf(peak, v)
        if (v < peak - 5) { start = null; from80 = null; peak = v }
        start?.let { s ->
            for (x in listOf(50.0, 100.0)) if (up(x)) note("0 à ${x.toInt()} km/h", (cross(x) - s) / 1000)
            val d = (v0 + v) / 7.2 * (at - t0) / 1000
            if (meters < 400 && meters + d >= 400) note("400 m départ arrêté", (t0 + (at - t0) * (400 - meters) / d - s) / 1000)
            meters += d
        }
        if (up(80.0)) from80 = cross(80.0)
        if (up(120.0)) from80?.let { note("80 à 120 km/h", (cross(120.0) - it) / 1000); from80 = null }
        if (v0 >= 100 && v < 100) from100 = cross(100.0) else if (v > v0 + 2) from100 = null
        if (v < 1) from100?.let { note("100 à 0 km/h", (at - it) / 1000); from100 = null }
    }
}

/** Position du soleil, pour passer au thème de nuit. */
object Sun {
    fun night(lat: Double, lon: Double, at: Long): Boolean {
        val d = at / 86_400_000.0 - 10_957.5 // jours depuis le 1er janvier 2000 à midi
        val g = Math.toRadians(357.529 + 0.98560028 * d)
        val l = Math.toRadians(280.459 + 0.98564736 * d + 1.915 * Math.sin(g) + 0.020 * Math.sin(2 * g))
        val e = Math.toRadians(23.439)
        val ra = Math.atan2(Math.cos(e) * Math.sin(l), Math.cos(l)); val dec = Math.asin(Math.sin(e) * Math.sin(l))
        val h = Math.toRadians((280.46061837 + 360.98564736629 * d + lon) % 360) - ra
        val phi = Math.toRadians(lat)
        return Math.sin(phi) * Math.sin(dec) + Math.cos(phi) * Math.cos(dec) * Math.cos(h) < Math.sin(Math.toRadians(-0.8))
    }
}
