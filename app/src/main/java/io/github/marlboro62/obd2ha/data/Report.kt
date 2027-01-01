package io.github.marlboro62.obd2ha.data

import java.net.URI
import java.net.URLEncoder

/**
 * Ticket GitHub préparé par l'appli : la page s'ouvre déjà remplie, et la personne l'envoie elle-même avec son compte.
 * Aucune clé GitHub dans l'appli : n'importe qui pourrait l'en extraire.
 */
object Report {
    const val NEW = "https://github.com/Marlboro62/obd2-home-assistant/issues/new"
    /** Sans compte connecté, GitHub recopie l'adresse dans celle de la page de connexion : dès 4 100 caractères environ, elle échoue (mesuré le 26/12/2026). */
    const val MAX_URL = 3500

    fun title(bug: Boolean, title: String) = (if (bug) "[bug] " else "[request] ") + title.trim().replace(Regex("\\s+"), " ").take(120)

    /** Le ticket est public : tout ce qui désigne la personne, sa voiture, sa maison ou son réseau est remplacé. */
    fun clean(text: String, c: Config): String {
        val names = buildList {
            (c.vehicles + c.parked.orEmpty()).forEachIndexed { i, v ->
                val car = if (c.vehicles.size > 1) "voiture ${i + 1}" else "voiture"
                add(v.name to car); add(v.haName to car); add(v.address to "adresse"); add(v.adapterName to "adaptateur"); add(v.radio to "adresse"); add(v.radioName to "autoradio")
            }
            add(c.driver to "conducteur"); add(c.sosName to "contact"); add(c.sosNumber to "numéro")
            add(c.url to "adresse"); host(c.url)?.let { add(it to "adresse") }
        }.filter { it.first.isNotBlank() }.sortedByDescending { it.first.length }
        var out = text
        for ((name, by) in names) {
            // Un nom court ne doit pas couper un mot qui le contient
            out = Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(name.trim()) + "(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE).replace(out) { "($by)" }
        }
        for ((rule, by) in RULES) out = rule.replace(out, by)
        return out.lines().joinToString("\n", transform = ::serial)
    }

    /** Certains calculateurs glissent le numéro de série de la voiture dans une réponse ordinaire. */
    private fun serial(line: String): String {
        val reply = line.substringAfter(" : ", "")
        val hex = reply.split(" | ").joinToString("") { it.trim().replace(FRAME, "") }.filter { it in '0'..'9' || it in 'A'..'F' }
        val found = (0..1).any { shift -> VIN.containsMatchIn(hex.drop(shift).chunked(2).filter { it.length == 2 }.joinToString("") { b -> b.toInt(16).toChar().let { if (it in ' '..'~') "$it" else "\u0000" } }) }
        return if (found) line.substringBefore(" : ") + " : (numéro masqué)" else line
    }

    /** Partie gauche commune à tous les tickets : de quoi reproduire, sans rien de personnel. */
    fun body(bug: Boolean, text: String, facts: List<String>, journal: List<String>, c: Config): String = buildString {
        append(clean(text.trim(), c)).append("\n\n---\n")
        facts.forEach { append("- ").append(it).append('\n') }
        if (bug && journal.isNotEmpty()) append("\n<details><summary>Journal</summary>\n\n```\n").append(journal.joinToString("\n") { clean(it, c) }.replace("```", "'''")).append("\n```\n</details>\n")
    }

    /** Adresse du ticket rempli. Trop long, le journal est réduit à ses dernières lignes, puis le texte est coupé ; renvoie aussi si tout y est. */
    fun link(bug: Boolean, title: String, text: String, facts: List<String>, journal: List<String>, c: Config): Pair<String, Boolean> {
        var kept = text.trim()
        fun url(lines: List<String>) = NEW + "?title=" + encode(clean(title(bug, title), c)) + "&body=" + encode(body(bug, kept, facts, lines, c))
        val short = journal.map { if (it.length > LINE) it.take(LINE) + "…" else it }
        while (kept.isNotEmpty() && url(emptyList()).length > MAX_URL) kept = kept.dropLast(kept.length / 10 + 1)
        var low = 0; var high = short.size
        while (low < high) { val n = (low + high + 1) / 2; if (url(short.takeLast(n)).length <= MAX_URL) low = n else high = n - 1 }
        return url(short.takeLast(low)) to (kept == text.trim() && (!bug || low == journal.size && short == journal))
    }

    private fun encode(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun host(url: String) = runCatching { URI(url.substringBefore('#')).host }.getOrNull()

    private const val LINE = 110
    private val FRAME = Regex("^[0-9A-F]:")
    private val VIN = Regex("[A-HJ-NPR-Z0-9]{17}")
    private val RULES = listOf(
        Regex("(?i)(?:https?|webdavs?|s3)://[^\\s)\"]+") to "(adresse)",
        Regex("(?i)(resolve host )\"(?![^\"]*(?:openstreetmap\\.\\w+|\\.gouv\\.fr|openfreemap\\.org)\")[^\"]*\"") to "$1(adresse)",
        Regex("(?i)[\\w.+-]+@[\\w-]+(?:\\.[\\w-]+)+") to "(adresse e-mail)",
        Regex("(?i)\\b(?:[0-9a-f]{2}[:-]){5}[0-9a-f]{2}\\b") to "(adresse Bluetooth)",
        Regex("(?<![\\d.])(?:\\d{1,3}\\.){3}\\d{1,3}(?![\\d.])(?::\\d+)?") to "(adresse IP)",
        Regex("(?i)(?<![0-9a-f:])(?:[0-9a-f]{1,4}:){3,}:?[0-9a-f:]*[0-9a-f]") to "(adresse IP)",
        Regex("(?<![\\d.])-?\\d{1,3}\\.\\d{4,}(?!\\d)") to "(position)",
        Regex("(?<!\\w)(?:\\+33|0)[1-9](?:[ .-]?\\d{2}){4}(?!\\w)") to "(numéro)",
    )
}
