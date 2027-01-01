package io.github.marlboro62.obd2ha.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.marlboro62.obd2ha.App
import io.github.marlboro62.obd2ha.core.*
import io.github.marlboro62.obd2ha.data.Config
import io.github.marlboro62.obd2ha.data.Skins
import io.github.marlboro62.obd2ha.data.shown
import io.github.marlboro62.obd2ha.service.Live
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

/** Donne aux autres applis le seul fichier de thème qu'on leur envoie. */
class ThemeFiles : FileProvider()

/** Lit un thème choisi ou reçu, sans jamais charger un gros fichier. */
fun readSkin(context: Context, uri: Uri): Skin.Opened = try {
    val out = ByteArrayOutputStream()
    context.contentResolver.openInputStream(uri)!!.use { s -> val b = ByteArray(8_192); while (out.size() <= Skin.MAX_BYTES) { val n = s.read(b); if (n < 0) break; out.write(b, 0, n) } }
    if (out.size() > Skin.MAX_BYTES) Skin.Opened(null, "Ce fichier est trop gros pour un thème d'OBD2HA.") else Skin.open(out.toString("UTF-8"))
} catch (e: Exception) { Skin.Opened(null, "Ce fichier ne peut pas être lu.") }

private fun share(context: Context, s: Skin): String = try {
    val dir = File(context.cacheDir, "themes").apply { deleteRecursively(); mkdirs() }
    val f = File(dir, s.fileName).apply { writeText(s.file()) }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.themes", f)
    val send = Intent(Intent.ACTION_SEND).setType("application/json").putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_SUBJECT, "Thème OBD2HA : ${s.name}").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri("", uri)
    context.startActivity(Intent.createChooser(send, "Partager le thème")); ""
} catch (e: ActivityNotFoundException) { "Aucune appli ne peut envoyer ce fichier." } catch (e: java.io.IOException) { "Partage impossible." }

/** Réglages > Thème et cadrans > Mes thèmes. */
@Composable
fun SkinsPage(config: Config, save: ((Config) -> Config) -> Unit, close: () -> Unit) {
    BackHandler { close() }
    val context = LocalContext.current; val app = context.applicationContext as App; val scope = rememberCoroutineScope()
    val status by Live.status.collectAsStateWithLifecycle(); val received by app.received.collectAsStateWithLifecycle()
    val car = config.shown(status.vehicle.takeIf { status.running })
    var name by rememberSaveable { mutableStateOf("") }
    var open by rememberSaveable { mutableStateOf("") }
    var message by rememberSaveable { mutableStateOf("") }
    var shelf by remember { mutableStateOf<List<Gallery.Entry>?>(null) }; var busy by remember { mutableStateOf(false) }; var trouble by remember { mutableStateOf("") }
    var removing by remember { mutableStateOf<Skin?>(null) }
    // Le bouton peut être loin du haut de la page
    fun say(text: String) = android.widget.Toast.makeText(context, text, android.widget.Toast.LENGTH_LONG).show()
    var written by remember { mutableStateOf<Skin?>(null) }
    val load = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) { message = ""; scope.launch { app.received.value = withContext(Dispatchers.IO) { readSkin(context, uri) } } } }
    val write = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val s = written; if (uri != null && s != null) say(try { context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(s.file().toByteArray()) }; "Fichier enregistré." } catch (e: Exception) { "Enregistrement impossible." })
    }
    val full = config.skins.size >= Skin.MAX
    fun wear(s: Skin) {
        if (full && Skins.unsaved(config, car)) { message = "Tu as déjà ${Skin.MAX} thèmes : supprimes-en un pour garder ton apparence actuelle avant d'en changer."; return }
        val before = config.skins.size
        save { Skins.wear(it, car, s) }
        message = "« ${s.name} » est en place." + if (app.store.config.value.skins.size > before) " Ton apparence d'avant est gardée dans la liste." else ""
    }
    removing?.let { s -> Confirm("Supprimer « ${s.name} » ?", "Il disparaît de la liste. L'apparence actuelle ne change pas.", "Supprimer", { removing = null }) { save { c -> c.copy(skins = c.skins.filter { it.id != s.id }) }; message = "« ${s.name} » est supprimé." } }

    Row(verticalAlignment = Alignment.CenterVertically) { Text("Mes thèmes", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold); TextButton(close) { Text("Fermer") } }
    if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.primary)

    received?.let { r ->
        val s = r.skin
        if (s == null) { ColorCard(Kind.TEMP.colors()) { Text(r.problem); TextButton({ app.received.value = null }) { Text("Compris") } } }
        else {
            Section("Thème reçu : ${s.name}")
            SkinPreview(s, config.units); DialNames(s)
            Hint("Il ne change que l'apparence.")
            if (full) Hint("Tu as déjà ${Skin.MAX} thèmes : supprimes-en un pour ajouter celui-ci.")
            fun add(): Skin { val had = config.skins.map { it.id }.toSet(); save { Skins.keep(it, s) }; app.received.value = null; return app.store.config.value.skins.last { it.id !in had } }
            Button({ wear(add()) }, Modifier.fillMaxWidth(), enabled = config.skins.size < Skin.MAX - 1) { Text("Ajouter et utiliser") }
            OutlinedButton({ message = "« ${add().name} » est dans ta liste." }, Modifier.fillMaxWidth(), enabled = !full) { Text("Ajouter à ma liste") }
            TextButton({ app.received.value = null }, Modifier.fillMaxWidth()) { Text("Ne pas l'ajouter") }
            HorizontalDivider()
        }
    }

    Section("Thèmes à télécharger")
    val found = shelf
    if (found == null) Hint("La liste vient de la page GitHub d'OBD2HA, contactée seulement quand tu appuies. Rien de tes voitures n'est envoyé.")
    else if (found.isEmpty()) Hint("Aucun thème pour l'instant.")
    else for (e in found) Card(Modifier.fillMaxWidth(), shape = CARD, colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(e.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            if (e.about.isNotEmpty()) Hint(e.about)
            if (e.by.isNotEmpty()) Hint("Par ${e.by}")
            OutlinedButton({ busy = true; scope.launch { app.received.value = withContext(Dispatchers.IO) { app.gallery.open(e) }; busy = false } }, enabled = !busy) { Text("Voir « ${e.name} »") }
        }
    }
    if (trouble.isNotEmpty()) Text(trouble, color = MaterialTheme.colorScheme.error)
    if (found == null) OutlinedButton({ busy = true; trouble = ""; scope.launch { try { shelf = withContext(Dispatchers.IO) { app.gallery.list() } } catch (x: java.io.IOException) { trouble = Gallery.OFFLINE }; busy = false } }, Modifier.fillMaxWidth(), enabled = !busy) { Text(if (busy) "Chargement…" else "Voir les thèmes à télécharger") }

    Section("Garder l'apparence actuelle")
    Hint("Le tableau de bord, les couleurs" + if (car == null) ". Choisis une voiture pour garder aussi ses cadrans." else if (config.vehicles.size > 1) " et les cadrans de « ${car.name} »." else " et les cadrans.")
    OutlinedTextField(name, { name = it.take(Skin.MAX_NAME) }, Modifier.fillMaxWidth(), label = { Text("Nom du thème") }, singleLine = true, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
    val wanted = Skin.clean(name); val same = config.skins.find { it.name.equals(wanted, true) }
    Button({ save { Skins.keep(it, Skins.current(it, car, wanted), replace = true) }; message = if (same == null) "« $wanted » est gardé." else "« $wanted » est mis à jour."; name = "" }, Modifier.fillMaxWidth(), enabled = wanted.isNotEmpty() && (same != null || !full)) { Text(if (same == null) "Garder ce thème" else "Remplacer « ${same.name} »") }

    Section(if (config.skins.isEmpty()) "Aucun thème gardé" else "Ma liste")
    for (s in config.skins) key(s.id) {
        val on = Skins.shown(config, car, s); val seen = open == s.id
        Card(Modifier.fillMaxWidth(), shape = CARD, colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer), border = if (on) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null) {
            Column(Modifier.fillMaxWidth().clickable { open = if (seen) "" else s.id }.padding(16.dp)) {
                Text(s.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Hint(Look.of(s.look).label + (if (s.dials.isEmpty()) "" else " · ${s.dials.size} cadran${if (s.dials.size > 1) "s" else ""}") + if (on) " · utilisé" else "")
            }
            if (seen) Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SkinPreview(s, config.units); DialNames(s)
                if (!on) Button({ wear(s) }, Modifier.fillMaxWidth()) { Text("Utiliser") }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton({ share(context, s).let { if (it.isNotEmpty()) say(it) } }, Modifier.weight(1f)) { Text("Partager") }
                    OutlinedButton({ written = s; write.launch(s.fileName) }, Modifier.weight(1f)) { Text("Créer un fichier") }
                }
                if (s.kept > 0) Hint("Cadrans de PID constructeur gardés pour toi : ${s.kept}. Ils portent les noms que tu leur as donnés et ne partent pas dans le fichier.")
                var renamed by rememberSaveable(s.name) { mutableStateOf(s.name) }
                OutlinedTextField(renamed, { renamed = it.take(Skin.MAX_NAME) }, Modifier.fillMaxWidth(), label = { Text("Renommer") }, singleLine = true, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
                val next = Skin.clean(renamed); val taken = config.skins.any { it.id != s.id && it.name.equals(next, true) }
                if (taken) Hint("Ce nom est déjà pris.")
                Row {
                    if (next != s.name) TextButton({ save { c -> c.copy(skins = c.skins.map { if (it.id == s.id) it.copy(name = next) else it }) } }, enabled = next.isNotEmpty() && !taken) { Text("Valider le nom") }
                    TextButton({ removing = s }) { Text("Supprimer", color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }

    Section("Thème de quelqu'un d'autre")
    Hint("Ouvre le fichier reçu : tu verras le thème avant de l'ajouter. Le nom et l'apparence sont tout ce qu'un fichier partagé contient.")
    OutlinedButton({ load.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth()) { Text("Importer un thème") }
    if (config.nightLook.isNotEmpty()) Hint("La nuit, « ${Look.of(config.nightLook).label} » reste affiché : c'est ton réglage de nuit, il ne fait pas partie des thèmes.")
}

private val NAMES: Map<String, Pid> by lazy { (StandardPids.ALL + Reader.VOLTAGE).associateBy { it.key } }

@Composable
private fun DialNames(s: Skin) {
    val known = s.dials.keys.mapNotNull { NAMES[it]?.name }; val more = s.dials.size - known.size
    if (s.dials.isNotEmpty()) Hint("Cadrans réglés : " + (known + if (more > 0) listOf("$more autre${if (more > 1) "s" else ""}") else emptyList()).joinToString(", ") + ". Une mesure que ta voiture ne donne pas est ignorée.")
}

/** Le thème tel qu'il sera, avec des valeurs d'exemple. */
@Composable
private fun SkinPreview(s: Skin, u: Units) = LookScheme(s.theme, s.accent, Look.of(s.look), s.mine) {
    val look = Look.of(s.look)
    fun gauge(id: String, label: String, v: Double, unit: String, max: Double): Gauge = s.dials[id].let { d -> Gauge(label, u.convert(v, unit).first, u.convert(v, unit).second, u.convert(d?.max?.takeIf { it > 0 } ?: max, unit).first, red = d?.red?.let { u.convert(it, unit).first }) }
    val samples = mapOf("k5" to 84.0, "k2f" to 59.0, "k4" to 38.0, "kf" to 27.0, "k11" to 22.0, "kff1238" to 14.1)
    // D'abord les mesures que le thème règle, puis les plus connues
    val shown = (samples.keys.filter { it in s.dials } + listOf("k5", "k2f")).distinct().take(4).mapNotNull(NAMES::get)
    Card(shape = CARD, colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surface), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))) {
        Column(Modifier.fillMaxWidth().backdrop(look).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Hero(look, s.accent, s.mine, gauge("kd", "Vitesse", 62.0, "km/h", 240.0), gauge("kc", "Régime", 2450.0, "tr/min", 7000.0))
            for (row in shown.chunked(2)) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (p in row) { val v = samples.getValue(p.key); val d = s.dials[p.key]; val (value, unit) = u.convert(v, p.unit)
                    Box(Modifier.weight(1f)) { StyledTile(look, s.mine, d, p.name, Kind.of(p), value, unit, false, listOf(0.92, 0.97, 1.0, 0.98, 1.0).map { value * it }, scaleOf(p, false, d)?.convert(u, p.unit)) {} } }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}
