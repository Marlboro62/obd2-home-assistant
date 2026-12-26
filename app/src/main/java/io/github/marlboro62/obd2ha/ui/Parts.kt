package io.github.marlboro62.obd2ha.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.abs
import io.github.marlboro62.obd2ha.service.Light
import io.github.marlboro62.obd2ha.service.Line

@Composable
fun Section(text: String) = Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))

@Composable
fun Hint(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** Une fonction de la version complète reste visible, avec un cadenas ; l'appui dit ce qu'elle fait. */
@Composable
fun Locked(title: String, text: String) {
    var open by remember { mutableStateOf(false) }
    if (open) LockedDialog(title, text) { open = false }
    Column(Modifier.fillMaxWidth().clickable { open = true }.padding(vertical = 10.dp)) {
        Text("🔒 $title", style = MaterialTheme.typography.titleMedium); Hint(FULL_ONLY)
    }
}

@Composable
fun LockedDialog(title: String, text: String, dismiss: () -> Unit) =
    AlertDialog(dismiss, { TextButton(dismiss) { Text("Fermer") } }, title = { Text("🔒 $title") }, text = { Text("$text\n\n$FULL_ONLY.") })

const val FULL_ONLY = "Réservé à la version complète"

@Composable
fun StateLine(label: String, line: Line) = Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
    Box(Modifier.size(12.dp).background(line.light.color(), CircleShape))
    Spacer(Modifier.width(12.dp))
    Text(label, Modifier.width(124.dp), style = MaterialTheme.typography.bodyMedium)
    Text(line.text.ifEmpty { "En attente" }, style = MaterialTheme.typography.bodyMedium, color = if (line.light == Light.ERROR) line.light.color() else MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
fun SwitchLine(title: String, hint: String, on: Boolean, change: (Boolean) -> Unit) =
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) { Text(title); if (hint.isNotEmpty()) Hint(hint) }
        Switch(on, change)
    }

@Composable
fun Confirm(title: String, text: String, action: String, dismiss: () -> Unit, confirm: () -> Unit) = AlertDialog(
    onDismissRequest = dismiss, title = { Text(title) }, text = { Text(text) },
    confirmButton = { TextButton({ dismiss(); confirm() }) { Text(action) } },
    dismissButton = { TextButton(dismiss) { Text("Annuler") } },
)

val CARD = RoundedCornerShape(22.dp)

/** Carte de la couleur d'une famille de mesures. */
@Composable
fun ColorCard(colors: Pair<Color, Color>, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    Card(modifier.fillMaxWidth(), shape = CARD, colors = CardDefaults.cardColors(colors.first, colors.second)) { Column(Modifier.padding(16.dp), content = content) }

/** Relu quatre fois par seconde : assez fluide, sans redessiner à chaque valeur. */
@Composable
fun ticker(running: Boolean): Long {
    var tick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(running) { while (running) { tick = System.currentTimeMillis(); delay(250) } }
    return tick
}

/** Petite courbe des dernières valeurs. Une valeur presque stable reste plate : ses fluctuations ne sont pas grossies. */
@Composable
fun Spark(values: List<Double>, color: Color, modifier: Modifier) = Canvas(modifier) {
    if (values.size >= 2) {
        val lo = values.min(); val hi = values.max(); val mid = (lo + hi) / 2
        val span = maxOf(hi - lo, abs(mid) * 0.05, 1e-6)
        val pen = 2.dp.toPx(); val room = size.height - 2 * pen
        val line = Path()
        values.forEachIndexed { i, v ->
            val x = size.width * i / (values.size - 1); val y = (pen + room * (0.5 - (v - mid) / span)).toFloat()
            if (i == 0) line.moveTo(x, y) else line.lineTo(x, y)
        }
        val area = Path().apply { addPath(line); lineTo(size.width, size.height); lineTo(0f, size.height); close() }
        drawPath(area, color.copy(alpha = 0.16f)); drawPath(line, color, style = Stroke(pen, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** Icônes dessinées ici : inutile d'embarquer une bibliothèque entière pour trois dessins. */
@Composable
fun TabIcon(tab: Int, size: Dp = 24.dp) {
    val color = LocalContentColor.current
    Canvas(Modifier.size(size)) {
        val u = this.size.width / 24
        val stroke = Stroke(2 * u, cap = StrokeCap.Round)
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) = drawLine(color, Offset(x1 * u, y1 * u), Offset(x2 * u, y2 * u), 2 * u, StrokeCap.Round)
        when (tab) {
            0 -> { drawArc(color, 150f, 240f, false, Offset(3 * u, 4 * u), Size(18 * u, 18 * u), style = stroke); line(12f, 13f, 16f, 8.5f) }
            1 -> {
                line(3f, 12f, 21f, 12f); line(3f, 12f, 3f, 17f); line(21f, 12f, 21f, 17f); line(3f, 17f, 21f, 17f)
                line(5f, 12f, 7.5f, 6f); line(7.5f, 6f, 16.5f, 6f); line(16.5f, 6f, 19f, 12f)
                drawCircle(color, 2 * u, Offset(7.5f * u, 18f * u)); drawCircle(color, 2 * u, Offset(16.5f * u, 18f * u))
            }
            4 -> {
                val p = listOf(5f to 9f, 8f to 9f, 10f to 7f, 15f to 7f, 15f to 10f, 18f to 10f, 20f to 12f, 20f to 17f, 16f to 17f, 14f to 19f, 9f to 19f, 7f to 16f, 5f to 16f)
                p.forEachIndexed { i, (x, y) -> val (a, b) = p[(i + 1) % p.size]; line(x, y, a, b) }
                line(2.5f, 10f, 2.5f, 15f); line(10f, 4f, 15f, 4f)
            }
            5 -> {
                val pin = Path().apply { moveTo(12 * u, 21 * u); cubicTo(8 * u, 16 * u, 5 * u, 13 * u, 5 * u, 9.5f * u); cubicTo(5 * u, 0.8f * u, 19 * u, 0.8f * u, 19 * u, 9.5f * u); cubicTo(19 * u, 13 * u, 16 * u, 16 * u, 12 * u, 21 * u); close() }
                drawPath(pin, color, style = stroke); drawCircle(color, 2.4f * u, Offset(12 * u, 9.6f * u))
            }
            else -> for ((y, x) in listOf(6f to 15f, 12f to 8f, 18f to 13f)) { line(3f, y, 21f, y); drawCircle(color, 3 * u, Offset(x * u, y * u)) }
        }
    }
}
