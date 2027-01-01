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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.core.content.ContextCompat
import io.github.marlboro62.obd2ha.core.Board
import io.github.marlboro62.obd2ha.core.HaSender
import io.github.marlboro62.obd2ha.core.DialShape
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

/** Démarrage sans question possible : la voiture est prête et les autorisations déjà données. */
fun canStart(c: Context, config: Config) = config.vehicles.filter { usable(it, config) }.singleOrNull()?.let { it.link != LinkType.DEMO && (config.selected.isEmpty() || it.id == config.selected) } == true &&
    (!config.gps || c.granted(Manifest.permission.ACCESS_FINE_LOCATION)) &&
    (config.vehicles.none { it.link == LinkType.CLASSIC || it.link == LinkType.BLE } || bluetoothPermissions().all(c::granted))

/** Autant de décimales qu'un vrai tableau de bord : aucune pour un régime ou une température, deux pour une pression de pneu. */
fun display(v: Double, unit: String = ""): String {
    if (!v.isFinite()) return "—"
    val decimals = when {
        v % 1.0 == 0.0 || kotlin.math.abs(v) >= 1000 || unit in WHOLE -> 0
        unit in TENTHS -> 1
        unit in HUNDREDTHS || kotlin.math.abs(v) < 10 -> 2
        else -> 1
    }
    return String.format(Locale.FRANCE, "%.${decimals}f", v).let { if (it == "-0") "0" else it }
}
private val WHOLE = setOf("rpm", "tr/min", "km/h", "mph", "°C", "°F", "mbar", "hPa", "kPa", "Nm", "W", "Ohm", "Ω", "µs", "μs", "min", "j", "mm")
private val TENTHS = setOf("%", "km", "mi", "L", "L/h", "L/min", "L/100 km", "kg/h", "g/s", "mg/cp", "°", "°vil", "psi")
private val HUNDREDTHS = setOf("V", "bar", "ms", "€")

@Composable
fun LiveScreen(store: Store, config: Config, status: Status, car: Vehicle?, details: Boolean, goTo: (Int) -> Unit, quit: () -> Unit, open: (String) -> Unit) {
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
            if (config.gps && !config.demo) { add(Manifest.permission.ACCESS_FINE_LOCATION); add(Manifest.permission.ACCESS_COARSE_LOCATION) }
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filterNot(context::granted)
        if (wanted.isEmpty()) ObdService.start(context) else ask.launch(wanted.toTypedArray())
    }
    fun start() { if (config.gps && !config.demo && !context.granted(Manifest.permission.ACCESS_FINE_LOCATION)) explainGps = true else launch() }
    if (explainGps) AlertDialog(
        onDismissRequest = { explainGps = false },
        title = { Text("Position du véhicule") },
        text = { Text("${Edition.NAME} recueille la position de ton téléphone, même quand l'appli est fermée, que tu ne l'utilises pas ou que l'écran est éteint, entre Démarrer et Arrêter.\n\nElle sert à situer la voiture dans ton Home Assistant, à signaler les zones de danger, les accidents et les travaux sur ta route, et à détecter un accident puis dire où il a eu lieu.\n\nElle est envoyée à ton Home Assistant et à personne d'autre pendant le trajet, sauf si tu ouvres la carte : le service qui la dessine voit la zone affichée. L'envoi s'arrête quand tu appuies sur Arrêter.") },
        confirmButton = { TextButton({ explainGps = false; launch() }) { Text("Continuer") } },
        dismissButton = { TextButton({ explainGps = false; store.update { it.copy(gps = false) }; ObdService.start(context) }) { Text("Sans position") } },
    )

    var journal by rememberSaveable { mutableStateOf(false) }
    if (journal) Journal { journal = false }
    val tick = ticker(status.running)
    val pids: List<Pid> = remember(status.groups) { if (status.groups.isEmpty()) emptyList() else status.groups.flatMap { it.pids } + Reader.VOLTAGE }
    val board = remember(pids, car?.pinned) { Board(pids, car?.pinned.orEmpty()) }
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    // « » : la liste des mesures ; sinon le cadran en cours de réglage
    var styling by rememberSaveable { mutableStateOf<String?>(null) }
    pids.find { Readings.id(it) == opened }?.let { p -> Detail(p, board, config, car, tick, { opened = null }, { opened = null; styling = Readings.id(p) }) { ids -> store.update { c -> c.copy(vehicles = c.vehicles.map { if (it.id == car?.id) it.copy(pinned = ids) else it }) } } }

    val look = LocalLook.current; val mine = LocalMine.current
    if (car != null && styling != null && status.running) {
        val p = pids.find { Readings.id(it) == styling }
        if (p == null) DialList(board, car, pids, { if (it === board.speed) "Vitesse" else if (it === board.rpm) "Régime moteur" else it.name }, { styling = null }) { styling = Readings.id(it) }
        else DialEditor(p, if (p === board.speed) "Vitesse" else if (p === board.rpm) "Régime moteur" else p.name, p === board.rpm || p === board.speed, p === board.speed, config, car.dials[Readings.id(p)], tick, { styling = "" }) { d ->
            store.update { c -> c.copy(vehicles = c.vehicles.map { v -> if (v.id == car.id) v.copy(dials = if (d == null) v.dials - Readings.id(p) else v.dials + (Readings.id(p) to d)) else v }) }
        }
        return
    }
    fun dial(p: Pid) = car?.dials?.get(Readings.id(p))
    fun shaped(p: Pid) = dial(p)?.let { it.shape != DialShape.THEME || it.wide } == true
    // Le compteur à aiguille ne montre que le régime : la vitesse a alors son propre cadran
    val needles = look == Look.DIALS || look == Look.MINE && mine.hero == DialShape.NEEDLE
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
                    if (!status.running) CarTile(ready[0].name) { start() }
                    if (incomplete != null && incomplete.named) {
                        Hint("${incomplete.name} n'a pas encore d'adaptateur : seule sa position sera envoyée.")
                        OutlinedButton({ open(incomplete.id) }) { Text("Choisir l'adaptateur") }
                    }
                    if (!status.running && config.url.isBlank()) {
                        Hint("Home Assistant n'est pas encore relié : les mesures resteront sur le téléphone.")
                        OutlinedButton({ goTo(2) }) { Text("Relier Home Assistant") }
                    }
                }
                if (!status.running) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (ready.isNotEmpty()) Command("Démarrer", Color(0xFF2E7D32), Modifier.weight(1f)) { start() }
                    Command("Quitter", Color(0xFFC62828), Modifier.weight(1f), quit)
                    Command("Journal", Color(0xFF1565C0), Modifier.weight(1f)) { journal = true }
                }
                CrashNote(context.applicationContext as io.github.marlboro62.obd2ha.App) { journal = true }
                if (status.running && (board.speed != null || board.rpm != null)) Hero(board, config, car, tick)
                if (status.running) Trip(pids, config, tick) { ObdService.stop(context) }
                if (status.running) Command("Journal en direct", Color(0xFF1565C0), Modifier.fillMaxWidth()) { journal = true }
                val app = context.applicationContext as io.github.marlboro62.obd2ha.App
                if (status.running && config.gps && app.canReport) Button({ app.reportDanger() }, Modifier.fillMaxWidth().heightIn(min = 64.dp), colors = ButtonDefaults.buttonColors(Color(0xFFFFB300), Color.Black)) { Text("Signaler un danger", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) }
                ReportNote(app)
                if (status.running && car?.link == LinkType.DEMO) DemoCrash { tryAlert(context.applicationContext as io.github.marlboro62.obd2ha.App) }
                if (!status.running && !config.crashSeen && config.crash && ready.isNotEmpty()) CrashIntro({ goTo(2) }) { store.update { it.copy(crashSeen = true) } }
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
        fun scaled(p: Pid) = !shaped(p) && scaleOf(p, false, dial(p)) != null
        fun span(p: Pid, wide: Boolean) = if (dial(p)?.wide == true) true else if (shaped(p)) false else wide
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
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { for (p in apart) Tile(p, board, config, car, tick, Shape.MINI, Modifier.weight(1f)) { opened = Readings.id(p) } }
        }
        if (needles) {
            if (board.rpm != null) board.speed?.let { p -> item(key = "vitesse", span = { GridItemSpan(if (look == Look.MINE) maxLineSpan else 1) }) { Tile(p, board, config, car, tick) { opened = Readings.id(p) } } }
            items(apart, key = { Readings.id(it) }) { p -> Tile(p, board, config, car, tick) { opened = Readings.id(p) } }
        }
        val full = look == Look.DIALS
        items(top, key = { Readings.id(it) }, span = { p -> GridItemSpan(if (span(p, full || look == Look.NIGHT && p === top.last() && top.size % 2 == 1)) maxLineSpan else 1) }) { p -> Tile(p, board, config, car, tick) { opened = Readings.id(p) } }
        for ((kind, all) in board.groups) {
            val list = all - apart.toSet(); if (list.isEmpty()) continue
            item(key = kind.name, span = { GridItemSpan(maxLineSpan) }) { Section(kind.label) }
            items(list, key = { Readings.id(it) }, span = { p -> GridItemSpan(if (span(p, full)) maxLineSpan else 1) }) { p -> Tile(p, board, config, car, tick, if (full) Shape.LINE else Shape.TILE) { opened = Readings.id(p) } }
        }
        if (status.running && car != null && pids.isNotEmpty()) item(key = "cadrans", span = { GridItemSpan(maxLineSpan) }) { OutlinedButton({ styling = "" }, Modifier.fillMaxWidth()) { Text("Personnaliser les cadrans") } }
    }
}

/** La démo d'urgence : l'écran d'alerte complet, sans accident. Un seul bouton, pour laisser la place aux mesures. */
@Composable
private fun DemoCrash(start: () -> Unit) = Button(start, Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(Color(0xFFD50000), Color.White)) { Text("Démo d'urgence : simuler un accident") }

/** Après un plantage : la trace est dans le journal, prête à être copiée. */
@Composable
private fun CrashNote(app: io.github.marlboro62.obd2ha.App, journal: () -> Unit) {
    val crashed by app.crashed.collectAsStateWithLifecycle()
    if (crashed) Card(Modifier.fillMaxWidth(), shape = CARD) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("L'appli s'est fermée toute seule", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Hint("Le journal montre l'erreur. Pour aider à la corriger, ouvre-le, appuie sur Copier et envoie le texte. Rien ne part sans toi.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { TextButton(journal) { Text("Ouvrir le journal") }; TextButton({ app.lastCrash.forget(); app.crashed.value = false }) { Text("Compris") } }
        }
    }
}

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
        val r = Live.readings.get(p); val d = car?.dials?.get(Readings.id(p))
        val (v, u) = config.units.convert(r?.value ?: Double.NaN, p.unit)
        return Gauge(label, v, u, config.units.convert(d?.max ?: max, p.unit).first, r == null || tick - r.at > 30_000, (d?.red ?: red)?.let { config.units.convert(it, p.unit).first })
    }
    Hero(LocalLook.current, config.accent, LocalMine.current, board.speed?.let { gauge(it, "Vitesse", 240.0, null) }, board.rpm?.let { gauge(it, "Régime", 7000.0, null) }, live = true)
}

@Composable
private fun Trip(pids: List<Pid>, config: Config, tick: Long, stop: () -> Unit) = Card(Modifier.fillMaxWidth(), shape = CARD, colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer)) {
    Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        val p = pids.find { it.key == TripComputer.TRIP_KM.key }
        val (v, u) = config.units.convert(tick.let { p?.let { Live.readings.get(it) }?.value ?: 0.0 }, "km")
        Column(Modifier.weight(1f)) { Hint("Trajet en cours"); if (p != null) Text("${display(v, u)} $u", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold) }
        var locked by remember { mutableStateOf(false) }
        if (locked) LockedDialog("Tête haute", "La vitesse en grand et en miroir, à lire dans le reflet du pare-brise, téléphone posé sur la planche de bord.") { locked = false }
        TextButton({ locked = true }) { Text("🔒 Tête haute") }
        Button(stop, Modifier.heightIn(min = 52.dp), colors = when (LocalLook.current) {
            Look.NIGHT -> ButtonDefaults.buttonColors(Color(0xFFD92F3E), Color.White)
            Look.DIALS -> ButtonDefaults.buttonColors()
            else -> ButtonDefaults.buttonColors(MaterialTheme.colorScheme.inverseSurface, MaterialTheme.colorScheme.inverseOnSurface)
        }) { Text("Arrêter") }
    }
}

@Composable
private fun Command(text: String, color: Color, modifier: Modifier, action: () -> Unit) =
    Button(action, modifier.heightIn(min = 56.dp), colors = ButtonDefaults.buttonColors(color, Color.White), contentPadding = PaddingValues(horizontal = 8.dp)) { Text(text, fontWeight = FontWeight.Bold, maxLines = 1) }

/** Échanges avec la voiture, qui défilent au fur et à mesure. Remonter dans la liste met le défilement en pause. */
@Composable
private fun Journal(dismiss: () -> Unit) = Dialog(dismiss, DialogProperties(usePlatformDefaultWidth = false)) {
    val lines by Live.journal.collectAsStateWithLifecycle()
    val list = rememberLazyListState(); val context = LocalContext.current
    var follow by remember { mutableStateOf(true) }
    LaunchedEffect(list.isScrollInProgress) { if (list.isScrollInProgress) follow = false else if (!list.canScrollForward) follow = true }
    LaunchedEffect(lines, follow) { if (follow && lines.isNotEmpty()) list.scrollToItem(lines.lastIndex) }
    Surface(Modifier.fillMaxSize(), color = Color(0xFF0B0F14), contentColor = Color(0xFFD7E3EE)) {
        Column(Modifier.safeDrawingPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Journal en direct", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(if (follow) "Défilement automatique" else "En pause : redescends tout en bas pour reprendre", style = MaterialTheme.typography.bodyMedium, color = Color(0xFF8FA3B5))
            if (lines.isEmpty()) Text("Rien pour l'instant. Appuie sur Démarrer, puis mets le contact.", Modifier.weight(1f))
            else LazyColumn(Modifier.weight(1f).fillMaxWidth(), list) { items(lines) { line ->
                Text(line, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = if (" > " in line) Color(0xFF8FD18F) else Color(0xFFFFC766))
            } }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Command("Fermer", Color(0xFF1565C0), Modifier.weight(1f), dismiss)
                if (lines.isNotEmpty()) Command("Copier", Color(0xFF455A64), Modifier.weight(1f)) { copy(context, lines.joinToString("\n")) }
            }
        }
    }
}

private enum class Shape { TILE, MINI, LINE }

@Composable
private fun Tile(p: Pid, board: Board, config: Config, car: Vehicle?, tick: Long, shape: Shape = Shape.TILE, modifier: Modifier = Modifier, open: () -> Unit) {
    val r = tick.let { Live.readings.get(p) }
    val (value, unit) = config.units.convert(r?.value ?: Double.NaN, p.unit)
    val old = r == null || tick - r.at > 30_000; val past = Live.readings.history(p); val name = p.name
    // La vitesse garde la forme du thème : seule son étendue se règle
    val set = car?.dials?.get(Readings.id(p)); val d = set.takeIf { p !== board.speed }
    val scale = scaleOf(p, p === board.speed, set)?.convert(config.units, p.unit)
    val free = d == null || d.shape == DialShape.THEME; val own = d?.hue?.let { tint(it, MaterialTheme.colorScheme.surfaceContainer) }
    when {
        shape == Shape.MINI && scale != null && free -> NightMini(name, Kind.of(p), value, unit, old, scale, modifier, own, open)
        shape == Shape.LINE && free -> SegmentLine(name, value, unit, old, past, scale, own ?: Flame, open)
        else -> StyledTile(LocalLook.current, LocalMine.current, d, if (p === board.speed) "Vitesse" else name, Kind.of(p), value, unit, old, past, scale, open)
    }
}

/** Une mesure en grand, avec de quoi l'épingler en haut de l'écran. */
@Composable
private fun Detail(p: Pid, board: Board, config: Config, car: Vehicle?, tick: Long, dismiss: () -> Unit, style: () -> Unit, pin: (List<String>) -> Unit) {
    val id = Readings.id(p); val pinned = car?.pinned.orEmpty()
    val past = tick.let { Live.readings.history(p) }
    fun text(v: Double) = config.units.convert(v, p.unit).let { (n, u) -> "${display(n, u)} $u".trim() }
    AlertDialog(dismiss, { TextButton(dismiss) { Text("Fermer") } }, title = { Text(p.name) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(text(Live.readings.get(p)?.value ?: Double.NaN), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold, color = Kind.of(p).colors().second)
            Spark(past, Kind.of(p).colors().second, Modifier.fillMaxWidth().height(110.dp))
            if (past.size >= 2) Hint("Dernière minute : de ${text(past.min())} à ${text(past.max())}")
            Live.readings.extremes(p)?.let { (lo, hi) -> Text("Depuis le départ : de ${text(lo)} à ${text(hi)}") }
            if (car != null) OutlinedButton(style) { Text("Personnaliser") }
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
