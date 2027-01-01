package io.github.marlboro62.obd2ha.ui

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.marlboro62.obd2ha.App
import io.github.marlboro62.obd2ha.core.*
import io.github.marlboro62.obd2ha.data.Config
import io.github.marlboro62.obd2ha.data.ConfigStore
import io.github.marlboro62.obd2ha.service.ObdService
import java.util.UUID

@Composable
fun VehiclesScreen(store: ConfigStore, config: Config, open: (String) -> Unit) = LazyColumn(
    Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
) {
    if (config.demo) item(key = "demo") { DemoCard() }
    items(config.vehicles, key = { it.id }) { v ->
        Card(Modifier.fillMaxWidth().clickable { open(v.id) }) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) { TabIcon(1, 44.dp); Column(Modifier.padding(start = 16.dp)) {
                Text(v.name.ifBlank { "Sans nom" }, style = MaterialTheme.typography.titleMedium)
                Hint(if (v.link == LinkType.DEMO) "Voiture de démonstration" else if (v.address.isBlank()) "Adaptateur à choisir" else v.adapterName.ifEmpty { v.address })
            } }
        }
    }
    // La Lite s'arrête à une voiture
    if (config.demo) Unit
    else if (config.vehicles.isNotEmpty()) item {
        Locked("Ajouter une autre voiture", "Autant de voitures que tu veux, chacune avec son adaptateur et ses mesures. L'appli peut aussi trouver seule celle qui répond.")
        Hint("La version Lite gère une voiture. Pour en changer, renomme celle-ci ou supprime-la.")
    }
    else item {
        fun add(v: Vehicle) { store.save(v); open(v.id) }
        Button({ add(Vehicle(UUID.randomUUID().toString(), "")) }, Modifier.fillMaxWidth()) { Text("Ajouter une voiture") }
        val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as io.github.marlboro62.obd2ha.App
        TextButton({ app.demo(true) }, Modifier.fillMaxWidth()) { Text("Essayer le mode démo") }
    }
}

/** Partie de la fiche à montrer : le menu Réglages mène directement à l'adaptateur ou aux mesures. */
enum class Part { ALL, ADAPTER, PIDS }

@Composable
fun VehicleScreen(store: ConfigStore, v: Vehicle, running: Boolean, part: Part = Part.ALL, list: PidList? = null, openList: (PidList?) -> Unit = {}, close: () -> Unit = {}) {
    val context = LocalContext.current
    val app = context.applicationContext as App
    val saved = !app.draft.dirty.collectAsStateWithLifecycle().value
    var dialog by rememberSaveable { mutableStateOf("") }
    fun save(n: Vehicle) = store.save(n)
    when (dialog) {
        "adapter" -> AdapterDialog(v, { dialog = "" }) { save(if (v.link == LinkType.DEMO) it.copy(heard = emptySet()) else it); dialog = "" }
        "standard" -> StandardDialog(v, { dialog = "" }, ::save)
        "delete" -> Confirm("Supprimer ${v.name.ifBlank { "cette voiture" }} ?", if (v.link == LinkType.DEMO && v.haName.isNotEmpty()) "Elle est effacée du téléphone, et ses capteurs sont retirés de Home Assistant." else "Ses réglages sont effacés du téléphone. Home Assistant n'est pas touché.", "Supprimer", { dialog = "" }) {
            if (running && v.link == LinkType.DEMO) ObdService.stop(context)
            store.delete(v.id); close()
        }
    }

    if (list == PidList.KNOWN) { KnownPage(v, running, { dialog = "standard" }, ::save); return }
    LazyColumn(Modifier.fillMaxSize().imePadding(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (running) Hint("Les changements s'appliquent au prochain démarrage.")
                var name by rememberSaveable(v.id) { mutableStateOf(v.name) }
                if (part == Part.ALL) OutlinedTextField(name, { name = it; if (it.trim() != v.name) save(v.copy(name = it.trim(), haName = "")) }, Modifier.fillMaxWidth(), label = { Text("Nom du véhicule") }, singleLine = true,
                    supportingText = { Text("Il désigne la voiture dans Home Assistant, par exemple Fiat") })
                if (part == Part.ALL && v.named) {
                    val answers by app.registrations.collectAsStateWithLifecycle()
                    if (v.haName.isNotEmpty()) Text("Dans Home Assistant : ${v.haName}", color = io.github.marlboro62.obd2ha.service.Light.OK.color())
                    else {
                        answers[v.id]?.let { Hint(it) }
                        OutlinedButton({ store.commit() }) { Text(if (saved) "Créer dans Home Assistant" else "Enregistrer et créer dans Home Assistant") }
                    }
                }
                if (part == Part.ALL) {
                    Locked("Logo de la voiture", "Le logo de la marque, ou celui de ton choix, sur la voiture et sur l'écran Direct.")
                    Locked("Consommation et coûts", "Réservoir, carburant et prix du litre : l'appli calcule la consommation, le carburant restant et le coût de chaque trajet, et reçoit tes pleins depuis Home Assistant.")
                }
                if (part != Part.PIDS) {
                Section("Adaptateur OBD2")
                if (v.link == LinkType.DEMO) Text("Voiture de démonstration : valeurs inventées, envoyées à Home Assistant pour essayer. En la supprimant, tu retires aussi ses capteurs. Choisis un adaptateur pour en faire une vraie voiture.")
                if (v.address.isNotBlank()) Text(listOf(v.adapterName, v.adapterVersion, v.address).filter { it.isNotBlank() }.distinct().joinToString(" · "))
                if (v.address.isBlank()) Button({ dialog = "adapter" }, Modifier.fillMaxWidth()) { Text("Rechercher l'adaptateur") }
                else {
                    OutlinedButton({ dialog = "adapter" }) { Text("Changer d'adaptateur") }
                    TextButton({ save(v.unplugged()) }) { Text("Retirer l'adaptateur") }
                }
                Protocol(v, ::save)
                if (v.link != LinkType.DEMO) RadioStart(v, store.config.collectAsStateWithLifecycle().value.gps, ::save)
                }
                if (part != Part.ADAPTER) {
                if (part == Part.ALL) Section("PID et capteurs")
                KnownCard(v) { openList(PidList.KNOWN) }
                SwitchLine("Mesures Peugeot et Citroën (essai)", "Température d'huile, température d'eau et kilométrage des moteurs 1.6 HDi à calculateur Bosch EDC17. À cocher seulement sur une Peugeot ou une Citroën. Pris en compte à la prochaine connexion.", v.peugeot) { save(v.copy(peugeot = it)) }
                Locked("PID ajoutés", "Les PID constructeur, propres à ta voiture, comme la pression des pneus, le couple ou la température d'huile : import d'un fichier CSV, listes fournies, ou ajout à la main.")
                }
            }
        }
        if (part == Part.ALL) item { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { GuardSection(v, store.config.collectAsStateWithLifecycle().value.units, ::save) } }
        if (part == Part.ALL) item { TextButton({ dialog = "delete" }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Supprimer cette voiture") } }
    }
}

private val PROTOCOLS = listOf("0" to "Automatique, recherche approfondie", "F" to "Automatique, recherche rapide", "6" to "CAN 11 bits 500 kb/s", "8" to "CAN 11 bits 250 kb/s", "7" to "CAN 29 bits 500 kb/s", "9" to "CAN 29 bits 250 kb/s", "5" to "KWP2000 rapide", "4" to "KWP2000 lent", "3" to "ISO 9141-2", "1" to "SAE J1850 PWM", "2" to "SAE J1850 VPW")

@Composable
private fun Protocol(v: Vehicle, save: (Vehicle) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton({ open = true }) { Text("Protocole : " + (PROTOCOLS.find { it.first == v.protocol }?.second ?: v.protocol)) }
        DropdownMenu(open, { open = false }) {
            PROTOCOLS.forEach { (id, label) -> DropdownMenuItem({ Text(label) }, { open = false; save(v.copy(protocol = id, lastProtocol = "")) }) }
        }
    }
}

internal data class Found(val name: String, val address: String, val link: LinkType)

@SuppressLint("MissingPermission")
internal fun paired(context: Context): List<Found> = runCatching {
    context.getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices.orEmpty()
        .map { Found(it.name ?: it.address, it.address, if (it.type == BluetoothDevice.DEVICE_TYPE_LE) LinkType.BLE else LinkType.CLASSIC) }.sortedBy { it.name.lowercase() }
}.getOrDefault(emptyList())

@SuppressLint("MissingPermission")
@Composable
private fun AdapterDialog(v: Vehicle, dismiss: () -> Unit, choose: (Vehicle) -> Unit) {
    val context = LocalContext.current
    // Avant Android 12, chercher un appareil Bluetooth exige l'autorisation de localisation
    val needed = if (Build.VERSION.SDK_INT >= 31) bluetoothPermissions() else listOf(Manifest.permission.ACCESS_FINE_LOCATION)
    var allowed by remember { mutableStateOf(needed.all(context::granted)) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { allowed = needed.all(context::granted) }
    var scanning by remember { mutableStateOf(false) }
    val nearby = remember { mutableStateListOf<Found>() }
    var wifi by rememberSaveable { mutableStateOf(if (v.link == LinkType.WIFI) v.address else "192.168.0.10:35000") }
    val known = remember(allowed) { if (allowed || Build.VERSION.SDK_INT < 31) paired(context) else emptyList() }
    val on = context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true

    DisposableEffect(scanning) {
        val scanner = if (scanning) context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner else null
        val callback = object : ScanCallback() {
            override fun onScanResult(type: Int, r: ScanResult) {
                val name = r.scanRecord?.deviceName ?: r.device.name ?: return
                if (nearby.none { it.address == r.device.address }) nearby += Found(name, r.device.address, LinkType.BLE)
            }
            override fun onScanFailed(code: Int) { scanning = false }
        }
        runCatching { scanner?.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback) }
        onDispose { runCatching { scanner?.stopScan(callback) } }
    }
    fun take(f: Found) = choose(v.copy(link = f.link, address = f.address, adapterName = f.name, adapterVersion = "", lastProtocol = ""))

    AlertDialog(dismiss, { TextButton(dismiss) { Text("Fermer") } }, title = { Text("Choisir l'adaptateur") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (!allowed) { Hint("Android doit autoriser l'accès au Bluetooth."); Button({ ask.launch(needed.toTypedArray()) }) { Text("Autoriser") } }
            if (!on) Hint("Le Bluetooth est coupé.")
            val (likely, others) = known.partition { obdName(it.name) }
            if (likely.isNotEmpty()) { Section("Adaptateur OBD2 probable"); likely.forEach { DeviceRow(it) { take(it) } } }
            Section(if (likely.isEmpty()) "Déjà associés au téléphone" else "Autres appareils associés")
            if (known.isEmpty()) Hint("Aucun. Associe d'abord l'adaptateur dans les réglages Bluetooth d'Android (code 1234 ou 0000).")
            others.forEach { DeviceRow(it) { take(it) } }
            if (allowed) {
                Section("Bluetooth basse consommation")
                OutlinedButton({ scanning = !scanning }) { Text(if (scanning) "Arrêter la recherche" else "Rechercher") }
                nearby.forEach { DeviceRow(it) { take(it) } }
            }
            Section("Wi-Fi")
            OutlinedTextField(wifi, { wifi = it.trim() }, label = { Text("Adresse:port") }, singleLine = true)
            OutlinedButton({ choose(v.copy(link = LinkType.WIFI, address = wifi, adapterName = "Wi-Fi", adapterVersion = "", lastProtocol = "")) }, enabled = Regex("[^:\\s]+:\\d{1,5}").matches(wifi)) { Text("Utiliser en Wi-Fi") }
            Hint("Un adaptateur Wi-Fi peut empêcher le téléphone d'utiliser Internet. Le Bluetooth est préférable.")
        }
    })
}

@Composable
internal fun DeviceRow(f: Found, click: () -> Unit) = Column(Modifier.fillMaxWidth().clickable(onClick = click).heightIn(min = 48.dp).padding(vertical = 6.dp)) {
    Text(f.name); Hint(f.address)
}

@Composable
private fun StandardDialog(v: Vehicle, dismiss: () -> Unit, save: (Vehicle) -> Unit) = AlertDialog(dismiss, { TextButton(dismiss) { Text("Fermer") } }, title = { Text("Mesures standard") }, text = {
    LazyColumn {
        items(StandardPids.ALL, key = { it.key }) { p ->
            val on = p.key !in v.disabledStandard
            fun flip() = save(v.copy(disabledStandard = if (on) v.disabledStandard + p.key else v.disabledStandard - p.key))
            Row(Modifier.fillMaxWidth().clickable { flip() }, verticalAlignment = Alignment.CenterVertically) { Checkbox(on, { flip() }); Text(p.name) }
        }
    }
})

