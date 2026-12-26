package io.github.marlboro62.obd2ha.core

import java.text.Normalizer

/** Famille d'une mesure : elle donne sa couleur et son groupe à l'écran. */
enum class Kind(val label: String) {
    TEMP("Températures"), FUEL("Carburant et mélange"), POWER("Électricité"), AIR("Air et pressions"), ENGINE("Moteur"), ROAD("Route et distances");

    companion object {
        private val FUEL_WORDS = listOf("carburant", "essence", "gazole", "ethanol", "reservoir", "injection", "richesse", "lambda", "melange", "o2", "conso")
        private val PRESSURES = setOf("bar", "mbar", "kpa", "hpa", "psi")

        fun of(p: Pid): Kind {
            val n = Board.plain(p.name); val u = p.unit.lowercase()
            return when {
                u == "°c" || u == "°f" -> TEMP
                FUEL_WORDS.any { it in n } || u in setOf("l", "l/h", "l/100 km", "€") -> FUEL
                "pedale" in n -> ENGINE
                "batterie" in n || "alternateur" in n || "tension" in n || u in setOf("v", "w", "a") -> POWER
                u in PRESSURES || u in setOf("kg/h", "g/s") || "debit d'air" in n -> AIR
                u in setOf("km", "km/h", "m") -> ROAD
                else -> ENGINE
            }
        }
    }
}

/** Ce que l'écran Direct met en avant, déduit du nom et de l'unité des mesures. */
class Board(pids: List<Pid>, pinned: List<String> = emptyList()) {
    val speed: Pid? = pids.find { it.key == "kd" }
    val rpm: Pid? = pids.find { it.key == "kc" }

    private val rest = pids.filter { p -> p !== speed && p !== rpm && p.key != TripComputer.TRIP_KM.key }

    /** Mesures choisies, dans l'ordre choisi ; à défaut, les plus utiles. */
    val top: List<Pid> = pinned.mapNotNull { id -> rest.find { Readings.id(it) == id } }.ifEmpty {
        ESSENTIAL.mapNotNull { wanted -> rest.firstOrNull { wanted(it, plain(it.name)) } }.distinct().take(4)
    }
    val groups: Map<Kind, List<Pid>> = (rest - top.toSet()).groupBy { Kind.of(it) }.toSortedMap()

    companion object {
        private val ESSENTIAL: List<(Pid, String) -> Boolean> = listOf(
            { p, n -> Kind.of(p) == Kind.TEMP && "refroidissement" in n },
            { p, n -> p.unit == "L" && ("restant" in n || "reservoir" in n || "jauge" in n) || n == "niveau de carburant" },
            { p, n -> "batterie" in n && p.unit == "V" || p.key == StandardPids.KEY_VOLTAGE },
            { p, n -> Kind.of(p) == Kind.TEMP && "huile" in n },
            { _, n -> n == "charge moteur" },
        )

        fun plain(text: String) = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")
    }
}
