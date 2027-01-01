package io.github.marlboro62.obd2ha.core

import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Thèmes du dossier « themes » du dépôt public. Rien n'est demandé sans un appui, et rien n'est envoyé. */
class Gallery(private val get: (String) -> String = ::download) {
    class Entry(val name: String, val file: String, val by: String, val about: String)

    @Throws(IOException::class)
    fun list(): List<Entry> = read(get("index.json"))

    fun open(e: Entry): Skin.Opened = try { Skin.open(get(e.file)) } catch (x: IOException) { Skin.Opened(null, OFFLINE) }

    companion object {
        const val PAGE = "https://raw.githubusercontent.com/Marlboro62/obd2-home-assistant/main/themes/"
        const val OFFLINE = "Les thèmes ne peuvent pas être chargés. Vérifie la connexion, puis réessaie."
        private const val MAX = 200
        /** Un simple nom de fichier : jamais une autre adresse ni un autre dossier. */
        private val FILE = Regex("^[a-z0-9][a-z0-9-]{0,40}\\.json$")

        private fun text(o: JSONObject, key: String, max: Int) = o.optString(key).map { if (it.isISOControl() || it.category == CharCategory.FORMAT) ' ' else it }.joinToString("").trim().take(max)

        internal fun read(json: String): List<Entry> = try {
            val all = JSONObject(json.removePrefix("\uFEFF")).getJSONArray("themes")
            (0 until minOf(all.length(), MAX)).mapNotNull { all.optJSONObject(it) }.mapNotNull { o ->
                Entry(Skin.clean(o.optString("name")), o.optString("file"), text(o, "by", 40), text(o, "about", 200)).takeIf { it.name.isNotEmpty() && FILE.matches(it.file) && it.file != "index.json" }
            }.distinctBy { it.file }
        } catch (e: JSONException) { throw IOException("Liste illisible") } catch (e: StackOverflowError) { throw IOException("Liste illisible") }

        private fun download(file: String): String {
            val c = URL(PAGE + file).openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 8_000; c.readTimeout = 10_000; c.instanceFollowRedirects = false; c.setRequestProperty("User-Agent", "OBD2HA")
                if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
                val out = ByteArrayOutputStream(); val b = ByteArray(8_192)
                c.inputStream.use { s -> while (true) { val n = s.read(b); if (n < 0) break; out.write(b, 0, n); if (out.size() > Skin.MAX_BYTES) throw IOException("Réponse trop longue") } }
                return out.toString("UTF-8")
            } finally { c.disconnect() }
        }
    }
}
