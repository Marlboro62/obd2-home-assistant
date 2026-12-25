package io.github.marlboro62.obd2ha.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.marlboro62.obd2ha.core.Kind
import java.util.Locale
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** Habillage de l'écran Direct. */
enum class Look(val id: String, val label: String, val hint: String) {
    COLORS("couleurs", "Couleurs", "Une couleur par famille de mesures"),
    DIALS("cadrans", "Cadrans", "Compteurs ronds à aiguille et jauges"),
    SPORT("sport", "Sport", "Grands chiffres et barre de régime"),
    PLAIN("sobre", "Sobre", "Sans couleur de fond, facile à lire");

    companion object { fun of(id: String) = entries.find { it.id == id } ?: COLORS }
}

/** Valeur déjà convertie dans l'unité affichée. [red] : début de la zone rouge, si elle est connue. */
class Gauge(val label: String, val value: Double, val unit: String, val max: Double, val old: Boolean = false, val red: Double? = null) {
    val share: Float get() = if (value.isFinite()) (value / max).toFloat().coerceIn(0f, 1f) else 0f
    val text: String get() = if (value.isFinite()) String.format(Locale.FRANCE, "%.0f", value) else "—"
    val shownUnit: String get() = if (unit == "rpm") "tr/min" else unit
    val hot: Boolean get() = red != null && value >= red
}

@Composable
private fun alert() = Kind.TEMP.colors().second

/** Vitesse et régime. */
@Composable
fun Hero(look: Look, accent: Int, speed: Gauge?, rpm: Gauge?) = when (look) {
    Look.COLORS -> Surface(Modifier.fillMaxWidth(), shape = CARD, color = Color.Transparent, contentColor = Color.White) {
        Column(Modifier.background(Brush.linearGradient(heroColors(accent))).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Numbers(speed, rpm, 72)
            rpm?.let { Bar(it, Color.White, Color.White.copy(alpha = 0.25f), Color(0xFFFFB4AB)) }
        }
    }
    Look.PLAIN -> Card(Modifier.fillMaxWidth(), shape = CARD, colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Numbers(speed, rpm, 72)
            rpm?.let { Bar(it, MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.primary.copy(alpha = 0.18f), alert()) }
        }
    }
    Look.DIALS -> Card(Modifier.fillMaxWidth(), shape = CARD, colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer)) {
        val list = listOfNotNull(speed, rpm)
        Row(Modifier.fillMaxWidth().padding(10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
            for (g in list) Dial(g, if (list.size > 1) Modifier.weight(1f) else Modifier.widthIn(max = 260.dp).fillMaxWidth())
        }
    }
    Look.SPORT -> Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(8.dp), colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            rpm?.let { Segments(it) }
            (speed ?: rpm)?.let { g ->
                Text(g.text, Modifier.alpha(if (g.old) 0.6f else 1f), color = MaterialTheme.colorScheme.primary, fontSize = 112.sp, lineHeight = 112.sp, fontWeight = FontWeight.Black)
                Text(g.shownUnit, style = MaterialTheme.typography.titleMedium)
            }
            if (speed != null) rpm?.let { Text("${it.text} ${it.shownUnit}", color = if (it.hot) alert() else Color.Unspecified, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold) }
        }
    }
}

@Composable
private fun Numbers(speed: Gauge?, rpm: Gauge?, size: Int) = Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
    @Composable fun Number(g: Gauge, big: Boolean, side: Alignment.Horizontal) = Column(horizontalAlignment = side) {
        Text(g.label, style = MaterialTheme.typography.bodyMedium)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(g.text, fontSize = if (big) size.sp else 32.sp, lineHeight = if (big) (size + 4).sp else 38.sp, fontWeight = FontWeight.Bold, modifier = Modifier.alpha(if (g.old) 0.6f else 1f))
            Text(" " + g.shownUnit, Modifier.padding(bottom = if (big) 12.dp else 5.dp), style = if (big) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium)
        }
    }
    speed?.let { Number(it, true, Alignment.Start) }
    rpm?.let { Number(it, speed == null, Alignment.End) }
}

@Composable
private fun Bar(g: Gauge, on: Color, off: Color, hot: Color) = Box(Modifier.fillMaxWidth().height(14.dp).clip(CircleShape).background(off)) {
    Box(Modifier.fillMaxWidth(if (g.old) 0f else g.share).fillMaxHeight().clip(CircleShape).background(if (g.hot) hot else on))
}

/** Barre de régime en segments, comme sur un tableau de bord de course. */
@Composable
private fun Segments(g: Gauge) {
    val on = MaterialTheme.colorScheme.primary; val off = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f); val red = alert()
    Canvas(Modifier.fillMaxWidth().height(34.dp)) {
        val n = 28; val gap = 3.dp.toPx(); val w = (size.width - gap * (n - 1)) / n
        for (i in 0 until n) {
            val at = (i + 1f) / n; val lit = !g.old && g.value.isFinite() && at <= g.share + 0.5f / n
            val hot = g.red != null && at * g.max > g.red
            val h = size.height * (0.45f + 0.55f * i / n)
            drawRect(if (lit) (if (hot) red else on) else if (hot) red.copy(alpha = 0.25f) else off, Offset(i * (w + gap), size.height - h), Size(w, h))
        }
    }
}

private const val START = 140f
private const val SWEEP = 260f

/** Compteur rond, gradué, avec aiguille. */
@Composable
private fun Dial(g: Gauge, modifier: Modifier) {
    val ink = MaterialTheme.colorScheme.onSurface; val main = MaterialTheme.colorScheme.primary; val red = alert()
    val ring = main.copy(alpha = 0.18f); val measurer = rememberTextMeasurer()
    val rpm = g.shownUnit == "tr/min"
    val step = if (rpm) 1000.0 else if (g.max > 150) 40.0 else 20.0
    Box(modifier.aspectRatio(1f), contentAlignment = Alignment.BottomCenter) {
        Canvas(Modifier.fillMaxSize()) {
            val pen = 8.dp.toPx(); val r = size.minDimension / 2 - pen / 2; val box = Size(2 * r, 2 * r); val corner = Offset(center.x - r, center.y - r)
            fun at(share: Float, d: Float): Offset { val a = Math.toRadians((START + SWEEP * share).toDouble()); return Offset(center.x + d * cos(a).toFloat(), center.y + d * sin(a).toFloat()) }
            drawArc(ring, START, SWEEP, false, corner, box, style = Stroke(pen, cap = StrokeCap.Round))
            g.red?.let { val from = (it / g.max).toFloat().coerceIn(0f, 1f); drawArc(red, START + SWEEP * from, SWEEP * (1 - from), false, corner, box, style = Stroke(pen)) }
            if (!g.old && g.share > 0) drawArc(if (g.hot) red else main, START, SWEEP * g.share, false, corner, box, style = Stroke(pen, cap = StrokeCap.Round))
            val n = (g.max / step).roundToInt()
            for (i in 0..n * 2) {
                val share = (i * step / 2 / g.max).toFloat(); if (share > 1.001f) break
                val big = i % 2 == 0
                drawLine(ink.copy(alpha = if (big) 0.9f else 0.4f), at(share, r - pen), at(share, r - pen - (if (big) 9 else 5).dp.toPx()), (if (big) 2 else 1).dp.toPx())
                if (big) {
                    val t = measurer.measure(if (rpm) "${i / 2}" else "${(i * step / 2).roundToInt()}", TextStyle(color = ink.copy(alpha = 0.8f), fontSize = 11.sp))
                    val c = at(share, r - pen - 19.dp.toPx()); drawText(t, topLeft = Offset(c.x - t.size.width / 2, c.y - t.size.height / 2))
                }
            }
            if (g.value.isFinite()) drawLine(red.copy(alpha = if (g.old) 0.4f else 1f), at(g.share, -10.dp.toPx()), at(g.share, r - pen - 12.dp.toPx()), 3.dp.toPx(), StrokeCap.Round)
            drawCircle(ink, 6.dp.toPx())
        }
        Column(Modifier.alpha(if (g.old) 0.6f else 1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(g.text, fontSize = 30.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold)
            Text(g.shownUnit, style = MaterialTheme.typography.labelMedium)
        }
    }
}

/** Étendue d'une jauge, quand elle a un sens pour cette mesure. */
fun span(name: String, unit: String): ClosedFloatingPointRange<Double>? {
    val n = io.github.marlboro62.obd2ha.core.Board.plain(name)
    val air = "air" in n || "ambiant" in n || "admission" in n || "exterieur" in n || "pneu" in n
    return when {
        unit == "%" && "correction" !in n -> 0.0..100.0
        unit == "°C" && ("refroidissement" in n || "huile" in n || "eau" in n) -> 40.0..130.0
        unit == "°C" && air -> -20.0..80.0
        unit == "V" && ("batterie" in n || "adaptateur" in n || "alternateur" in n) -> 11.0..15.0
        else -> null
    }
}

/** Une mesure. [share] : place dans la jauge, de 0 à 1, ou null sans jauge. */
@Composable
fun ValueTile(look: Look, name: String, kind: Kind, value: Double, unit: String, old: Boolean, past: List<Double>, share: Float?, open: () -> Unit) {
    val main = MaterialTheme.colorScheme.primary; val ink = MaterialTheme.colorScheme.onSurface
    val (back, front) = if (look == Look.COLORS) kind.colors() else MaterialTheme.colorScheme.surfaceContainer to ink
    val strong = when (look) { Look.COLORS -> front; Look.DIALS -> ink; else -> main }
    val trace = if (look == Look.COLORS) front else main
    Card(open, shape = if (look == Look.SPORT) RoundedCornerShape(8.dp) else CARD, colors = CardDefaults.cardColors(back, front)) {
        if (look == Look.SPORT) Box(Modifier.fillMaxWidth().height(4.dp).background(main))
        Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 12.dp).heightIn(min = 104.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Text(name, style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val number = @Composable {
                Row(Modifier.alpha(if (old) 0.55f else 1f), verticalAlignment = Alignment.Bottom) {
                    Text(display(value), color = strong, style = if (look == Look.SPORT) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.headlineMedium, fontWeight = if (look == Look.SPORT) FontWeight.Black else FontWeight.Bold)
                    if (unit.isNotEmpty()) Text(" $unit", Modifier.padding(bottom = 4.dp), style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (look == Look.DIALS && share != null) Box(Modifier.fillMaxWidth().height(74.dp), contentAlignment = Alignment.BottomCenter) {
                val ring = main.copy(alpha = 0.18f)
                Canvas(Modifier.fillMaxSize()) {
                    val pen = 8.dp.toPx(); val r = minOf(size.width / 2, size.height) - pen / 2; val corner = Offset(center.x - r, size.height - r)
                    drawArc(ring, 180f, 180f, false, corner, Size(2 * r, 2 * r), style = Stroke(pen))
                    if (value.isFinite()) drawArc(if (old) main.copy(alpha = 0.5f) else main, 180f, 180f * share, false, corner, Size(2 * r, 2 * r), style = Stroke(pen))
                }
                number()
            } else { number(); Spark(past, trace, Modifier.fillMaxWidth().height(26.dp)) }
        }
    }
}

/** Choix du thème : chaque proposition est montrée telle qu'elle sera. */
@Composable
fun LookPicker(current: Look, accent: Int, choose: (Look) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
    for (l in Look.entries) {
        val on = l == current
        Card({ choose(l) }, Modifier.fillMaxWidth().semantics { role = Role.RadioButton; selected = on }, shape = CARD, colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surface),
            border = androidx.compose.foundation.BorderStroke(if (on) 3.dp else 1.dp, if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(l.label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold); Hint(l.hint)
                Hero(l, accent, Gauge("Vitesse", 72.0, "km/h", 220.0), Gauge("Régime", 2400.0, "tr/min", 7000.0))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.weight(1f)) { ValueTile(l, "Liquide", Kind.TEMP, 89.0, "°C", false, listOf(70.0, 78.0, 84.0, 88.0, 89.0), 0.54f) { choose(l) } }
                    Box(Modifier.weight(1f)) { ValueTile(l, "Carburant", Kind.FUEL, 59.0, "%", false, listOf(62.0, 61.0, 60.0, 59.0), 0.59f) { choose(l) } }
                }
            }
        }
    }
}
