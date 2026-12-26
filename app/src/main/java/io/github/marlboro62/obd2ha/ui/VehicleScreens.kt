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
import io.github.marlboro62.obd2ha.Edition
import io.github.marlboro62.obd2ha.data.Config
import io.github.marlboro62.obd2ha.data.ConfigStore
import io.github.marlboro62.obd2ha.service.ObdService
import java.util.UUID

@Composable
fun VehiclesScreen(store: ConfigStore, config: Config, open: (String) -> Unit) = LazyColumn(
    Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
) {
    items(config.vehicles, key = { it.id }) { v ->
        Card(Modifier.fillMaxWidth().clickable { open(v.id) }) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) { BrandIcon(Brand.of(v), 44.dp); Column(Modifier.padding(start = 16.dp)) {
                Text(v.name.ifBlank { "Sans nom" }, style = MaterialTheme.typography.titleMedium)
                Hint(if (v.link == LinkType.DEMO) "Voiture de démonstration" else if (v.address.isBlank()) "Adaptateur à choisir" else v.adapterName.ifEmpty { v.address })
                if (v.profile.type.isNotEmpty()) Hint(v.profile.type)
                if (v.pids.isNotEmpty()) Hint("${v.pids.count { it.enabled }} PID constructeur")
            } }
        }
    }
    // La Lite s'arrête à une voiture
    if (Edition.lite && config.vehicles.isNotEmpty()) item {
        Locked("Ajouter une autre voiture", "Autant de voitures que tu veux, chacune avec son adaptateur et ses mesures. L'appli peut aussi trouver seule celle qui répond.")
        Hint("La version Lite gère une voiture. Pour en changer, renomme celle-ci ou supprime-la.")
    }
    else item {
        fun add(v: Vehicle) { store.save(v); open(v.id) }
        Button({ add(Vehicle(UUID.randomUUID().toString(), "")) }, Modifier.fillMaxWidth()) { Text("Ajouter une voiture") }
        if (config.vehicles.none { it.link == LinkType.DEMO })
            TextButton({ store.save(Vehicle(UUID.randomUUID().toString(), "Démo", LinkType.DEMO)) }, Modifier.fillMaxWidth()) { Text("Ajouter une voiture de démonstration") }
    }
}

/** Partie de la fiche à montrer : le menu Réglages mène directement à l'adaptateur ou aux PID. */
enum class Part { ALL, ADAPTER, PIDS }

@Composable
fun VehicleScreen(store: ConfigStore, v: Vehicle, running: Boolean, part: Part = Part.ALL, close: () -> Unit = {}) {
    val context = LocalContext.current
    val app = context.applicationContext as App
    val saved = !app.draft.dirty.collectAsStateWithLifecycle().value
    var dialog by rememberSaveable { mutableStateOf("") }
    var pidIndex by rememberSaveable { mutableIntStateOf(-1) }
    var message by remember { mutableStateOf("") }
    fun save(n: Vehicle) = store.save(n)
    var incoming by remember { mutableStateOf<Incoming?>(null) }
    val others = store.config.collectAsStateWithLifecycle().value.vehicles.filter { it.id != v.id && it.pids.isNotEmpty() }
    fun import(label: String, text: String, limits: Boolean = false) {
        val r = TorqueCsv.parse(text)
        val rejected = if (r.rejected.isEmpty()) "" else "\nNon repris :\n" + r.rejected.take(20).joinToString("\n") { "• $it" }
        if (r.pids.isEmpty()) message = "$label : aucun PID à importer.$rejected" else incoming = Incoming(label, r.pids, rejected, true, limits)
    }
    fun copyFrom(o: Vehicle) { incoming = Incoming(o.name.ifBlank { "Sans nom" }, o.pids, "", false) }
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

    incoming?.let { i ->
        PickDialog(i, v, { incoming = null }) { chosen ->
            save(v.copy(pids = TorqueCsv.merge(v.pids, chosen))); incoming = null
            message = "${i.label} : ${chosen.size} PID ajoutés à ${v.name.ifBlank { "cette voiture" }}." + i.rejected
        }
    }
    when (dialog) {
        "copy" -> AlertDialog({ dialog = "" }, { TextButton({ dialog = "" }) { Text("Fermer") } }, title = { Text("Copier les PID de…") }, text = {
            Column { others.forEach { o -> Text("${o.name.ifBlank { "Sans nom" }} (${o.pids.size})", Modifier.fillMaxWidth().clickable { dialog = ""; copyFrom(o) }.padding(vertical = 14.dp)) } }
        })
        "brand" -> BrandDialog(v, { dialog = "" }) { save(v.copy(brand = it)); dialog = "" }
        "adapter" -> AdapterDialog(v, { dialog = "" }) { save(it); dialog = "" }
        "lists" -> ListsDialog(context, { dialog = "" }) { name, text -> dialog = ""; import(name, text, limits = true) }
        "standard" -> StandardDialog(v, { dialog = "" }, ::save)
        "delete" -> Confirm("Supprimer ${v.name.ifBlank { "cette voiture" }} ?", if (v.link == LinkType.DEMO && v.haName.isNotEmpty()) "Elle est effacée du téléphone, et ses capteurs sont retirés de Home Assistant." else "Ses réglages et ses PID sont effacés du téléphone. Home Assistant n'est pas touché.", "Supprimer", { dialog = "" }) {
            if (running && v.link == LinkType.DEMO) ObdService.stop(context)
            store.delete(v.id); close()
        }
        "clear" -> Confirm("Retirer tous les PID constructeur ?", "Les ${v.pids.size} PID de cette voiture sont retirés de l'appli, et leurs capteurs de Home Assistant.", "Retirer", { dialog = "" }) { save(v.copy(pids = emptyList())) }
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
                    supportingText = { Text("Il désigne la voiture dans Home Assistant, par exemple Renault") })
                if (part == Part.ALL && !Edition.lite) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    BrandIcon(Brand.of(v), 40.dp); OutlinedButton({ dialog = "brand" }) { Text("Choisir le logo") }
                }
                if (part == Part.ALL && v.named) {
                    val answers by app.registrations.collectAsStateWithLifecycle()
                    if (v.fillText.isNotEmpty()) Hint("Dernier plein reçu : ${v.fillText}")
                    if (v.haName.isNotEmpty()) Text("Dans Home Assistant : ${v.haName}", color = io.github.marlboro62.obd2ha.service.Light.OK.color())
                    else {
                        answers[v.id]?.let { Hint(it) }
                        OutlinedButton({ store.commit() }) { Text(if (saved) "Créer dans Home Assistant" else "Enregistrer et créer dans Home Assistant") }
                    }
                }
                if (part == Part.ALL && Edition.lite) {
                    Locked("Logo de la voiture", "Le logo de la marque, ou celui de ton choix, sur la voiture et sur l'écran Direct.")
                    Locked("Consommation et coûts", "Réservoir, carburant et prix du litre : l'appli calcule la consommation, le carburant restant et le coût de chaque trajet, et reçoit tes pleins depuis Home Assistant.")
                } else if (part == Part.ALL) ProfileSection(store, v)
                if (part != Part.PIDS) {
                Section("Adaptateur OBD2")
                if (v.link == LinkType.DEMO) Text("Voiture de démonstration : valeurs inventées, " + (if (Edition.lite) "envoyées à Home Assistant pour essayer. En la supprimant, tu retires aussi ses capteurs." else "rien n'est envoyé.") + " Choisis un adaptateur pour en faire une vraie voiture, tes PID sont gardés.")
                if (v.address.isNotBlank()) Text(listOf(v.adapterName, v.address).filter { it.isNotBlank() }.distinct().joinToString(" · "))
                if (v.address.isBlank()) Button({ dialog = "adapter" }, Modifier.fillMaxWidth()) { Text("Rechercher l'adaptateur") }
                else {
                    OutlinedButton({ dialog = "adapter" }) { Text("Changer d'adaptateur") }
                    TextButton({ save(v.unplugged()) }) { Text("Retirer l'adaptateur") }
                }
                Protocol(v, ::save)
                }
                if (part != Part.ADAPTER) {
                Section("Mesures standard")
                Hint("L'appli demande à la voiture ce qu'elle sait donner et lit tout ce qui est coché.")
                OutlinedButton({ dialog = "standard" }) { Text("Choisir les mesures") }
                if (Edition.lite) Locked("PID constructeur", "Les mesures propres à ta voiture, comme la pression des pneus, le couple ou la température d'huile : import d'un fichier CSV, listes fournies, ou ajout à la main.")
                else {
                Section("PID constructeur (${v.pids.size})")
                Hint("Ils ne concernent que cette voiture. À l'import, tu choisis ceux à garder.")
                if (v.removed.isNotEmpty()) Hint(app.registrations.collectAsStateWithLifecycle().value[v.id]?.takeIf { it.startsWith("Mets à jour") } ?: "${v.removed.size} capteur(s) à retirer de Home Assistant après « Enregistrer ».")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ pick.launch(arrayOf("*/*")) }) { Text("Importer un CSV") }
                    OutlinedButton({ dialog = "lists" }) { Text("Listes fournies") }
                }
                if (others.isNotEmpty()) OutlinedButton({ if (others.size == 1) copyFrom(others[0]) else dialog = "copy" }) { Text(if (others.size == 1) "Copier de ${others[0].name.ifBlank { "l'autre voiture" }}" else "Copier d'une autre voiture") }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton({ pidIndex = -1; dialog = "pid" }) { Text("Ajouter un PID") }
                    if (v.pids.isNotEmpty()) TextButton({ export.launch("PID ${v.name}.csv") }) { Text("Exporter") }
                    if (v.pids.isNotEmpty()) TextButton({ dialog = "clear" }) { Text("Tout retirer") }
                }
                }
                }
            }
        }
        if (part != Part.ADAPTER) itemsIndexed(v.pids) { i, p ->
            Row(Modifier.fillMaxWidth().clickable { pidIndex = i; dialog = "pid" }.heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(p.name)
                    Hint(listOf(p.request, p.header, p.unit, if (p.slow) "lent" else "", if (p.limited && p.hasLimits) "limité" else "").filter { it.isNotEmpty() }.joinToString(" · "))
                }
                Switch(p.enabled, { on -> save(v.copy(pids = v.pids.toMutableList().also { it[i] = p.copy(enabled = on) })) })
            }
        }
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
            OutlinedButton({ choose(v.copy(link = LinkType.WIFI, address = wifi, adapterName = "Wi-Fi", lastProtocol = "")) }, enabled = Regex("[^:\\s]+:\\d{1,5}").matches(wifi)) { Text("Utiliser en Wi-Fi") }
            Hint("Un adaptateur Wi-Fi peut empêcher le téléphone d'utiliser Internet. Le Bluetooth est préférable.")
        }
    })
}

@Composable
private fun DeviceRow(f: Found, click: () -> Unit) = Column(Modifier.fillMaxWidth().clickable(onClick = click).heightIn(min = 48.dp).padding(vertical = 6.dp)) {
    Text(f.name); Hint(f.address)
}

/** PID proposés à l'ajout : fichier, liste fournie ou autre voiture. */
private class Incoming(
    val label: String, val pids: List<Pid>, val rejected: String, val askLimits: Boolean,
    /** Les listes fournies ont de vraies limites ; celles d'un export Torque servent souvent aux cadrans. */
    val limits: Boolean = false,
)

@Composable
private fun PickDialog(i: Incoming, v: Vehicle, dismiss: () -> Unit, add: (List<Pid>) -> Unit) {
    var chosen by remember(i) { mutableStateOf(i.pids.indices.toSet()) }
    var limits by remember(i) { mutableStateOf(i.limits) }
    val known = remember(i) { v.pids.map { Readings.id(it).lowercase() }.toSet() }
    val groups = remember(i) { i.pids.indices.groupBy { i.pids[it].header.ifEmpty { "moteur" } } }
    fun flip(s: Collection<Int>) { chosen = if (chosen.containsAll(s)) chosen - s.toSet() else chosen + s }
    AlertDialog(dismiss, {
        TextButton({ add(chosen.sorted().map { n -> i.pids[n].let { p -> if (i.askLimits) p.copy(limited = limits && p.hasLimits) else p } }) }, enabled = chosen.isNotEmpty()) { Text("Ajouter (${chosen.size})") }
    }, title = { Text("PID pour ${v.name.ifBlank { "cette voiture" }}") }, dismissButton = { TextButton(dismiss) { Text("Annuler") } }, text = {
        LazyColumn {
            item {
                Hint("${i.label} : décoche ceux qui sont pour une autre voiture. Touche un calculateur pour cocher ou décocher tout son groupe.")
                Row {
                    TextButton({ chosen = i.pids.indices.toSet() }) { Text("Tout cocher") }
                    TextButton({ chosen = emptySet() }) { Text("Tout décocher") }
                }
                if (i.askLimits && i.pids.any { it.hasLimits })
                    SwitchLine("Appliquer les limites", if (i.limits) "Ignore les valeurs hors minimum et maximum." else "Ignore les valeurs hors minimum et maximum. Dans Torque elles servent aux cadrans : à activer seulement si elles sont justes.", limits) { limits = it }
            }
            groups.forEach { (header, members) ->
                item(key = "g$header") {
                    Row(Modifier.fillMaxWidth().clickable { flip(members) }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Calculateur $header (${members.count { it in chosen }}/${members.size})", style = MaterialTheme.typography.titleSmall)
                    }
                }
                items(members, key = { it }) { n ->
                    val p = i.pids[n]
                    Row(Modifier.fillMaxWidth().clickable { flip(listOf(n)) }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(n in chosen, { flip(listOf(n)) })
                        Column { Text(p.name); Hint(listOf(p.request, p.unit, if (Readings.id(p).lowercase() in known) "déjà présent, sera remplacé" else "").filter { it.isNotEmpty() }.joinToString(" · ")) }
                    }
                }
            }
        }
    })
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
    fun shown(n: Double?) = n?.let(Payload::number)?.removeSuffix(".0").orEmpty()
    var min by rememberSaveable { mutableStateOf(shown(p?.min)) }
    var max by rememberSaveable { mutableStateOf(shown(p?.max)) }
    var limited by rememberSaveable { mutableStateOf(p?.limited ?: false) }
    fun number(s: String) = s.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }
    val made = Pid.custom(name, short, code, eq, unit, number(min), number(max), header, p?.startDiagnostic.orEmpty()).copy(enabled = p?.enabled ?: true, slow = slow, limited = limited)
    val problem = made.problem() ?: when {
        listOf(min, max).any { it.isNotBlank() && number(it) == null } -> "Minimum et maximum : un nombre, ou rien"
        limited && !made.hasLimits -> "Indique un minimum ou un maximum valable"
        else -> null
    }
    AlertDialog(dismiss, { TextButton({ save(made) }, enabled = problem == null) { Text("Enregistrer") } }, title = { Text(if (p == null) "Ajouter un PID" else "Modifier le PID") },
        dismissButton = { if (p != null) TextButton(delete) { Text("Supprimer") }; TextButton(dismiss) { Text("Annuler") } },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                @Composable fun field(v: String, label: String, set: (String) -> Unit) = OutlinedTextField(v, set, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true)
                field(name, "Nom") { name = it }
                field(short, "Nom court") { short = it }
                field(code, "Code, par exemple 222006") { code = it }
                field(eq, "Formule, par exemple (A*256+B)/10") { eq = it }
                field(unit, "Unité") { unit = it }
                field(header, "Calculateur (7E0 = moteur)") { header = it }
                SwitchLine("Lecture lente", "De temps en temps, pour ce qui varie peu", slow) { slow = it }
                SwitchLine("Ignorer les valeurs hors limites", "Par exemple 255 ou 655,35 quand la donnée manque", limited) { limited = it }
                if (limited) { field(min, "Valeur minimale valide") { min = it }; field(max, "Valeur maximale valide") { max = it } }
                if (p != null) Hint("Le nom et l'unité sont aussi changés dans Home Assistant. Changer le code ou le nom court crée un nouveau capteur à la place de l'ancien. Supprimer retire aussi son capteur.")
                if (problem != null && code.isNotBlank() && eq.isNotBlank()) Text(problem, color = MaterialTheme.colorScheme.error)
            }
        })
}
