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

/** Une roue et ses mesures. */
data class Wheel(val front: Boolean, val left: Boolean, val pressure: Pid?, val temp: Pid?) {
    val label: String get() = (if (front) "Avant" else "Arrière") + if (left) " gauche" else " droit"
}

/** Ce que l'écran Direct met en avant, déduit du nom et de l'unité des mesures. */
class Board(pids: List<Pid>, pinned: List<String> = emptyList()) {
    val speed: Pid? = pids.find { it.key == "kd" && !it.custom } ?: pids.find { it.unit == "km/h" && plain(it.name).let { n -> "vitesse" in n && "essieu" !in n && "gps" !in n } }
    val rpm: Pid? = pids.find { it.key == "kc" && !it.custom } ?: pids.find { plain(it.name).let { n -> "regime" in n && "consigne" !in n && "ralenti" !in n } }
    val wheels: List<Wheel> = wheels(pids)

    private val rest = pids.filter { p -> p !== speed && p !== rpm && p.key != TripComputer.TRIP_KM.key && wheels.none { it.pressure === p || it.temp === p } }

    /** Mesures choisies, dans l'ordre choisi ; à défaut, les plus utiles. */
    val top: List<Pid> = pinned.mapNotNull { id -> rest.find { Readings.id(it) == id } }.ifEmpty {
        ESSENTIAL.mapNotNull { wanted -> rest.firstOrNull { wanted(it, plain(it.name)) } }.distinct().take(if (wheels.isEmpty()) 4 else 3)
    }
    val groups: Map<Kind, List<Pid>> = (rest - top.toSet()).groupBy { Kind.of(it) }.toSortedMap()

    private val prefix: String = pids.filter { it.custom }.let { c ->
        val first = c.firstOrNull()?.name?.substringBefore(' ').orEmpty()
        if (c.size >= 3 && first.isNotEmpty() && c.all { it.name.startsWith("$first ") }) "$first " else ""
    }

    /** « Laguna Temp huile » devient « Temp huile » quand tous les PID commencent par le nom de la voiture. */
    fun name(p: Pid) = if (p.custom && prefix.isNotEmpty()) p.name.removePrefix(prefix).replaceFirstChar { it.uppercase() } else p.name

    companion object {
        private val ESSENTIAL: List<(Pid, String) -> Boolean> = listOf(
            { p, n -> Kind.of(p) == Kind.TEMP && "refroidissement" in n },
            { p, n -> p.unit == "L" && ("restant" in n || "reservoir" in n || "jauge" in n) || n == "niveau de carburant" },
            { p, n -> "batterie" in n && p.unit == "V" || p.key == StandardPids.KEY_VOLTAGE },
            { p, n -> Kind.of(p) == Kind.TEMP && "huile" in n || p.key == TripComputer.INSTANT.key },
            { _, n -> n == "charge moteur" },
        )
        private val TYRE = Regex("pneu|tyre|tpms|\\btires?\\b")
        private val PLACE = Regex("\\b(avant|arriere|av|ar)[ .]*(gauche|droite?|g|d)\\b")

        fun plain(text: String) = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")

        fun wheels(pids: List<Pid>): List<Wheel> {
            val found = pids.mapNotNull { p ->
                val n = plain(p.name)
                if (!TYRE.containsMatchIn(n)) null else PLACE.find(n)?.let { m -> Triple(m.groupValues[1].startsWith("av"), m.groupValues[2].startsWith("g"), p) }
            }
            return listOf(true to true, true to false, false to true, false to false).mapNotNull { (front, left) ->
                val mine = found.filter { it.first == front && it.second == left }.map { it.third }
                val pressure = mine.find { Units.isPressure(it.unit) }; val temp = mine.find { it.unit == "°C" }
                if (pressure == null && temp == null) null else Wheel(front, left, pressure, temp)
            }.takeIf { all -> all.any { it.pressure != null } }.orEmpty()
        }

        /** Écart avec l'autre roue du même essieu, en bar : l'avant et l'arrière n'ont pas toujours la même pression conseillée. */
        fun low(w: Wheel, bars: Map<Wheel, Double>): Double? {
            val mine = bars[w] ?: return null
            val other = bars.entries.find { it.key.front == w.front && it.key.left != w.left }?.value ?: return null
            return (other - mine).takeIf { it >= 0.3 }
        }
    }
}
