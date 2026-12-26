package io.github.marlboro62.obd2ha.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.marlboro62.obd2ha.core.Kind
import java.util.Locale

/** Valeur déjà convertie dans l'unité affichée. */
class Gauge(val label: String, val value: Double, val unit: String, val max: Double, val old: Boolean = false) {
    val share: Float get() = if (value.isFinite()) (value / max).toFloat().coerceIn(0f, 1f) else 0f
    val text: String get() = if (value.isFinite()) String.format(Locale.FRANCE, "%.0f", value) else "—"
    val shownUnit: String get() = if (unit == "rpm") "tr/min" else unit
}

/** Vitesse et régime en grand. */
@Composable
fun Hero(accent: Int, speed: Gauge?, rpm: Gauge?) = Surface(Modifier.fillMaxWidth(), shape = CARD, color = Color.Transparent, contentColor = Color.White) {
    Column(Modifier.background(Brush.linearGradient(heroColors(accent))).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Numbers(speed, rpm, 72)
        rpm?.let { Bar(it, Color.White, Color.White.copy(alpha = 0.25f)) }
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
private fun Bar(g: Gauge, on: Color, off: Color) = Box(Modifier.fillMaxWidth().height(14.dp).clip(CircleShape).background(off)) {
    Box(Modifier.fillMaxWidth(if (g.old) 0f else g.share).fillMaxHeight().clip(CircleShape).background(on))
}

/** Une mesure. */
@Composable
fun ValueTile(name: String, kind: Kind, value: Double, unit: String, old: Boolean, past: List<Double>, open: () -> Unit) {
    val (back, front) = kind.colors()
    Card(open, shape = CARD, colors = CardDefaults.cardColors(back, front)) {
        Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 12.dp).heightIn(min = 104.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Text(name, style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(Modifier.alpha(if (old) 0.55f else 1f), verticalAlignment = Alignment.Bottom) {
                Text(display(value, unit), color = front, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                if (unit.isNotEmpty()) Text(" $unit", Modifier.padding(bottom = 4.dp), style = MaterialTheme.typography.bodyMedium)
            }
            Spark(past, front, Modifier.fillMaxWidth().height(26.dp))
        }
    }
}
