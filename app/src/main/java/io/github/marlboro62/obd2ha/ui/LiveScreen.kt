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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
import io.github.marlboro62.obd2ha.Edition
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

/** Démarrage sans question possible : une seule voiture prête et les autorisations déjà données. Avec plusieurs, c'est au conducteur de choisir. */
fun canStart(c: Context, config: Config) = config.vehicles.filter { usable(it, config) }.singleOrNull()?.let { it.link != LinkType.DEMO && (config.selected.isEmpty() || it.id == config.selected) } == true &&
    (!config.gps || c.granted(Manifest.permission.ACCESS_FINE_LOCATION)) &&
    (config.vehicles.none { it.link == LinkType.CLASSIC || it.link == LinkType.BLE } || bluetoothPermissions().all(c::granted))

fun display(v: Double): String = when {
    !v.isFinite() -> "—"
    v % 1.0 == 0.0 || kotlin.math.abs(v) >= 1000 -> String.format(Locale.FRANCE, "%.0f", v)
    kotlin.math.abs(v) >= 10 -> String.format(Locale.FRANCE, "%.1f", v)
    else -> String.format(Locale.FRANCE, "%.2f", v)
}

@Composable
fun LiveScreen(store: Store, config: Config, status: Status, car: Vehicle?, details: Boolean, goTo: (Int) -> Unit, headUp: () -> Unit, open: (String) -> Unit) {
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
    fun start() { if (config.gps && !context.granted(Manifest.permission.ACCESS_FINE_LOCATION)) explainGps = true else launch() }
    if (explainGps) AlertDialog(
        onDismissRequest = { explainGps = false },
        title = { Text("Position du véhicule") },
        text = { Text("${Edition.name} recueille la position de ton téléphone, même quand l'appli est fermée, que tu ne l'utilises pas ou que l'écran est éteint, entre Démarrer et Arrêter.\n\nElle sert à situer la voiture dans ton Home Assistant, à signaler les zones de danger, et à détecter un accident puis dire où il a eu lieu." + (if (Edition.lite) "" else " Si tu actives les limitations de vitesse, elle part aussi au service qui les donne.") + "\n\nElle est envoyée à ton Home Assistant et à personne d'autre pendant le trajet" + (if (Edition.lite) "." else ", sauf ces limitations.") + " L'envoi s'arrête quand tu appuies sur Arrêter.") },
        confirmButton = { TextButton({ explainGps = false; launch() }) { Text("Continuer") } },
        dismissButton = { TextButton({ explainGps = false; store.update { it.copy(gps = false) }; ObdService.start(context) }) { Text("Sans position") } },
    )

    val tick = ticker(status.running)
    val pids: List<Pid> = remember(status.groups) { if (status.groups.isEmpty()) emptyList() else status.groups.flatMap { it.pids } + Reader.VOLTAGE }
    val board = remember(pids, car?.pinned) { Board(pids, car?.pinned.orEmpty()) }
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    pids.find { Readings.id(it) == opened }?.let { p -> Detail(p, board, config, car, tick, { opened = null }) { ids -> store.update { c -> c.copy(vehicles = c.vehicles.map { if (it.id == car?.id) it.copy(pinned = ids) else it }) } } }

    val look = LocalLook.current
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
                if (status.speeding == null) status.road?.let { RoadCard(it) }
                if (config.limits == null && config.gps && config.zones && config.vehicles.any { usable(it, config) }) AskLimits { on -> store.update { it.copy(limits = on) } }
                val ready = config.vehicles.filter { usable(it, config) }
                val incomplete = config.vehicles.firstOrNull { !it.ready }
                if (ready.isEmpty() && incomplete != null) {
                    Hint("Il manque l'adaptateur OBD2 ou le nom de la voiture.")
                    Button({ open(incomplete.id) }, Modifier.fillMaxWidth()) { Text("Régler ${incomplete.name.ifBlank { "la voiture" }}") }
                } else if (ready.isEmpty()) {
                    Hint("Ajoute une voiture et son adaptateur OBD2 pour commencer.")
                    Button({ goTo(1) }, Modifier.fillMaxWidth()) { Text("Ajouter une voiture") }
                } else {
                    if (!status.running && ready.size > 1) Text("Quelle voiture prends-tu ?", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    if (!status.running) Garage(ready, config.selected) { id -> if (id != null) store.update { it.copy(selected = id) }; start() }
                    if (config.vehicles.count { it.named } > 1 && config.selected.isEmpty()) Hint("En automatique, la position part une fois la voiture reconnue. Choisis une voiture pour l'envoyer tout de suite.")
                    // Une voiture choisie : le manque d'une autre ne la concerne pas
                    val missing = if (config.selected.isEmpty()) incomplete else config.vehicles.find { it.id == config.selected && !it.ready }
                    if (missing != null && missing.named) {
                        Hint("${missing.name} n'a pas encore d'adaptateur : seule sa position sera envoyée.")
                        OutlinedButton({ open(missing.id) }) { Text("Choisir l'adaptateur") }
                    }
                    if (!status.running && config.url.isBlank()) {
                        Hint("Home Assistant n'est pas encore relié : les mesures resteront sur le téléphone.")
                        OutlinedButton({ goTo(2) }) { Text("Relier Home Assistant") }
                    }
                    if (!status.running) Button({ start() }, Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text("Démarrer") }
                }
                if (status.running && (board.speed != null || board.rpm != null)) Hero(board, config, car, tick)
                if (status.running) Trip(pids, config, tick, headUp) { ObdService.stop(context) }
                if (status.running && car?.link == LinkType.DEMO) DemoCrash { tryAlert(context.applicationContext as io.github.marlboro62.obd2ha.App) }
                if (!status.running && !config.crashSeen && config.crash && ready.isNotEmpty()) CrashIntro({ goTo(2) }) { store.update { it.copy(crashSeen = true) } }
                if (status.running && config.cam) CamBar(store, config, tick)
                UploadBar(card = true)
                val vpn by (context.applicationContext as io.github.marlboro62.obd2ha.App).vpn.state.collectAsStateWithLifecycle()
                val lines = listOf(status.adapter, status.car, status.ha, status.gps, vpn)
                if ((status.running && details) || lines.any { it.light == Light.WAIT || it.light == Light.ERROR }) Card(Modifier.fillMaxWidth(), shape = CARD) {
                    Column(Modifier.padding(16.dp)) {
                        StateLine("Adaptateur", status.adapter)
                        StateLine("Voiture", status.car)
                        StateLine("Home Assistant", status.ha)
                        StateLine("Position", status.gps)
                        if (vpn.text.isNotEmpty()) StateLine("VPN", vpn)
                        if (status.sent > 0) Hint("Envois réussis : ${status.sent}")
                    }
                }
            }
        }
        fun scaled(p: Pid) = Scale.of(p.name, p.unit) != null
        val tyre = board.wheels.isNotEmpty()
        // Mesures montrées dans une rangée à part ou en cadran, pour ne pas les répéter plus bas
        val apart = when (look) {
            Look.NIGHT -> board.top.filter { scaled(it) && Kind.of(it) != Kind.FUEL }.take(3)
            Look.DIALS -> board.top.filter(::scaled).let { d ->
                // Avec la vitesse, les cadrans vont par deux
                val odd = (d.size + if (board.rpm != null && board.speed != null) 1 else 0) % 2 == 1
                if (odd) d + listOfNotNull(board.groups.values.flatten().firstOrNull(::scaled)) else d
            }
            else -> emptyList()
        }
        val top = board.top - apart.toSet()
        if (look == Look.NIGHT && apart.isNotEmpty()) item(key = "jauges", span = { GridItemSpan(maxLineSpan) }) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { for (p in apart) Tile(p, board, config, tick, Shape.MINI, Modifier.weight(1f)) { opened = Readings.id(p) } }
        }
        if (look == Look.DIALS) {
            if (board.rpm != null) board.speed?.let { p -> item(key = "vitesse") { Tile(p, board, config, tick) { opened = Readings.id(p) } } }
            items(apart, key = { Readings.id(it) }) { p -> Tile(p, board, config, tick) { opened = Readings.id(p) } }
        }
        val full = look == Look.DIALS
        items(top, key = { Readings.id(it) }, span = { p -> GridItemSpan(if (full || look == Look.NIGHT && !tyre && p === top.last() && top.size % 2 == 1) maxLineSpan else 1) }) { p -> Tile(p, board, config, tick) { opened = Readings.id(p) } }
        if (tyre) item(key = "pneus", span = { GridItemSpan(if (full || look == Look.NIGHT && top.size % 2 == 0) maxLineSpan else 1) }) { TyreTile(board, config, tick) { goTo(3) } }
        for ((kind, all) in board.groups) {
            val list = all - apart.toSet(); if (list.isEmpty()) continue
            item(key = kind.name, span = { GridItemSpan(maxLineSpan) }) { Section(kind.label) }
            items(list, key = { Readings.id(it) }, span = { GridItemSpan(if (full) maxLineSpan else 1) }) { p -> Tile(p, board, config, tick, if (full) Shape.LINE else Shape.TILE) { opened = Readings.id(p) } }
        }
    }
}

/** La démo d'urgence : l'écran d'alerte complet, sans accident. Un seul bouton, pour laisser la place aux mesures. */
@Composable
private fun DemoCrash(start: () -> Unit) = Button(start, Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(Color(0xFFD50000), Color.White)) { Text("Démo d'urgence : simuler un accident") }

/** Montré une fois : la détection est active d'office. */
@Composable
private fun CrashIntro(settings: () -> Unit, seen: () -> Unit) = Card(Modifier.fillMaxWidth(), shape = CARD) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Détection d'accident active", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Hint("Après un choc suivi d'un arrêt, le téléphone affiche SOS. Sans réponse en 30 secondes, Home Assistant prévient tes proches avec la position. Choisis ton contact, ou coupe la détection, dans Réglages > Accident et SOS. C'est une aide en plus, pas un système de secours.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { TextButton({ seen(); settings() }) { Text("Ouvrir les réglages") }; TextButton(seen) { Text("Compris") } }
    }
}

/** Vitesse et régime en grand, dans l'habillage choisi. */
@Composable
private fun Hero(board: Board, config: Config, car: Vehicle?, tick: Long) {
    fun gauge(p: Pid, label: String, max: Double, red: Double?): Gauge {
        val r = Live.readings.get(p)
        val (v, u) = config.units.convert(r?.value ?: Double.NaN, p.unit)
        return Gauge(label, v, u, config.units.convert(max, p.unit).first, r == null || tick - r.at > 30_000, red)
    }
    val limit = car?.profile?.maxRpm
    Hero(LocalLook.current, config.accent, board.speed?.let { gauge(it, "Vitesse", 240.0, null) }, board.rpm?.let { gauge(it, "Régime", limit?.let { m -> kotlin.math.ceil(m / 1000) * 1000 } ?: 7000.0, limit?.times(0.9)) })
}

@Composable
private fun Trip(pids: List<Pid>, config: Config, tick: Long, headUp: () -> Unit, stop: () -> Unit) = Card(Modifier.fillMaxWidth(), shape = CARD, colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer)) {
    Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        val p = pids.find { it.key == TripComputer.TRIP_KM.key }
        val (v, u) = config.units.convert(tick.let { p?.let { Live.readings.get(it) }?.value ?: 0.0 }, "km")
        Column(Modifier.weight(1f)) { Hint("Trajet en cours"); if (p != null) Text("${display(v)} $u", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold) }
        var locked by remember { mutableStateOf(false) }
        if (locked) LockedDialog("Tête haute", "La vitesse en grand et en miroir, à lire dans le reflet du pare-brise, téléphone posé sur la planche de bord.") { locked = false }
        TextButton({ if (Edition.lite) locked = true else headUp() }) { Text(if (Edition.lite) "🔒 Tête haute" else "Tête haute") }
        Button(stop, Modifier.heightIn(min = 52.dp), colors = when (LocalLook.current) {
            Look.NIGHT -> ButtonDefaults.buttonColors(Color(0xFFD92F3E), Color.White)
            Look.DIALS -> ButtonDefaults.buttonColors()
            else -> ButtonDefaults.buttonColors(MaterialTheme.colorScheme.inverseSurface, MaterialTheme.colorScheme.inverseOnSurface)
        }) { Text("Arrêter") }
    }
}

private enum class Shape { TILE, MINI, LINE }

@Composable
private fun Tile(p: Pid, board: Board, config: Config, tick: Long, shape: Shape = Shape.TILE, modifier: Modifier = Modifier, open: () -> Unit) {
    val r = tick.let { Live.readings.get(p) }
    val (value, unit) = config.units.convert(r?.value ?: Double.NaN, p.unit)
    val old = r == null || tick - r.at > 30_000; val past = Live.readings.history(p); val name = board.name(p)
    val scale = (if (p === board.speed) Scale(0.0, 240.0) else Scale.of(p.name, p.unit))?.convert(config.units, p.unit)
    when {
        shape == Shape.MINI && scale != null -> NightMini(name, Kind.of(p), value, unit, old, scale, modifier, open)
        shape == Shape.LINE -> SegmentLine(name, value, unit, old, past, scale, open)
        else -> ValueTile(LocalLook.current, if (p === board.speed) "Vitesse" else name, Kind.of(p), value, unit, old, past, scale, open)
    }
}

@Composable
private fun TyreTile(board: Board, config: Config, tick: Long, open: () -> Unit) {
    val low = tick.let { bars(board.wheels) }.minByOrNull { it.value }?.key
    val p = low?.pressure ?: board.wheels.firstNotNullOf { it.pressure }
    val r = Live.readings.get(p)
    val (value, unit) = config.units.convert(r?.value ?: Double.NaN, p.unit)
    ValueTile(LocalLook.current, "Pneu le plus bas", Kind.AIR, value, unit, r == null || tick - r.at > 120_000, Live.readings.history(p), null, open)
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
            if (past.size >= 2) Hint("Dernière minute : de ${text(past.min())} à ${text(past.max())}")
            Live.readings.extremes(p)?.let { (lo, hi) -> Text("Depuis le départ : de ${text(lo)} à ${text(hi)}") }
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
