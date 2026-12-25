package io.github.marlboro62.obd2ha.core

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.tan

/** Un trajet enregistré, relu pour être affiché. */
class TripFile(val times: List<Long>, val places: List<Pair<Double, Double>?>, val columns: List<Column>) {
    class Column(val name: String, val unit: String, val values: List<Double>) {
        val known = values.filter { it.isFinite() }
    }

    val minutes get() = if (times.isEmpty()) 0L else (times.last() - times.first()) / 60_000
    val speed get() = columns.find { it.unit == "km/h" && "GPS" !in it.name }
    /** Distance suivie par le GPS, ou null sans position. */
    val km: Double? get() {
        val p = places.filterNotNull(); if (p.size < 2) return null
        return p.zipWithNext { a, b -> Fix(a.first, a.second, 0.0, null, null, null, 0).metersTo(Fix(b.first, b.second, 0.0, null, null, null, 0)) }.sum() / 1000
    }

    companion object {
        private const val POINTS = 1500

        /** Un long trajet est allégé : l'écran ne montre pas plus de points. */
        fun read(file: File): TripFile {
            val count = file.useLines { it.count() } - 1
            val step = maxOf(1, (count + POINTS - 1) / POINTS)
            val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
            val times = mutableListOf<Long>(); val places = mutableListOf<Pair<Double, Double>?>(); val rows = mutableListOf<List<String>>()
            var head = emptyList<String>()
            file.useLines { lines ->
                lines.forEachIndexed { i, l ->
                    if (i == 0) { head = TorqueCsv.rows(l).firstOrNull().orEmpty(); return@forEachIndexed }
                    if ((i - 1) % step != 0 && i != count) return@forEachIndexed
                    val c = l.split(','); val t = runCatching { format.parse(c[0])!!.time }.getOrNull() ?: return@forEachIndexed
                    val lat = c.getOrNull(1)?.toDoubleOrNull(); val lon = c.getOrNull(2)?.toDoubleOrNull()
                    times += t; places += if (lat != null && lon != null) lat to lon else null; rows += c
                }
            }
            val columns = head.drop(3).mapIndexed { i, h ->
                val m = Regex("^(.*) \\(([^()]*)\\)$").find(h)
                Column(m?.groupValues?.get(1) ?: h, m?.groupValues?.get(2).orEmpty(), rows.map { it.getOrNull(i + 3)?.toDoubleOrNull() ?: Double.NaN })
            }
            return TripFile(times, places, columns.filter { it.known.isNotEmpty() })
        }
    }
}

/** Projection des cartes en ligne : le monde fait 1 de côté. */
object Mercator {
    fun x(lon: Double) = (lon + 180) / 360
    fun y(lat: Double) = Math.toRadians(lat.coerceIn(-85.0, 85.0)).let { (1 - ln(tan(it) + 1 / cos(it)) / PI) / 2 }

    /** Zoom le plus fort où [places] tient dans [w] sur [h] carreaux. */
    fun zoom(places: List<Pair<Double, Double>>, w: Double, h: Double): Int {
        val dx = places.maxOf { x(it.second) } - places.minOf { x(it.second) }; val dy = places.maxOf { y(it.first) } - places.minOf { y(it.first) }
        return (17 downTo 3).firstOrNull { z -> dx * (1 shl z) <= w && dy * (1 shl z) <= h } ?: 3
    }
}

/** Fond de carte Plan IGN, gardé sur le téléphone après le premier affichage. */
class TileSource(private val dir: File, var url: String = "https://data.geopf.fr/wmts") {
    fun get(z: Int, x: Int, y: Int): ByteArray? {
        val n = 1 shl z; if (y !in 0 until n) return null
        val col = Math.floorMod(x, n); val f = File(dir, "$z-$col-$y.png")
        if (f.exists() && System.currentTimeMillis() - f.lastModified() < 30L * 86_400_000) return f.readBytes()
        val c = URL("$url?SERVICE=WMTS&REQUEST=GetTile&VERSION=1.0.0&LAYER=GEOGRAPHICALGRIDSYSTEMS.PLANIGNV2&STYLE=normal&FORMAT=image/png&TILEMATRIXSET=PM&TILEMATRIX=$z&TILEROW=$y&TILECOL=$col").openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 6_000; c.readTimeout = 8_000; c.setRequestProperty("User-Agent", "OBD2HA")
            if (c.responseCode == 404) return null // hors de France
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
            val out = java.io.ByteArrayOutputStream(); val b = ByteArray(8_192)
            c.inputStream.use { s -> while (true) { val r = s.read(b); if (r < 0) break; out.write(b, 0, r); if (out.size() > 1_000_000) throw IOException("Carte trop lourde") } }
            dir.mkdirs(); File(dir, f.name + ".part").let { it.writeBytes(out.toByteArray()); it.renameTo(f) }
            return out.toByteArray()
        } finally { c.disconnect() }
    }

    /** Retire les plus anciens carreaux au-delà d'environ 30 Mo. */
    fun trim() { dir.listFiles().orEmpty().sortedByDescending { it.lastModified() }.drop(500).forEach { it.delete() } }
}
