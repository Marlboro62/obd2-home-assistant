package io.github.marlboro62.obd2ha.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.marlboro62.obd2ha.core.HaSender
import io.github.marlboro62.obd2ha.core.LinkType
import io.github.marlboro62.obd2ha.core.Vehicle
import io.github.marlboro62.obd2ha.core.Pid
import io.github.marlboro62.obd2ha.core.Reader
import io.github.marlboro62.obd2ha.data.Config
import io.github.marlboro62.obd2ha.data.Store
import io.github.marlboro62.obd2ha.service.Diagnostic
import io.github.marlboro62.obd2ha.service.Live
import io.github.marlboro62.obd2ha.service.ObdService
import io.github.marlboro62.obd2ha.service.Status
import kotlinx.coroutines.delay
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
fun LiveScreen(store: Store, config: Config, status: Status, goTo: (Int) -> Unit, open: (String) -> Unit) {
    val context = LocalContext.current
    var faults by rememberSaveable { mutableStateOf(false) }
    if (faults) FaultDialog(status) { faults = false }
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

    // Relu quatre fois par seconde : assez fluide, sans redessiner à chaque valeur
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(status.running) { while (status.running) { tick = System.currentTimeMillis(); delay(250) } }
    val maxRpm = config.vehicles.find { it.name == status.vehicle }?.profile?.maxRpm
    val pids: List<Pid> = remember(status.groups) { if (status.groups.isEmpty()) emptyList() else status.groups.flatMap { it.pids } + Reader.VOLTAGE }

    LazyVerticalGrid(
        GridCells.Adaptive(156.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                    if (status.running) FilledTonalButton({ ObdService.stop(context) }, Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text("Arrêter") }
                    else Button({ if (config.gps && !context.granted(Manifest.permission.ACCESS_FINE_LOCATION)) explainGps = true else launch() }, Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text("Démarrer") }
                    if (status.running && status.car.light == io.github.marlboro62.obd2ha.service.Light.OK) OutlinedButton({ Diagnostic.forget(); faults = true }, Modifier.fillMaxWidth()) { Text("Codes défaut") }
                }
                if (status.running || status.adapter.text.isNotEmpty()) Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        if (status.vehicle.isNotEmpty()) Text(status.vehicle, style = MaterialTheme.typography.titleLarge)
                        StateLine("Adaptateur", status.adapter)
                        StateLine("Voiture", status.car)
                        StateLine("Home Assistant", status.ha)
                        StateLine("Position", status.gps)
                        if (status.sent > 0) Hint("Envois réussis : ${status.sent}")
                    }
                }
            }
        }
        items(pids, key = { io.github.marlboro62.obd2ha.core.Readings.id(it) }) { p ->
            val r = tick.let { Live.readings.get(p) }
            val old = r == null || tick - r.at > 30_000
            Card(colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer)) {
                Column(Modifier.padding(12.dp).heightIn(min = 72.dp), verticalArrangement = Arrangement.SpaceBetween) {
                    Text(p.name, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(verticalAlignment = Alignment.Bottom) {
                        val (value, unit) = config.units.convert(r?.value ?: Double.NaN, p.unit)
                        Text(display(value), style = MaterialTheme.typography.headlineSmall, color = if (old) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.onSurface)
                        if (unit.isNotEmpty()) Text(" $unit", Modifier.padding(bottom = 3.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (p.key == "kc" && !p.custom && maxRpm != null) {
                        val share = if (old || r == null) 0f else (r.value / maxRpm).toFloat().coerceIn(0f, 1f)
                        LinearProgressIndicator({ share }, Modifier.fillMaxWidth(), color = if (share >= 0.9f) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                    }
                }
            }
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
