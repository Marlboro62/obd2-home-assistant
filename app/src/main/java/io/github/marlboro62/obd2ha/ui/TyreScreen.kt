package io.github.marlboro62.obd2ha.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.marlboro62.obd2ha.core.Board
import io.github.marlboro62.obd2ha.core.Kind
import io.github.marlboro62.obd2ha.core.Units
import io.github.marlboro62.obd2ha.core.Wheel
import io.github.marlboro62.obd2ha.service.Live

/** Pression de chaque roue connue, en bar. */
fun bars(wheels: List<Wheel>): Map<Wheel, Double> = wheels.mapNotNull { w ->
    val p = w.pressure ?: return@mapNotNull null
    val v = Live.readings.get(p)?.value?.takeIf { it.isFinite() } ?: return@mapNotNull null
    w to Units(pressure = "bar").convert(v, p.unit).first
}.toMap()

@Composable
fun TyreScreen(wheels: List<Wheel>, units: Units, running: Boolean) {
    val tick = ticker(running)
    val bars = tick.let { bars(wheels) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth().height(330.dp), verticalAlignment = Alignment.CenterVertically) {
            for (left in listOf(true, false)) {
                Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.SpaceEvenly, horizontalAlignment = if (left) Alignment.Start else Alignment.End) {
                    for (front in listOf(true, false)) WheelText(wheels.find { it.front == front && it.left == left }, units, bars, tick, if (left) Alignment.Start else Alignment.End)
                }
                if (left) Car(Modifier.width(124.dp).height(260.dp))
            }
        }
        val low = wheels.mapNotNull { w -> Board.low(w, bars)?.let { w to it } }
        for ((w, gap) in low) ColorCard(if (LocalLook.current == Look.NIGHT) Color(0xFF2E2819) to Color(0xFFFFD27A) else Kind.TEMP.colors()) {
            val (v, u) = units.convert(gap, "bar")
            Text("${w.label} : à contrôler", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text("${display(v)} $u de moins que l'autre roue du même essieu")
        }
        val missing = wheels.count { it.pressure != null } - bars.size
        when {
            bars.isEmpty() -> ColorCard(Kind.AIR.colors()) { Text(if (running) "En attente des pneus : certaines voitures ne les envoient qu'en roulant." else "Démarre la lecture dans Direct pour voir la pression des pneus.") }
            missing > 0 -> ColorCard(Kind.AIR.colors()) { Text(if (missing == 1) "Une roue n'a pas encore répondu." else "$missing roues n'ont pas encore répondu.") }
            low.isEmpty() && bars.size == 4 -> ColorCard(Kind.FUEL.colors()) { Text("Pas d'écart anormal entre les roues d'un même essieu.") }
        }
        // La roue à surveiller, sinon la première
        val shown = low.maxByOrNull { it.second }?.first ?: wheels.firstOrNull { it.pressure != null }
        val past = shown?.pressure?.let { Live.readings.history(it) }.orEmpty()
        if (shown != null && past.size >= 2) Card(Modifier.fillMaxWidth(), shape = CARD, colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Hint("${shown.label}, dernières pressions")
                Spark(past, MaterialTheme.colorScheme.primary, Modifier.fillMaxWidth().height(70.dp))
            }
        }
        Hint("Compare toujours avec la pression conseillée par le constructeur, pneus froids.")
    }
}

@Composable
private fun WheelText(w: Wheel?, units: Units, bars: Map<Wheel, Double>, tick: Long, side: Alignment.Horizontal) = Column(horizontalAlignment = side) {
    if (w != null) {
        val r = w.pressure?.let { Live.readings.get(it) }
        val color = when { r == null || tick - r.at > 120_000 -> MaterialTheme.colorScheme.outline; Board.low(w, bars) != null -> if (LocalLook.current == Look.NIGHT) Color(0xFFFFC14A) else Kind.TEMP.colors().second; LocalLook.current.own -> MaterialTheme.colorScheme.primary; else -> Kind.AIR.colors().second }
        Text(w.label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val (v, u) = units.convert(r?.value ?: Double.NaN, w.pressure?.unit.orEmpty())
        Row(verticalAlignment = Alignment.Bottom) {
            Text(display(v), style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold, color = color)
            Text(" $u", Modifier.padding(bottom = 5.dp), style = MaterialTheme.typography.bodyMedium, color = color)
        }
        w.temp?.let { t -> val (d, du) = units.convert(Live.readings.get(t)?.value ?: Double.NaN, t.unit); Text("${display(d)} $du", color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/** Voiture vue de dessus. */
@Composable
private fun Car(modifier: Modifier) {
    val (body, line) = when (LocalLook.current) {
        Look.NIGHT -> Color(0xFF1D3850) to Color(0xFF5B86A8); Look.DIALS -> Color(0xFF2A2D32) to Color(0xFF9A9DA3); else -> Kind.AIR.colors()
    }
    val tyre = if (LocalLook.current.own) Color(0xFF020304) else MaterialTheme.colorScheme.onSurface
    Canvas(modifier) {
        val x = size.width / 150; val y = size.height / 300
        for ((l, t) in listOf(8 to 48, 128 to 48, 8 to 206, 128 to 206)) drawRoundRect(tyre, Offset(l * x, t * y), Size(14 * x, 46 * y), CornerRadius(5 * x))
        fun path(build: Path.() -> Unit) = Path().apply(build)
        val shape = path { moveTo(34 * x, 26 * y); quadraticTo(75 * x, 4 * y, 116 * x, 26 * y); quadraticTo(130 * x, 40 * y, 128 * x, 90 * y); lineTo(128 * x, 230 * y); quadraticTo(130 * x, 268 * y, 114 * x, 282 * y); quadraticTo(75 * x, 296 * y, 36 * x, 282 * y); quadraticTo(20 * x, 268 * y, 22 * x, 230 * y); lineTo(22 * x, 90 * y); quadraticTo(20 * x, 40 * y, 34 * x, 26 * y); close() }
        drawPath(shape, body); drawPath(shape, line, style = Stroke(2.dp.toPx()))
        val glass = line.copy(alpha = 0.55f)
        drawPath(path { moveTo(36 * x, 98 * y); quadraticTo(75 * x, 78 * y, 114 * x, 98 * y); lineTo(104 * x, 130 * y); quadraticTo(75 * x, 121 * y, 46 * x, 130 * y); close() }, glass)
        drawPath(path { moveTo(46 * x, 222 * y); quadraticTo(75 * x, 231 * y, 104 * x, 222 * y); lineTo(112 * x, 250 * y); quadraticTo(75 * x, 264 * y, 38 * x, 250 * y); close() }, glass)
    }
}
