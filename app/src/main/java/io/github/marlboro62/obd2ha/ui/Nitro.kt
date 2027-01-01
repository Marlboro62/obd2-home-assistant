package io.github.marlboro62.obd2ha.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import io.github.marlboro62.obd2ha.App
import io.github.marlboro62.obd2ha.core.*
import io.github.marlboro62.obd2ha.data.Config
import io.github.marlboro62.obd2ha.service.Light
import io.github.marlboro62.obd2ha.service.Live
import io.github.marlboro62.obd2ha.service.ObdService
import io.github.marlboro62.obd2ha.service.Status
import java.util.Locale
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tan

/** Couleurs de « Nitro », pour les boutons et les pages autour. */
internal val NITRO = Tone("Nitro", Color(0xFF03102A), Color(0xFF0B4A7A), Color(0xFF3FE3CD), Color(0xFFBDF7EF))
private val Glow = Color(0xFF16C0C6); private val Rim = Color(0xFF14A9B4); private val Line = Color(0xFF8CF7EA)
private val Hot = Color(0xFFFF4A42); private val Care = Color(0xFFFFB52E)

/** Un cadran : sa mesure, son centre et son rayon. */
private class Spot(val id: String, val x: Float, val y: Float, val r: Float)

/** [spots] : du fond vers l'avant. [panels] : ce qui complète le contour lumineux, à [out] des cercles. [note] : place du message. */
private class NitroPlan(val w: Float, val h: Float, val out: Float, val note: Offset, val room: Float, val spots: List<Spot>, val panels: List<Rect>)
private const val FAR = 3000f
private val WIDE = NitroPlan(852f, 393f, 12f, Offset(312f, 347f), 150f,
    listOf(Spot("rpm", 480f, 143f, 118f), Spot("spd", 150f, 101f, 73f), Spot("map", 146f, 289f, 73f), Spot("bat", 280f, 196f, 80f), Spot("fuel", 694f, 112f, 73f), Spot("air", 694f, 284f, 73f), Spot("temp", 476f, 301f, 76f)),
    listOf(Rect(-FAR, 16f, 150f, FAR), Rect(480f, 13f, FAR, FAR), Rect(-FAR, 92f, 480f, 298f)))
private val TALL = NitroPlan(393f, 590f, 11f, Offset(196f, 569f), 330f,
    listOf(Spot("rpm", 235f, 162f, 147f), Spot("spd", 80f, 327f, 72f), Spot("temp", 240f, 350f, 79f), Spot("map", 67f, 484f, 60f), Spot("bat", 197f, 484f, 60f), Spot("fuel", 326f, 484f, 60f)),
    listOf(Rect(235f, 4f, FAR, FAR), Rect(-FAR, 244f, 80f, FAR), Rect(-FAR, 296f, FAR, FAR)))

/** Vitesse et régime seuls, au-dessus des mesures. */
private val DUO = NitroPlan(500f, 250f, 12f, Offset(250f, 125f), 100f, listOf(Spot("rpm", 325f, 125f, 106f), Spot("spd", 125f, 138f, 86f)), listOf(Rect(-FAR, 40f, 125f, FAR), Rect(325f, 7f, FAR, FAR), Rect(125f, 90f, 325f, 190f)))

/** Ce qu'un cadran montre. [share] : part de l'arc, null sans arc. [from] : départ de l'arc. */
private class Needle(val text: String, val unit: String = "", val share: Float? = null, val from: Float = 0f, val red: Float? = null)

// ---- Écriture large, tracée trait par trait : largeur de chaque signe, puis son dessin sur 18 de haut

private val SIGNS = mapOf(
    '0' to (13f to "M2 0H13V16L11 18H0V2Z"), '1' to (4f to "M3 0V18"), '2' to (13f to "M0 0H13V8L11 9H0V18H13"), '3' to (13f to "M0 0H13V18H0M3 9H13"), '4' to (13f to "M0 0V9.5H13M13 0V18"),
    '5' to (13f to "M13 0H0V8H13V18H0"), '6' to (13f to "M12 0H2L0 2V18H13V8.5H0"), '7' to (13f to "M0 0H13V3L7 18"), '8' to (13f to "M0 0H13V18H0ZM0 9H13"), '9' to (13f to "M13 9.5H0V0H13V16L11 18H1"),
    '.' to (1.5f to "M0 15.6V19.4"), '-' to (8f to "M0 9H8"), 'S' to (14f to "M14 0H0V9H14V18H0"), 'P' to (14f to "M0 19.5V0H14V11H0"), 'D' to (14f to "M0 0H11L14 3V15L11 18H0Z"), 'R' to (14f to "M0 19.5V0H14V10H0M8 10L14 19.5"),
    'M' to (17f to "M0 19.5V0H2L8.5 11L15 0H17V19.5"), 'B' to (14f to "M0 0H13V9H0M13 9H14V18H0V0"), 'A' to (15f to "M0 19.5V3L3 0H15V19.5M0 11H15"), 'T' to (14f to "M-1.5 0H15.5M7 0V19.5"), 'V' to (15f to "M0 -1.5L7.5 17L15 -1.5"),
    'C' to (14f to "M14 0H0V18H14"), 'E' to (13f to "M14 0H0V18H14M0 9H12"), 'F' to (13f to "M14 0H0V19.5M0 9H12"), 'U' to (14f to "M0 -1.5V18H14V-1.5"), 'L' to (12f to "M0 -1.5V18H13"), 'I' to (1f to "M0.5 -1.5V19.5"),
    'K' to (13f to "M0 -1.5V19.5M13 -1.5L1 9L13 19.5"), 'H' to (14f to "M0 -1.5V19.5M14 -1.5V19.5M0 9H14"), '/' to (9f to "M0 19.5L9 -1.5"), '%' to (15f to "M0 0H4V5H0ZM15 -1L0 19M11 13H15V18H11Z"), '°' to (5f to "M0 0H5V5H0Z"),
).mapValues { (_, s) -> s.first to PathParser().parsePathString(s.second).toPath() }

/** Texte centré sur [x], [y]. [pen] : épaisseur du trait pour 18 de haut ; [lean] : penchant en degrés ; [wide] : élargissement. */
private fun DrawScope.letters(text: String, x: Float, y: Float, height: Float, pen: Float, lean: Float, wide: Float, color: Color) {
    val all = Path(); var w = 0f
    for (c in text.replace(',', '.').replace('—', '-').uppercase()) { val (size, path) = SIGNS[c] ?: continue; all.addPath(path, Offset(w, 0f)); w += size + 6.2f }
    w -= 6.2f
    val k = height / 18; val slant = -tan(Math.toRadians(lean.toDouble())).toFloat() * k
    all.transform(Matrix().apply { values[Matrix.ScaleX] = k * wide; values[Matrix.ScaleY] = k; values[Matrix.SkewX] = slant; values[Matrix.TranslateX] = x - w / 2 * k * wide - 9 * slant; values[Matrix.TranslateY] = y - 9 * k })
    drawPath(all, color.copy(alpha = 0.22f), style = Stroke(pen * k * 2.1f, join = StrokeJoin.Round, cap = StrokeCap.Round)); drawPath(all, color, style = Stroke(pen * k, miter = 6f))
}

// ---- Décor

private const val START = 135f; private const val TURN = 280f
private val CHROME = listOf(0xFFF4F1EC, 0xFF8C817B, 0xFFD9D3CD, 0xFF5E5049, 0xFFB9B0A9, 0xFFFFFDFA, 0xFF7A6C65, 0xFFE8E3DE, 0xFF64564F, 0xFFCFC8C2, 0xFFFDFBF8, 0xFF8B7F78, 0xFFF1EDE8).map { Color(it) }

private fun circle(s: Spot, r: Float) = Path().apply { addOval(Rect(Offset(s.x, s.y), r)) }

/** Une seule ligne autour de tous les cadrans. */
private fun outline(p: NitroPlan): Path {
    var all = Path()
    for (one in p.spots.map { circle(it, it.r + p.out) } + p.panels.map { r -> Path().apply { addRect(r) } }) all = Path.combine(PathOperation.Union, all, one)
    return all
}

private fun DrawScope.scenery(p: NitroPlan, edge: Path, alerts: Map<String, Color>) {
    drawPath(edge, Color(0xFF073A5C))
    for ((pen, a) in listOf(26f to 0.07f, 19f to 0.12f, 13f to 0.22f)) drawPath(edge, Glow.copy(alpha = a), style = Stroke(pen))
    drawPath(edge, Rim, style = Stroke(6.6f)); drawPath(edge, Line, style = Stroke(1.9f))
    for (s in p.spots) {
        val c = Offset(s.x, s.y); val r = s.r; val alert = alerts[s.id]; val rim = alert ?: Rim
        for ((pen, a) in listOf(25f to 0.09f, 18f to 0.16f, 12f to 0.3f)) drawCircle((alert ?: Glow).copy(alpha = a), r, c, style = Stroke(pen))
        val deep = if (alert == null) listOf(Color(0xFF0D5D97), Color(0xFF083A7A), Color(0xFF05205A), Color(0xFF051646)) else List(4) { lerp(alert, Color(0xFF180205), 0.55f + 0.08f * it) }
        drawCircle(Brush.radialGradient(0f to deep[0], 0.45f to deep[1], 0.8f to deep[2], 1f to deep[3], center = Offset(s.x - 0.16f * r, s.y + 0.56f * r), radius = 1.7f * r), r, c)
        clipPath(circle(s, r - 3)) {
            val top = Offset(s.x + 0.05f * r, s.y - 0.72f * r); drawCircle(Brush.radialGradient(listOf((if (alert == null) Color(0xFF27B7D6) else alert).copy(alpha = 0.65f), Color.Transparent), top, 0.42f * r), 0.42f * r, top)
            val glass = Brush.linearGradient(listOf(Color(0x338FE3FF), Color(0x088FE3FF)), Offset(s.x - r, s.y - 0.1f * r), Offset(s.x + 0.4f * r, s.y + r))
            drawPath(Path().apply { moveTo(s.x - 0.95f * r, s.y - 0.1f * r); quadraticTo(s.x - 0.2f * r, s.y - 0.02f * r, s.x - 0.12f * r, s.y + 0.5f * r); lineTo(s.x - 0.5f * r, s.y + r); lineTo(s.x - r, s.y + r); close() }, glass)
            drawPath(Path().apply { moveTo(s.x + 0.16f * r, s.y + 0.28f * r); quadraticTo(s.x + 0.55f * r, s.y - 0.12f * r, s.x + 0.95f * r, s.y - 0.1f * r); lineTo(s.x + 0.95f * r, s.y + 0.45f * r); quadraticTo(s.x + 0.6f * r, s.y + 0.2f * r, s.x + 0.16f * r, s.y + 0.28f * r); close() }, glass)
        }
        drawCircle(rim, r, c, style = Stroke(5.5f)); drawCircle(if (alert == null) Line else lerp(alert, Color.White, 0.6f), r, c, style = Stroke(1.9f))
    }
}

private fun DrawScope.arc(s: Spot, radius: Float, from: Float, to: Float, pen: Float, brush: Brush) =
    drawArc(brush, START + TURN * from, TURN * (to - from), false, Offset(s.x - radius, s.y - radius), Size(2 * radius, 2 * radius), style = Stroke(pen))

private fun DrawScope.reading(s: Spot, n: Needle, share: Float, alert: Color?) {
    val big = s.id == "rpm"; val r = s.r; val pen = r * if (big) 0.15f else 0.13f; val mid = r * 0.83f - pen / 2 + 2
    n.red?.let { arc(s, mid, it, 1f, pen, SolidColor(Color(0xFFA31D5B))) }
    if (n.share != null) {
        // Un arc reste visible même à zéro
        val a = minOf(n.from, share); val b = maxOf(n.from, share).coerceAtLeast(a + 0.011f)
        arc(s, mid, a, b, pen + 1.6f, SolidColor(Color(0xFF1B1716)))
        arc(s, mid, a, b, pen, Brush.linearGradient(CHROME, Offset(s.x - r, s.y + 0.6f * r), Offset(s.x + 0.9f * r, s.y - 0.5f * r)))
        arc(s, mid + pen * 0.27f, a, b, pen * 0.2f, SolidColor(Color.White.copy(alpha = 0.72f))); arc(s, mid - pen * 0.33f, a, b, pen * 0.3f, SolidColor(Color(0x802C211D)))
    }
    val ink = if (alert == null) NITRO.main else lerp(alert, Color.White, 0.75f)
    val long = n.text.length > if (big) 4 else 3 // « 14.1 » et « 6050 » tiennent, pas « 10500 »
    letters(n.text, s.x + r * if (big) 0.055f else 0.03f, s.y - r * if (big) 0.02f else 0.1f, r * (if (big) 0.275f else 0.34f) * if (long && !('.' in n.text || ',' in n.text)) 0.8f else 1f, if (big) 3.1f else 3.3f, 14f, if (big) 1.02f else 1f, ink)
    if (n.unit.isNotEmpty()) letters(n.unit, s.x + 0.02f * r, s.y + 0.27f * r, 0.125f * r, 3.6f, 6f, 1.25f, ink)
    letters(s.id, s.x, s.y + r * if (big) 0.5f else 0.58f, r * if (big) 0.145f else 0.17f, 4.6f, 4f, 1.3f, ink)
}

/** Les cadrans, dans toute la place donnée. [foot] : hauteur gardée en bas, en dp. */
@Composable
private fun NitroDials(p: NitroPlan, needles: Map<String, Needle>, alerts: Map<String, Color>, note: String, noteColor: Color?, foot: Float, modifier: Modifier) {
    val m = rememberTextMeasurer()
    fun DrawScope.fit(draw: DrawScope.() -> Unit) { val room = size.height - foot.dp.toPx(); val k = minOf(size.width / p.w, room / p.h).coerceAtLeast(0.01f); val down = ((room - p.h * k) / 2).coerceAtLeast(0f); clipRect { withTransform({ translate((size.width - p.w * k) / 2, down); scale(k, k, Offset.Zero) }) { draw() } } }
    val edge = remember(p) { outline(p) }
    Box(modifier) {
        // Le décor ne change presque jamais : il n'est pas redessiné avec les valeurs
        Spacer(Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithCache { onDrawBehind { drawRect(Brush.linearGradient(listOf(Color(0xFF041A3A), Color(0xFF020A1C)))); fit { scenery(p, edge, alerts) } } })
        val shares = p.spots.map { s -> key(s.id) { needles[s.id]?.let { smooth(it.share ?: 0f) } ?: 0f } }
        Canvas(Modifier.fillMaxSize()) { fit {
            p.spots.forEachIndexed { i, s -> reading(s, needles[s.id] ?: Needle("-"), shares[i], alerts[s.id]) }
            if (note.isNotEmpty()) {
                val w = p.room; val h = 31f; val at = Offset(p.note.x - w / 2, p.note.y - h / 2); val round = androidx.compose.ui.geometry.CornerRadius(h / 2)
                drawRoundRect(if (noteColor == null) Color(0xFF05204A) else lerp(noteColor, Color(0xFF180205), 0.6f), at, Size(w, h), round); drawRoundRect(noteColor ?: Rim, at, Size(w, h), round, style = Stroke(1.5f))
                write(m, note, p.note.x, p.note.y, 16f, Color.White, FontWeight.SemiBold, w - 18)
            }
        } }
    }
}

/** Aperçu, au format d'un téléphone couché. [live] : vraies valeurs, donc sans les cadrans d'exemple. */
@Composable
fun NitroPreview(speed: Gauge?, rpm: Gauge?, live: Boolean) {
    val needles = mapOf("rpm" to Needle(rpm?.takeIf { !it.old }?.let { rounded(it.value) } ?: "-", "", rpm?.takeIf { !it.old }?.share, red = rpm?.red?.let { (it / rpm.max).toFloat().coerceIn(0f, 1f) }), "spd" to Needle(speed?.takeIf { !it.old }?.text ?: "-", speed?.unit.orEmpty(), speed?.takeIf { !it.old }?.share),
        "bat" to Needle("14.1", "V"), "map" to Needle("0.4", "bar", 0.6f, 0.5f), "temp" to Needle("90", "°C", 0.69f), "fuel" to Needle("62", "%", 0.62f), "air" to Needle("21", "°C", 0.41f))
    val p = if (live) DUO else WIDE
    NitroDials(p, needles, emptyMap(), "", null, 0f, Modifier.fillMaxWidth().aspectRatio(p.w / p.h).clearAndSetSemantics { contentDescription = listOfNotNull(speed, rpm).joinToString { "${it.label} ${it.text} ${it.shownUnit}" } })
}

private fun rounded(rpm: Double) = if (rpm.isFinite()) ((rpm / 10).roundToInt() * 10).toString() else "-"

/** « Nitro » en plein écran, pendant la lecture. */
@Composable
fun NitroScreen(app: App, config: Config, status: Status, car: Vehicle?, measures: () -> Unit) {
    val context = LocalContext.current; val u = config.units; val tick = ticker(true)
    val pids = remember(status.groups) { if (status.groups.isEmpty()) emptyList() else status.groups.flatMap { it.pids } + Reader.VOLTAGE }
    val board = remember(pids) { Board(pids) }
    fun value(p: Pid?, age: Long = 120_000) = p?.let { Live.readings.get(it) }?.takeIf { it.value.isFinite() && tick - it.at < age }?.value
    fun range(p: Pid?) = p?.let { car?.dials?.get(Readings.id(it)) }

    // Sans la vitesse de la voiture, celle du GPS
    val kmh = value(board.speed, 10_000)?.let { u.convert(it, board.speed!!.unit) } ?: Live.fix?.takeIf { tick - it.at < 10_000 }?.speedKmh?.let { u.convert(it, "km/h") }
    val speedUnit = kmh?.second ?: u.convert(0.0, "km/h").second
    val maxSpeed = range(board.speed)?.max?.let { u.convert(it, board.speed!!.unit).first } ?: if (speedUnit == "mph") 160.0 else 240.0
    val rpm = value(board.rpm, 10_000)
    var limit: Double? = null
    val maxRpm = range(board.rpm)?.max ?: limit?.let { kotlin.math.ceil(it / 1000) * 1000 } ?: 7000.0
    val redRpm = range(board.rpm)?.red ?: limit?.times(0.9)

    val guard = car?.guard ?: Bounds()
    val waterPid = remember(pids) { WarmWatch.coolant(pids) ?: ClusterRules.oil(pids) }; val fuelPid = remember(pids) { ClusterRules.fuel(pids) }; val batteryPid = remember(pids) { ClusterRules.battery(pids) }
    val lampPid = remember(pids) { ClusterRules.lamp(pids) }; val lowPid = remember(pids) { ClusterRules.lowFuel(pids) }
    val boostPid = remember(pids) { NitroRules.manifold(pids) }; val airPid = remember(pids) { NitroRules.air(pids) }; val outside = remember(pids) { pids.find { it.key == "k33" } }
    val water = value(waterPid); val volts = value(batteryPid); val air = value(airPid)
    // La moyenne de la dernière minute : le carburant bouge dans le réservoir
    val fuel = value(fuelPid)?.let { now -> Live.readings.history(fuelPid!!).ifEmpty { listOf(now) }.average() }
    val boost = value(boostPid)?.let { NitroRules.boost(it, boostPid!!.unit, value(outside)) }
    var tank: Double? = null
    val full = if (fuelPid?.unit == "L") tank ?: 70.0 else 100.0
    val warnings = ClusterRules.warnings(guard, water.takeIf { WarmWatch.coolant(pids) != null }, value(lampPid), Live.lamp, Live.readings.get(TripComputer.FAULTS)?.value?.takeIf { it.isFinite() }?.toInt() ?: 0, status.danger, fuel, fuelPid?.unit.orEmpty(), value(lowPid) == 1.0)
    fun hue(w: Warning) = if (w.red) Hot else Care
    val alerts = warnings.mapNotNull { w -> when (w.sign) { Sign.WATER -> "temp"; Sign.FUEL -> "fuel"; else -> null }?.let { it to hue(w) } }.toMap()

    fun needle(v: Double?, unit: String, lo: Double, hi: Double, decimals: Int = 0, from: Float = 0f) = if (v == null) Needle("-", u.convert(0.0, unit).second)
        else u.convert(v, unit).let { (n, x) -> Needle(String.format(Locale.US, "%.${decimals}f", n).let { if (it.trim('-', '0', '.').isEmpty()) it.removePrefix("-") else it }, x, ((v - lo) / (hi - lo)).toFloat().coerceIn(0f, 1f), from) }
    val needles = mapOf(
        "rpm" to Needle(rpm?.let(::rounded) ?: "-", "", rpm?.let { (it / maxRpm).toFloat().coerceIn(0f, 1f) }, red = redRpm?.let { (it / maxRpm).toFloat() }?.takeIf { it < 1 }),
        "spd" to Needle(kmh?.first?.roundToInt()?.toString() ?: "-", speedUnit, kmh?.let { (it.first / maxSpeed).toFloat().coerceIn(0f, 1f) }),
        "temp" to needle(water, "°C", 0.0, 130.0), "fuel" to needle(fuel, fuelPid?.unit ?: "%", 0.0, full), "air" to needle(air, "°C", -20.0, 80.0),
        "map" to needle(boost, "bar", -2.0, 2.0, 1, 0.5f), "bat" to (volts?.let { Needle(String.format(Locale.US, "%.1f", it), "V") } ?: Needle("-", "V")))
    val waiting = listOf(status.adapter, status.car).firstOrNull { it.light != Light.OK && it.light != Light.OFF }?.text ?: if (status.car.light == Light.OK) "" else "Connexion…"
    val first = warnings.firstOrNull()
    val speech = listOfNotNull("Vitesse ${kmh?.first?.roundToInt() ?: "en attente"} $speedUnit", rpm?.let { "Régime ${it.roundToInt()} tr/min" }, water?.let { "Température ${needles.getValue("temp").text} ${needles.getValue("temp").unit}" },
        fuel?.let { "Carburant ${needles.getValue("fuel").text} ${needles.getValue("fuel").unit}" }, volts?.let { "Batterie ${needles.getValue("bat").text} V" }).joinToString()

    val canReport = config.gps && app.canReport
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth > maxHeight * 1.2f
        NitroDials(if (wide) WIDE else TALL, needles, alerts, first?.text ?: waiting, first?.let(::hue), if (wide || !canReport) 60f else 118f, Modifier.fillMaxSize().clearAndSetSemantics { contentDescription = speech })
        Box(Modifier.semantics { liveRegion = LiveRegionMode.Polite; contentDescription = warnings.joinToString { it.text } })

        @Composable fun Key(text: String, modifier: Modifier, colors: ButtonColors = ButtonDefaults.buttonColors(NITRO.mid, Color.White), act: () -> Unit) =
            Button(act, modifier.height(50.dp), colors = colors, contentPadding = PaddingValues(horizontal = 6.dp)) { Text(text, maxLines = 1, softWrap = false, fontWeight = FontWeight.SemiBold) }
        val yellow = ButtonDefaults.buttonColors(Color(0xFFFFB300), Color.Black); val off = ButtonDefaults.buttonColors(Color(0xFFD92F3E), Color.White)
        Column(Modifier.align(Alignment.BottomCenter).widthIn(max = 640.dp).fillMaxWidth().padding(4.dp), Arrangement.spacedBy(8.dp)) {
            if (canReport && !wide) Key("Signaler un danger", Modifier.fillMaxWidth(), yellow) { app.reportDanger() }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Key("Mesures", Modifier.weight(1f), act = measures); if (canReport && wide) Key("Danger", Modifier.weight(1f), yellow) { app.reportDanger() }; Key("Arrêter", Modifier.weight(1f), off) { ObdService.stop(context) }
            }
        }
        Box(Modifier.align(Alignment.BottomCenter).padding(bottom = if (wide) 60.dp else 120.dp)) { ReportNote(app) }
    }
}
