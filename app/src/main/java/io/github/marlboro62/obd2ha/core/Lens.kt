package io.github.marlboro62.obd2ha.core

/** Résolutions que la bibliothèque caméra sait enregistrer, de la plus grande à la plus petite. */
enum class Definition(val label: String, val width: Int, val height: Int, private val mbps: Int) {
    UHD("4K", 3840, 2160, 35), FHD("1080p", 1920, 1080, 10), HD("720p", 1280, 720, 5), SD("480p", 720, 480, 2);

    /** Débit demandé : plus d'images par seconde en demande davantage, sans doubler. */
    fun bitRate(fps: Int): Int = mbps * 1_000_000 / 10 * if (fps > 30) 15 else 10
    fun gbPerHour(fps: Int): Double = bitRate(fps) / 8.0 * 3600 / 1e9
}

/** Réglage d'une caméra. */
data class Lens(val definition: Definition = Definition.HD, val fps: Int = 30)

/** Ce qu'une caméra du téléphone sait filmer. */
data class Ability(val rates: Map<Definition, List<Int>>, val sport: Boolean = false, /** La mise au point à l'infini est fiable. */ val far: Boolean = false) {
    val best: Definition? get() = Definition.entries.firstOrNull { it in rates }

    /** Le réglage voulu, ou ce qui s'en approche le plus : une sauvegarde peut venir d'un autre téléphone. */
    fun closest(l: Lens): Lens {
        if (rates.isEmpty()) return l
        val d = Definition.entries.filter { it in rates }.let { all -> all.find { it >= l.definition } ?: all.last() }
        return Lens(d, rates.getValue(d).let { r -> r.filter { it <= l.fps }.maxOrNull() ?: r.minOrNull() ?: 30 })
    }

    companion object {
        /** Cadences utiles : annoncées par la caméra et tenables à cette résolution. [ranges] : minimum et maximum. */
        fun rates(ranges: List<Pair<Int, Int>>, max: Double): List<Int> =
            ranges.map { it.second }.filter { it in 24..60 && it <= max + 0.5 }.distinct().sorted().ifEmpty { listOf(30) }

        /** Plage à demander pour cette cadence : fixe si possible, sinon la plus resserrée. */
        fun range(ranges: List<Pair<Int, Int>>, fps: Int): Pair<Int, Int>? = ranges.filter { it.second == fps }.maxByOrNull { it.first }
    }
}
