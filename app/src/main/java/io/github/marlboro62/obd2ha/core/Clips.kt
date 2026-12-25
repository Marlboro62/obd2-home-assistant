package io.github.marlboro62.obd2ha.core

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.exp
import kotlin.math.sqrt

/** Une séquence filmée. L'état tient dans les noms : rien à tenir à jour à côté. */
data class Clip(val file: File, val kept: Boolean, /** Destinations qui l'ont reçue. */ val sentTo: Set<Int> = emptySet()) {
    val sent: Boolean get() = sentTo.isNotEmpty()
    val bytes: Long get() = file.length()
}

/** Séquences de la dashcam, dans un dossier de l'appli. */
class Clips(val dir: File) {
    private fun mark(f: File, slot: Int) = File(dir, f.name + SENT + if (slot == 0) "" else "${slot + 1}")
    private fun marks(f: File) = SLOTS.filter { mark(f, it).exists() }.toSet()

    fun list(): List<Clip> = dir.listFiles().orEmpty().filter { it.name.endsWith(".mp4") }.sortedBy { it.name }.map { Clip(it, it.name.endsWith(KEPT), marks(it)) }

    /** Fichier en cours d'écriture, invisible jusqu'à [finish]. */
    fun begin(vehicle: String, now: Long): File {
        dir.mkdirs()
        val car = vehicle.replace(Regex("[^\\p{L}\\p{N}-]"), "-").take(50).ifEmpty { "trajet" }
        return File(dir, "${SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.US).format(Date(now))}_$car$PART")
    }

    fun finish(part: File, keep: Boolean): File? {
        val f = File(dir, part.name.removeSuffix(PART) + if (keep) KEPT else ".mp4")
        return f.takeIf { part.length() > 0 && part.renameTo(it) } ?: null.also { part.delete() }
    }

    /** Protège une séquence de l'effacement automatique, ou lève la protection. */
    fun keep(f: File, on: Boolean): File {
        val base = f.name.removeSuffix(KEPT).removeSuffix(".mp4"); val to = File(dir, base + if (on) KEPT else ".mp4")
        if (to == f || !f.exists()) return f
        val sent = marks(f)
        if (!f.renameTo(to)) return f
        for (s in sent) { mark(f, s).delete(); sent(to, s) }
        return to
    }

    /** La séquence a pu être protégée pendant l'envoi : elle est retrouvée sous son nouveau nom. */
    fun current(f: File): File? = f.takeIf { it.exists() } ?: listOf(KEPT, ".mp4").map { File(dir, f.name.removeSuffix(KEPT).removeSuffix(".mp4") + it) }.find { it.exists() }

    fun sent(f: File, slot: Int = 0) { mark(f, slot).createNewFile() }
    /** Tout est de nouveau à envoyer. */
    fun forget(slot: Int? = null) { list().forEach { c -> for (s in SLOTS) if (slot == null || s == slot) mark(c.file, s).delete() } }
    fun delete(f: File) { SLOTS.forEach { mark(f, it).delete() }; f.delete() }

    /** Restes d'un arrêt brutal : une vidéo non terminée est illisible. */
    fun clean() { dir.listFiles().orEmpty().filter { it.name.endsWith(PART) || SENT in it.name && !File(dir, it.name.substringBefore(SENT)).exists() }.forEach { it.delete() } }

    /** Fait de la place : d'abord ce qui est déjà envoyé, puis le plus ancien. Jamais les séquences protégées. */
    fun trim(max: Long, safe: (Clip) -> Boolean = { it.sent }) {
        val all = list(); var used = all.sumOf { it.bytes }
        for (c in all.filter { !it.kept }.sortedBy { !safe(it) }) { if (used <= max) return; used -= c.bytes; delete(c.file) }
    }

    private companion object { val SLOTS = 0..2; const val KEPT = "_gardee.mp4"; const val PART = ".part"; const val SENT = ".envoyee" }
}

/** Moments à garder : la séquence en cours, et sa voisine si le choc tombe près d'une coupure. */
class Guard(private val margin: Long = 15_000) {
    private val marks = mutableListOf<Long>()
    fun mark(at: Long) { marks += at }
    fun keeps(start: Long, end: Long) = marks.any { it in start - margin..end + margin }
}

/** Choc senti par le téléphone, gravité déduite. Un nid-de-poule est trop bref pour passer le filtre. */
class ShockWatch(private val limit: Double) {
    private val f = DoubleArray(3); private var at = 0L; private var quiet = Long.MIN_VALUE / 2

    fun step(x: Double, y: Double, z: Double, now: Long): Boolean {
        val dt = now - at; at = now
        val a = if (dt !in 0..500) 0.0 else 1 - exp(-dt / 50.0)
        for ((i, v) in doubleArrayOf(x, y, z).withIndex()) f[i] += a * (v - f[i])
        if (dt !in 0..500) f.fill(0.0)
        if (sqrt(f.sumOf { it * it }) < limit || now - quiet < 10_000) return false
        quiet = now; return true
    }
}

/** Freinage d'urgence, d'après la vitesse de la voiture : au moins 0,7 g pendant près d'une seconde. */
class BrakeWatch {
    private val past = ArrayDeque<Pair<Long, Double>>(); private var quiet = Long.MIN_VALUE / 2

    fun add(at: Long, kmh: Double): Boolean {
        if (past.isNotEmpty() && at <= past.last().first) return false
        past += at to kmh
        while (at - past.first().first > 1_600) past.removeFirst()
        val (t0, v0) = past.first(); val s = (at - t0) / 1000.0
        // Au-delà de 15 m/s², c'est une mesure fausse : un vrai choc est senti par le téléphone
        if (s < 0.7 || v0 - kmh < 25 || (v0 - kmh) / 3.6 / s !in 7.0..15.0 || at - quiet < 10_000) return false
        quiet = at; return true
    }
}

/** Batterie du téléphone trop faible pour filmer. Deux seuils pour ne pas s'arrêter et repartir sans cesse. */
class BatteryWatch {
    private var low = false

    /** [percent] : charge, ou null si le téléphone ne la donne pas. Branché, filmer peut vider plus vite que le chargeur ne remplit. */
    fun step(percent: Int?, plugged: Boolean): Boolean {
        if (percent == null) return false
        low = if (low) percent < (if (plugged) 8 else 20) else percent <= (if (plugged) 5 else 15)
        return low
    }
}

/** Le trajet est fini quand le moteur, vu tourner, reste éteint. Un arrêt au feu avec « stop & start » ne suffit pas. */
class EngineWatch(private val after: Long = 120_000) {
    private var seen = false; private var last = 0L

    /** [rpm] : régime récent, ou null ; [kmh] : vitesse du GPS. */
    fun step(rpm: Double?, kmh: Double?, now: Long): Boolean {
        val runs = rpm != null && rpm > 300
        if (runs) seen = true
        if (runs || kmh != null && kmh > 10 || last == 0L) last = now
        return !seen || now - last < after
    }
}
