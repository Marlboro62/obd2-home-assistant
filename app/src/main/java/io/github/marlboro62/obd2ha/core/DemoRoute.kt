package io.github.marlboro62.obd2ha.core

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot

/** Trajet du mode démo : la boucle autour du lac d'Annecy (© contributeurs OpenStreetMap, ODbL). La vraie position n'est jamais lue. */
object DemoRoute {
    private class Leg(val from: Double, val length: Double, val a: Pair<Double, Double>, val b: Pair<Double, Double>, val bearing: Double)

    private const val LINE = "spcwGgald@jB[tA_JjDgC`AyBtLyN~F_K~J_T`AsEj@aIv@_BxAaAjICnNrEtLxAty@|AnTdDt^rD~NuDzAZj@aAzAm@fOsDc@iEkDfAaCM|Bz@B_@v@LVK@" +
        "w@xA_@b@hEjOqDnt@}SzEkCdFqEjAWf@aClRcYz`@_j@nCcCP}@rFyHdDiH`Gwj@j@aEp@yAMeBz@{HxFw`@?{BfPsxAz@oE|@aB{@cGs@k\\mDkJ_HiJNqAr" +
        "RkD~CwDjAi@bMeBrC`AjFpGzBfA|B?~NyFfL{@rIgGtT}D`q@}I|w@{ElC{Ahx@ja@dAxCp@zE@lCTRzCwBvAqDnMmIxAeBvG{ZL{Pj@cHr@eAd@yBdByBd@" +
        "eDcCyAu@qDoJuD{CaCeCm@gMSiJsDCa@zPwUcIyJeBcAmBOwIj@aWsFiLr@qEoC}ASg^bEwBnA_GlImFr@qKyF_H_G}GoCoBf@wGByBnA{D?qSlEmEQyK~Hc" +
        "KY{GlBaEhCiBpCqClBqCgAyC^_B`BoMhXgEdEgPtBaLpDoC~BqDvHmBvA{Gx@gSOgFr@iCpAuHdGsAlBuAzFsBdEWlHyCgI@}GaEnGaGuHkAKeQz^aFxHe@o" +
        "@iCwLkCbDqElByFvKwA~AqAFiBwAaIrBlAnE@nBk@zBsCjEO`F{@bEqC`BMzG}AbE@hDx@bCkDhDw@bBQvGu@`DqAtBuEvCc]n^m`@xSyQpDaYbKWMyH~H_H" +
        "fBwTnTeCt@q@UOd@kCl@mGfEiIfL{BtGsLlGq\\hc@eCzA_HzA_E`C{MfEaGvFqB~Mf@z@hGjx@OhG{AnJBzDtWx{Ar@VjNuH"

    private val legs: List<Leg> by lazy {
        var done = 0.0
        decode(LINE).zipWithNext().mapNotNull { (a, b) ->
            val north = (b.first - a.first) * 111_320; val east = (b.second - a.second) * 111_320 * cos(Math.toRadians(a.first))
            val length = hypot(north, east)
            if (length == 0.0) null else Leg(done, length, a, b, (Math.toDegrees(atan2(east, north)) + 360) % 360).also { done += length }
        }
    }

    /** Position après [s] secondes, à la vitesse que donne [DemoAdapter]. */
    fun at(s: Double, now: Long): Fix {
        val total = legs.last().let { it.from + it.length }
        val d = (60 * s + 270 * (1 - cos(s / 9))) / 3.6 % total
        val leg = legs.last { it.from <= d }; val part = (d - leg.from) / leg.length
        return Fix(leg.a.first + (leg.b.first - leg.a.first) * part, leg.a.second + (leg.b.second - leg.a.second) * part, 5.0, 450.0, 60 + 30 * kotlin.math.sin(s / 9), leg.bearing, now)
    }

    /** Format « polyline ». */
    private fun decode(text: String): List<Pair<Double, Double>> {
        var i = 0; var lat = 0; var lon = 0; val out = mutableListOf<Pair<Double, Double>>()
        fun next(): Int { var shift = 0; var v = 0; do { val c = text[i++].code - 63; v = v or ((c and 31) shl shift); shift += 5 } while (c >= 32); return if (v and 1 == 1) (v shr 1).inv() else v shr 1 }
        while (i < text.length) { lat += next(); lon += next(); out += lat / 1e5 to lon / 1e5 }
        return out
    }
}
