package io.github.marlboro62.obd2ha.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.marlboro62.obd2ha.App
import io.github.marlboro62.obd2ha.core.Mercator
import io.github.marlboro62.obd2ha.core.TripFile
import io.github.marlboro62.obd2ha.core.Units
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.floor
import kotlin.math.roundToInt

/** « 1 h 05 » ou « 12 min ». */
fun duration(minutes: Long) = if (minutes < 60) "$minutes min" else "${minutes / 60} h %02d".format(minutes % 60)

/** Un trajet enregistré : son tracé, et la courbe de chaque mesure. Le curseur montre les deux au même instant. */
@Composable
fun TripViewer(file: File, units: Units, map: Boolean, allowMap: () -> Unit, close: () -> Unit) = Dialog(close, DialogProperties(usePlatformDefaultWidth = false)) {
    val loaded by produceState<Result<TripFile>?>(null, file) { value = withContext(Dispatchers.IO) { runCatching { TripFile.read(file) } } }
    val look = LocalLook.current
    Surface(Modifier.fillMaxSize(), color = Color.Transparent, contentColor = MaterialTheme.colorScheme.onBackground) {
        Column(Modifier.fillMaxSize().backdrop(look).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(file.nameWithoutExtension.substringBefore("_20").replace('_', ' '), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                TextButton(close) { Text("Fermer") }
            }
            val t = loaded?.getOrNull()
            when {
                loaded == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                t == null || t.times.isEmpty() -> Hint("Ce trajet est vide ou illisible.")
                else -> Trip(t, units, map, allowMap)
            }
        }
    }
}

@Composable
private fun Trip(t: TripFile, units: Units, map: Boolean, allowMap: () -> Unit) {
    var at by rememberSaveable { mutableIntStateOf(0) }
    Text(SimpleDateFormat("EEEE d MMMM yyyy, HH:mm", Locale.FRANCE).format(Date(t.times.first())) + " · " + duration(t.minutes) +
        t.km?.let { k -> units.convert(k, "km").let { (v, u) -> " · ${display((v * 10).roundToInt() / 10.0)} $u" } }.orEmpty())
    if (t.places.filterNotNull().size >= 2) {
        TripMap(t, map, t.places.getOrNull(at))
        if (!map) {
            Hint("Le fond de carte vient de l'IGN : pour l'afficher, l'appli lui demande la zone de ce trajet. Rien d'autre n'est envoyé.")
            OutlinedButton(allowMap) { Text("Afficher le fond de carte") }
        }
    } else Hint("Sans position GPS, ce trajet n'a pas de tracé.")
    if (t.times.size >= 2) Slider(at.toFloat(), { at = it.roundToInt() }, valueRange = 0f..(t.times.size - 1).toFloat())
    Hint("À ${SimpleDateFormat("HH:mm:ss", Locale.FRANCE).format(Date(t.times[at]))}. Déplace le curseur pour suivre le trajet.")
    if (t.columns.isEmpty()) return
    var chosen by rememberSaveable { mutableStateOf((t.speed ?: t.columns[0]).name) }
    var list by remember { mutableStateOf(false) }
    val c = t.columns.find { it.name == chosen } ?: t.columns[0]
    Box {
        OutlinedButton({ list = true }, Modifier.fillMaxWidth()) { Text(c.name) }
        DropdownMenu(list, { list = false }) { for (x in t.columns) DropdownMenuItem({ Text(x.name) }, { chosen = x.name; list = false }) }
    }
    fun text(v: Double) = units.convert(v, c.unit).let { (n, u) -> "${display(n)} $u".trim() }
    Card(Modifier.fillMaxWidth(), shape = CARD, colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(text(c.values[at]), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Curve(c.values, at, Modifier.fillMaxWidth().height(170.dp))
            Hint("Minimum ${text(c.known.min())}, moyenne ${text(c.known.average())}, maximum ${text(c.known.max())}")
        }
    }
}

/** Courbe entière du trajet ; un trou de mesure n'est pas relié. */
@Composable
private fun Curve(values: List<Double>, at: Int, modifier: Modifier) {
    val color = MaterialTheme.colorScheme.primary; val cursor = MaterialTheme.colorScheme.onSurface
    Canvas(modifier) {
        val known = values.filter { it.isFinite() }; if (known.isEmpty() || values.size < 2) return@Canvas
        val lo = known.min(); val span = (known.max() - lo).takeIf { it > 0 } ?: 1.0; val pen = 2.dp.toPx()
        fun p(i: Int) = Offset(size.width * i / (values.size - 1), (pen + (size.height - 2 * pen) * (1 - (values[i] - lo) / span)).toFloat())
        for (i in 1 until values.size) if (values[i - 1].isFinite() && values[i].isFinite()) drawLine(color, p(i - 1), p(i), pen, StrokeCap.Round)
        val x = size.width * at / (values.size - 1)
        drawLine(cursor.copy(alpha = 0.5f), Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
        if (values[at].isFinite()) drawCircle(cursor, 4.dp.toPx(), p(at))
    }
}

/** Tracé du trajet, du bleu (lent) au rouge (rapide), sur le Plan IGN si l'utilisateur l'a accepté. */
@Composable
private fun TripMap(t: TripFile, online: Boolean, here: Pair<Double, Double>?) {
    val source = (LocalContext.current.applicationContext as App).tiles
    val places = remember(t) { t.places.filterNotNull() }
    val tiles = remember(t) { mutableStateMapOf<Pair<Int, Int>, ImageBitmap>() }
    var missing by remember(t) { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxWidth().height(300.dp)) {
        val side = 256.dp
        val w = maxWidth / side; val h = maxHeight / side
        val z = remember(places, w) { Mercator.zoom(places, w * 0.86, h * 0.86) }; val n = 1 shl z
        val cx = (places.minOf { Mercator.x(it.second) } + places.maxOf { Mercator.x(it.second) }) / 2 * n
        val cy = (places.minOf { Mercator.y(it.first) } + places.maxOf { Mercator.y(it.first) }) / 2 * n
        val left = cx - w / 2; val top = cy - h / 2
        if (online) LaunchedEffect(t, z) {
            withContext(Dispatchers.IO) {
                for (y in floor(top).toInt()..floor(top + h).toInt()) for (x in floor(left).toInt()..floor(left + w).toInt()) {
                    val b = try { source.get(z, x, y) } catch (e: java.io.IOException) { null }
                    val image = b?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }?.asImageBitmap()
                    withContext(Dispatchers.Main) { if (image != null) tiles[x to y] = image else missing = true }
                }
                source.trim()
            }
        }
        val back = MaterialTheme.colorScheme.surfaceContainer
        val speeds = t.speed?.values; val fast = speeds?.filter { it.isFinite() }?.maxOrNull()?.coerceAtLeast(1.0) ?: 1.0
        Canvas(Modifier.fillMaxSize().clipToBounds()) {
            val s = side.toPx()
            drawRect(back)
            for ((k, image) in tiles) {
                val x = ((k.first - left) * s).roundToInt(); val y = ((k.second - top) * s).roundToInt()
                drawImage(image, dstOffset = IntOffset(x, y), dstSize = IntSize(((k.first + 1 - left) * s).roundToInt() - x, ((k.second + 1 - top) * s).roundToInt() - y))
            }
            fun p(q: Pair<Double, Double>) = Offset(((Mercator.x(q.second) * n - left) * s).toFloat(), ((Mercator.y(q.first) * n - top) * s).toFloat())
            fun each(draw: (Int, Offset, Offset) -> Unit) { for (i in 1 until t.places.size) { val a = t.places[i - 1]; val b = t.places[i]; if (a != null && b != null) draw(i, p(a), p(b)) } }
            if (tiles.isNotEmpty()) each { _, a, b -> drawLine(Color.White, a, b, 8.dp.toPx(), StrokeCap.Round) }
            each { i, a, b ->
                val v = speeds?.get(i)?.takeIf { it.isFinite() } ?: 0.0
                drawLine(lerp(Color(0xFF2F6BFF), Color(0xFFE5322D), (v / fast).toFloat().coerceIn(0f, 1f)), a, b, 5.dp.toPx(), StrokeCap.Round)
            }
            fun dot(q: Pair<Double, Double>, c: Color, r: Float) { drawCircle(Color.White, r + 2.dp.toPx(), p(q)); drawCircle(c, r, p(q)) }
            dot(places.first(), Color(0xFF1E9E4A), 5.dp.toPx()); dot(places.last(), Color(0xFF1A1F36), 5.dp.toPx())
            here?.let { dot(it, Color(0xFFFF9D2E), 7.dp.toPx()) }
        }
        if (tiles.isNotEmpty()) Surface(Modifier.align(Alignment.BottomEnd), color = Color.White.copy(alpha = 0.8f), contentColor = Color.Black) { Text("© IGN", Modifier.padding(horizontal = 6.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall) }
    }
    if (online && missing && tiles.isEmpty()) Hint("Fond de carte indisponible : pas de réseau, ou trajet hors de France.")
    else if (t.speed != null) Hint("Bleu : lent. Rouge : rapide. Point vert : départ.")
}

/** Trajets gardés sur le téléphone. */
@Composable
fun TripRow(f: File, view: () -> Unit, export: () -> Unit, delete: () -> Unit) = Card(Modifier.fillMaxWidth().clickable(onClick = view), shape = CARD, colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer)) {
    Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp)) {
        Text(f.nameWithoutExtension.replace('_', ' '), fontWeight = FontWeight.SemiBold)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Hint("${(f.length() + 1023) / 1024} Ko"); Spacer(Modifier.weight(1f))
            TextButton(view) { Text("Voir") }; TextButton(export) { Text("Exporter") }; TextButton(delete) { Text("Supprimer") }
        }
    }
}
