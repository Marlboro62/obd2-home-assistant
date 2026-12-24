package io.github.marlboro62.obd2ha.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.math.cos
import kotlin.math.hypot

/** Route suivie et sa vitesse maximale. */
data class Road(
    val limit: Int,
    val name: String = "",
    /** Aucun panneau connu : règle générale du Code de la route. */
    val estimated: Boolean = false,
    val france: Boolean = false,
)

/** Excès en cours, vitesse GPS en km/h. */
data class Speeding(val speed: Int, val limit: Int, val france: Boolean) {
    /** Barème de service-public.gouv.fr, vérifié le 29 décembre 2025. */
    val penalty: String get() {
        val over = speed - limit
        val fine = if (limit <= 50 || over >= 20) "135 €" else "68 €"
        return when {
            !france || over <= 0 -> ""
            over < 5 -> "Amende de $fine"
            over < 20 -> "Amende de $fine et 1 point"
            over < 30 -> "Amende de $fine et 2 points"
            over < 40 -> "Amende de $fine, 3 points, suspension possible"
            over < 50 -> "Amende de $fine, 4 points, suspension possible"
            else -> "Délit : 6 points, jusqu'à 3 mois de prison et 3 750 €"
        }
    }
}

/** Derniers points du trajet : ils disent quelle route est suivie, même près d'un pont ou d'une voie parallèle. */
class Trace {
    private val list = ArrayDeque<Fix>()
    val points: List<Fix> get() = list.toList()

    fun add(f: Fix) {
        if (f.accuracy > 30) return
        val last = list.lastOrNull()
        if (last != null) {
            val d = last.metersTo(f)
            if (f.at - last.at > 15_000 || d > 700) list.clear() else if (d < 15) return
        }
        list.addLast(f)
        while (list.size > 5) list.removeFirst()
    }

    fun clear() = list.clear()
}

/** Dit quand la limitation est dépassée. */
class SpeedWatch {
    var over = false; private set
    private var limit = 0
    private var since = NEVER
    private var saidAt = Long.MIN_VALUE / 2
    private var saidLimit = 0

    /** Vrai quand il faut prévenir. Un dépassement compte après [HOLD], le temps de ralentir au panneau et d'ignorer un sursaut du GPS. */
    fun step(speed: Double?, max: Int?, now: Long): Boolean {
        if (speed == null || max == null || speed < max + if (over && max == limit) 0.5 else MARGIN) { over = false; since = NEVER; return false }
        if (max != limit || since == NEVER) { limit = max; since = now; over = false }
        if (over || now - since < HOLD) return false
        over = true
        // Autour de la limite, on ne répète pas la même annonce
        if (max == saidLimit && now - saidAt < 30_000) return false
        saidAt = now; saidLimit = max
        return true
    }

    companion object { const val MARGIN = 3.0; const val HOLD = 2_000L; private const val NEVER = -1L }
}

/**
 * Limitation de la route suivie, d'après OpenStreetMap (service public Valhalla de l'association FOSSGIS).
 * Sans panneau connu, en France, l'IGN dit si la route est en ville.
 */
class LimitSource(
    private val match: String = "https://valhalla1.openstreetmap.de/trace_attributes",
    private val ign: String = "https://data.geopf.fr/wfs/ows",
) {
    /** Route du dernier point de [trace], ou null si elle ou sa limitation est inconnue. */
    fun find(trace: List<Fix>): Road? = try {
        val shape = JSONArray(trace.map { JSONObject().put("lat", round(it.lat)).put("lon", round(it.lon)) })
        val ask = JSONObject().put("costing", "auto").put("shape_match", "map_snap").put("units", "kilometers").put("shape", shape)
            .put("trace_options", JSONObject().put("search_radius", 30))
            .put("filters", JSONObject().put("action", "include").put("attributes", JSONArray(WANTED)))
        road(JSONObject(http(match, ask.toString())), trace.last())
    } catch (e: JSONException) { throw IOException("Réponse illisible") }

    private fun road(o: JSONObject, at: Fix): Road? {
        val edges = o.getJSONArray("edges"); val points = o.getJSONArray("matched_points")
        val p = points.optJSONObject(points.length() - 1) ?: return null
        // Loin de toute route connue : un parking, une voie trop récente
        if (p.optString("type") != "matched" || p.optDouble("distance_from_trace_point", 99.0) > 25) return null
        val e = edges.optJSONObject(p.optInt("edge_index", -1)) ?: return null
        val country = o.optJSONArray("admins")?.optJSONObject(e.optJSONObject("end_node")?.optInt("admin_index") ?: 0)?.optString("country_code")
        val france = country in FRANCE
        val name = e.optJSONArray("names")?.optString(0).orEmpty()
        val known = e.optInt("speed_limit")
        if (known in 5..140) return Road(known, name, false, france)
        if (!france) return null
        val use = e.optString("use"); val type = e.optString("road_class")
        val usual = when {
            use == "living_street" -> 20
            use != "road" && use != "turn_channel" && use != "cul_de_sac" -> null // bretelle, parking, chemin
            type == "motorway" -> 130
            type == "trunk" || type == "service_other" -> null // 80, 90 ou 110 : impossible à deviner
            else -> when (town(at)) { true -> 50; false -> 80; null -> null }
        } ?: return null
        return Road(usual, name, true, true)
    }

    /** La route la plus proche est-elle en zone bâtie ? */
    internal fun town(at: Fix): Boolean? {
        val k = cos(Math.toRadians(at.lat)) * 111_195; val dy = 40 / 111_195.0; val dx = 40 / k
        val box = String.format(Locale.US, "%.5f,%.5f,%.5f,%.5f,CRS:84", at.lon - dx, at.lat - dy, at.lon + dx, at.lat + dy)
        val o = JSONObject(http("$ign?SERVICE=WFS&VERSION=2.0.0&REQUEST=GetFeature&TYPENAMES=BDTOPO_V3:troncon_de_route&outputFormat=application/json&COUNT=30&SRSNAME=CRS:84&PROPERTYNAME=nature,urbain,geometrie&BBOX=$box", null))
        var best = 40.0; var town: Boolean? = null
        val list = o.getJSONArray("features")
        for (i in 0 until list.length()) {
            val f = list.getJSONObject(i); val p = f.getJSONObject("properties")
            if (p.isNull("urbain") || p.optString("nature") in PATHS) continue
            val c = f.getJSONObject("geometry").getJSONArray("coordinates")
            for (j in 1 until c.length()) {
                fun x(n: Int) = (c.getJSONArray(n).getDouble(0) - at.lon) * k
                fun y(n: Int) = (c.getJSONArray(n).getDouble(1) - at.lat) * 111_195
                val ax = x(j - 1); val ay = y(j - 1); val vx = x(j) - ax; val vy = y(j) - ay; val q = vx * vx + vy * vy
                val s = if (q == 0.0) 0.0 else (-(ax * vx + ay * vy) / q).coerceIn(0.0, 1.0)
                val d = hypot(ax + s * vx, ay + s * vy)
                if (d < best) { best = d; town = p.getBoolean("urbain") }
            }
        }
        return town
    }

    private fun round(v: Double) = Math.round(v * 1e5) / 1e5

    private fun http(url: String, body: String?): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 5_000; c.readTimeout = 6_000
            c.setRequestProperty("User-Agent", "OBD2HA"); c.setRequestProperty("X-Client-Id", "obd2ha")
            if (body != null) { c.doOutput = true; c.setRequestProperty("Content-Type", "application/json"); c.outputStream.use { it.write(body.toByteArray()) } }
            // 400 : aucune route près d'ici
            if (c.responseCode == 400) return """{"edges":[],"matched_points":[]}"""
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
            val out = java.io.ByteArrayOutputStream(); val b = ByteArray(8_192)
            c.inputStream.use { s -> while (true) { val r = s.read(b); if (r < 0) break; out.write(b, 0, r); if (out.size() > 1_000_000) throw IOException("Réponse trop longue") } }
            return out.toString("UTF-8")
        } finally { c.disconnect() }
    }

    companion object {
        private val WANTED = listOf("edge.speed_limit", "edge.names", "edge.road_class", "edge.use", "edge.end_node.admin_index", "node.admin_index", "admin.country_code", "matched.type", "matched.edge_index", "matched.distance_from_trace_point")
        private val FRANCE = setOf("FR", "GP", "MQ", "GF", "RE", "YT")
        private val PATHS = setOf("Sentier", "Chemin", "Escalier")
    }
}
