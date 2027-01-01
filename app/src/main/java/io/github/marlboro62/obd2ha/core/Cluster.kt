package io.github.marlboro62.obd2ha.core

import org.json.JSONObject
import java.util.Locale

/** Ce que le combiné numérique montre au centre. */
enum class Center(val id: String, val label: String, val hint: String) {
    MAP("carte", "Carte OBD2HA", "Ta position, les accidents, les travaux et les dangers. Il faut Internet et le GPS."),
    ROAD("route", "Route dessinée", "Une route qui défile avec ta vitesse, sans Internet ni GPS.");

    companion object { fun of(id: String) = entries.find { it.id == id } ?: MAP }
}

/** Seuils des alertes du combiné, propres à la voiture. Null : seuil habituel. */
data class Bounds(
    /** Réserve en litres ou en %, selon ce que donne la jauge. */
    val litres: Double? = null, val percent: Double? = null,
    /** Température d'eau à ne pas dépasser, en °C. */
    val water: Double? = null,
) {
    fun reserve(unit: String) = if (unit == "L") litres ?: LITRES else percent ?: PERCENT

    fun json(): JSONObject = JSONObject().putOpt("litres", litres).putOpt("percent", percent).putOpt("water", water)

    companion object {
        const val LITRES = 7.0
        const val PERCENT = 12.0
        const val WATER = 110.0

        fun read(o: JSONObject?): Bounds {
            fun n(k: String) = o?.optDouble(k)?.takeIf { it.isFinite() && it > 0 }
            return Bounds(litres = n("litres"), percent = n("percent"), water = n("water")
            )
        }
    }
}

enum class Sign { WATER, ENGINE, DANGER, TYRE, FUEL }

/** Un voyant allumé sur le combiné. */
data class Warning(val sign: Sign, val text: String, val red: Boolean = false)

/** Où le combiné trouve ses mesures, et quand il allume ses voyants. */
object ClusterRules {
    private fun find(pids: List<Pid>, unit: String, test: (String) -> Boolean) = pids.find { it.unit == unit && test(Board.plain(it.name)) }
    private fun has(n: String, vararg words: String) = words.any { it in n }

    /** La jauge de la voiture d'abord, le niveau calculé à défaut. */
    fun fuel(pids: List<Pid>): Pid? {
        fun gauge(n: String) = has(n, "carburant", "reservoir", "fuel") && !has(n, "trajet", "consomm", "restant", "debit", "correction", "cumul", "inject")
        return find(pids, "L", ::gauge) ?: pids.find { it.key == "k2f" } ?: find(pids, "%") { gauge(it) && has(it, "niveau", "jauge", "reservoir") }
    }

    /** Témoin de réserve de la voiture : 0 ou 1. */
    fun lowFuel(pids: List<Pid>): Pid? = find(pids, "") { "carburant" in it && has(it, " bas", "reserve") }

    /** Voyant moteur lu directement : 0 éteint, 1 allumé, 2 clignotant. */
    fun lamp(pids: List<Pid>): Pid? = find(pids, "") { "voyant moteur" in it }

    fun oil(pids: List<Pid>): Pid? = find(pids, "°C") { "huile" in it }

    fun battery(pids: List<Pid>): Pid? = find(pids, "V") { "batterie" in it } ?: pids.find { it.key == Reader.VOLTAGE.key }

    /** Voyants à allumer, le plus grave en premier. [lit] : le calculateur demande le voyant ; [codes] : codes défaut présents. */
    fun warnings(
        g: Bounds, water: Double?, lamp: Double?, lit: Boolean?, codes: Int, danger: Boolean, fuel: Double?, fuelUnit: String, lowFuel: Boolean,
    ): List<Warning> = listOfNotNull(
        Warning(Sign.WATER, "Moteur trop chaud", true).takeIf { water != null && water >= (g.water ?: Bounds.WATER) },
        when {
            lamp == 2.0 -> Warning(Sign.ENGINE, "Voyant clignotant", true)
            lamp == 1.0 || lit == true -> Warning(Sign.ENGINE, "Voyant moteur allumé")
            codes > 0 -> Warning(Sign.ENGINE, if (codes == 1) "1 code défaut" else "$codes codes défaut")
            else -> null
        },
        Warning(Sign.DANGER, "Zone de danger").takeIf { danger },
        Warning(Sign.FUEL, "Réserve").takeIf { lowFuel || fuel != null && fuel <= g.reserve(fuelUnit) },
    ).sortedByDescending { it.red }
}
