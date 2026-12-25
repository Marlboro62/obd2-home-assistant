package io.github.marlboro62.obd2ha.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.marlboro62.obd2ha.App
import io.github.marlboro62.obd2ha.core.Clip
import io.github.marlboro62.obd2ha.core.Cloud
import io.github.marlboro62.obd2ha.core.CloudKind
import io.github.marlboro62.obd2ha.core.Definition
import io.github.marlboro62.obd2ha.core.Lens
import io.github.marlboro62.obd2ha.data.Config
import io.github.marlboro62.obd2ha.data.ConfigStore
import io.github.marlboro62.obd2ha.service.Cameras
import io.github.marlboro62.obd2ha.service.GoogleDrive
import io.github.marlboro62.obd2ha.service.Live
import io.github.marlboro62.obd2ha.service.ObdService
import io.github.marlboro62.obd2ha.service.UploadJob
import io.github.marlboro62.obd2ha.service.Uploads
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Locale

/** Interrupteur du son : l'autorisation du micro n'est demandée qu'à ce moment-là. */
@Composable
private fun soundSwitch(store: ConfigStore): (Boolean) -> Unit {
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) store.update { it.copy(camSound = true) } else Toast.makeText(context, "Autorise le micro pour OBD2HA dans les réglages Android.", Toast.LENGTH_LONG).show()
    }
    return { on -> if (!on || context.granted(Manifest.permission.RECORD_AUDIO)) store.update { it.copy(camSound = on) } else ask.launch(Manifest.permission.RECORD_AUDIO) }
}

/** Dans Direct : ce que fait la caméra, le son et la protection de la séquence. */
@Composable
fun CamBar(store: ConfigStore, config: Config, tick: Long) {
    val cam by Live.cam.collectAsStateWithLifecycle(); val context = LocalContext.current
    val sound = soundSwitch(store)
    Card(Modifier.fillMaxWidth(), shape = CARD, colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(11.dp).background(if (cam.filming) Color(0xFFE5322D) else Color(0xFF8A93A3), CircleShape))
                Text(if (cam.filming) "Dashcam " + ((tick - cam.since).coerceAtLeast(0) / 1000).let { "%d:%02d".format(it / 60, it % 60) } else cam.problem.ifEmpty { "Dashcam : démarrage…" }, Modifier.weight(1f).padding(start = 10.dp), fontWeight = FontWeight.SemiBold)
                if (cam.filming) if (cam.kept) Text("Protégée", Modifier.padding(horizontal = 12.dp), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold) else TextButton({ ObdService.keepClip(context) }) { Text("Protéger") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (cam.filming) Text(cam.format, Modifier.padding(end = 12.dp), style = MaterialTheme.typography.bodySmall)
                Text(if (config.camSound) "Son enregistré" else "Son coupé", Modifier.weight(1f)); Switch(config.camSound, sound)
            }
        }
    }
}

private fun size(b: Long) = if (b >= 1_000_000_000) "%.1f Go".format(Locale.FRANCE, b / 1e9) else "${(b + 999_999) / 1_000_000} Mo"

@Composable
fun DashcamPage(store: ConfigStore, config: Config, running: Boolean, cloud: () -> Unit) {
    val context = LocalContext.current; val sound = soundSwitch(store)
    var refused by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> refused = !ok; if (ok) store.update { it.copy(cam = true) } }
    SwitchLine("Filmer la route", "Pendant la lecture, écran éteint compris. Séquences de 3 minutes, les plus anciennes effacées quand la place est pleine.", config.cam) { on ->
        if (!on || context.granted(Manifest.permission.CAMERA)) store.update { it.copy(cam = on) } else ask.launch(Manifest.permission.CAMERA)
    }
    if (refused) Hint("Autorise la caméra pour OBD2HA dans les réglages Android.")
    SwitchLine("Enregistrer le son", "Coupé d'office. Préviens tes passagers avant de l'activer. Le même bouton est dans Direct.", config.camSound, sound)
    Section("Caméra")
    Choice(listOf(false to "Arrière", true to "Avant"), config.camFront) { v -> store.update { it.copy(camFront = v) } }
    if (config.camFront) Hint("Elle filme l'habitacle : préviens tes passagers.")
    if (config.cam && !running) key(config.camFront) { Framing(config.camFront) }
    val able = remember(config.camFront) { Cameras.read(context, config.camFront) }
    val lens = able?.closest(config.camLens) ?: config.camLens
    fun set(l: Lens) = store.update { if (it.camFront) it.copy(camFrontLens = l) else it.copy(camBackLens = l) }
    Section("Résolution")
    if (able == null) Hint("Ce téléphone ne dit pas ce que cette caméra sait filmer. L'appli prendra ce qui s'en approche.")
    val sizes = able?.rates?.keys?.sorted() ?: listOf(Definition.FHD, Definition.HD)
    Choice(sizes.map { d -> d to "${d.label}, ${d.width} × ${d.height}" + if (able != null && d == able.best) " (max)" else "" }, lens.definition) { d ->
        // La cadence choisie reste si cette résolution la permet ; en mode sport, la plus rapide
        set(Lens(d, if (config.camSport) able?.rates?.get(d)?.max() ?: 30 else config.camLens.fps).let { able?.closest(it) ?: it })
    }
    Section("Images par seconde")
    Choice((able?.rates?.get(lens.definition) ?: listOf(30)).map { it to "$it" }, lens.fps) { f -> set(lens.copy(fps = f)) }
    val hourly = lens.definition.gbPerHour(lens.fps)
    Hint("Environ ${"%.1f".format(Locale.FRANCE, hourly)} Go par heure : ${config.camGb} Go gardent ${(config.camGb / hourly * 60).toInt().let { if (it < 60) "$it min" else "${it / 60} h ${"%02d".format(it % 60)}" }} de route.")
    if (lens.definition == Definition.UHD || lens.fps > 30) Hint("Ce réglage chauffe davantage le téléphone et allonge l'envoi. S'il n'y arrive pas, l'appli filme plus simplement et le dit dans Direct.")
    SwitchLine("Mode sport", "Pour l'autoroute : le plus d'images par seconde possible" + (if (able?.sport == true) ", temps de pose court" else "") + (if (able?.far == true && !config.camFront) ", netteté réglée sur le lointain" else "") + ". De nuit, l'image peut être plus sombre.", config.camSport) { on ->
        store.update { c -> val fast = able?.rates?.get(lens.definition)?.max(); c.copy(camSport = on).let { if (!on || fast == null) it else if (it.camFront) it.copy(camFrontLens = lens.copy(fps = fast)) else it.copy(camBackLens = lens.copy(fps = fast)) } }
    }
    Section("Place sur le téléphone")
    Choice(listOf(2 to "2 Go", 5 to "5 Go", 10 to "10 Go", 20 to "20 Go", 50 to "50 Go"), config.camGb) { v -> store.update { it.copy(camGb = v) } }
    Section("Protéger en cas de choc")
    Choice(listOf(1.3 to "Sensible", 2.0 to "Normal", 3.0 to "Choc fort"), config.camShock) { v -> store.update { it.copy(camShock = v) } }
    Hint("Un freinage d'urgence protège aussi la séquence. Une séquence protégée n'est jamais effacée toute seule.")
    SwitchLine("Écrire sur l'image", "Date, vitesse, régime, voiture et conducteur.", config.camText) { on -> store.update { it.copy(camText = on) } }
    OutlinedTextField(config.driver, { v -> store.update { it.copy(driver = v.take(20)) } }, Modifier.fillMaxWidth(), label = { Text("Conducteur (facultatif)") }, singleLine = true, keyboardOptions = KeyboardOptions(capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Words))
    Hint("Le prénom de qui conduit avec ce téléphone. Il s'écrit en haut de l'image, et le nom des vidéos devient « ${config.copy(driver = config.driver.ifBlank { "Camille" }).crew("Mercedes")} ». Mets un prénom différent sur chaque téléphone.")
    OutlinedButton(cloud, Modifier.fillMaxWidth()) { Text(config.clouds.filter { it.kind != CloudKind.NONE }.let { l -> if (l.isEmpty()) "Envoyer les vidéos ailleurs" else "Envoi : " + l.joinToString(", ") { it.short } }) }
    Section("Vidéos")
    Videos(config)
    Section("À savoir")
    Hint("Fixe le téléphone sans gêner la vue et branche-le : filmer chauffe et vide la batterie. L'enregistrement se met en pause s'il est trop chaud, ou à 15 % de batterie s'il n'est pas branché. Il s'arrête deux minutes après le moteur. Ne publie pas d'images où l'on reconnaît des visages ou des plaques.")
}

/** Avancement de l'envoi, de 0 à 100 %. [card] : dans Direct, il disparaît une fois lu. */
@Composable
fun UploadBar(card: Boolean = false) {
    val s by Live.uploads.collectAsStateWithLifecycle()
    var old by remember(s) { mutableStateOf(false) }
    LaunchedEffect(s) { if (card && !s.busy) { delay(30_000); old = true } }
    if (!s.busy && (s.message.isEmpty() || old)) return
    @Composable fun body() = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row {
            Text(if (s.busy) "Envoi de la vidéo ${s.rank} sur ${s.total}" + (if (s.to.isEmpty()) "" else " vers ${s.to}") else s.message.replaceFirstChar(Char::uppercase), Modifier.weight(1f))
            if (s.busy || s.percent == 100) Text("${s.percent} %", fontWeight = FontWeight.SemiBold)
        }
        if (s.busy || s.percent == 100) LinearProgressIndicator({ s.percent / 100f }, Modifier.fillMaxWidth().height(8.dp))
    }
    if (card) Card(Modifier.fillMaxWidth(), shape = CARD, colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer)) { Box(Modifier.padding(16.dp)) { body() } } else body()
}

/** Aperçu pour orienter le téléphone ; rien n'est enregistré. */
@Composable
private fun Framing(front: Boolean) {
    var open by rememberSaveable { mutableStateOf(false) }
    OutlinedButton({ open = !open }, Modifier.fillMaxWidth()) { Text(if (open) "Fermer l'aperçu" else "Régler le cadrage") }
    if (!open) return
    val context = LocalContext.current; val owner = LocalLifecycleOwner.current
    val view = remember { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FIT_CENTER } }
    var problem by remember { mutableStateOf("") }
    val shown = remember { Preview.Builder().build() }
    LaunchedEffect(Unit) {
        val p = try { ProcessCameraProvider.awaitInstance(context) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { problem = "Caméra indisponible."; return@LaunchedEffect }
        try { shown.surfaceProvider = view.surfaceProvider; p.bindToLifecycle(owner, if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA, shown); kotlinx.coroutines.awaitCancellation() }
        catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { problem = "Caméra indisponible." }
        finally { p.unbind(shown) }
    }
    if (problem.isEmpty()) AndroidView({ view }, Modifier.fillMaxWidth().height(260.dp)) else Hint(problem)
}

private fun Context.video(c: Clip, share: Boolean) {
    val uri = try { FileProvider.getUriForFile(this, "$packageName.videos", c.file) } catch (e: IllegalArgumentException) { return }
    val i = (if (share) Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, uri) else Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4")).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    i.clipData = android.content.ClipData.newRawUri("", uri)
    try { startActivity(if (share) Intent.createChooser(i, "Partager la vidéo") else i) } catch (e: ActivityNotFoundException) { Toast.makeText(this, "Aucune appli ne lit cette vidéo.", Toast.LENGTH_LONG).show() }
}

@Composable
private fun Videos(config: Config) {
    val targets = Uploads.targets(config); val erased = config.cloud.delete && targets.isNotEmpty()
    val context = LocalContext.current; val app = context.applicationContext as App; val scope = rememberCoroutineScope()
    var clips by remember { mutableStateOf<List<Clip>>(emptyList()) }
    var limit by rememberSaveable { mutableIntStateOf(20) }
    val cam by Live.cam.collectAsStateWithLifecycle()
    val upload by Live.uploads.collectAsStateWithLifecycle()
    var deleting by remember { mutableStateOf<Clip?>(null) }
    suspend fun refresh() { clips = withContext(Dispatchers.IO) { app.clips.list().reversed() } }
    LaunchedEffect(Unit) { while (true) { refresh(); delay(3_000) } }
    fun change(action: () -> Unit) { scope.launch { withContext(Dispatchers.IO) { action() }; refresh() } }
    deleting?.let { c -> Confirm("Supprimer cette vidéo ?", "Elle disparaît du téléphone." + if (c.sent) " La copie déjà envoyée reste." else "", "Supprimer", { deleting = null }) { change { app.clips.delete(c.file) } } }
    Hint(if (clips.isEmpty()) (if (erased) "Aucune vidéo sur le téléphone : celles qui sont envoyées y sont effacées, tu l'as choisi dans Envoi des vidéos." else "Aucune vidéo pour l'instant.") else "${clips.size} vidéo${if (clips.size > 1) "s" else ""}, ${size(clips.sumOf { it.bytes })}")
    UploadBar()
    if (cam.filming) Hint("Enregistrement en cours : la vidéo apparaîtra ici une fois terminée, au bout de 3 minutes ou à l'arrêt.")
    for (c in clips.take(limit)) Card(Modifier.fillMaxWidth(), shape = CARD, colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp)) {
            val (day, time, car) = c.file.name.removeSuffix(".mp4").removeSuffix("_gardee").split('_', limit = 3).let { Triple(it[0], it.getOrElse(1) { "" }, it.getOrElse(2) { "" }) }
            Text(day.split('-').reversed().joinToString("/") + " à " + time.chunked(2).take(2).joinToString(" h ") + " · " + car.replace('-', ' '), fontWeight = FontWeight.SemiBold)
            Hint(listOfNotNull(size(c.bytes), "protégée".takeIf { c.kept }, if (targets.size > 1) targets.filter { it.index in c.sentTo }.joinToString(", ") { it.value.short }.ifEmpty { null }?.let { "envoyée : $it" } else "envoyée".takeIf { c.sent }, "envoi en cours".takeIf { upload.busy && upload.name == c.file.name }).joinToString(" · "))
            FlowRow {
                TextButton({ context.video(c, false) }) { Text("Lire") }
                TextButton({ context.video(c, true) }) { Text("Partager") }
                TextButton({ change { app.clips.keep(c.file, !c.kept) } }) { Text(if (c.kept) "Ne plus protéger" else "Protéger") }
                TextButton({ deleting = c }) { Text("Supprimer") }
            }
        }
    }
    if (clips.size > limit) TextButton({ limit += 20 }) { Text("Voir plus") }
}

/** Choix des destinations, essai et envoi. */
@Composable
fun CloudPage(store: ConfigStore, config: Config) {
    val context = LocalContext.current; val app = context.applicationContext as App; val activity = LocalActivity.current; val scope = rememberCoroutineScope()
    var slot by rememberSaveable { mutableIntStateOf(0) }
    val c = config.clouds[slot]; val state by Live.uploads.collectAsStateWithLifecycle()
    val saved by app.store.config.collectAsStateWithLifecycle()
    fun set(change: (Cloud) -> Cloud) = store.update { it.with(slot, change(it.clouds[slot])) }
    var message by remember(slot, c.kind) { mutableStateOf("") }; var busy by remember { mutableStateOf(false) }
    Hint("Les vidéos partent une fois le trajet fini et le moteur éteint, dès que le réseau choisi est là et que la batterie du téléphone n'est pas faible. Elles vont directement chez toi ou chez le service choisi.")
    Section("Destinations")
    Hint("Jusqu'à trois copies de chaque vidéo : par exemple une à la maison, une à l'extérieur et une de secours sur une clé USB. Si l'une ne répond pas, les autres reçoivent quand même la leur.")
    Choice(config.clouds.mapIndexed { i, d -> i to "${i + 1} · ${d.short}" }, slot) { slot = it }
    Section("Destination ${slot + 1}")
    Choice(CloudKind.entries.map { it to it.label }, c.kind) { k -> set { it.to(k) } }
    if (c.kind != CloudKind.NONE) key(slot) {
    @Composable fun field(label: String, value: String, hidden: Boolean = false, change: (String) -> Unit) = OutlinedTextField(value, change, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true,
        visualTransformation = if (hidden) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = if (hidden) KeyboardType.Password else KeyboardType.Uri))
    when (c.kind) {
        CloudKind.DRIVE -> {
            val answer = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
                message = try { GoogleDrive.answer(activity!!, r.data); "Google Drive est connecté." } catch (e: Exception) { GoogleDrive.explain(e) }
            }
            Hint("L'appli ne voit que les fichiers qu'elle y dépose.")
            Button({
                message = ""
                GoogleDrive.ask(activity!!).addOnSuccessListener { r -> val p = r.pendingIntent; if (r.hasResolution() && p != null) answer.launch(IntentSenderRequest.Builder(p.intentSender).build()) else message = "Google Drive est connecté." }
                    .addOnFailureListener { message = GoogleDrive.explain(it) }
            }, Modifier.fillMaxWidth()) { Text("Connecter Google Drive") }
        }
        CloudKind.WEBDAV -> {
            Hint("Synology : installe le paquet WebDAV Server sur le NAS, puis indique son adresse et un dossier partagé, par exemple https://mon-nas.synology.me:5006/video. Crée de préférence un utilisateur limité à ce dossier.")
            Hint("OpenMediaVault : installe le module openmediavault-webdav, puis indique l'adresse du NAS suivie de /webdav, par exemple https://mon-nas.fr/webdav. Dans ses options supplémentaires, ajoute « client_max_body_size 0; », sinon les vidéos sont trop lourdes.")
            field("Adresse", c.url) { v -> set { it.copy(url = v.trim()) } }
            field("Identifiant", c.user) { v -> set { it.copy(user = v) } }
            field("Mot de passe", c.secret, true) { v -> set { it.copy(secret = v) } }
        }
        CloudKind.USB -> {
            val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
                if (uri != null) message = try {
                    context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    set { it.copy(url = uri.toString()) }; "Dossier choisi. Essaie-le, puis appuie sur Enregistrer."
                } catch (e: SecurityException) { "Android refuse ce dossier : choisis-en un autre." }
            }
            Hint("Branche la clé avec un adaptateur USB-C, puis choisis un dossier dessus. Si Android refuse, crées-y d'abord un dossier. L'appli n'a accès qu'à lui.")
            Hint("La clé peut rester débranchée : rebranche-la, ouvre l'appli moteur éteint, et les copies en attente se font. Attends la fin avant de la retirer. Préfère une clé en exFAT : FAT32 refuse les fichiers de plus de 4 Go.")
            if (c.url.isNotEmpty()) Text("Dossier : " + (android.net.Uri.parse(c.url).lastPathSegment.orEmpty().substringAfter(':').ifEmpty { "racine de la clé" }))
            Button({ try { pick.launch(null) } catch (e: ActivityNotFoundException) { message = "Ce téléphone ne sait pas choisir un dossier." } }, Modifier.fillMaxWidth()) { Text(if (c.url.isEmpty()) "Choisir le dossier" else "Changer de dossier") }
        }
        else -> {
            Hint("Amazon S3, Backblaze, Scaleway, MinIO… Amazon Photos ne permet pas l'envoi par une autre appli. Crée une clé limitée à ce compartiment.")
            field("Adresse", c.url) { v -> set { it.copy(url = v.trim()) } }
            Hint("Exemple pour Paris : https://s3.eu-west-3.amazonaws.com")
            field("Région (eu-west-3)", c.region) { v -> set { it.copy(region = v.trim()) } }
            field("Compartiment (bucket)", c.bucket) { v -> set { it.copy(bucket = v.trim()) } }
            field("Clé d'accès", c.user) { v -> set { it.copy(user = v.trim()) } }
            field("Clé secrète", c.secret, true) { v -> set { it.copy(secret = v.trim()) } }
        }
    }
    field(if (c.kind == CloudKind.USB) "Sous-dossier" else "Dossier", c.folder) { v -> set { it.copy(folder = v) } }
    OutlinedButton({
        val p = c.problem()
        if (p != null) message = p else { busy = true; message = "Essai en cours…"; scope.launch {
            message = withContext(Dispatchers.IO) { try { Uploads.remote(app, c) { false }.check(); "Ça marche : les vidéos pourront être envoyées." } catch (e: IOException) { e.message.orEmpty() } }; busy = false
        } }
    }, Modifier.fillMaxWidth(), enabled = !busy) { Text(if (c.kind == CloudKind.USB) "Essayer la clé" else "Essayer la connexion") }
    if (message.isNotEmpty()) Text(message)
    SwitchLine("Envoyer après chaque trajet", "Sinon, seulement avec le bouton du bas.", c.auto) { on -> set { it.copy(auto = on) } }
    if (c.kind != CloudKind.USB) SwitchLine("Aussi avec les données mobiles", "Une heure de vidéo fait environ ${"%.0f".format(Locale.FRANCE, saved.camLens.run { definition.gbPerHour(fps) })} Go avec ta résolution. Sinon, l'envoi attend le Wi-Fi.", c.mobile) { on -> set { it.copy(mobile = on) } }
    SwitchLine("Seulement les séquences protégées", "Chocs, freinages d'urgence et celles que tu protèges.", c.keptOnly) { on -> set { it.copy(keptOnly = on) } }
    }
    if (config.clouds.all { it.kind == CloudKind.NONE }) return
    Section("Pour toutes les destinations")
    SwitchLine("Effacer du téléphone après l'envoi", "Quand chaque destination a reçu sa copie. Sauf les séquences protégées, qui restent jusqu'à ce que tu les supprimes.", config.cloud.delete) { on -> store.update { it.copy(cloud = it.cloud.copy(delete = on)) } }
    if (saved.clouds != config.clouds) Hint("Appuie sur Enregistrer pour appliquer.") else {
        var again by remember { mutableIntStateOf(0) }; var asking by remember { mutableStateOf(false) }
        val sent by produceState(0, state, again, slot) { value = withContext(Dispatchers.IO) { app.clips.list().count { slot in it.sentTo } } }
        val left by produceState("", state, again) { value = withContext(Dispatchers.IO) { val all = Uploads.pending(app); if (Uploads.targets(app.store.config.value).size < 2) (if (all.isEmpty()) "" else "${all.size} à envoyer.") else all.groupBy { it.slot }.values.joinToString(", ") { "${it.size} vers ${it[0].cloud.short}" }.let { if (it.isEmpty()) "" else "À envoyer : $it." } } }
        val skipped by produceState(0, state, again, slot) { value = withContext(Dispatchers.IO) { Uploads.skipped(app, slot) } }
        if (!state.busy) Hint(left.ifEmpty { "Aucune vidéo à envoyer." })
        if (skipped > 0) Text((if (skipped == 1) "1 vidéo non protégée reste" else "$skipped vidéos non protégées restent") + " sur le téléphone, à cause du réglage « Seulement les séquences protégées ».")
        UploadBar()
        Button({ UploadJob.now(app) }, Modifier.fillMaxWidth(), enabled = !state.busy && left.isNotEmpty()) { Text("Envoyer maintenant") }
        if (sent > 0) {
            Hint((if (sent == 1) "1 vidéo du téléphone est marquée envoyée" else "$sent vidéos du téléphone sont marquées envoyées") + " à la destination ${slot + 1}.")
            TextButton({ asking = true }, enabled = !state.busy) { Text("Tout renvoyer") }
        }
        if (asking) Confirm("Tout renvoyer ?", "Utile après un changement d'adresse ou de dossier. Les vidéos encore sur le téléphone seront de nouveau à envoyer à la destination ${slot + 1} ; celles déjà reçues peuvent se retrouver en double.", "Renvoyer", { asking = false }) { asking = false; scope.launch { withContext(Dispatchers.IO) { app.clips.forget(slot) }; again++ } }
    }
}
