package io.github.marlboro62.obd2ha.core

/**
 * Une mesure à lire dans la voiture.
 *
 * [key] est la base de la clé envoyée à Home Assistant : « kc », « k222006 »…
 * Plusieurs PID constructeur peuvent partager le même code (pneus « 2176 ») : le nom court les sépare.
 */
data class Pid(
    val key: String,
    val name: String,
    val shortName: String,
    val request: String,
    val equation: String,
    val unit: String = "",
    val min: Double? = null,
    val max: Double? = null,
    /** Adresse du calculateur : « 7E0 », ou « 743/763 » pour imposer l'adresse de réponse. Vide : moteur. */
    val header: String = "",
    /** Commande d'ouverture de session (« 10C0 »), seulement si la liste importée la demande. */
    val startDiagnostic: String = "",
    val enabled: Boolean = true,
    /** Lu de temps en temps (10 s par défaut) au lieu d'à chaque tour. */
    val slow: Boolean = false,
    val custom: Boolean = true,
    /** Les valeurs hors de [min]..[max] sont ignorées (255, 655,35… quand le calculateur n'a pas la donnée). */
    val limited: Boolean = false,
) {
    /** Torque écrit souvent 0 et 0 quand rien n'a été choisi : ce n'est pas une limite. */
    val hasLimits: Boolean get() = (min != null || max != null) && !(min != null && max != null && min >= max)
    fun accepts(v: Double) = !limited || !hasLimits || ((min == null || v >= min) && (max == null || v <= max))

    val formula: Formula? by lazy { try { Formula.parse(equation) } catch (e: FormulaException) { null } }

    /** Ce qui empêche de lire ce PID, ou null. */
    fun problem(): String? = when {
        name.isBlank() -> "Nom manquant"
        !REQUEST.matches(request) -> "Code invalide : il doit commencer par 01, 21 ou 22 (ex. 222006)"
        header.isNotEmpty() && !HEADER.matches(header) -> "Adresse invalide (ex. 7E0 ou 743/763)"
        startDiagnostic.isNotEmpty() && !SESSION.matches(startDiagnostic) -> "Ouverture de session invalide (ex. 10C0)"
        else -> Formula.problem(equation)?.let { "Formule : $it" }
    }

    companion object {
        /** Lecture seule : données actuelles (01), données constructeur (21, 22). */
        val REQUEST = Regex("^(01[0-9A-F]{2}|21[0-9A-F]{2}|22[0-9A-F]{4})$")
        val HEADER = Regex("^([0-9A-F]{3}|[0-9A-F]{6}|[0-9A-F]{8})(/([0-9A-F]{3}|[0-9A-F]{8}))?$")
        val SESSION = Regex("^10[0-9A-F]{2}$")

        fun hex(text: String): String = text.trim().uppercase().removePrefix("0X").filterNot { it.isWhitespace() }

        fun custom(
            name: String, shortName: String, request: String, equation: String, unit: String = "",
            min: Double? = null, max: Double? = null, header: String = "", startDiagnostic: String = "",
        ): Pid {
            val r = hex(request)
            val h = hex(header).let { if (it == "AUTO") "" else it }
            return Pid(
                key = "k" + r.lowercase(), name = name.trim(), shortName = shortName.trim().ifEmpty { name.trim() },
                request = r, equation = equation.trim(), unit = unit.trim(), min = min, max = max, header = h,
                startDiagnostic = hex(startDiagnostic),
                // Les autres calculateurs (tableau de bord, pneus…) varient lentement et coûtent un changement d'adresse
                slow = h.isNotEmpty() && !h.startsWith("7E"),
            )
        }
    }
}
