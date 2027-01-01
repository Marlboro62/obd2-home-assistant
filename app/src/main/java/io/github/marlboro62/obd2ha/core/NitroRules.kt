package io.github.marlboro62.obd2ha.core

/** Mesures propres au tableau de bord « Nitro ». */
object NitroRules {
    private val BAR = mapOf("bar" to 1.0, "mbar" to 0.001, "hpa" to 0.001, "kpa" to 0.01, "psi" to 0.0689476)

    /** Pression absolue dans le collecteur d'admission. */
    fun manifold(pids: List<Pid>): Pid? = pids.find { it.key == "kb" }
        ?: pids.find { p -> p.unit.lowercase() in BAR && Board.plain(p.name).let { n -> ("collecteur" in n || "suralimentation" in n) && "consigne" !in n } }

    fun air(pids: List<Pid>): Pid? = pids.find { it.key == "kf" } ?: pids.find { p -> p.unit == "°C" && Board.plain(p.name).let { "air" in it.split(' ') && "admission" in it } }

    /** Pression par rapport à l'air extérieur, en bar : négative au ralenti, positive quand le turbo souffle. [outside] en kPa. */
    fun boost(v: Double, unit: String, outside: Double?): Double? = BAR[unit.lowercase()]?.let { v * it - (outside?.takeIf { o -> o in 50.0..115.0 } ?: 101.3) / 100 }
}
