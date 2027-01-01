package io.github.marlboro62.obd2ha.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.marlboro62.obd2ha.core.Board
import io.github.marlboro62.obd2ha.core.Kind
import io.github.marlboro62.obd2ha.core.Units
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/** Étendue d'une jauge. [red] : début de la zone rouge, si elle a un sens. */
data class Scale(val min: Double, val max: Double, val red: Double? = null) {
    fun share(v: Double) = if (v.isFinite()) ((v - min) / (max - min)).toFloat().coerceIn(0f, 1f) else 0f
    fun convert(u: Units, unit: String) = Scale(u.convert(min, unit).first, u.convert(max, unit).first, red?.let { u.convert(it, unit).first })

    companion object {
        /** Étendue habituelle de la mesure, ou null si elle est inconnue. */
        fun of(name: String, unit: String): Scale? {
            val n = Board.plain(name)
            fun has(vararg w: String) = w.any { it in n }
            return when (unit) {
                "%" -> if (has("correction")) null else Scale(0.0, 100.0)
                "°C" -> when {
                    has("refroidissement", "eau") -> Scale(40.0, 140.0, 110.0)
                    has("huile") -> Scale(40.0, 160.0, 135.0)
                    has("cataly", "echappement") -> Scale(0.0, 1000.0)
                    has("air", "ambiant", "admission", "exterieur") -> Scale(-20.0, 80.0)
                    else -> null
                }
                "V" -> if (has("batterie", "adaptateur", "alternateur")) Scale(8.0, 16.0, 15.0) else null
                "kPa" -> if (has("collecteur", "admission", "suralimentation", "turbo")) Scale(0.0, 250.0) else null
                "mbar" -> if (has("collecteur", "admission", "suralimentation", "turbo")) Scale(0.0, 2500.0) else null
                "g/s" -> Scale(0.0, 150.0)
                "kg/h" -> Scale(0.0, 500.0)
                "Nm" -> Scale(0.0, 400.0)
                "°" -> Scale(-20.0, 60.0)
                else -> null
            }
        }
    }
}

/** Nom assez court pour tenir dans un cadran. */
fun short(name: String): String {
    val n = Board.plain(name)
    return when {
        "refroidissement" in n || Regex("\\beau\\b").containsMatchIn(n) -> "Eau"
        "huile" in n -> "Huile"
        "batterie" in n || "adaptateur" in n -> "Batterie"
        "carburant" in n || "jauge" in n -> "Carburant"
        n == "charge moteur" -> "Charge"
        "admission" in n && "air" in n -> "Admission"
        "ambiant" in n || "exterieur" in n -> "Extérieur"
        else -> name
    }
}

private fun point(cx: Float, cy: Float, r: Float, degrees: Float): Offset {
    val a = Math.toRadians(degrees.toDouble()); return Offset(cx + r * cos(a).toFloat(), cy + r * sin(a).toFloat())
}

/** Texte centré sur ([x], [y]) ; [size] en unités du dessin, sans suivre la taille de police du téléphone : il doit tenir dans le cadran. */
internal fun DrawScope.write(m: TextMeasurer, text: String, x: Float, y: Float, size: Float, color: Color, weight: FontWeight = FontWeight.Normal, room: Float = Float.MAX_VALUE) {
    var t = m.measure(text, TextStyle(color = color, fontSize = size.toSp(), fontWeight = weight), softWrap = false, maxLines = 1)
    if (t.size.width > room) t = m.measure(text, TextStyle(color = color, fontSize = (size * room / t.size.width).coerceAtLeast(size * 0.62f).toSp(), fontWeight = weight), overflow = TextOverflow.Ellipsis, softWrap = false, maxLines = 1, constraints = androidx.compose.ui.unit.Constraints(maxWidth = room.toInt()))
    drawText(t, topLeft = Offset(x - t.size.width / 2, y - t.size.height / 2))
}

/** Suit la valeur sans saccade. */
@Composable
internal fun smooth(share: Float): Float { val s by animateFloatAsState(share, tween(240), label = "aiguille"); return s }

// ---- Cockpit de nuit

private val Mint = Color(0xFF3CE7C8); private val Sky = Color(0xFF5AA9FF); private val Amber = Color(0xFFFFC14A); private val Mist = Color(0xFF9FB3C6)

fun nightColor(kind: Kind) = when (kind) { Kind.TEMP, Kind.FUEL, Kind.ROAD -> Mint; Kind.POWER, Kind.AIR -> Sky; Kind.ENGINE -> Amber }

/** Grand compteur lumineux : le régime autour, la vitesse au centre. */
@Composable
fun NightHero(speed: Gauge?, rpm: Gauge?, own: Color? = null) {
    val m = rememberTextMeasurer(); val ring = rpm ?: speed ?: return; val main = speed ?: ring
    val at = smooth(if (ring.old) 0f else ring.share)
    Canvas(Modifier.fillMaxWidth().wrapContentWidth().widthIn(max = 420.dp).aspectRatio(380f / 300f).clearAndSetSemantics { contentDescription = listOfNotNull(speed, rpm).joinToString { "${it.label} ${it.text} ${it.shownUnit}" } }) {
        val k = size.width / 380; val cx = 190 * k; val cy = 172 * k; val r = 142 * k; val pen = 20 * k
        val corner = Offset(cx - r, cy - r); val box = Size(2 * r, 2 * r)
        fun arc(brush: Brush, from: Float, sweep: Float) = drawArc(brush, 140 + from, sweep, false, corner, box, style = Stroke(pen, cap = StrokeCap.Round))
        arc(Brush.linearGradient(listOf(Color(0x14FFFFFF), Color(0x14FFFFFF))), 0f, 260f)
        ring.red?.let { val f = (it / ring.max).toFloat().coerceIn(0f, 1f); arc(Brush.linearGradient(listOf(Color(0x66FF4D5A), Color(0x66FF4D5A))), 260 * f, 260 * (1 - f)) }
        if (at > 0.003f) arc(if (own != null) Brush.horizontalGradient(listOf(own.copy(alpha = 0.7f), own), startX = cx - r, endX = cx + r) else Brush.horizontalGradient(0f to Color(0xFF1FB6D8), 0.6f to Mint, 1f to Amber, startX = cx - r, endX = cx + r), 0f, 260 * at)
        val thousand = ring === rpm; val step = if (thousand) 1000.0 else 40.0
        for (i in 0..floor(ring.max / step).toInt()) {
            val v = i * step; val p = point(cx, cy, 113 * k, 140 + 260 * (v / ring.max).toFloat())
            write(m, if (thousand) "$i" else "${v.roundToInt()}", p.x, p.y, 15 * k, if (ring.red != null && v >= ring.red) Color(0xFFFF7D86) else Mist, FontWeight.SemiBold)
        }
        val fade = if (main.old) 0.6f else 1f
        write(m, main.text, cx, 158 * k, 92 * k, Color.White.copy(alpha = fade), FontWeight.SemiBold, 190 * k)
        write(m, main.shownUnit, cx, 212 * k, 18 * k, Mist)
        if (speed != null && rpm != null) {
            write(m, rpm.text, cx, 258 * k, 26 * k, if (rpm.hot) Color(0xFFFF7D86) else own ?: Color(0xFF5FE9D6), FontWeight.SemiBold)
            write(m, rpm.shownUnit, cx, 283 * k, 14 * k, Mist)
        }
    }
}

/** Petite jauge en arc, trois par ligne. */
@Composable
fun NightMini(name: String, kind: Kind, value: Double, unit: String, old: Boolean, scale: Scale, modifier: Modifier, own: Color? = null, open: () -> Unit) {
    val m = rememberTextMeasurer(); val at = smooth(scale.share(value)); val color = if (scale.red != null && value >= scale.red) Color(0xFFFF7D86) else own ?: nightColor(kind)
    Card(open, modifier, shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 10.dp).alpha(if (old) 0.6f else 1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Canvas(Modifier.width(104.dp).aspectRatio(110f / 88f).clearAndSetSemantics { contentDescription = "${display(value, unit)} $unit" }) {
                val k = size.width / 110; val r = 40 * k; val corner = Offset(15 * k, 12 * k); val pen = Stroke(8 * k, cap = StrokeCap.Round)
                drawArc(Color(0x1CFFFFFF), 150f, 240f, false, corner, Size(2 * r, 2 * r), style = pen)
                if (at > 0.003f) drawArc(color, 150f, 240 * at, false, corner, Size(2 * r, 2 * r), style = pen)
                write(m, display(value, unit), 55 * k, 50 * k, 23 * k, Color.White, FontWeight.SemiBold, 62 * k); write(m, unit, 55 * k, 71 * k, 12 * k, Mist)
            }
            Text(short(name), color = Mist, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        }
    }
}

/** Mesure avec sa barre, ou sa courbe quand son étendue est inconnue. */
@Composable
fun NightTile(name: String, kind: Kind, value: Double, unit: String, old: Boolean, past: List<Double>, scale: Scale?, color: Color = nightColor(kind), open: () -> Unit) =
    Card(open, Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp).heightIn(min = 84.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(name, color = Mist, style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(Modifier.alpha(if (old) 0.55f else 1f), verticalAlignment = Alignment.Bottom) {
                Text(display(value, unit), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                if (unit.isNotEmpty()) Text(" $unit", Modifier.padding(bottom = 3.dp), color = Mist, style = MaterialTheme.typography.bodyMedium)
            }
            if (scale != null && unit == "%") Box(Modifier.padding(top = 8.dp).fillMaxWidth().height(9.dp).clip(CircleShape).background(Color(0x1CFFFFFF))) { Box(Modifier.fillMaxWidth(scale.share(value)).fillMaxHeight().clip(CircleShape).background(color)) }
            else Spark(past, color, Modifier.fillMaxWidth().height(26.dp))
        }
    }

// ---- Cadrans à aiguilles

internal val Flame = Color(0xFFFF9D2E); private val Ivory = Color(0xFFF3F0EA); private val Hot = Color(0xFFFF4A3D)

/** Pas des graduations : 1, 2, 2,5, 4 ou 5 fois une puissance de dix. */
internal fun step(range: Double, parts: Int): Double {
    val raw = range / parts; val ten = 10.0.pow(floor(log10(raw)))
    return listOf(1.0, 2.0, 2.5, 4.0, 5.0, 10.0).first { it * ten >= raw * 0.999 } * ten
}

/** Compteur à aiguille cerclé de métal. [divide] : 1000 pour un régime. */
@Composable
fun NeedleDial(label: String, value: Double, text: String, unit: String, scale: Scale, old: Boolean, big: Boolean, modifier: Modifier, divide: Double = 1.0, tint: Color = Flame, open: (() -> Unit)? = null) {
    val m = rememberTextMeasurer(); val at = smooth(scale.share(value))
    val said = "$label ${if (value.isFinite()) text else "en attente"} $unit"
    Canvas(modifier.aspectRatio(1f).clip(CircleShape).then(if (open != null) Modifier.clickable(onClick = open) else Modifier).clearAndSetSemantics { contentDescription = said; if (open != null) onClick { open(); true } }) {
        val k = size.width / 200; val c = 100 * k
        drawCircle(Brush.verticalGradient(0f to Color(0xFFE8E8EA), 0.5f to Color(0xFF5D6066), 1f to Color(0xFFB9BBC0)), 98 * k, Offset(c, c))
        drawCircle(Brush.radialGradient(0.3f to Color(0xFF25282D), 1f to Color(0xFF0A0B0C), center = Offset(c, c), radius = 91 * k), 91 * k, Offset(c, c))
        val lo = scale.min / divide; val hi = scale.max / divide; val red = scale.red?.let { it / divide }
        fun angle(v: Double) = 135 + 270 * ((v - lo) / (hi - lo)).toFloat()
        val s = step(hi - lo, if (big) 8 else 6); val first = ceil(lo / s * 5 - 1e-6).toInt(); val last = floor(hi / s * 5 + 1e-6).toInt()
        for (i in first..last) {
            val v = i * s / 5; val main = i % 5 == 0; val hot = red != null && v >= red - 1e-9; val a = angle(v)
            drawLine(if (hot) Hot else Ivory, point(c, c, 83 * k, a), point(c, c, (if (main) 70 else 77) * k, a), (if (main) 2.6f else 1.2f) * k)
            if (main) { val p = point(c, c, 56 * k, a); write(m, if (v % 1.0 == 0.0) "${v.roundToInt()}" else String.format(java.util.Locale.FRANCE, "%.2f", v).trimEnd('0'), p.x, p.y, (if (big) 12f else 13f) * k, if (hot) Color(0xFFFF6A5E) else Ivory, FontWeight.SemiBold) }
        }
        // Chiffres du cadran en milliers, valeur entière au centre, comme sur un vrai compte-tours
        if (divide != 1.0) write(m, "x${divide.roundToInt()}", c, 70 * k, 9f * k, Color(0xFFB3AEA5))
        val fade = if (old) 0.55f else 1f
        write(m, text, c, (if (big) 131 else 132) * k, (if (big) 22f else 24f) * k, Color.White.copy(alpha = fade), FontWeight.SemiBold, 80 * k)
        write(m, unit, c, (if (big) 149 else 150) * k, (if (big) 9f else 11.5f) * k, Color(0xFFB3AEA5))
        write(m, label.uppercase(), c, (if (big) 171 else 170) * k, (if (big) 11f else 11.5f) * k, tint, FontWeight.SemiBold, 84 * k)
        if (value.isFinite()) {
            val a = 135 + 270 * at; val tip = point(c, c, 74 * k, a); val l = point(c, c, 5 * k, a + 90); val r = point(c, c, 5 * k, a - 90)
            drawPath(Path().apply { moveTo(l.x, l.y); lineTo(tip.x, tip.y); lineTo(r.x, r.y); close() }, tint.copy(alpha = fade))
        }
        drawCircle(Color(0xFF33363B), 10 * k, Offset(c, c)); drawCircle(Color(0xFF8B8E94), 10 * k, Offset(c, c), style = Stroke(2 * k))
    }
}

@Composable
fun NeedleHero(speed: Gauge?, rpm: Gauge?, tint: Color = Flame) {
    val g = rpm ?: speed ?: return
    val thousand = g === rpm
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        NeedleDial(g.label, g.value, g.text, g.shownUnit, Scale(0.0, g.max, g.red), g.old, true, Modifier.widthIn(max = 330.dp).fillMaxWidth(0.9f), if (thousand) 1000.0 else 1.0, tint)
    }
}

/** Ligne à segments lumineux, ou courbe quand l'étendue est inconnue. */
@Composable
fun SegmentLine(name: String, value: Double, unit: String, old: Boolean, past: List<Double>, scale: Scale?, color: Color = Flame, open: () -> Unit) =
    Card(open, Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 11.dp).alpha(if (old) 0.6f else 1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name, Modifier.weight(1f).padding(end = 10.dp), color = Color(0xFFB3AEA5), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(display(value, unit), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                if (unit.isNotEmpty()) Text(" $unit", color = Color(0xFFB3AEA5), style = MaterialTheme.typography.bodyMedium)
            }
            if (scale == null) Spark(past, color, Modifier.fillMaxWidth().height(26.dp))
            else Canvas(Modifier.fillMaxWidth().height(13.dp)) {
                val n = 30; val gap = 3.dp.toPx(); val w = (size.width - gap * (n - 1)) / n; val share = scale.share(value)
                for (i in 0 until n) {
                    val hot = scale.red != null && scale.min + (scale.max - scale.min) * i / n >= scale.red
                    drawRoundRect(if (i / n.toFloat() < share) (if (hot) Hot else color) else Color(0x17FFFFFF), Offset(i * (w + gap), 0f), Size(w, size.height), androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()))
                }
            }
        }
    }
