package io.github.marlboro62.obd2ha.core

/** Carburant : rapport air/carburant idéal et masse d'un litre, en grammes. */
enum class Fuel(val label: String, val afr: Double, val density: Double) {
    UNKNOWN("Non indiqué", 0.0, 0.0),
    PETROL("Essence", 14.7, 745.0),
    E85("Superéthanol E85", 9.8, 785.0),
    LPG("GPL", 15.6, 540.0),
    DIESEL("Diesel", 14.5, 835.0),
}

/** Caractéristiques d'une voiture, pour calculer ce que l'OBD ne donne pas, et ses compteurs. */
data class Profile(
    val type: String = "",
    val engineL: Double? = null,
    /** En ordre de marche, conducteur et carburant compris. */
    val weightKg: Double? = null,
    val fuel: Fuel = Fuel.UNKNOWN,
    val tankL: Double? = null,
    /** Niveau du réservoir en %, donné par la voiture ou saisi puis décompté. */
    val level: Double? = null,
    val pricePerL: Double? = null,
    val maxRpm: Double? = null,
    /** Correction ajoutée à la pression de turbo, en bar. */
    val boostBar: Double = 0.0,
    val drag: Double = 0.30,
    /** Remplissage des cylindres en %, utilisé sans débitmètre d'air. */
    val volumetric: Double = 85.0,
    val fuelFactor: Double = 1.0,
    val speedFactor: Double = 1.0,
    val totalKm: Double = 0.0,
    /** Distance et litres mesurés ensemble, pour la moyenne et l'autonomie. */
    val fuelKm: Double = 0.0,
    val fuelL: Double = 0.0,
) {
    companion object {
        val TYPES = listOf("Citadine", "Berline", "Break", "Coupé", "Cabriolet", "SUV ou 4x4", "Monospace", "Utilitaire", "Camping-car", "Moto")
    }
}

/** Commandes de réglage de l'adaptateur saisies à la main, séparées par « \ » ou une par ligne. */
object ElmSetup {
    /** Délais, réveil de ligne K, débits… mais rien qui change la forme des réponses, efface ou programme l'adaptateur. */
    private const val PATTERN = "AT(ST[0-9A-F]{2}|AT[0-2]|AL|NL|IIA[0-9A-F]{2}|SW[0-9A-F]{2}|KW[01]|IB(10|12|15|48|96)|TA[0-9A-F]{2}|CFC[01]|SS|FE)"
    val ALLOWED = Regex("^$PATTERN$")

    fun commands(text: String): List<String> = text.split('\\', '\n').map { c -> c.uppercase().filterNot { it.isWhitespace() } }.filter { it.isNotEmpty() }
    fun problem(text: String): String? = commands(text).firstOrNull { !ALLOWED.matches(it) }?.let { "Commande non acceptée : $it" }
}
