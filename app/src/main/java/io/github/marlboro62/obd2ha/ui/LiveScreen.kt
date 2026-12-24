package io.github.marlboro62.obd2ha.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import io.github.marlboro62.obd2ha.core.Board
import io.github.marlboro62.obd2ha.core.HaSender
import io.github.marlboro62.obd2ha.core.Kind
import io.github.marlboro62.obd2ha.core.Readings
import io.github.marlboro62.obd2ha.core.TripComputer
import io.github.marlboro62.obd2ha.service.Light
import io.github.marlboro62.obd2ha.core.LinkType
import io.github.marlboro62.obd2ha.core.Vehicle
import io.github.marlboro62.obd2ha.core.Pid
import io.github.marlboro62.obd2ha.core.Reader
import io.github.marlboro62.obd2ha.data.Config
import io.github.marlboro62.obd2ha.data.Store
import io.github.marlboro62.obd2ha.service.Live
import io.github.marlboro62.obd2ha.service.ObdService
import io.github.marlboro62.obd2ha.service.Status
import java.util.Locale

fun Context.granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED
fun bluetoothPermissions() = if (Build.VERSION.SDK_INT >= 31) listOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN) else emptyList()

/** De quoi démarrer : un adaptateur, ou au moins une position à envoyer. */
fun usable(v: Vehicle, config: Config) = v.ready || (v.named && config.gps && HaSender.problem(config.url) == null)

/** Démarrage sans question possible : une voiture prête et les autorisations déjà données. */
fun canStart(c: Context, config: Config) = config.vehicles.any { it.link != LinkType.DEMO && usable(it, config) } &&
    (!config.gps || c.granted(Manifest.permission.ACCESS_FINE_LOCATION)) &&
    (config.vehicles.none { it.link == LinkType.CLASSIC || it.link == LinkType.BLE } || bluetoothPermissions().all(c::granted))

fun display(v: Double): String = when {
    !v.isFinite() -> "—"
    v % 1.0 == 0.0 || kotlin.math.abs(v) >= 1000 -> String.format(Locale.FRANCE, "%.0f", v)
    kotlin.math.abs(v) >= 10 -> String.format(Locale.FRANCE, "%.1f", v)
    else -> String.format(Locale.FRANCE, "%.2f", v)
}

@Composable
fun LiveScreen(store: Store, config: Config, status: Status, car: Vehicle?, details: Boolean, goTo: (Int) -> Unit, open: (String) -> Unit) {
    val context = LocalContext.current
    var explainGps by rememberSaveable { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val needsBluetooth = config.vehicles.any { it.link == LinkType.CLASSIC || it.link == LinkType.BLE }
        if (!needsBluetooth || bluetoothPermissions().all(context::granted)) ObdService.start(context)
        else Live.set { s -> s.copy(adapter = io.github.marlboro62.obd2ha.service.Line(io.github.marlboro62.obd2ha.service.Light.ERROR, "Autorise « Appareils à proximité » pour OBD2HA dans les réglages Android")) }
    }
    fun launch() {
        val wanted = buildList {
            if (config.vehicles.any { it.link == LinkType.CLASSIC || it.link == LinkType.BLE }) addAll(bluetoothPermissions())
            if (config.gps) { add(Manifest.permission.ACCESS_FINE_LOCATION); add(Manifest.permission.ACCESS_COARSE_LOCATION) }
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filterNot(context::granted)
        if (wanted.isEmpty()) ObdService.start(context) else ask.launch(wanted.toTypedArray())
    }
    if (explainGps) AlertDialog(
        onDismissRequest = { explainGps = false },
        title = { Text("Position du véhicule") },
        text = { Text("OBD2HA envoie la position du téléphone à ton Home Assistant dès le démarrage, même sans adaptateur et écran éteint. Home Assistant sait ainsi si la voiture est à la maison ou en déplacement. Elle ne va nulle part ailleurs, et s'arrête quand tu appuies sur Arrêter.") },
        confirmButton = { TextButton({ explainGps = false; launch() }) { Text("Continuer") } },
        dismissButton = { TextButton({ explainGps = false; store.update { it.copy(gps = false) }; ObdService.start(context) }) { Text("Sans position") } },
    )

    val tick = ticker(status.running)
    val pids: List<Pid> = remember(status.groups) { if (status.groups.isEmpty()) emptyList() else status.groups.flatMap { it.pids } + Reader.VOLTAGE }
    val board = remember(pids, car?.pinned) { Board(pids, car?.pinned.orEmpty()) }
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    pids.find { Readings.id(it) == opened }?.let { p -> Detail(p, board, config, car, tick, { opened = null }) { ids -> store.update { c -> c.copy(vehicles = c.vehicles.map { if (it.id == car?.id) it.copy(pinned = ids) else it }) } } }

    LazyVerticalGrid(
        GridCells.Adaptive(156.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (status.danger) ColorCard(Kind.TEMP.colors()) {
                    Text("Zone de danger", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text("Prudence, adapte ta vitesse", style = MaterialTheme.typography.bodyLarge)
                }
                val ready = config.vehicles.filter { usable(it, config) }
                val incomplete = config.vehicles.firstOrNull { !it.ready }
                if (ready.isEmpty() && incomplete != null) {
                    Hint("Il manque l'adaptateur OBD2 ou le nom de la voiture.")
                    Button({ open(incomplete.id) }, Modifier.fillMaxWidth()) { Text("Régler ${incomplete.name.ifBlank { "la voiture" }}") }
                } else if (ready.isEmpty()) {
                    Hint("Ajoute une voiture et son adaptateur OBD2 pour commencer.")
                    Button({ goTo(1) }, Modifier.fillMaxWidth()) { Text("Ajouter une voiture") }
                } else {
                    if (!status.running && ready.size > 1) VehicleChoice(store, config)
                    if (config.vehicles.count { it.named } > 1 && config.selected.isEmpty()) Hint("En automatique, la position part une fois la voiture reconnue. Choisis une voiture pour l'envoyer tout de suite.")
                    if (incomplete != null && incomplete.named) {
                        Hint("${incomplete.name} n'a pas encore d'adaptateur : seule sa position sera envoyée.")
                        OutlinedButton({ open(incomplete.id) }) { Text("Choisir l'adaptateur") }
                    }
                    if (!status.running && config.url.isBlank()) {
                        Hint("Home Assistant n'est pas encore relié : les mesures resteront sur le téléphone.")
                        OutlinedButton({ goTo(2) }) { Text("Relier Home Assistant") }
                    }
                    if (!status.running) Button({ if (config.gps && !context.granted(Manifest.permission.ACCESS_FINE_LOCATION)) explainGps = true else launch() }, Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text("Démarrer") }
                }
                if (status.running && (board.speed != null || board.rpm != null)) Hero(board, config, car, tick)
                if (status.running) Trip(pids, config, tick) { ObdService.stop(context) }
                val lines = listOf(status.adapter, status.car, status.ha, status.gps)
                if ((status.running && details) || lines.any { it.light == Light.WAIT || it.light == Light.ERROR }) Card(Modifier.fillMaxWidth(), shape = CARD) {
                    Column(Modifier.padding(16.dp)) {
                        StateLine("Adaptateur", status.adapter)
                        StateLine("Voiture", status.car)
                        StateLine("Home Assistant", status.ha)
                        StateLine("Position", status.gps)
                        if (status.sent > 0) Hint("Envois réussis : ${status.sent}")
                    }
                }
            }
        }
        items(board.top, key = { Readings.id(it) }) { p -> Tile(p, board, config, tick) { opened = Readings.id(p) } }
        if (board.wheels.isNotEmpty()) item(key = "pneus") { TyreTile(board, config, tick) { goTo(3) } }
        for ((kind, list) in board.groups) {
            item(key = kind.name, span = { GridItemSpan(maxLineSpan) }) { Section(kind.label) }
            items(list, key = { Readings.id(it) }) { p -> Tile(p, board, config, tick) { opened = Readings.id(p) } }
        }
    }
}

/** Vitesse et régime en grand. */
@Composable
private fun Hero(board: Board, config: Config, car: Vehicle?, tick: Long) = Surface(Modifier.fillMaxWidth(), shape = CARD, color = Color.Transparent, contentColor = Color.White) {
    @Composable fun Number(p: Pid, big: Boolean, side: Alignment.Horizontal) = Column(horizontalAlignment = side) {
        val r = Live.readings.get(p); val old = r == null || tick - r.at > 30_000
        val (v, u) = config.units.convert(r?.value ?: Double.NaN, p.unit)
        Text(if (p === board.speed) "Vitesse" else "Régime", style = MaterialTheme.typography.bodyMedium)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(if (v.isFinite()) String.format(Locale.FRANCE, "%.0f", v) else "—", fontSize = if (big) 72.sp else 32.sp, lineHeight = if (big) 76.sp else 38.sp, fontWeight = FontWeight.Bold, modifier = Modifier.alpha(if (old) 0.6f else 1f))
            Text(if (u == "rpm") " tr/min" else " $u", Modifier.padding(bottom = if (big) 12.dp else 5.dp), style = if (big) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium)
        }
    }
    Column(Modifier.background(Brush.linearGradient(heroColors(config.accent))).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
            board.speed?.let { Number(it, true, Alignment.Start) }
            board.rpm?.let { Number(it, board.speed == null, Alignment.End) }
        }
        board.rpm?.let { p ->
            val limit = car?.profile?.maxRpm
            val r = Live.readings.get(p)?.takeIf { tick - it.at <= 30_000 && it.value.isFinite() }
            val share = ((r?.value ?: 0.0) / (limit ?: 7000.0)).toFloat().coerceIn(0f, 1f)
            Box(Modifier.fillMaxWidth().height(14.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.25f))) {
                Box(Modifier.fillMaxWidth(share).fillMaxHeight().clip(CircleShape).background(if (limit != null && share >= 0.9f) Color(0xFFFFB4AB) else Color.White))
            }
        }
    }
}

@Composable
private fun Trip(pids: List<Pid>, config: Config, tick: Long, stop: () -> Unit) = Card(Modifier.fillMaxWidth(), shape = CARD, colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer)) {
    Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        val p = pids.find { it.key == TripComputer.TRIP_KM.key }
        val (v, u) = config.units.convert(tick.let { p?.let { Live.readings.get(it) }?.value ?: 0.0 }, "km")
        Column(Modifier.weight(1f)) { Hint("Trajet en cours"); if (p != null) Text("${display(v)} $u", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold) }
        Button(stop, Modifier.heightIn(min = 52.dp), colors = ButtonDefaults.buttonColors(MaterialTheme.colorScheme.inverseSurface, MaterialTheme.colorScheme.inverseOnSurface)) { Text("Arrêter") }
    }
}

@Composable
private fun Tile(p: Pid, board: Board, config: Config, tick: Long, open: () -> Unit) {
    val r = tick.let { Live.readings.get(p) }
    val (value, unit) = config.units.convert(r?.value ?: Double.NaN, p.unit)
    ValueTile(board.name(p), Kind.of(p), value, unit, r == null || tick - r.at > 30_000, Live.readings.history(p), open)
}

@Composable
private fun TyreTile(board: Board, config: Config, tick: Long, open: () -> Unit) {
    val low = tick.let { bars(board.wheels) }.minByOrNull { it.value }?.key
    val p = low?.pressure ?: board.wheels.firstNotNullOf { it.pressure }
    val r = Live.readings.get(p)
    val (value, unit) = config.units.convert(r?.value ?: Double.NaN, p.unit)
    ValueTile("Pneu le plus bas", Kind.AIR, value, unit, r == null || tick - r.at > 120_000, Live.readings.history(p), open)
}

@Composable
private fun ValueTile(name: String, kind: Kind, value: Double, unit: String, old: Boolean, past: List<Double>, open: () -> Unit) {
    val (back, front) = kind.colors()
    Card(open, shape = CARD, colors = CardDefaults.cardColors(back, front)) {
        Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 12.dp).heightIn(min = 104.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Text(name, style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(Modifier.alpha(if (old) 0.55f else 1f), verticalAlignment = Alignment.Bottom) {
                Text(display(value), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                if (unit.isNotEmpty()) Text(" $unit", Modifier.padding(bottom = 4.dp), style = MaterialTheme.typography.bodyMedium)
            }
            Spark(past, front, Modifier.fillMaxWidth().height(26.dp))
        }
    }
}

/** Une mesure en grand, avec de quoi l'épingler en haut de l'écran. */
@Composable
private fun Detail(p: Pid, board: Board, config: Config, car: Vehicle?, tick: Long, dismiss: () -> Unit, pin: (List<String>) -> Unit) {
    val id = Readings.id(p); val pinned = car?.pinned.orEmpty()
    val past = tick.let { Live.readings.history(p) }
    fun text(v: Double) = config.units.convert(v, p.unit).let { (n, u) -> "${display(n)} $u".trim() }
    AlertDialog(dismiss, { TextButton(dismiss) { Text("Fermer") } }, title = { Text(board.name(p)) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(text(Live.readings.get(p)?.value ?: Double.NaN), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold, color = Kind.of(p).colors().second)
            Spark(past, Kind.of(p).colors().second, Modifier.fillMaxWidth().height(110.dp))
            if (past.size >= 2) Hint("Dernières valeurs : de ${text(past.min())} à ${text(past.max())}")
        }
    }, dismissButton = {
        if (car != null) {
            if (id in pinned) TextButton({ pin(pinned - id); dismiss() }) { Text("Ne plus épingler") }
            // La première fois, les mesures proposées d'office restent en place
            else TextButton({ pin(pinned.ifEmpty { board.top.map(Readings::id) }.minus(id) + id); dismiss() }) { Text("Épingler en haut") }
        }
    })
}

/** État en un coup d'œil ; un appui montre le détail. */
@Composable
fun StatePill(status: Status, click: () -> Unit) {
    val light = status.car.light.takeIf { it != Light.OFF } ?: status.adapter.light.takeIf { it != Light.OFF } ?: Light.WAIT
    val color = light.color()
    Surface(click, shape = CircleShape, color = color.copy(alpha = 0.15f), contentColor = color) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Box(Modifier.size(9.dp).background(color, CircleShape))
            Text(when (light) { Light.OK -> "Connectée"; Light.ERROR -> "Problème"; else -> "Connexion" }, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun VehicleChoice(store: Store, config: Config) {
    var open by remember { mutableStateOf(false) }
    val name = config.vehicles.find { it.id == config.selected }?.name ?: "Automatique (premier adaptateur qui répond)"
    Box {
        OutlinedButton({ open = true }, Modifier.fillMaxWidth()) { Text("Voiture : $name") }
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem({ Text("Automatique") }, { open = false; store.update { it.copy(selected = "") } })
            config.vehicles.filter { usable(it, config) }.forEach { v -> DropdownMenuItem({ Text(v.name) }, { open = false; store.update { it.copy(selected = v.id) } }) }
        }
    }
}
