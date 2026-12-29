package io.github.marlboro62.obd2ha.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.zxing.client.android.Intents
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import io.github.marlboro62.obd2ha.App
import io.github.marlboro62.obd2ha.BuildConfig
import io.github.marlboro62.obd2ha.core.*
import io.github.marlboro62.obd2ha.Edition
import io.github.marlboro62.obd2ha.data.Config
import io.github.marlboro62.obd2ha.data.ConfigStore
import io.github.marlboro62.obd2ha.data.Report
import io.github.marlboro62.obd2ha.service.Light
import io.github.marlboro62.obd2ha.service.Live
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

enum class Page(val title: String, val hint: String) {
    BOOK("Carnet de la voiture", "Bilan par conducteur, batterie, entretien, dernier trajet"),
    GENERAL("Général", "Écran allumé, démarrage automatique, conducteur"),
    CRASH("Accident et SOS", "Détection d'accident, contact à appeler, essai"),
    THEME("Thème", "Clair, sombre, couleur"),
    UNITS("Unités", "Vitesse, température, pression"),
    ADAPTER("Adaptateur OBD2", "Recherche, protocole"),
    UPLOAD("Enregistrement et envoi", "Home Assistant, fréquence"),
    VPN("VPN", "Passer par ton tunnel WireGuard"),
    TRIPS("Trajets", "Enregistrement, carte, courbes"),
    CAMERA("Dashcam", "Filmer la route, son, vidéos"),
    CLOUD("Envoi des vidéos", "NAS, Google Drive, S3, clé USB : jusqu'à trois"),
    ENGINE("Surveillance du moteur", "Codes défaut, moteur froid"),
    VOICE("Voix", "Annonces parlées"),
    ALARMS("Alarmes", "Seuils à surveiller"),
    ZONES("Vitesse et zones de danger", "Sécurité routière"),
    PIDS("PID et capteurs", "Mesures standard"),
    GPS("Position GPS", "Envoi de la position"),
    CHRONO("Chronos", "0 à 100, reprises, freinage, sur circuit"),
    BACKUP("Sauvegarde", "Tout garder ou changer de téléphone"),
    HELP("Aide et à propos", "Signaler un bug, idée, journal, version");

    companion object {
        /** Pages réservées à la version complète, et ce qu'elles y font. */
        private val FULL = mapOf(
            VPN to "Elle allume ton tunnel WireGuard pendant la lecture, passe à un tunnel de secours si le premier tombe, puis le coupe à l'arrêt.",
            TRIPS to "Elle enregistre chaque trajet sur le téléphone, avec le tracé sur la carte, la courbe de chaque mesure et l'export en CSV, et calcule la consommation et le coût du trajet.",
            CAMERA to "Elle filme la route pendant la lecture, avec ou sans le son, et garde la vidéo en cas de choc.",
            CLOUD to "Elle envoie les vidéos de la dashcam vers ton NAS, Google Drive, un stockage S3 ou une clé USB, jusqu'à trois à la fois.",
        )
    }

    /** Ce que fait la page dans la version complète, si elle lui est réservée. */
    val locked: String? get() = FULL[this]
}

@Composable
fun SettingsScreen(store: ConfigStore, config: Config, running: Boolean, page: Page?, open: (Page) -> Unit) {
    when (page) {
        null -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            for (p in Page.entries) {
                Column(Modifier.fillMaxWidth().clickable { open(p) }.padding(horizontal = 16.dp, vertical = 14.dp)) {
                    Text(if (p.locked != null) "🔒 ${p.title}" else p.title, style = MaterialTheme.typography.titleMedium); Hint(if (p.locked != null) FULL_ONLY else p.hint)
                }
                HorizontalDivider()
            }
            Box(Modifier.padding(16.dp)) { Hint(Edition.MORE) }
        }
        Page.ADAPTER -> ForVehicle(store, config, running, Part.ADAPTER)
        Page.PIDS -> ForVehicle(store, config, running, Part.PIDS)
        Page.ALARMS -> Alarms(store, config)
        else -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).imePadding(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val locked = page.locked
            if (locked != null) {
                Section(FULL_ONLY)
                Hint(locked)
                if (page == Page.VPN) Hint("Dans la version Lite, tu peux toujours allumer toi-même ton tunnel dans l'appli WireGuard : les envois y passeront.")
            } else when (page) {
                Page.GENERAL -> {
                    SwitchLine("Garder l'écran allumé", "Sur l'écran Direct, pendant la lecture.", config.keepScreenOn) { on -> store.update { it.copy(keepScreenOn = on) } }
                    SwitchLine("Démarrer à l'ouverture", "Position et lecture commencent dès que tu ouvres l'appli, une fois les autorisations données.", config.autoStart) { on -> store.update { it.copy(autoStart = on) } }
                    SwitchLine("Rappel de l'adaptateur", "Une notification quand tu arrêtes ou quittes, pour penser à le débrancher.", config.remind) { on -> store.update { it.copy(remind = on) } }
                    OutlinedTextField(config.driver, { v -> store.update { it.copy(driver = v.take(20)) } }, Modifier.fillMaxWidth(), label = { Text("Conducteur (facultatif)") }, singleLine = true, keyboardOptions = KeyboardOptions(capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Words))
                    Hint("Le prénom de qui conduit avec ce téléphone. Il sert au bilan du carnet, et ton Home Assistant l'affiche pendant que ce téléphone lit la voiture. Mets un prénom différent sur chaque téléphone.")
                }
                Page.BOOK -> BookPage(config) { open(Page.GENERAL) }
                Page.THEME -> {
                    // Rien à perdre ici : le choix se voit et s'enregistre dès l'appui
                    val saved = (LocalContext.current.applicationContext as App).store
                    Hint("Le choix s'applique et reste enregistré tout de suite.")
                    Section("Aspect")
                    Choice(listOf("auto" to "Comme le téléphone", "clair" to "Clair", "sombre" to "Sombre"), config.theme) { v -> saved.update { it.copy(theme = v) } }
                    Section("Couleur")
                    Choice(ACCENTS.mapIndexed { i, a -> i to a.first }, config.accent) { v -> saved.update { it.copy(accent = v) } }
                    Locked("Tableaux de bord", "Cockpit de nuit, cadrans ou sport : l'écran Direct change d'habillage, avec un autre choix possible pour la nuit.")
                }
                Page.UNITS -> {
                    val u = config.units
                    fun set(n: Units) = store.update { it.copy(units = n) }
                    Hint("Pour l'affichage seulement : Home Assistant reçoit toujours les mêmes unités.")
                    Section("Vitesse et distance"); Choice(listOf(false to "km/h, km", true to "mph, miles"), u.miles) { set(u.copy(miles = it)) }
                    Section("Température"); Choice(listOf(false to "°C", true to "°F"), u.fahrenheit) { set(u.copy(fahrenheit = it)) }
                    Section("Pression"); Choice(listOf("" to "D'origine", "bar" to "bar", "kPa" to "kPa", "psi" to "psi"), u.pressure) { set(u.copy(pressure = it)) }
                }
                Page.CRASH -> CrashPage(config)
                Page.UPLOAD -> Upload(store, config)
                Page.ENGINE -> {
                    SwitchLine("Surveiller les codes défaut", "Toutes les 3 minutes pendant la lecture. Un nouveau code te prévient une seule fois ; leur nombre et leur liste partent aussi vers Home Assistant.", config.watchFaults) { on -> store.update { it.copy(watchFaults = on) } }
                    SwitchLine("Suivre la température du moteur", "Dit quand le liquide atteint 80 °C, et prévient si le moteur monte trop haut en régime sous 60 °C.", config.warmUp) { on -> store.update { it.copy(warmUp = on) } }
                    if (config.watchFaults || config.warmUp) SwitchLine("Dire ces annonces à voix haute", "", config.voiceEngine) { on -> store.update { it.copy(voiceEngine = on) } }
                    Hint("Le régime conseillé moteur froid est de 3000 tr/min au plus. L'huile chauffe plus lentement que l'eau : reste doux encore quelques minutes.")
                }
                Page.CHRONO -> Chrono(running)
                Page.BACKUP -> BackupPage(running)
                Page.VOICE -> {
                    SwitchLine("Dire les alarmes", "Par la voix du téléphone, ou de l'autoradio s'il est relié.", config.voice) { on -> store.update { it.copy(voice = on) } }
                    SwitchLine("Dire quand la voiture est connectée", "", config.voiceLink) { on -> store.update { it.copy(voiceLink = on) } }
                }
                Page.ZONES -> {
                    Locked("Limitations de vitesse", "Le panneau de la route suivie s'affiche pendant la conduite, avec une alerte, parlée si tu veux, à partir de 3 km/h de trop.")
                    SwitchLine("Signaler les zones de danger", "Pendant le trajet, un bandeau et une notification à l'entrée de chaque zone.", config.zones) { on -> store.update { it.copy(zones = on) } }
                    if (config.zones) SwitchLine("Les dire à voix haute", "« Zone de danger. Prudence. »", config.voiceZones) { on -> store.update { it.copy(voiceZones = on) } }
                    SwitchLine("Accidents et travaux en direct", "Bison Futé, sur les routes nationales sans péage. Ta position n'est pas envoyée.", config.events) { on -> store.update { it.copy(events = on) } }
                    SwitchLine("Carte en direct", MAP_PRIVACY, config.liveMap) { on -> store.update { it.copy(liveMap = on) } }
                    if (config.zones && !config.gps) Hint("Active aussi Position GPS dans les réglages : sans elle, aucune zone ne peut être signalée.")
                    val app = LocalContext.current.applicationContext as App
                    val day by produceState("") { value = withContext(Dispatchers.IO) { app.zones.zones().day } }
                    Hint("Une zone mesure au moins 500 m en ville, 2 km sur route et 4 km sur voie rapide. Comme la loi l'exige, l'appli n'indique jamais l'emplacement d'un radar.")
                    Hint("La liste est complétée chaque semaine par OpenStreetMap (© contributeurs, ODbL). Accidents et travaux : Bison Futé, Licence Ouverte.")
                    Hint("Les contrôles mobiles et les radars de chantier n'y sont pas, et une zone peut manquer : respecte toujours les limitations.")
                    if (day.length == 10) Hint("Source : ministère de l'Intérieur, data.gouv.fr, liste du ${day.substring(8)}/${day.substring(5, 7)}/${day.take(4)}. L'appli cherche une nouvelle liste chaque semaine, sans envoyer ta position.")
                }
                Page.GPS -> {
                    SwitchLine("Envoyer la position", "Position du téléphone entre Démarrer et Arrêter, même sans adaptateur. Prend effet au prochain démarrage.", config.gps) { on -> store.update { it.copy(gps = on) } }
                    val status by Live.status.collectAsStateWithLifecycle()
                    if (status.running) StateLine("État", status.gps)
                }
                else -> Help(config)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> Choice(options: List<Pair<T, String>>, current: T, choose: (T) -> Unit) = FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    for ((v, label) in options) FilterChip(v == current, { choose(v) }, { Text(label) })
}

/** Réglages propres à une voiture : on choisit laquelle s'il y en a plusieurs. */
@Composable
private fun ForVehicle(store: ConfigStore, config: Config, running: Boolean, part: Part) {
    var id by rememberSaveable { mutableStateOf(config.selected) }
    val v = config.vehicles.find { it.id == id } ?: config.vehicles.firstOrNull()
    if (v == null) { Box(Modifier.padding(16.dp)) { Hint("Ajoute d'abord une voiture dans l'onglet Voitures.") }; return }
    Column(Modifier.fillMaxSize()) {
        if (config.vehicles.size > 1) Box(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp)) { Choice(config.vehicles.map { it.id to it.name.ifBlank { "Sans nom" } }, v.id) { id = it } }
        key(v.id) { VehicleScreen(store, v, running, part) }
    }
}

/** Home Assistant dessine le QR code en clair sur fond sombre avec un thème sombre : les deux sens sont lus. */
fun scanOptions(): ScanOptions = ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
    .setPrompt("Vise le QR code affiché par Home Assistant").setBeepEnabled(false).setOrientationLocked(false)
    .addExtra(Intents.Scan.SCAN_TYPE, Intents.Scan.MIXED_SCAN)

@Composable
private fun Upload(store: ConfigStore, config: Config) {
    val context = LocalContext.current
    val app = context.applicationContext as App
    val scope = rememberCoroutineScope()
    var url by rememberSaveable { mutableStateOf(config.url) }
    var visible by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var testing by remember { mutableStateOf(false) }
    val problem = if (url.isBlank()) null else HaSender.problem(url)
    fun change(v: String) {
        url = v.trim(); result = null
        if (url.isBlank() || HaSender.problem(url) == null) store.update { c -> if (c.url == url) c else c.copy(url = url, vehicles = c.vehicles.map { it.copy(haName = "") }) }
    }
    fun test() {
        testing = true; result = null
        val tested = url
        scope.launch {
            val r = withContext(Dispatchers.IO) { HaSender(tested).sendPatiently(emptyList()) }
            result = when (r) {
                HaSender.Result.Ok -> true to "Home Assistant répond et accepte cette application."
                HaSender.Result.UnknownWebhook -> false to HaSender.UNKNOWN + ". Si tu viens de scanner le QR code, valide d'abord la fenêtre dans Home Assistant."
                is HaSender.Result.Failed -> false to r.reason
            }
            if (r == HaSender.Result.Ok && tested == app.store.config.value.url) app.register()
            testing = false
        }
    }
    val scanner = rememberLauncherForActivityResult(ScanContract()) { r ->
        val text = r.contents?.trim()
        when {
            text == null -> if (r.originalIntent?.hasExtra("MISSING_CAMERA_PERMISSION") == true) result = false to "Autorise l'appareil photo pour scanner le QR code."
            // Un autre QR code ne remplace jamais l'adresse déjà enregistrée
            HaSender.problem(text) != null -> result = false to "Ce QR code n'est pas celui de l'intégration OBD2HA."
            else -> { change(text); store.commit(); test() }
        }
    }

    Section("Home Assistant")
    Hint("Dans Home Assistant : Paramètres > Appareils et services > OBD2HA > Configurer > Afficher le QR code.")
    Button({
        scanner.launch(scanOptions())
    }, enabled = !testing) { Text("Scanner le QR code") }
    Hint("Ou colle l'adresse en entier, avec la clé après #. Garde-la secrète : elle associe ton téléphone.")
    OutlinedTextField(
        url, { change(it) },
        Modifier.fillMaxWidth(), label = { Text("Adresse privée") }, singleLine = true, isError = problem != null,
        supportingText = problem?.let { { Text(it) } },
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        trailingIcon = { TextButton({ visible = !visible }) { Text(if (visible) "Masquer" else "Voir") } },
    )
    if (url.startsWith("http://", true)) Hint("Attention : en http, l'adresse et la position circulent en clair. À réserver au réseau de la maison ou à un VPN.")
    OutlinedButton({ test() }, enabled = url.isNotBlank() && problem == null && !testing) { Text(if (testing) "Test en cours…" else "Tester la connexion") }
    result?.let { (ok, text) -> Text(text, color = (if (ok) Light.OK else Light.ERROR).color()) }

    Section("Fréquence")
    Text("Envoi")
    Choice(listOf(1, 2, 5, 10).map { it to "$it s" }, config.intervalS) { v -> store.update { it.copy(intervalS = v) } }
    Text("Mesures lentes (températures, niveaux, distances)")
    Choice(listOf(5, 10, 30, 60).map { it to "$it s" }, config.slowS) { v -> store.update { it.copy(slowS = v) } }
}

@Composable
private fun Alarms(store: ConfigStore, config: Config) {
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    editing?.let { id -> AlarmDialog(config, config.alarms.find { it.id == id }, { editing = null }, { a ->
        store.update { c -> c.copy(alarms = if (c.alarms.any { it.id == a.id }) c.alarms.map { if (it.id == a.id) a else it } else c.alarms + a) }; editing = null
    }, { store.update { c -> c.copy(alarms = c.alarms.filter { it.id != id }) }; editing = null }) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Hint("Une notification, et la voix si elle est activée, quand une mesure franchit le seuil. Fonctionne aussi écran éteint.") }
        items(config.alarms, key = { it.id }) { a ->
            Row(Modifier.fillMaxWidth().clickable { editing = a.id }.heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(a.label)
                    Hint("${config.vehicles.find { it.id == a.vehicleId }?.name.orEmpty()} · ${if (a.above) "au-dessus de" else "en dessous de"} ${display(a.threshold, a.unit)} ${a.unit}")
                }
                Switch(a.enabled, { on -> store.update { c -> c.copy(alarms = c.alarms.map { if (it.id == a.id) a.copy(enabled = on) else it }) } })
            }
        }
        item {
            if (config.vehicles.isEmpty()) Hint("Ajoute d'abord une voiture dans l'onglet Voitures.")
            else Button({ editing = "" }, Modifier.fillMaxWidth()) { Text("Ajouter une alarme") }
        }
    }
}

@Composable
private fun AlarmDialog(config: Config, a: Alarm?, dismiss: () -> Unit, save: (Alarm) -> Unit, delete: () -> Unit) {
    var vehicle by rememberSaveable { mutableStateOf(a?.vehicleId ?: config.selected.ifEmpty { config.vehicles.first().id }) }
    var pidId by rememberSaveable { mutableStateOf(a?.pidId ?: "k5") }
    var above by rememberSaveable { mutableStateOf(a?.above ?: true) }
    var level by rememberSaveable { mutableStateOf(a?.threshold?.let { if (it % 1.0 == 0.0) it.toLong().toString() else it.toString() } ?: "110") }
    var list by remember { mutableStateOf(false) }
    val pids = remember(vehicle) { StandardPids.ALL + (if (config.vehicles.any { it.id == vehicle && it.peugeot }) PeugeotPids.ALL else emptyList()) + Reader.VOLTAGE + TripComputer.TRIP_KM }
    val pid = pids.find { Readings.id(it) == pidId }
    val value = level.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }
    AlertDialog(dismiss, {
        TextButton({ save(Alarm(a?.id ?: UUID.randomUUID().toString(), vehicle, pidId, pid!!.name, pid.unit, above, value!!, a?.enabled ?: true)) }, enabled = pid != null && value != null) { Text("Enregistrer") }
    }, dismissButton = { if (a != null) TextButton(delete) { Text("Supprimer") }; TextButton(dismiss) { Text("Annuler") } },
        title = { Text(if (a == null) "Ajouter une alarme" else "Modifier l'alarme") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (config.vehicles.size > 1) Choice(config.vehicles.map { it.id to it.name.ifBlank { "Sans nom" } }, vehicle) { vehicle = it }
                Box {
                    OutlinedButton({ list = true }, Modifier.fillMaxWidth()) { Text(pid?.name ?: "Choisir la mesure") }
                    DropdownMenu(list, { list = false }) { pids.forEach { p -> DropdownMenuItem({ Text(p.name) }, { pidId = Readings.id(p); list = false }) } }
                }
                Choice(listOf(true to "Au-dessus de", false to "En dessous de"), above) { above = it }
                OutlinedTextField(level, { level = it }, Modifier.fillMaxWidth(), label = { Text("Seuil" + pid?.unit.orEmpty().let { if (it.isEmpty()) "" else " ($it)" }) }, singleLine = true, isError = value == null)
            }
        })
}

@Composable
private fun Help(config: Config) {
    val context = LocalContext.current
    var ticket by rememberSaveable { mutableStateOf<Boolean?>(null) }
    ticket?.let { bug -> Ticket(bug, config) { ticket = null }; return }
    Section("Un problème, une idée ?")
    Hint("L'appli prépare un ticket sur GitHub. Tu relis et tu l'envoies avec ton compte GitHub, gratuit.")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button({ ticket = true }) { Text("Signaler un bug") }
        OutlinedButton({ ticket = false }) { Text("Proposer une idée") }
    }
    var journal by rememberSaveable { mutableStateOf(false) }
    Section("Aide au dépannage")
    val lines by Live.journal.collectAsStateWithLifecycle()
    Hint("Échanges avec l'adaptateur. Ni l'adresse privée ni la position n'y figurent.")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton({ journal = !journal }) { Text(if (journal) "Masquer le journal" else "Voir le journal") }
        if (lines.isNotEmpty()) OutlinedButton({ copy(context, lines.joinToString("\n")) }) { Text("Copier") }
    }
    if (journal) Text(if (lines.isEmpty()) "Journal vide" else lines.takeLast(120).joinToString("\n"), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
    Section("À propos")
    Hint("${Edition.NAME} ${BuildConfig.VERSION_NAME}. Application non officielle, sans lien avec Home Assistant ni Torque. Elle lit la voiture et n'y modifie rien. Bluetooth basse consommation adapté d'OBD2 Reader (licence MIT, © 2026 zakwakian).")
    Hint("Ne manipule pas le téléphone en conduisant.")
    val browser = LocalUriHandler.current
    var closed by remember { mutableStateOf(false) }
    OutlinedButton({ closed = runCatching { browser.openUri(Edition.PRIVACY) }.isFailure }) { Text("Politique de confidentialité") }
    if (closed) Hint("Aucun navigateur sur ce téléphone. Adresse : ${Edition.PRIVACY}")
}

/** Ticket public : ce qui part est montré avant d'ouvrir GitHub. */
@Composable
private fun Ticket(bug: Boolean, config: Config, dismiss: () -> Unit) {
    val context = LocalContext.current
    val browser = LocalUriHandler.current
    var title by rememberSaveable { mutableStateOf("") }
    var text by rememberSaveable { mutableStateOf("") }
    var join by rememberSaveable { mutableStateOf(true) }
    var show by rememberSaveable { mutableStateOf(false) }
    var closed by remember { mutableStateOf(false) }
    // Figé à l'ouverture : ce qui est relu est exactement ce qui part
    val journal = remember { Live.journal.value }
    val car = config.vehicles.find { it.id == config.selected } ?: config.vehicles.firstOrNull()
    val facts = listOfNotNull(
        "${Edition.NAME} ${BuildConfig.VERSION_NAME}", "Android ${Build.VERSION.RELEASE}",
        car?.takeIf { bug }?.let { "Adaptateur : ${it.link.name}, protocole ${it.lastProtocol.ifEmpty { it.protocol }}" },
    )
    val lines = if (bug && join) journal else emptyList()
    Section(if (bug) "Signaler un bug" else "Proposer une idée")
    OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), label = { Text("Titre") }, prefix = { Text(if (bug) "[bug] " else "[request] ") }, singleLine = true)
    OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text(if (bug) "Que s'est-il passé, et quand ?" else "Ton idée") }, minLines = 3)
    if (bug) Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Joindre le journal", Modifier.weight(1f)); Switch(join, { join = it })
    }
    Hint("Le ticket est public. Noms, adresses et positions sont retirés, mais relis avant d'envoyer.")
    if (bug && join) Hint("S'il est trop long, seules les dernières lignes sont jointes. Le ticket entier est alors copié : colle-le dans GitHub à la place.")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button({
            val (url, whole) = Report.link(bug, title, text, facts, lines, config)
            if (!whole) copy(context, Report.body(bug, text, facts, lines, config))
            if (runCatching { browser.openUri(url) }.isSuccess) dismiss() else closed = true
        }, enabled = title.isNotBlank()) { Text("Ouvrir GitHub") }
        OutlinedButton(dismiss) { Text("Annuler") }
    }
    if (closed) Text("Aucun navigateur sur ce téléphone.", color = MaterialTheme.colorScheme.error)
    TextButton({ show = !show }) { Text(if (show) "Masquer ce qui part" else "Voir ce qui part") }
    if (show) {
        val whole = remember(text, join) { Report.body(bug, text, facts, lines, config) }
        Text(whole, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
    }
}

internal fun copy(context: Context, text: String) {
    val clip = ClipData.newPlainText("Journal OBD2HA", text)
    if (Build.VERSION.SDK_INT >= 33) clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}
