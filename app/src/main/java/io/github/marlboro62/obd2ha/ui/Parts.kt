package io.github.marlboro62.obd2ha.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import io.github.marlboro62.obd2ha.service.Light
import io.github.marlboro62.obd2ha.service.Line

@Composable
fun Section(text: String) = Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))

@Composable
fun Hint(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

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

/** Icônes dessinées ici : inutile d'embarquer une bibliothèque entière pour trois dessins. */
@Composable
fun TabIcon(tab: Int) {
    val color = LocalContentColor.current
    Canvas(Modifier.size(24.dp)) {
        val u = size.width / 24
        val stroke = Stroke(2 * u, cap = StrokeCap.Round)
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) = drawLine(color, Offset(x1 * u, y1 * u), Offset(x2 * u, y2 * u), 2 * u, StrokeCap.Round)
        when (tab) {
            0 -> { drawArc(color, 150f, 240f, false, Offset(3 * u, 4 * u), Size(18 * u, 18 * u), style = stroke); line(12f, 13f, 16f, 8.5f) }
            1 -> {
                line(3f, 12f, 21f, 12f); line(3f, 12f, 3f, 17f); line(21f, 12f, 21f, 17f); line(3f, 17f, 21f, 17f)
                line(5f, 12f, 7.5f, 6f); line(7.5f, 6f, 16.5f, 6f); line(16.5f, 6f, 19f, 12f)
                drawCircle(color, 2 * u, Offset(7.5f * u, 18f * u)); drawCircle(color, 2 * u, Offset(16.5f * u, 18f * u))
            }
            else -> for ((y, x) in listOf(6f to 15f, 12f to 8f, 18f to 13f)) { line(3f, y, 21f, y); drawCircle(color, 3 * u, Offset(x * u, y * u)) }
        }
    }
}
