package io.github.marlboro62.obd2ha.ui

import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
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
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

/** Couleurs du combiné : fond, fond clair, lumière, texte discret. */
class Tone(val label: String, val back: Color, val mid: Color, val main: Color, val light: Color)
val TONES = listOf(
    Tone("Bleu", Color(0xFF050D24), Color(0xFF0B2A6B), Color(0xFF3FA4FF), Color(0xFFBFE3FF)), Tone("Émeraude", Color(0xFF04160F), Color(0xFF0A4A34), Color(0xFF2BE0A0), Color(0xFFC6FFE8)),
    Tone("Violet", Color(0xFF10082A), Color(0xFF3A1C80), Color(0xFFA47BFF), Color(0xFFE5D9FF)), Tone("Ambre", Color(0xFF170B02), Color(0xFF5E3206), Color(0xFFFFA22E), Color(0xFFFFE6C2)),
)
fun tone(m: Mine) = TONES.getOrElse(m.tone) { TONES[0] }

internal fun toneScheme(t: Tone): ColorScheme {
    val soft = lerp(t.back, t.mid, 0.75f); val card = lerp(t.back, t.mid, 0.4f)
    return darkColorScheme(primary = t.main, secondary = t.light, onPrimary = t.back, primaryContainer = soft, onPrimaryContainer = t.light, secondaryContainer = soft, onSecondaryContainer = t.light, background = t.back, surface = t.back,
        onSurface = Color(0xFFF2F6FC), onBackground = Color(0xFFF2F6FC), onSurfaceVariant = t.light, surfaceContainer = card, surfaceContainerHighest = card, surfaceContainerHigh = card)
}

private val Stop = Color(0xFFFF6B70); private val Care = Color(0xFFFFB52E); private val Ink = Color(0xFF1C1206)

/** Place de chaque élément, dans l'unité de [w] et [h]. En largeur, la carte est entre les compteurs ; en hauteur, au-dessus. [foot] : hauteur gardée en bas. */
class ClusterPlan(val w: Float, val h: Float, foot: Float) {
    val wide = w > h * 1.2f
    val map: Rect; val left: Rect; val right: Rect
    /** Places des voyants, dans l'ordre. */
    val slots: List<Offset>
    init {
        if (wide) {
            val d = minOf(h - 8, w * 0.42f); val side = (w - d) / 2; val dial = minOf(side - 8, h - foot - 8).coerceAtLeast(1f); val y = (h - foot) / 2
            map = Rect(Offset(w / 2, h / 2), d / 2); left = Rect(Offset(side / 2, y), dial / 2); right = Rect(Offset(w - side / 2, y), dial / 2)
            val x = d * 0.485f; slots = listOf(Offset(w / 2 - x, 22f), Offset(w / 2 + x, 22f), Offset(w / 2 - x, h - 22), Offset(w / 2 + x, h - 22))
        } else {
            val room = (h - foot - 44).coerceAtLeast(2f); val d = minOf(w * 0.94f, room * 0.62f); val dial = minOf(w / 2 - 6, room - d - 6).coerceAtLeast(1f)
            val gap = ((room - d - dial) / 3).coerceAtLeast(0f); val row = gap + d + 24 + gap / 2; val y = h - foot - gap - dial / 2
            map = Rect(Offset(w / 2, gap + d / 2), d / 2); left = Rect(Offset(w / 4, y), dial / 2); right = Rect(Offset(w * 3 / 4, y), dial / 2)
            slots = (0..3).map { Offset(w * (2 * it + 1) / 8, row) }
        }
    }
}

/** Voyants dessinés dans un carré de 36, centrés sur zéro. */
private val SIGNS = mapOf(
    Sign.ENGINE to "M-13-3H-9V-8H-5L-2-11H7V-7H11L14-3V6H10L7 10H-4L-8 5H-9H-13ZM-17-5V7M-4-15H5",
    Sign.WATER to "M-3 2V-12A3 3 0 0 1 3-12V2A6 6 0 1 1-3 2ZM7-10H12M7-5H12M-14 13Q-10 9-7 13M7 13Q10 9 14 13",
    Sign.TYRE to "M-8 11Q-15-2-9-12M8 11Q15-2 9-12M-10 11H10M0-9V2M0 6V7",
    Sign.FUEL to "M-10 12V-10Q-10-12-8-12H2Q4-12 4-10V12ZM-13 12H7M-7-8H1V-2H-7ZM4 1H7Q9 1 9 4V7Q9 10 11 10T13 7V-4L9-9",
    Sign.DANGER to "M0-13L14 11H-14ZM0-5V3M0 7V8",
).mapValues { PathParser().parsePathString(it.value).toPath() }
private val BODY = PathParser().parsePathString("M-20 26V2Q-20-7-14-10L-10-24Q0-29 10-24L14-10Q20-7 20 2V26Q0 32-20 26Z").toPath()
private val GLASS = PathParser().parsePathString("M-11-10L-8-21Q0-24 8-21L11-10Q0-13-11-10Z").toPath()
private val TRUNK = PathParser().parsePathString("M-13-4Q0-8 13-4L10 5H-10Z").toPath()

private fun at(r: Float, degrees: Float): Offset { val a = Math.toRadians(degrees - 90.0); return Offset(125 + r * cos(a).toFloat(), 125 + r * sin(a).toFloat()) }
private fun turn(share: Float) = -128 + 256 * share

/** Petite jauge sous un compteur. */
class Under(val text: String, val share: Float, val alert: Color? = null)

private fun DrawScope.dial(m: TextMeasurer, t: Tone, r: Rect, share: Float, max: Double, step: Double, minor: Double, red: Double?, under: Under?, small: Boolean) = withTransform({ translate(r.left, r.top); scale(r.width / 250, r.width / 250, Offset.Zero) }) {
    val c = Offset(125f, 125f)
    fun arc(radius: Float, from: Float, to: Float, color: Color, pen: Float, cap: StrokeCap = StrokeCap.Butt) = drawArc(color, from - 90, to - from, false, Offset(125 - radius, 125 - radius), Size(2 * radius, 2 * radius), style = Stroke(pen, cap = cap))
    drawCircle(Brush.radialGradient(0.45f to t.back, 1f to t.mid, center = c, radius = 119f), 119f, c); drawCircle(t.main, 119f, c, style = Stroke(2f))
    arc(111f, -128f, 128f, t.main.copy(alpha = 0.3f), 6f)
    if (red != null) arc(111f, turn((red / max).toFloat().coerceIn(0f, 1f)), 128f, Stop, 6f)
    val a = turn(share)
    if (share > 0.002f) {
        arc(111f, -128f, a, t.light, 6f)
        val from = maxOf(-128f, a - 26); val glow = Path().apply { arcTo(Rect(c, 104f), from - 90, a - from, true); arcTo(Rect(c, 45f), a - 90, from - a, false); close() }
        drawPath(glow, Brush.radialGradient(0.3f to t.main.copy(alpha = 0f), 1f to t.main.copy(alpha = 0.95f), center = c, radius = 104f))
    }
    for (i in 0..floor(max / minor + 1e-6).toInt()) {
        val v = i * minor; val g = turn((v / max).toFloat()); val main = v / step % 1.0 < 1e-6; val color = if (red != null && v >= red) Stop else Color.White
        drawLine(color, at(105f, g), at(if (main) 93f else 99f, g), if (main) 3f else 1.3f)
        if (main) { val p = at(if (v >= 100) 68f else 75f, g); write(m, "${v.roundToInt()}", p.x, p.y, if (!small) 20f else if (v >= 100) 22f else 25f, Color.White, FontWeight.Medium) }
    }
    drawLine(Color.White, at(45f, a), at(104f, a), 4f, StrokeCap.Round)
    if (under != null) {
        arc(108f, 212f, 148f, t.main.copy(alpha = 0.3f), 9f, StrokeCap.Round)
        if (under.share > 0.01f) arc(108f, 212f, 212 - 64 * under.share, under.alert ?: t.light, 9f, StrokeCap.Round)
        write(m, under.text, 125f, 194f, if (small) 31f else 24f, under.alert ?: Color.White, FontWeight.SemiBold, 105f)
    }
}

/** Route en perspective ; [travel] : mètres parcourus. */
private fun DrawScope.road(t: Tone, travel: Float) {
    val round = Path().apply { addOval(Rect(Offset(125f, 125f), 122f)) }
    clipPath(round) {
        drawRect(Brush.verticalGradient(0f to t.back, 0.42f to t.mid, 0.43f to lerp(t.back, t.mid, 0.35f), 1f to lerp(t.back, t.mid, 0.8f), startY = 0f, endY = 250f), Offset.Zero, Size(250f, 250f))
        fun quad(a: Float, b: Float, near: Float, far: Float, color: Color) {
            // Profondeur : 0 tout près, 1 à l'horizon
            fun y(d: Float) = 106 + 154 * (1 - d) * (1 - d)
            fun x(s: Float, d: Float) = 125 + s * (4 + 112 * (1 - d) * (1 - d))
            drawPath(Path().apply { moveTo(x(a, near), y(near)); lineTo(x(b, near), y(near)); lineTo(x(b, far), y(far)); lineTo(x(a, far), y(far)); close() }, color)
        }
        // Droite une fois en perspective : un seul morceau, sans raccord visible
        quad(-1f, 1f, 0f, 1f, Color(0xFF10141C))
        for (s in listOf(-0.95f, 0.91f)) quad(s, s + 0.04f, 0f, 1f, t.main)
        val shift = travel / 60 % 0.2f
        for (i in -1 until 5) for (s in listOf(-0.35f, 0.31f)) { val near = (i * 0.2f + 0.2f - shift).coerceIn(0f, 1f); val far = (near + 0.09f).coerceAtMost(1f); if (near < 0.98f) quad(s, s + 0.04f, near, far, Color.White.copy(alpha = 0.85f)) }
    }
}

/** Le rond central, par-dessus la carte s'il y en a une. */
private fun DrawScope.heart(m: TextMeasurer, t: Tone, r: Rect, speed: String, unit: String, /** Une carte est dessous, même encore en chargement. */ under: Boolean, map: Boolean, travel: Float, warning: Warning?, note: String) = withTransform({ translate(r.left, r.top); scale(r.width / 250, r.width / 250, Offset.Zero) }) {
    val c = Offset(125f, 125f); val hue = warning?.let { if (it.red) Stop else Care }
    // La carte est carrée : ses coins prennent la couleur du fond
    if (under) drawPath(Path().apply { fillType = PathFillType.EvenOdd; addRect(Rect(-2f, -2f, 252f, 252f)); addOval(Rect(c, 122f)) }, t.back)
    if (!map) road(t, travel)
    drawCircle(Brush.verticalGradient(0.28f to t.back, 0.56f to t.back.copy(alpha = 0f), startY = 0f, endY = 250f), 122f, c)
    drawCircle(hue ?: t.main, 122f, c, style = Stroke(if (hue != null) 6f else 3f))
    withTransform({ translate(125f, 170f); scale(0.75f, 0.75f, Offset.Zero) }) {
        drawOval(Color.Black.copy(alpha = 0.45f), Offset(-25f, 23f), Size(50f, 12f)); drawPath(BODY, Color(0xFFF2F6FC)); drawPath(GLASS, Color(0xFF1B2A44)); drawPath(TRUNK, Color(0xFFCBD6E6))
        for (x in listOf(-19f, 8f)) drawRoundRect(Color(0xFFFF3B42), Offset(x, 9f), Size(11f, 5f), CornerRadius(2f))
    }
    write(m, speed, 125f, 52f, 62f, Color.White, FontWeight.SemiBold, 150f); write(m, unit, 125f, 91f, 15f, t.light, FontWeight.Medium)
    var pill = 121f
    val said = warning?.text ?: note
    if (said.isNotEmpty() && (warning != null || pill < 200)) {
        drawRoundRect(hue ?: t.back.copy(alpha = 0.86f), Offset(32f, pill - 14), Size(186f, 28f), CornerRadius(14f)); write(m, said, 125f, pill, 15f, if (hue != null) Ink else Color.White, FontWeight.SemiBold, 174f)
    }
    if (map) { drawRoundRect(t.back.copy(alpha = 0.7f), Offset(68f, 229f), Size(114f, 12f), CornerRadius(6f)); write(m, "© OpenMapTiles © OpenStreetMap", 125f, 235f, 7.2f, Color.White, FontWeight.Normal, 112f) }
}

private fun DrawScope.signs(all: List<Warning>, slots: List<Offset>, k: Float) = all.take(slots.size).forEachIndexed { i, w ->
    withTransform({ translate(slots[i].x * k, slots[i].y * k); scale(k * 1.05f, k * 1.05f, Offset.Zero) }) { drawPath(SIGNS.getValue(w.sign), if (w.red) Stop else Care, style = Stroke(2.4f, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
}

/** Aperçu du combiné, au format d'un téléphone couché. */
@Composable
fun ClusterPreview(speed: Gauge?, rpm: Gauge?) {
    val m = rememberTextMeasurer(); val t = tone(LocalMine.current)
    Canvas(Modifier.fillMaxWidth().aspectRatio(2.15f).clearAndSetSemantics { contentDescription = listOfNotNull(speed, rpm).joinToString { "${it.label} ${it.text} ${it.shownUnit}" } }) {
        val p = ClusterPlan(size.width, size.height, 0f)
        rpm?.let { dial(m, t, p.left, if (it.old) 0f else it.share, it.max / 1000, 1.0, 0.5, it.red?.div(1000), null, true) }
        speed?.let { dial(m, t, p.right, if (it.old) 0f else it.share, it.max, speedStep(it.unit, true), speedStep(it.unit, false), null, null, true) }
        heart(m, t, p.map, (speed ?: rpm)?.text ?: "—", (speed ?: rpm)?.shownUnit.orEmpty(), false, false, 0f, null, "")
    }
}

private fun speedStep(unit: String, small: Boolean) = if (unit == "mph") (if (small) 40.0 else 20.0) else if (small) 60.0 else 40.0

/** Marges de l'écran couché, égales à gauche et à droite : la caméra n'est que d'un côté et décalerait le combiné. */
@Composable
internal fun evenPadding(): PaddingValues {
    val p = WindowInsets.safeDrawing.asPaddingValues(); val ltr = androidx.compose.ui.unit.LayoutDirection.Ltr
    val side = maxOf(p.calculateLeftPadding(ltr), p.calculateRightPadding(ltr))
    return PaddingValues(side, p.calculateTopPadding(), side, p.calculateBottomPadding())
}

/** Combiné numérique en plein écran, pendant la lecture. */
@Composable
fun ClusterScreen(app: App, config: Config, status: Status, car: Vehicle?, goTo: (Int) -> Unit, measures: () -> Unit) {
    val context = LocalContext.current; val u = config.units; val m = rememberTextMeasurer(); val t = tone(LocalMine.current)
    val tick = ticker(true)
    val pids = remember(status.groups) { if (status.groups.isEmpty()) emptyList() else status.groups.flatMap { it.pids } + Reader.VOLTAGE }
    val board = remember(pids) { Board(pids) }
    fun value(p: Pid?, age: Long = 120_000) = p?.let { Live.readings.get(it) }?.takeIf { it.value.isFinite() && tick - it.at < age }?.value

    // Sans la vitesse de la voiture, celle du GPS
    val kmh = value(board.speed, 10_000)?.let { u.convert(it, board.speed!!.unit) } ?: Live.fix?.takeIf { tick - it.at < 10_000 }?.speedKmh?.let { u.convert(it, "km/h") }
    val speedUnit = kmh?.second ?: u.convert(0.0, "km/h").second
    fun range(p: Pid?) = p?.let { car?.dials?.get(Readings.id(it)) }
    val maxSpeed = range(board.speed)?.max?.let { u.convert(it, board.speed!!.unit).first } ?: if (speedUnit == "mph") 160.0 else 240.0
    val rpm = value(board.rpm, 10_000)
    var limit: Double? = null
    val maxRpm = range(board.rpm)?.max ?: limit?.let { kotlin.math.ceil(it / 1000) * 1000 } ?: 7000.0
    val redRpm = range(board.rpm)?.red ?: limit?.times(0.9)

    val guard = car?.guard ?: Bounds()
    val waterPid = remember(pids) { WarmWatch.coolant(pids) }; val fuelPid = remember(pids) { ClusterRules.fuel(pids) }
    val spare = remember(pids) { ClusterRules.oil(pids) to ClusterRules.battery(pids) }
    val lampPid = remember(pids) { ClusterRules.lamp(pids) }; val lowPid = remember(pids) { ClusterRules.lowFuel(pids) }
    val water = value(waterPid)
    // Le carburant bouge dans le réservoir : la moyenne de la dernière minute évite un voyant qui clignote dans les virages
    val fuel = value(fuelPid)?.let { now -> Live.readings.history(fuelPid!!).ifEmpty { listOf(now) }.average() }
    val warnings = ClusterRules.warnings(guard, water, value(lampPid), Live.lamp, Live.readings.get(TripComputer.FAULTS)?.value?.takeIf { it.isFinite() }?.toInt() ?: 0, status.danger, fuel, fuelPid?.unit.orEmpty(), value(lowPid) == 1.0)
    fun hue(s: Sign) = warnings.find { it.sign == s }?.let { if (it.red) Stop else Care }
    fun said(v: Double, unit: String) = u.convert(v, unit).let { (n, x) -> "${display(n, x)} $x" }
    fun volts() = value(spare.second)?.let { Under(said(it, "V"), ((it - 10) / 5).toFloat().coerceIn(0f, 1f)) }
    val under = when {
        water != null -> Under("${u.convert(water, "°C").first.roundToInt()} ${u.convert(water, "°C").second}", ((water - 40) / 90).toFloat().coerceIn(0f, 1f), hue(Sign.WATER))
        waterPid == null && value(spare.first) != null -> value(spare.first)!!.let { Under("Huile ${u.convert(it, "°C").first.roundToInt()} ${u.convert(it, "°C").second}", ((it - 40) / 110).toFloat().coerceIn(0f, 1f)) }
        else -> null
    }
    var tank: Double? = null
    val full = if (fuelPid?.unit == "L") tank ?: 70.0 else 100.0
    val gauge = if (fuel != null) Under("${display(if (fuelPid!!.unit == "%") Math.rint(fuel) else Math.rint(fuel * 10) / 10, fuelPid.unit)} ${fuelPid.unit}", (fuel / full).toFloat().coerceIn(0f, 1f), hue(Sign.FUEL)) else if (fuelPid == null) volts() else null

    val center = Center.of(config.center)
    var ready by remember { mutableStateOf(false) }; var broken by rememberSaveable { mutableIntStateOf(0) }
    val wantsMap = center != Center.ROAD && config.liveMap && config.gps && broken < 3
    val map = wantsMap && ready
    var travel by remember { mutableFloatStateOf(0f) }; val pace by rememberUpdatedState(kmh?.first?.toFloat() ?: 0f)
    if (!map && pace > 1) LaunchedEffect(Unit) { var last = 0L; while (true) withInfiniteAnimationFrameNanos { now -> if (last != 0L) travel += pace / 3.6f * (now - last) / 1e9f; last = now } }
    val note = listOf(status.adapter, status.car).firstOrNull { it.light != Light.OK && it.light != Light.OFF }?.text ?: if (status.car.light == Light.OK) "" else "Connexion…"

    var choosing by rememberSaveable { mutableStateOf(false) }
    if (choosing) AlertDialog({ choosing = false }, { TextButton({ choosing = false }) { Text("Fermer") } }, title = { Text("Au centre") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(10.dp)) { CenterSettings(config) { f -> app.store.update(f) } }
    })
    val canReport = config.gps && app.canReport
    BoxWithConstraints(Modifier.fillMaxSize().padding(4.dp)) {
        val wide = maxWidth > maxHeight * 1.2f
        val plan = ClusterPlan(maxWidth.value, maxHeight.value, if (wide) 58f else if (canReport) 116f else 58f)
        val place = Modifier.offset(plan.map.left.dp, plan.map.top.dp).size(plan.map.width.dp)
        if (wantsMap) key(broken, t) { ClusterMap(app, config, t, place, { ready = it }) { ready = false; broken++ } }
        val rev = smooth(((rpm ?: 0.0) / maxRpm).toFloat().coerceIn(0f, 1f)); val go = smooth(((kmh?.first ?: 0.0) / maxSpeed).toFloat().coerceIn(0f, 1f))
        val speech = listOfNotNull("Vitesse ${kmh?.first?.roundToInt() ?: "en attente"} $speedUnit", rpm?.let { "Régime ${it.roundToInt()} tr/min" }, under?.let { "Température ${it.text}" }, gauge?.let { "Carburant ${it.text}" }.takeIf { fuel != null }).joinToString()
        Canvas(Modifier.fillMaxSize().clearAndSetSemantics { contentDescription = speech }) {
            val k = size.width / plan.w; fun Rect.px() = Rect(left * k, top * k, right * k, bottom * k)
            dial(m, t, plan.left.px(), rev, maxRpm / 1000, 1.0, 0.5, redRpm?.div(1000), under, !wide)
            dial(m, t, plan.right.px(), go, maxSpeed, speedStep(speedUnit, !wide), speedStep(speedUnit, !wide) / if (wide) 4 else 3, null, gauge, !wide)
            heart(m, t, plan.map.px(), kmh?.first?.roundToInt()?.toString() ?: "—", speedUnit, wantsMap, map, travel, warnings.firstOrNull(), note)
            signs(warnings, plan.slots, k)
        }
        Box(Modifier.semantics { liveRegion = LiveRegionMode.Polite; contentDescription = warnings.joinToString { it.text } })
        Box(place.clip(CircleShape).clickable(onClickLabel = "Ouvrir la carte") { goTo(5) })

        @Composable fun Key(text: String, modifier: Modifier, colors: ButtonColors = ButtonDefaults.buttonColors(lerp(t.back, t.mid, 0.75f), Color.White), act: () -> Unit) =
            Button(act, modifier.height(50.dp), colors = colors, contentPadding = PaddingValues(horizontal = 6.dp)) { Text(text, maxLines = 1, softWrap = false, fontWeight = FontWeight.SemiBold) }
        val yellow = ButtonDefaults.buttonColors(Color(0xFFFFB300), Color.Black); val off = ButtonDefaults.buttonColors(Color(0xFFD92F3E), Color.White)
        if (wide) {
            val side = ((plan.w - plan.map.width) / 2 - 24).dp
            Row(Modifier.align(Alignment.BottomStart).width(side), Arrangement.spacedBy(6.dp)) { Key("Mesures", Modifier.weight(1f), act = measures); Key("Centre", Modifier.weight(1f)) { choosing = true } }
            Row(Modifier.align(Alignment.BottomEnd).width(side), Arrangement.spacedBy(6.dp)) { if (canReport) Key("Danger", Modifier.weight(1f), yellow) { app.reportDanger() }; Key("Arrêter", Modifier.weight(1f), off) { ObdService.stop(context) } }
        } else Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
            if (canReport) Key("Signaler un danger", Modifier.fillMaxWidth(), yellow) { app.reportDanger() }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Key("Mesures", Modifier.weight(1f), act = measures); Key("Centre", Modifier.weight(1f)) { choosing = true }; Key("Arrêter", Modifier.weight(1f), off) { ObdService.stop(context) } }
        }
        Box(Modifier.align(Alignment.BottomCenter).padding(bottom = if (wide) 58.dp else 118.dp)) { ReportNote(app) }
    }
}

/** Réglages > Thème : la couleur et le centre du combiné. */
@Composable
fun ClusterSettings(config: Config, save: ((Config) -> Config) -> Unit) {
    Section("Combiné numérique : la couleur")
    Choice(TONES.mapIndexed { i, t -> i to t.label }, config.mine.tone) { v -> save { it.copy(mine = it.mine.copy(tone = v)) } }
    Section("Au centre")
    CenterSettings(config, save)
    Hint("Il s'affiche pendant la lecture. « Mesures » montre toutes les autres valeurs. Les seuils des alertes se règlent dans la fiche de chaque voiture.")
}

/** Choix de la carte, ici et depuis le combiné. */
@Composable
private fun CenterSettings(config: Config, save: ((Config) -> Config) -> Unit) {
    val center = Center.of(config.center)
    Choice(Center.entries.map { it.id to it.label }, center.id) { v -> save { it.copy(center = v) } }
    Hint(center.hint)
    Locked("Flèches de Google Maps", "La prochaine flèche, la distance et la rue de ton itinéraire Google Maps, affichées sur la carte d'OBD2HA.")
    if (center == Center.ROAD) return
    if (!config.gps) Hint("La position est coupée dans Réglages : la route dessinée remplace la carte.")
    else if (!config.liveMap) { Hint(MAP_PRIVACY); Button({ save { it.copy(liveMap = true) } }) { Text("Afficher la carte") } }
}

/** Fiche de la voiture : seuils des voyants du combiné. */
@Composable
fun GuardSection(v: Vehicle, units: Units, save: (Vehicle) -> Unit) {
    val g = v.guard; fun put(n: Bounds) = save(v.copy(guard = n))
    Section("Alertes du combiné numérique")
    Hint("Une case vide garde le seuil habituel.")
    LimitField("Réserve de carburant", g.percent, "%", units, 1.0..60.0, Bounds.PERCENT) { put(g.copy(percent = it)) }
    LimitField("Température d'eau maximale", g.water, "°C", units, 80.0..140.0, Bounds.WATER) { put(g.copy(water = it)) }
}

@Composable
private fun LimitField(label: String, value: Double?, unit: String, u: Units, range: ClosedFloatingPointRange<Double>, usual: Double? = null, save: (Double?) -> Unit) {
    val shownUnit = u.convert(0.0, unit).second
    fun shown(v: Double) = String.format(Locale.FRANCE, "%.2f", u.convert(v, unit).first).trimEnd('0').trimEnd(',')
    var text by rememberSaveable { mutableStateOf(value?.let(::shown).orEmpty()) }
    fun parse(s: String) = s.trim().replace(',', '.').toDoubleOrNull()?.let { u.back(it, unit) }?.takeIf { it in range }
    OutlinedTextField(text, { s -> text = s.take(7); if (text.isBlank()) save(null) else parse(text)?.let(save) }, Modifier.fillMaxWidth(), label = { Text(label) }, suffix = { Text(shownUnit) },
        placeholder = usual?.let { { Text(shown(it)) } }, singleLine = true, isError = text.isNotBlank() && parse(text) == null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
}
