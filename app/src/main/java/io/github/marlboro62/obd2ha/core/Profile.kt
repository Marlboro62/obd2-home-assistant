package io.github.marlboro62.obd2ha.core

/** Carburant : rapport air/carburant idéal et masse d'un litre, en grammes. */
enum class Fuel(val label: String, val afr: Double, val density: Double, /** Nom dans le service public des prix. */ val code: String) {
    UNKNOWN("Non indiqué", 0.0, 0.0, ""),
    SP95("SP95", 14.4, 745.0, "sp95"),
    SP98("SP98", 14.4, 750.0, "sp98"),
    E10("SP95-E10", 14.1, 748.0, "e10"),
    E85("E85", 9.8, 785.0, "e85"),
    LPG("GPL", 15.6, 540.0, "gplc"),
    DIESEL("Gazole", 14.5, 835.0, "gazole"),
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
    /** Deuxième carburant accepté (E85 et SP95 par exemple), ou [Fuel.UNKNOWN]. */
    val fuel2: Fuel = Fuel.UNKNOWN,
    val price2: Double? = null,
    /** Part du deuxième carburant dans le réservoir, en %. */
    val share2: Double = 0.0,
    /** Station et jour des derniers prix choisis. */
    val station: String = "",
) {
    val fuels: Set<Fuel> get() = setOf(fuel, fuel2) - Fuel.UNKNOWN
    private val second: Double get() = if (fuel2 == Fuel.UNKNOWN) 0.0 else share2 / 100

    /** Grammes d'air pour brûler un litre du mélange qui est dans le réservoir. */
    val airPerL: Double get() = fuel.afr * fuel.density * (1 - second) + fuel2.afr * fuel2.density * second

    /** Prix d'un litre du mélange, ou null s'il manque un prix utile. */
    val price: Double? get() {
        val a = if (second < 1) pricePerL ?: return null else 0.0
        val b = if (second > 0) price2 ?: return null else 0.0
        return a * (1 - second) + b * second
    }

    /** Après un plein : nouveau niveau et nouveau mélange. Null si la capacité ou le niveau manque. */
    fun refuel(litres: Double, secondFuel: Boolean): Profile? {
        val tank = tankL ?: return null
        val before = tank * (level ?: return null) / 100
        val after = before + litres
        if (litres <= 0) return null
        return copy(level = (after / tank * 100).coerceAtMost(100.0), share2 = (before * share2 + if (secondFuel) litres * 100 else 0.0) / after)
    }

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
