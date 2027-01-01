package io.github.marlboro62.obd2ha.core

import org.json.JSONObject

/** Un thème gardé sous un nom : tableau de bord, couleurs et cadrans. Rien sur la voiture, la position ou Home Assistant. */
data class Skin(
    val id: String,
    val name: String,
    /** Tableau de bord, « auto », « clair » ou « sombre », et couleur : voir les réglages du même nom. */
    val look: String = "couleurs",
    val theme: String = "auto",
    val accent: Int = 0,
    val mine: Mine = Mine(),
    val dials: Map<String, Dial> = emptyMap(),
) {
    fun json(): JSONObject = JSONObject().put("id", id).put("name", name).put("look", look).put("theme", theme).put("accent", accent).put("mine", mine.json()).put("dials", Dial.json(dials))

    /** Cadrans qui ne partent pas : un PID constructeur est reconnu par le nom que son propriétaire lui a donné. */
    val kept: Int get() = dials.keys.count { !COMMON.matches(it) }

    /** Contenu du fichier à partager. */
    fun file(): String = JSONObject().put("app", "obd2ha").put("kind", "theme").put("version", if (look in RECENT) VERSION else 1).put("name", name).put("look", look).put("theme", theme).put("accent", accent)
        .put("mine", mine.json()).put("dials", Dial.json(dials.filterKeys(COMMON::matches))).toString(1)

    /** Nom de fichier accepté partout. */
    val fileName: String get() = "OBD2HA " + name.map { if (it.isLetterOrDigit() || it in "-_") it else ' ' }.joinToString("").trim().replace(Regex(" +"), " ").ifEmpty { "theme" } + ".json"

    companion object {
        const val VERSION = 2
        /** Au-delà, ce n'est pas un thème. */
        const val MAX_BYTES = 64 * 1024
        const val MAX_NAME = 30
        const val MAX = 50
        private const val MAX_DIALS = 200
        private val LOOKS = setOf("couleurs", "nuit", "cadrans", "sport", "sobre", "perso", "combine", "nitro")
        /** Tableaux de bord inconnus des versions qui lisent seulement les fichiers 1 : elles demandent alors une mise à jour. */
        private val RECENT = setOf("nitro")
        /** Mesures communes à toutes les voitures : « kc », « k5 », « kff1238 ». */
        private val COMMON = Regex("^k[0-9a-f]{1,8}$")

        /** Sans retour à la ligne ni caractère invisible, qui pourrait masquer ou inverser le texte. */
        fun clean(name: String): String = name.map { if (it.isISOControl() || it.category == CharCategory.FORMAT || it.isWhitespace()) ' ' else it }.joinToString("").replace(Regex(" +"), " ").trim().take(MAX_NAME).trim()

        fun read(o: JSONObject): Skin = Skin(
            o.optString("id"), clean(o.optString("name")), o.optString("look").takeIf { it in LOOKS } ?: "couleurs", o.optString("theme").takeIf { it in setOf("clair", "sombre") } ?: "auto",
            o.optInt("accent").coerceIn(0, 99), Mine.read(o.optJSONObject("mine")), Dial.all(o.optJSONObject("dials")),
        )

        /** Un fichier reçu vient de n'importe qui : seul ce qui est reconnu est repris. */
        fun open(text: String): Opened {
            val no = Opened(null, "Ce fichier n'est pas un thème d'OBD2HA.")
            return try {
                val o = JSONObject(text.removePrefix("\uFEFF"))
                if (o.optString("app") != "obd2ha" || o.optString("kind") != "theme") return if (o.optInt("backup") == 1) Opened(null, "C'est une sauvegarde : elle se reprend dans Réglages > Sauvegarde.") else no
                if (o.optInt("version") > VERSION) return Opened(null, "Ce thème vient d'une version plus récente d'OBD2HA. Mets l'appli à jour pour l'ouvrir.")
                val s = read(o)
                Opened(s.copy(id = "", name = s.name.ifEmpty { "Thème reçu" }, dials = s.dials.filter { (id, d) -> COMMON.matches(id) && d.sound }.entries.take(MAX_DIALS).associate { it.key to it.value }))
            } catch (e: org.json.JSONException) { no } catch (e: StackOverflowError) { no }
        }

        /** Même nom déjà pris : « Nom 2 ». */
        fun free(name: String, taken: Collection<String>): String =
            if (taken.none { it.equals(name, true) }) name else (2..MAX + 2).asSequence().map { n -> "${name.take(MAX_NAME - 3).trim()} $n" }.first { t -> taken.none { it.equals(t, true) } }

        /** Remplace les cadrans des mesures communes ; ceux des PID constructeur restent, sauf si le thème les a aussi. */
        fun dress(old: Map<String, Dial>, new: Map<String, Dial>): Map<String, Dial> = old.filterKeys { !COMMON.matches(it) } + new
    }

    /** Thème lu dans un fichier, ou ce qui l'en empêche. */
    class Opened(val skin: Skin?, val problem: String = "")
}
