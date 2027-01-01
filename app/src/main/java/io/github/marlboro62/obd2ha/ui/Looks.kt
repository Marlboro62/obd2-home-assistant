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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.marlboro62.obd2ha.core.DialShape
import io.github.marlboro62.obd2ha.core.Kind
import io.github.marlboro62.obd2ha.core.Mine
import java.util.Locale

/** Habillage de l'écran Direct. */
enum class Look(val id: String, val label: String, val hint: String, /** Couleurs propres, toujours sombres. */ val own: Boolean = false) {
    COLORS("couleurs", "Clair et coloré", "Une couleur par famille de mesures"),
    NIGHT("nuit", "Cockpit de nuit", "Grand compteur lumineux sur fond sombre", true),
    DIALS("cadrans", "Cadrans à aiguilles", "Compteurs cerclés de métal, façon tableau de bord", true),
    SPORT("sport", "Sport", "Grands chiffres et barre de régime"),
    PLAIN("sobre", "Sobre", "Sans couleur de fond, facile à lire"),
    CLUSTER("combine", "Combiné numérique", "Deux compteurs autour de la carte, et des voyants en cas de souci", true),
    NITRO("nitro", "Nitro", "Cadrans lumineux reliés et arcs chromés, façon voiture préparée", true),
    MINE("perso", "Mon thème", "Ton fond, ta couleur et tes cadrans", true);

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
fun Hero(look: Look, accent: Int, mine: Mine, speed: Gauge?, rpm: Gauge?, live: Boolean = false): Unit = when (look) {
    Look.MINE -> when (mine.hero) {
        DialShape.NEEDLE -> NeedleHero(speed, rpm, MaterialTheme.colorScheme.primary)
        DialShape.BAR -> Hero(Look.SPORT, accent, mine, speed, rpm)
        DialShape.NUMBER -> Hero(Look.PLAIN, accent, mine, speed, rpm)
        else -> NightHero(speed, rpm, MaterialTheme.colorScheme.primary)
    }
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
    Look.NIGHT -> NightHero(speed, rpm)
    Look.CLUSTER -> ClusterPreview(speed, rpm)
    Look.NITRO -> NitroPreview(speed, rpm, live)
    Look.DIALS -> NeedleHero(speed, rpm)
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

/** Une mesure, pour les thèmes à tuiles. */
@Composable
fun ValueTile(look: Look, name: String, kind: Kind, value: Double, unit: String, old: Boolean, past: List<Double>, scale: Scale?, own: Color? = null, open: () -> Unit) {
    if (look == Look.NIGHT) return NightTile(name, kind, value, unit, old, past, scale, own ?: nightColor(kind), open)
    if (look == Look.DIALS) return if (scale == null) SegmentLine(name, value, unit, old, past, null, own ?: Flame, open) else NeedleDial(short(name), value, display(value, unit), unit, scale, old, false, Modifier.fillMaxWidth(), tint = own ?: Flame, open = open)
    val main = own ?: MaterialTheme.colorScheme.primary
    val (back, front) = if (look == Look.COLORS && own == null) kind.colors() else MaterialTheme.colorScheme.surfaceContainer to MaterialTheme.colorScheme.onSurface
    val strong = if (scale?.red != null && value >= scale.red) alert() else if (look == Look.COLORS && own == null) front else main
    Card(open, shape = if (look == Look.SPORT) RoundedCornerShape(8.dp) else CARD, colors = CardDefaults.cardColors(back, front)) {
        if (look == Look.SPORT) Box(Modifier.fillMaxWidth().height(4.dp).background(main))
        Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 12.dp).heightIn(min = 104.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Text(name, style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(Modifier.alpha(if (old) 0.55f else 1f), verticalAlignment = Alignment.Bottom) {
                Text(display(value, unit), color = strong, style = if (look == Look.SPORT) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.headlineMedium, fontWeight = if (look == Look.SPORT) FontWeight.Black else FontWeight.Bold)
                if (unit.isNotEmpty()) Text(" $unit", Modifier.padding(bottom = 4.dp), style = MaterialTheme.typography.bodyMedium)
            }
            Spark(past, strong, Modifier.fillMaxWidth().height(26.dp))
        }
    }
}

/** Choix du thème : chaque proposition est montrée telle qu'elle sera. */
@Composable
fun LookPicker(current: Look, theme: String, accent: Int, mine: Mine, choose: (Look) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
    val edge = MaterialTheme.colorScheme.primary
    for (l in Look.entries) LookScheme(theme, accent, l, mine) {
        val on = l == current
        Card({ choose(l) }, Modifier.fillMaxWidth().semantics { role = Role.RadioButton; selected = on }, shape = CARD, colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surface),
            border = androidx.compose.foundation.BorderStroke(if (on) 3.dp else 1.dp, if (on) edge else MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))) {
            Column(Modifier.fillMaxWidth().backdrop(l).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(l.label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold); Hint(l.hint)
                Hero(l, accent, mine, Gauge("Vitesse", 62.0, "km/h", 240.0), Gauge("Régime", 2450.0, "tr/min", 7000.0, red = 6000.0))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.weight(1f)) { StyledTile(l, mine, null, "Eau", Kind.TEMP, 84.0, "°C", false, listOf(70.0, 78.0, 84.0, 83.0, 84.0), Scale(40.0, 140.0, 110.0)) { choose(l) } }
                    Box(Modifier.weight(1f)) { StyledTile(l, mine, null, "Carburant", Kind.FUEL, 59.0, "%", false, listOf(62.0, 61.0, 60.0, 59.0), Scale(0.0, 100.0)) { choose(l) } }
                }
            }
        }
    }
}
