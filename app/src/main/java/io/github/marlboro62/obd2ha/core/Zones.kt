package io.github.marlboro62.obd2ha.core

import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Portion de route à risque. La loi française interdit d'indiquer l'emplacement d'un radar : une zone ne garde
 * donc ni point, ni type, ni nombre, et son centre est décalé au hasard du lieu réel.
 */
class Zone internal constructor(val lat: Double, val lon: Double, val radius: Double, /** Voie rapide : ignorée depuis une petite route voisine. */ val fast: Boolean)

/** Zones de danger : liste officielle du ministère de l'Intérieur (data.gouv.fr, Licence Ouverte), complétée par OpenStreetMap (ODbL). */
class Zones(val list: List<Zone>, /** Jour de publication, AAAA-MM-JJ. */ val day: String, /** Lieux officiels, pour comparer seulement : ils ne sont jamais montrés. */ private val places: List<Pair<Double, Double>> = emptyList()) {
    /** [margin] évite de sortir et rentrer sans cesse au bord d'une zone. */
    fun around(f: Fix, margin: Double = 0.0) = list.filter { abs(it.lat - f.lat) < 0.06 && Fix(it.lat, it.lon, 0.0, null, null, null, 0).metersTo(f) <= it.radius + margin }

    /** Ajoute les lieux notés dans OpenStreetMap depuis la parution de la liste officielle, s'ils n'y sont pas déjà. */
    fun with(osm: String): Zones {
        val official = places.groupBy { cell(it.first) }
        return Zones(list + osm.lineSequence().mapNotNull { line ->
            val c = line.trim().split(';')
            val lat = c.getOrNull(1)?.toDoubleOrNull() ?: return@mapNotNull null; val lon = c.getOrNull(2)?.toDoubleOrNull() ?: return@mapNotNull null
            // Pas touché depuis : l'officiel l'aurait repris s'il existait encore
            if (c.size < 5 || c[3].take(10) < day) return@mapNotNull null
            val here = Fix(lat, lon, 0.0, null, null, null, 0)
            if ((-1..1).any { d -> official[cell(lat) + d].orEmpty().any { (a, b) -> abs(b - lon) < 0.02 && here.metersTo(here.copy(lat = a, lon = b)) < SAME } }) return@mapNotNull null
            val limit = c[4].toIntOrNull()
            zone("osm" + c[0], lat, lon, if (limit != null && limit >= 110) FAST else if (limit != null && limit <= 50) TOWN else ROAD)
        }, day, places)
    }

    companion object {
        private const val SAME = 400.0
        private fun cell(lat: Double) = kotlin.math.floor(lat * 100).toInt()

        /** Longueurs annoncées en ville, hors agglomération et sur voie rapide. */
        const val TOWN = 500.0; const val ROAD = 2_000.0; const val FAST = 4_000.0
        private const val SHIFT = 0.6

        fun parse(csv: String, day: String): Zones {
            val places = ArrayList<Pair<Double, Double>>()
            return Zones(csv.lineSequence().drop(1).mapNotNull { line ->
            val c = line.split(';').map { it.trim() }
            val lat = c.getOrNull(4)?.toDoubleOrNull() ?: return@mapNotNull null
            val lon = c.getOrNull(5)?.toDoubleOrNull() ?: return@mapNotNull null
            if (abs(lat) > 90 || abs(lon) > 180 || (lat == 0.0 && lon == 0.0)) return@mapNotNull null
            val limit = c[3].toIntOrNull()
            val length = when {
                limit != null && limit >= 110 -> FAST
                limit != null && limit <= 50 || limit == null && c[1] in setOf("ETFR", "ETU") -> TOWN
                else -> ROAD
            }
            places += lat to lon
            zone(c[0], lat, lon, length)
            }.toList(), day, places)
        }

        /** Décalage propre à chaque lieu, le même à chaque passage. Même décalée, la zone couvre toute [length] sur la route. */
        private fun zone(id: String, lat: Double, lon: Double, length: Double): Zone {
            val radius = length / 2 / sqrt(1 - SHIFT * SHIFT)
            val dice = Random(id.hashCode() * 31L + 7)
            val far = radius * SHIFT * sqrt(dice.nextDouble()); val angle = dice.nextDouble() * 2 * PI
            val north = far * cos(angle) / 111_195; val east = far * sin(angle) / (111_195 * cos(Math.toRadians(lat)))
            return Zone(lat + north, lon + east, radius, length == FAST)
        }
    }
}

/** Dit quand on entre dans une zone de danger. Les zones qui se touchent n'en font qu'une. */
class ZoneWatch {
    var inside = false; private set
    private var saidAt = Long.MIN_VALUE / 2

    /** Vrai une seule fois, à l'entrée, et au plus une fois par minute. */
    fun step(zones: Zones, f: Fix, now: Long): Boolean {
        val speed = f.speedKmh ?: 0.0
        val was = inside
        inside = if (was) zones.around(f, 100.0).isNotEmpty() else speed >= 5 && zones.around(f).any { !it.fast || speed >= 60 }
        if (!inside || was || now - saidAt < 60_000) return false
        saidAt = now
        return true
    }
}

/** Liste fournie avec l'appli, remplacée par la plus récente du ministère. Aucune position n'est envoyée. */
class ZoneSource(
    private val dir: File,
    private val bundled: () -> InputStream,
    private val dataset: String = "https://www.data.gouv.fr/api/1/datasets/liste-des-radars-fixes-en-france/",
    private val files: String = "https://static.data.gouv.fr/",
    private val recent: () -> InputStream = { "".byteInputStream() },
    private val overpass: String = "https://overpass-api.de/api/interpreter",
) {
    private val saved get() = File(dir, "zones.csv")
    private val checked get() = File(dir, "zones.date")
    @Volatile private var current: Zones? = null

    private val osm get() = File(dir, "zones_osm.csv")
    private val osmChecked get() = File(dir, "zones_osm.date")
    private var official: Zones? = null

    @Synchronized fun zones(): Zones = current ?: official().with(try { osm.readText() } catch (e: IOException) { text(recent()) }).also { current = it }

    private fun official(): Zones = official ?: (local() ?: Zones.parse(text(bundled()), BUNDLED)).also { official = it }

    /** Lieux ajoutés ou modifiés dans OpenStreetMap depuis la liste officielle, au plus une fois par semaine. */
    @Synchronized fun refreshRecent(now: Long): Boolean {
        val last = try { osmChecked.readText().toLong() } catch (e: IOException) { 0L } catch (e: NumberFormatException) { 0L }
        if (now - last in 0 until WEEK) return false
        val ask = "[out:csv(::id,::lat,::lon,::timestamp,\"maxspeed\";false;\";\")][timeout:40];area[\"ISO3166-1\"=\"FR\"][admin_level=2]->.f;" +
            "node[\"highway\"=\"speed_camera\"](area.f)(newer:\"${official().day}T00:00:00Z\");out meta;"
        val csv = get(overpass + "?data=" + java.net.URLEncoder.encode(ask, "UTF-8"), 2_000_000, 50_000)
        val lines = csv.lines().filter { it.isNotBlank() }
        // Un serveur débordé répond par une page d'erreur : elle ne remplace jamais une bonne liste
        if (lines.any { it.split(';').size != 5 }) throw IOException("Liste OpenStreetMap illisible")
        if (lines.isNotEmpty()) { val part = File(dir, "zones_osm.part"); part.writeText(csv); osm.delete(); if (!part.renameTo(osm)) throw IOException("Liste non enregistrée"); current = null }
        osmChecked.writeText(now.toString())
        return lines.isNotEmpty()
    }

    private fun local(): Zones? = try {
        val t = saved.readText(); val day = t.substringBefore('\n')
        if (day > BUNDLED) Zones.parse(t.substringAfter('\n'), day).takeIf { it.list.size >= ENOUGH } else null
    } catch (e: IOException) { null }

    /** Cherche une liste plus récente, au plus une fois par semaine. Renvoie true si elle a changé. */
    @Synchronized fun refresh(now: Long): Boolean {
        val last = try { checked.readText().toLong() } catch (e: IOException) { 0L } catch (e: NumberFormatException) { 0L }
        if (now - last in 0 until WEEK) return false
        val newest = newest(get(dataset, 1_000_000), files)
        var changed = false
        if (newest != null && newest.second > official().day) {
            val csv = get(newest.first, 3_000_000)
            val z = Zones.parse(csv, newest.second)
            // Un fichier vide ou d'un autre format ne remplace jamais une bonne liste
            if (z.list.size < ENOUGH) throw IOException("Liste des zones illisible")
            val part = File(dir, "zones.part"); part.writeText(newest.second + "\n" + csv)
            if (!part.renameTo(saved)) { saved.delete(); if (!part.renameTo(saved)) throw IOException("Liste des zones non enregistrée") }
            official = z; current = null; changed = true
        }
        checked.writeText(now.toString())
        return changed
    }

    private fun text(s: InputStream) = s.use { it.readBytes() }.toString(Charsets.ISO_8859_1)

    private fun get(url: String, max: Int, wait: Int = 15_000): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8_000; c.readTimeout = wait; c.setRequestProperty("User-Agent", "OBD2HA")
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
            val out = java.io.ByteArrayOutputStream(); val b = ByteArray(16_384)
            c.inputStream.use { s -> while (true) { val r = s.read(b); if (r < 0) break; out.write(b, 0, r); if (out.size() > max) throw IOException("Réponse trop longue") } }
            return out.toByteArray().toString(Charsets.ISO_8859_1)
        } finally { c.disconnect() }
    }

    companion object {
        const val BUNDLED = "2025-12-30"
        private const val ENOUGH = 1_000
        private const val WEEK = 7 * 86_400_000L

        /** Adresse et jour du fichier CSV le plus récent. Le ministère en ajoute un nouveau chaque année. */
        internal fun newest(json: String, files: String): Pair<String, String>? = try {
            val r = JSONObject(json).getJSONArray("resources")
            (0 until r.length()).map { r.getJSONObject(it) }
                .filter { it.optString("format").equals("csv", true) && it.optString("type") == "main" && it.optString("url").startsWith(files) }
                .map { it.getString("url") to it.optString("last_modified").take(10) }
                .filter { Regex("\\d{4}-\\d\\d-\\d\\d").matches(it.second) }.maxByOrNull { it.second }
        } catch (e: JSONException) { throw IOException("Réponse illisible") }
    }
}
