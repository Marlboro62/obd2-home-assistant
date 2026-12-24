package io.github.marlboro62.obd2ha.ui

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.Manifest
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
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
import io.github.marlboro62.obd2ha.data.Store
import java.util.UUID

@Composable
fun VehiclesScreen(store: Store, config: Config, open: (String) -> Unit) = LazyColumn(
    Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
) {
    items(config.vehicles, key = { it.id }) { v ->
        Card(Modifier.fillMaxWidth().clickable { open(v.id) }) {
            Column(Modifier.padding(16.dp)) {
                Text(v.name.ifBlank { "Sans nom" }, style = MaterialTheme.typography.titleMedium)
                Hint(if (v.link == LinkType.DEMO) "Voiture de démonstration" else if (v.address.isBlank()) "Adaptateur à choisir" else v.adapterName.ifEmpty { v.address })
                if (v.pids.isNotEmpty()) Hint("${v.pids.count { it.enabled }} PID constructeur")
            }
        }
    }
    item {
        fun add(v: Vehicle) { store.save(v); open(v.id) }
        Button({ add(Vehicle(UUID.randomUUID().toString(), "")) }, Modifier.fillMaxWidth()) { Text("Ajouter une voiture") }
        if (config.vehicles.none { it.link == LinkType.DEMO })
            TextButton({ store.save(Vehicle(UUID.randomUUID().toString(), "Démo", LinkType.DEMO)) }, Modifier.fillMaxWidth()) { Text("Ajouter une voiture de démonstration") }
    }
}

/** Partie de la fiche à montrer : le menu Réglages mène directement à l'adaptateur ou aux PID. */
enum class Part { ALL, ADAPTER, PIDS }

@Composable
fun VehicleScreen(store: Store, v: Vehicle, running: Boolean, part: Part = Part.ALL, close: () -> Unit = {}) {
    val context = LocalContext.current
    val app = context.applicationContext as App
    // En quittant la fiche : la voiture existe aussitôt dans Home Assistant, sans attendre l'adaptateur
    DisposableEffect(v.id) { onDispose { if (part == Part.ALL) app.register() } }
    var dialog by rememberSaveable { mutableStateOf("") }
    var pidIndex by rememberSaveable { mutableIntStateOf(-1) }
    var message by remember { mutableStateOf("") }
    fun save(n: Vehicle) = store.save(n)
    fun import(label: String, text: String) {
        val r = TorqueCsv.parse(text)
        save(v.copy(pids = TorqueCsv.merge(v.pids, r.pids)))
        message = "$label : ${r.pids.size} PID importés." + if (r.rejected.isEmpty()) "" else "\nNon repris :\n" + r.rejected.take(20).joinToString("\n") { "• $it" }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) try {
            // Un fichier de PID fait quelques Ko : au-delà de 1 Mo, ce n'en est pas un
            val bytes = context.contentResolver.openInputStream(uri)!!.use { s -> val b = ByteArray(1_000_001); var n = 0; while (n < b.size) { val r = s.read(b, n, b.size - n); if (r < 0) break; n += r }; b.copyOf(n) }
            if (bytes.size > 1_000_000) message = "Ce fichier est trop gros pour une liste de PID."
            else {
                val utf = String(bytes, Charsets.UTF_8)
                import("Fichier", if ('\uFFFD' in utf) String(bytes, charset("windows-1252")) else utf)
            }
        } catch (e: Exception) { message = "Fichier illisible." }
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) message = try {
            context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(TorqueCsv.write(v.pids).toByteArray()) }; "Liste enregistrée."
        } catch (e: Exception) { "Enregistrement impossible." }
    }

    when (dialog) {
        "adapter" -> AdapterDialog(v, { dialog = "" }) { save(it); dialog = "" }
        "lists" -> ListsDialog(context, { dialog = "" }) { name, text -> dialog = ""; import(name, text) }
        "standard" -> StandardDialog(v, { dialog = "" }, ::save)
        "delete" -> Confirm("Supprimer ${v.name.ifBlank { "cette voiture" }} ?", "Ses réglages et ses PID sont effacés du téléphone. Home Assistant n'est pas touché.", "Supprimer", { dialog = "" }) { store.delete(v.id); close() }
        "clear" -> Confirm("Retirer tous les PID constructeur ?", "Les ${v.pids.size} PID de cette voiture sont retirés de l'appli.", "Retirer", { dialog = "" }) { save(v.copy(pids = emptyList())) }
        "pid" -> PidDialog(v.pids.getOrNull(pidIndex), { dialog = "" }, { p ->
            save(v.copy(pids = if (pidIndex in v.pids.indices) v.pids.toMutableList().also { it[pidIndex] = p } else v.pids + p)); dialog = ""
        }, { save(v.copy(pids = v.pids.filterIndexed { i, _ -> i != pidIndex })); dialog = "" })
    }
    if (message.isNotEmpty()) AlertDialog({ message = "" }, { TextButton({ message = "" }) { Text("OK") } }, text = { Text(message, Modifier.verticalScroll(rememberScrollState())) })

    LazyColumn(Modifier.fillMaxSize().imePadding(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (running) Hint("Les changements s'appliquent au prochain démarrage.")
                var name by rememberSaveable(v.id) { mutableStateOf(v.name) }
                if (part == Part.ALL) OutlinedTextField(name, { name = it; if (it.trim() != v.name) save(v.copy(name = it.trim(), haName = "")) }, Modifier.fillMaxWidth(), label = { Text("Nom du véhicule") }, singleLine = true,
                    supportingText = { Text("Le même que dans Home Assistant (et que le profil Torque), par exemple Renault") })
                if (part == Part.ALL && v.named) {
                    val answers by app.registrations.collectAsStateWithLifecycle()
                    if (v.haName.isNotEmpty()) Text("Dans Home Assistant : ${v.haName}", color = io.github.marlboro62.obd2ha.service.Light.OK.color())
                    else {
                        answers[v.id]?.let { Hint(it) }
                        OutlinedButton({ app.register() }) { Text("Créer dans Home Assistant") }
                    }
                }
                if (part != Part.PIDS) {
                Section("Adaptateur OBD2")
                if (v.link == LinkType.DEMO) Text("Voiture de démonstration : valeurs inventées, rien n'est envoyé. Choisis un adaptateur pour en faire une vraie voiture, tes PID sont gardés.")
                if (v.address.isNotBlank()) Text(listOf(v.adapterName, v.address).filter { it.isNotBlank() }.distinct().joinToString(" · "))
                if (v.address.isBlank()) Button({ dialog = "adapter" }, Modifier.fillMaxWidth()) { Text("Rechercher l'adaptateur") }
                else OutlinedButton({ dialog = "adapter" }) { Text("Changer d'adaptateur") }
                Protocol(v, ::save)
                }
                if (part != Part.ADAPTER) {
                Section("Mesures standard")
                Hint("L'appli demande à la voiture ce qu'elle sait donner et lit tout ce qui est coché.")
                OutlinedButton({ dialog = "standard" }) { Text("Choisir les mesures") }
                Section("PID constructeur (${v.pids.size})")
                Hint("Importe tes PID exportés de Torque pour garder les mêmes capteurs dans Home Assistant.")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ pick.launch(arrayOf("*/*")) }) { Text("Importer un CSV") }
                    OutlinedButton({ dialog = "lists" }) { Text("Listes fournies") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton({ pidIndex = -1; dialog = "pid" }) { Text("Ajouter un PID") }
                    if (v.pids.isNotEmpty()) TextButton({ export.launch("PID ${v.name}.csv") }) { Text("Exporter") }
                    if (v.pids.isNotEmpty()) TextButton({ dialog = "clear" }) { Text("Tout retirer") }
                }
                }
            }
        }
        if (part != Part.ADAPTER) itemsIndexed(v.pids) { i, p ->
            Row(Modifier.fillMaxWidth().clickable { pidIndex = i; dialog = "pid" }.heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(p.name)
                    Hint(listOf(p.request, p.header, p.unit, if (p.slow) "lent" else "").filter { it.isNotEmpty() }.joinToString(" · "))
                }
                Switch(p.enabled, { on -> save(v.copy(pids = v.pids.toMutableList().also { it[i] = p.copy(enabled = on) })) })
            }
        }
        if (part == Part.ALL) item { TextButton({ dialog = "delete" }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Supprimer cette voiture") } }
    }
}

private val PROTOCOLS = listOf("0" to "Automatique", "6" to "CAN 11 bits 500 kb/s", "8" to "CAN 11 bits 250 kb/s", "7" to "CAN 29 bits 500 kb/s", "9" to "CAN 29 bits 250 kb/s", "5" to "KWP2000 rapide", "4" to "KWP2000 lent", "3" to "ISO 9141-2")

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

private data class Found(val name: String, val address: String, val link: LinkType)

@SuppressLint("MissingPermission")
private fun paired(context: Context): List<Found> = runCatching {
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
    fun take(f: Found) = choose(v.copy(link = f.link, address = f.address, adapterName = f.name, lastProtocol = ""))

    AlertDialog(dismiss, { TextButton(dismiss) { Text("Fermer") } }, title = { Text("Choisir l'adaptateur") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (!allowed) { Hint("Android doit autoriser l'accès au Bluetooth."); Button({ ask.launch(needed.toTypedArray()) }) { Text("Autoriser") } }
            if (!on) Hint("Le Bluetooth est coupé.")
            Section("Déjà associés au téléphone")
            if (known.isEmpty()) Hint("Aucun. Associe d'abord l'adaptateur dans les réglages Bluetooth d'Android (code 1234 ou 0000).")
            known.forEach { DeviceRow(it) { take(it) } }
            if (allowed) {
                Section("Bluetooth basse consommation")
                OutlinedButton({ scanning = !scanning }) { Text(if (scanning) "Arrêter la recherche" else "Rechercher") }
                nearby.forEach { DeviceRow(it) { take(it) } }
            }
            Section("Wi-Fi")
            OutlinedTextField(wifi, { wifi = it.trim() }, label = { Text("Adresse:port") }, singleLine = true)
            OutlinedButton({ choose(v.copy(link = LinkType.WIFI, address = wifi, adapterName = "Wi-Fi", lastProtocol = "")) }, enabled = Regex("[^:\\s]+:\\d{1,5}").matches(wifi)) { Text("Utiliser en Wi-Fi") }
            Hint("Un adaptateur Wi-Fi peut empêcher le téléphone d'utiliser Internet. Le Bluetooth est préférable.")
        }
    })
}

@Composable
private fun DeviceRow(f: Found, click: () -> Unit) = Column(Modifier.fillMaxWidth().clickable(onClick = click).heightIn(min = 48.dp).padding(vertical = 6.dp)) {
    Text(f.name); Hint(f.address)
}

@Composable
private fun ListsDialog(context: Context, dismiss: () -> Unit, choose: (String, String) -> Unit) {
    val names = remember { context.assets.list("pids").orEmpty().filter { it.endsWith(".csv") }.sorted() }
    AlertDialog(dismiss, { TextButton(dismiss) { Text("Fermer") } }, title = { Text("Listes fournies") }, text = {
        LazyColumn {
            item { Hint("Choisis celle de ton modèle. Un PID que la voiture ne connaît pas est simplement ignoré.") }
            items(names) { n -> Text(n.removeSuffix(".csv").replace('_', ' '), Modifier.fillMaxWidth().clickable { choose(n.removeSuffix(".csv"), context.assets.open("pids/$n").use { String(it.readBytes()) }) }.padding(vertical = 14.dp)) }
        }
    })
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

@Composable
private fun PidDialog(p: Pid?, dismiss: () -> Unit, save: (Pid) -> Unit, delete: () -> Unit) {
    var name by rememberSaveable { mutableStateOf(p?.name.orEmpty()) }
    var short by rememberSaveable { mutableStateOf(p?.shortName.orEmpty()) }
    var code by rememberSaveable { mutableStateOf(p?.request.orEmpty()) }
    var eq by rememberSaveable { mutableStateOf(p?.equation.orEmpty()) }
    var unit by rememberSaveable { mutableStateOf(p?.unit.orEmpty()) }
    var header by rememberSaveable { mutableStateOf(p?.header ?: "7E0") }
    var slow by rememberSaveable { mutableStateOf(p?.slow ?: false) }
    val made = Pid.custom(name, short, code, eq, unit, p?.min, p?.max, header, p?.startDiagnostic.orEmpty()).copy(enabled = p?.enabled ?: true, slow = slow)
    val problem = made.problem()
    AlertDialog(dismiss, { TextButton({ save(made) }, enabled = problem == null) { Text("Enregistrer") } }, title = { Text(if (p == null) "Ajouter un PID" else "Modifier le PID") },
        dismissButton = { if (p != null) TextButton(delete) { Text("Supprimer") }; TextButton(dismiss) { Text("Annuler") } },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                @Composable fun field(v: String, label: String, set: (String) -> Unit) = OutlinedTextField(v, set, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true)
                field(name, "Nom") { name = it }
                field(short, "Nom court (le même que dans Torque)") { short = it }
                field(code, "Code, par exemple 222006") { code = it }
                field(eq, "Formule, par exemple (A*256+B)/10") { eq = it }
                field(unit, "Unité") { unit = it }
                field(header, "Calculateur (7E0 = moteur)") { header = it }
                SwitchLine("Lecture lente", "De temps en temps, pour ce qui varie peu", slow) { slow = it }
                if (problem != null && code.isNotBlank() && eq.isNotBlank()) Text(problem, color = MaterialTheme.colorScheme.error)
            }
        })
}
