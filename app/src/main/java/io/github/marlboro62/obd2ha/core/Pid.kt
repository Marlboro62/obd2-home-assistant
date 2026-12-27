package io.github.marlboro62.obd2ha.core

/** Une mesure à lire dans la voiture. [key] est la clé envoyée à Home Assistant : « kc », « k5 »… */
data class Pid(
    val key: String,
    val name: String,
    val request: String,
    val equation: String,
    val unit: String = "",
    /** Lu de temps en temps (10 s par défaut) au lieu d'à chaque tour. */
    val slow: Boolean = false,
) {
    val formula: Formula? by lazy { try { Formula.parse(equation) } catch (e: FormulaException) { null } }

    companion object {
        /** Lecture seule : données actuelles normalisées, et les trois mesures de [PeugeotPids]. */
        val REQUEST = Regex("^(01[0-9A-F]{2}|22D4(15|7D|9C))$")
    }
}
