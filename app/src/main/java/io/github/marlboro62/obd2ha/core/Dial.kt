package io.github.marlboro62.obd2ha.core

import org.json.JSONObject

/** Forme d'un cadran. [scaled] : il lui faut un minimum et un maximum. */
enum class DialShape(val id: String, val label: String, val scaled: Boolean = false) {
    THEME("", "Comme le thème"), NEEDLE("aiguille", "Aiguille", true), ARC("arc", "Arc lumineux", true), BAR("barre", "Barre", true), NUMBER("chiffres", "Chiffres"), CURVE("courbe", "Courbe");

    companion object { fun of(id: String, other: DialShape = THEME) = entries.find { it.id == id } ?: other }
}

/** Cadran réglé pour une mesure. Les valeurs sont dans l'unité de la mesure, quelle que soit celle affichée ; null : comme d'habitude. */
data class Dial(
    val shape: DialShape = DialShape.THEME,
    /** Teinte de 0 à 359. */
    val hue: Int? = null,
    val min: Double? = null, val max: Double? = null,
    /** Début de la zone rouge. */
    val red: Double? = null,
    /** Toute la largeur de l'écran. */
    val wide: Boolean = false,
) {
    /** Étendue du cadran, ou null si elle n'est pas connue. */
    fun range(usual: Triple<Double, Double, Double?>?): Triple<Double, Double, Double?>? {
        val lo = min ?: usual?.first ?: return null; val hi = max ?: usual?.second ?: return null
        return if (hi > lo) Triple(lo, hi, red ?: usual?.third) else null
    }

    /** Nombres raisonnables et dans l'ordre. */
    val sound: Boolean get() = listOfNotNull(min, max, red).all { kotlin.math.abs(it) <= 1e7 } && (min == null || max == null || max > min)

    fun json(): JSONObject = JSONObject().put("shape", shape.id).put("wide", wide).also { o -> hue?.let { o.put("hue", it) }; min?.let { o.put("min", it) }; max?.let { o.put("max", it) }; red?.let { o.put("red", it) } }

    companion object {
        fun read(o: JSONObject): Dial {
            fun number(k: String) = o.optDouble(k).takeIf { it.isFinite() }
            return Dial(DialShape.of(o.optString("shape")), if (o.has("hue")) o.optInt("hue").coerceIn(0, 359) else null, number("min"), number("max"), number("red"), o.optBoolean("wide"))
        }

        fun json(all: Map<String, Dial>): JSONObject = JSONObject().also { o -> for ((id, d) in all) o.put(id, d.json()) }
        fun all(o: JSONObject?): Map<String, Dial> = o?.keys()?.asSequence()?.mapNotNull { k -> o.optJSONObject(k)?.let { k to read(it) } }?.toMap().orEmpty()
    }
}

/** « Mon thème » : un fond, une couleur, la forme du grand compteur et celle des cadrans. */
data class Mine(val back: Int = 1, val hue: Int = 170, val hero: DialShape = DialShape.ARC, val tiles: DialShape = DialShape.ARC, /** Couleur du combiné numérique. */ val tone: Int = 0) {
    fun json(): JSONObject = JSONObject().put("back", back).put("hue", hue).put("hero", hero.id).put("tiles", tiles.id).put("tone", tone)

    companion object {
        val HEROES = listOf(DialShape.ARC, DialShape.NEEDLE, DialShape.BAR, DialShape.NUMBER)
        val TILES = DialShape.entries - DialShape.THEME

        fun read(o: JSONObject?): Mine = if (o == null) Mine() else Mine(
            o.optInt("back", 1).coerceAtLeast(0), o.optInt("hue", 170).coerceIn(0, 359),
            DialShape.of(o.optString("hero")).takeIf { it in HEROES } ?: DialShape.ARC, DialShape.of(o.optString("tiles")).takeIf { it in TILES } ?: DialShape.ARC, o.optInt("tone").coerceIn(0, 99),
        )
    }
}

/** Valeur affichée ramenée dans l'unité de la mesure : toutes les conversions sont des droites. */
fun Units.back(shown: Double, unit: String): Double { val zero = convert(0.0, unit).first; return (shown - zero) / (convert(1.0, unit).first - zero) }
