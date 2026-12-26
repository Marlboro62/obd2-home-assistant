package io.github.marlboro62.obd2ha.core

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.time.OffsetDateTime
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos

enum class HazardKind(val label: String) {
    ACCIDENT("Accident"), OBSTACLE("Obstacle sur la route"), CLOSED("Route fermée"), WEATHER("Route dangereuse"), WORKS("Travaux"), REPORTED("Danger signalé"),
}

/** Danger en cours, à un ou deux points de la route. [heading] : sens de circulation concerné, null pour les deux. */
data class Hazard(val id: String, val kind: HazardKind, val points: List<Pair<Double, Double>>, val until: Long, val heading: Double? = null)

/** Danger droit devant, et sa distance en mètres. */
data class Ahead(val hazard: Hazard, val meters: Int) {
    val distance: String get() = if (meters >= 1_000) "${(meters + 50) / 1_000},${(meters + 50) % 1_000 / 100} km".replace(",0", "") else "${(meters / 50).coerceAtLeast(1) * 50} m"
}

/** Choisit le danger le plus proche devant la voiture. Chacun n'est annoncé qu'une fois par trajet. */
class HazardWatch {
    private val said = HashSet<String>()
    var ahead: Ahead? = null; private set

    /** Vrai quand il faut l'annoncer. */
    fun step(all: List<Hazard>, f: Fix, now: Long): Boolean {
        val speed = f.speedKmh ?: 0.0
        // À l'arrêt, le GPS ne donne plus de cap fiable : rien ne change
        if (speed < 5 || f.bearing == null) { ahead = ahead?.takeIf { a -> a.hazard.until > now && all.any { it.id == a.hazard.id } }; return false }
        val reach = if (speed >= 80) 2_000.0 else if (speed >= 50) 1_200.0 else 600.0
        ahead = all.filter { it.until > now && (it.heading == null || angle(it.heading, f.bearing) <= 90) }
            .mapNotNull { h -> h.points.mapNotNull { meters(f, it, reach) }.minOrNull()?.let { Ahead(h, it.toInt()) } }.minByOrNull { it.meters }
        return ahead?.let { said.add(it.hazard.id) } == true
    }

    private fun meters(f: Fix, p: Pair<Double, Double>, reach: Double): Double? {
        if (abs(p.first - f.lat) > 0.03) return null
        val d = f.metersTo(f.copy(lat = p.first, lon = p.second))
        if (d > reach) return null
        val north = p.first - f.lat; val east = (p.second - f.lon) * cos(Math.toRadians(f.lat))
        // Tout près, le cap vers le danger tourne vite ; plus loin, la route fait des virages
        return d.takeIf { angle(Math.toDegrees(atan2(east, north)), f.bearing!!) <= 50 }
    }

    private fun angle(a: Double, b: Double): Double { val d = abs(a - b) % 360; return if (d > 180) 360 - d else d }
}

/** Accidents, obstacles et travaux des routes nationales sans péage (Bison Futé, Licence Ouverte 2.0). Aucune position n'est envoyée. */
class EventSource(private val url: String = "https://tipi.bison-fute.gouv.fr/bison-fute-ouvert/publicationsDIR/Evenementiel-DIR/grt/RRN/content.xml") {
    @Volatile var events: List<Hazard> = emptyList(); private set
    private var tag = ""
    private var askedAt = 0L
    private var gotAt = 0L

    /** Relit le fichier au plus toutes les dix minutes, seulement s'il a changé. */
    @Synchronized fun refresh(now: Long) {
        if (now - askedAt in 0 until EVERY) return
        askedAt = now
        // Sans nouvelles depuis longtemps, mieux vaut se taire que d'annoncer du passé
        if (now - gotAt > 3 * 3_600_000) { events = emptyList(); tag = "" }
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8_000; c.readTimeout = 20_000; c.setRequestProperty("User-Agent", "OBD2HA")
            if (tag.isNotEmpty()) c.setRequestProperty("If-None-Match", tag)
            when (c.responseCode) {
                304 -> gotAt = now
                200 -> { events = c.inputStream.use { parse(it, now) }; tag = c.getHeaderField("ETag").orEmpty(); gotAt = now }
                else -> throw IOException("HTTP ${c.responseCode}")
            }
        } catch (e: IOException) {
            askedAt = now - EVERY + 60_000 // réseau coupé : nouvel essai dans une minute
            throw e
        } finally { c.disconnect() }
    }

    companion object {
        private const val EVERY = 600_000L
        private const val DAY = 86_400_000L
        private const val XSI = "http://www.w3.org/2001/XMLSchema-instance"
        private val KINDS = mapOf(
            "Accident" to HazardKind.ACCIDENT, "VehicleObstruction" to HazardKind.OBSTACLE, "GeneralObstruction" to HazardKind.OBSTACLE, "AnimalPresenceObstruction" to HazardKind.OBSTACLE,
            "EnvironmentalObstruction" to HazardKind.OBSTACLE, "InfrastructureDamageObstruction" to HazardKind.OBSTACLE, "WeatherRelatedRoadConditions" to HazardKind.WEATHER,
            "MaintenanceWorks" to HazardKind.WORKS, "ConstructionWorks" to HazardKind.WORKS, "RoadOrCarriagewayOrLaneManagement" to HazardKind.CLOSED,
        )
        private val HEADINGS = mapOf("northBound" to 0.0, "northEastBound" to 45.0, "eastBound" to 90.0, "southEastBound" to 135.0, "southBound" to 180.0, "southWestBound" to 225.0, "westBound" to 270.0, "northWestBound" to 315.0)

        /** Le fichier garde des événements finis, à venir ou jamais refermés : seuls ceux en cours sont repris. */
        fun parse(input: InputStream, now: Long): List<Hazard> = try {
            val found = LinkedHashMap<String, Hazard>()
            val x = Xml.newPullParser().apply { setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true); setInput(input, null) }
            var seen = false
            var kind: HazardKind? = null; var id = ""; var closed = false; var text = ""
            var start = 0L; var end = 0L; var version = 0L; var lat: Double? = null; var heading: Double? = null
            val points = ArrayList<Pair<Double, Double>>()
            while (true) when (x.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.TEXT -> text = x.text.trim()
                XmlPullParser.START_TAG -> {
                    text = ""
                    if (x.name == "situationRecord") {
                        seen = true
                        kind = KINDS[x.getAttributeValue(XSI, "type").orEmpty().substringAfter(':')]; id = x.getAttributeValue(null, "id").orEmpty()
                        closed = false; start = 0; end = 0; version = 0; lat = null; heading = null; points.clear()
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (kind != null) when (x.name) {
                        "overallStartTime" -> start = time(text)
                        "overallEndTime" -> end = time(text)
                        "situationRecordVersionTime" -> version = time(text)
                        "roadOrCarriagewayOrLaneManagementType" -> closed = text == "roadClosed"
                        "tpegDirection" -> heading = HEADINGS[text]
                        "latitude" -> lat = text.toDoubleOrNull()
                        "longitude" -> { val a = lat; val o = text.toDoubleOrNull(); if (a != null && o != null) points += a to o }
                        "situationRecord" -> {
                            // Sans fin annoncée : un accident est oublié après un jour, un chantier après un mois
                            val until = if (end > 0) end else version + if (kind == HazardKind.WORKS || kind == HazardKind.CLOSED) 30 * DAY else DAY
                            if (start <= now && until > now && points.isNotEmpty() && (kind != HazardKind.CLOSED || closed)) {
                                // Un même événement compte souvent plusieurs fiches : une seule annonce, la plus grave
                                val key = id.substringBeforeLast('-'); val old = found[key]
                                if (old == null || kind!! < old.kind) found[key] = Hazard(key, kind!!, points.toList(), until, heading)
                            }
                            kind = null
                        }
                    }
                    text = ""
                }
            }
            // Une page de panne ou de connexion Wi-Fi ne veut pas dire « rien sur la route »
            if (!seen) throw IOException("Réponse illisible")
            found.values.toList()
        } catch (e: XmlPullParserException) { throw IOException("Réponse illisible") }

        private fun time(t: String) = runCatching { OffsetDateTime.parse(t).toInstant().toEpochMilli() }.getOrDefault(0L)
    }
}

/** Dangers signalés par les téléphones de la maison, tels que Home Assistant les renvoie : id,lat,lon,secondes restantes;… */
fun reported(list: String, now: Long): List<Hazard> = list.split(';').mapNotNull { one ->
    val c = one.split(',')
    val lat = c.getOrNull(1)?.toDoubleOrNull() ?: return@mapNotNull null; val lon = c.getOrNull(2)?.toDoubleOrNull() ?: return@mapNotNull null
    val left = c.getOrNull(3)?.toLongOrNull() ?: return@mapNotNull null
    Hazard(c[0], HazardKind.REPORTED, listOf(lat to lon), now + left * 1_000)
}
