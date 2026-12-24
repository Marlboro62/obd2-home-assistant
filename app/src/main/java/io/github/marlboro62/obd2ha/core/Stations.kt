package io.github.marlboro62.obd2ha.core

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

data class Price(val euros: Double, /** Jour du relevé, AAAA-MM-JJ. */ val day: String)
data class Station(val id: String, val name: String, val address: String, val km: Double, val prices: Map<Fuel, Price>)

/** Prix officiels des carburants en France : données ouvertes du ministère, et nom de la station sur prix-carburants.gouv.fr. */
class Stations(
    private val data: String = "https://data.economie.gouv.fr/api/explore/v2.1/catalog/datasets/prix-des-carburants-en-france-flux-instantane-v2/records",
    private val site: String = "https://www.prix-carburants.gouv.fr/map/recuperer_infos_pdv/",
) {
    /** Stations les plus proches qui vendent au moins un des carburants demandés. */
    fun near(lat: Double, lon: Double, fuels: Set<Fuel>): List<Station> = parse(get(query(lat, lon, fuels)), lat, lon, fuels)

    /** Le service des prix ne donne que l'adresse : le nom vient de la fiche publique de la station, ou rien. */
    fun name(id: String): String? = if (!id.all { it.isDigit() }) null else try { nameIn(get(site + id)) } catch (e: IOException) { null }

    internal fun query(lat: Double, lon: Double, fuels: Set<Fuel>): String {
        // Position arrondie à une centaine de mètres : c'est assez pour trouver une station
        val point = String.format(Locale.US, "geom'POINT(%.3f %.3f)'", lon, lat)
        fun e(s: String) = URLEncoder.encode(s, "UTF-8")
        val sold = fuels.joinToString(" or ") { "${it.code}_prix is not null" }
        val fields = listOf("id", "adresse", "ville", "geom") + fuels.flatMap { listOf("${it.code}_prix", "${it.code}_maj") }
        return data + "?select=" + e(fields.joinToString(",")) + "&where=" + e("within_distance(geom, $point, 20km) and ($sold)") +
            "&order_by=" + e("distance(geom, $point)") + "&limit=10"
    }

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8_000; c.readTimeout = 10_000
            c.setRequestProperty("User-Agent", "OBD2HA"); c.setRequestProperty("X-Requested-With", "XMLHttpRequest")
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
            return c.inputStream.use { s -> val b = ByteArray(500_000); var n = 0; while (n < b.size) { val r = s.read(b, n, b.size - n); if (r < 0) break; n += r }; String(b, 0, n) }
        } finally { c.disconnect() }
    }

    companion object {
        internal fun parse(text: String, lat: Double, lon: Double, fuels: Set<Fuel>): List<Station> = try {
            val rows = JSONObject(text).getJSONArray("results")
            (0 until rows.length()).map { rows.getJSONObject(it) }.mapNotNull { o ->
                val g = o.optJSONObject("geom") ?: return@mapNotNull null
                val prices = fuels.mapNotNull { f ->
                    o.optDouble("${f.code}_prix").takeIf { it > 0.1 && it < 10 }?.let { f to Price(it, o.optString("${f.code}_maj").take(10)) }
                }.toMap()
                val here = Fix(lat, lon, 0.0, null, null, null, 0)
                Station(o.get("id").toString(), "", listOf(o.optString("adresse"), o.optString("ville")).filter { it.isNotBlank() && it != "null" }.joinToString(", "),
                    here.metersTo(here.copy(lat = g.getDouble("lat"), lon = g.getDouble("lon"))) / 1000, prices).takeIf { prices.isNotEmpty() }
            }.sortedBy { it.km }
        } catch (e: org.json.JSONException) { throw IOException("Réponse illisible") }

        internal fun nameIn(html: String): String? {
            fun tag(t: String) = Regex("<$t[^>]*>([^<]{1,80})</$t>").find(html)?.groupValues?.get(1)?.trim()
                ?.replace("&#039;", "'")?.replace("&quot;", "\"")?.replace("&amp;", "&")?.takeIf { it.isNotEmpty() }
            val name = tag("h3"); val brand = tag("strong")
            return if (name == null) brand else if (brand == null || brand.lowercase() in name.lowercase()) name else "$name ($brand)"
        }
    }
}
