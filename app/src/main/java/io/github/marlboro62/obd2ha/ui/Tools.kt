package io.github.marlboro62.obd2ha.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.marlboro62.obd2ha.App
import io.github.marlboro62.obd2ha.core.Board
import io.github.marlboro62.obd2ha.core.Kind
import io.github.marlboro62.obd2ha.core.Sprint
import io.github.marlboro62.obd2ha.core.Sun
import io.github.marlboro62.obd2ha.data.Backup
import io.github.marlboro62.obd2ha.data.Config
import io.github.marlboro62.obd2ha.service.Live
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Fait-il nuit ici ? Sans position connue, le centre de la France sert de repère. */
@Composable
fun nightNow(wanted: Boolean): Boolean {
    fun now() = Live.place.let { Sun.night(it?.first ?: 46.6, it?.second ?: 2.5, System.currentTimeMillis()) }
    var night by remember(wanted) { mutableStateOf(wanted && now()) }
    if (wanted) LaunchedEffect(Unit) { while (true) { delay(60_000); night = now() } }
    return night
}

/** Temps d'accélération et de freinage, mesurés tant que la page est ouverte. */
@Composable
fun Chrono(running: Boolean) {
    val sprint = remember { Sprint() }
    var speed by remember { mutableStateOf<Double?>(null) }
    var shown by remember { mutableStateOf(emptyList<Triple<String, Double, Double>>()) }
    if (running) LaunchedEffect(Unit) {
        while (true) {
            val board = Board(Live.status.value.groups.flatMap { it.pids })
            val r = board.speed?.let { Live.readings.get(it) }?.takeIf { it.value.isFinite() && System.currentTimeMillis() - it.at < 5_000 }
            speed = r?.value
            if (r != null) { sprint.add(r.at, r.value); shown = sprint.last.map { (k, v) -> Triple(k, v, sprint.best.getValue(k)) } }
            delay(40)
        }
    }
    ColorCard(Kind.TEMP.colors()) { Text("Uniquement sur circuit ou route fermée. Sur la route, les limitations s'appliquent.") }
    Text(speed?.let { "%.0f km/h".format(it) } ?: "—", style = MaterialTheme.typography.displayMedium, fontWeight = FontWeight.Bold)
    Hint(if (!running) "Appuie d'abord sur Démarrer dans Direct." else if (speed == null) "En attente de la vitesse de la voiture." else "Arrête-toi, puis pars : le chrono démarre seul.")
    for (name in listOf("0 à 50 km/h", "0 à 100 km/h", "80 à 120 km/h", "400 m départ arrêté", "100 à 0 km/h")) {
        val r = shown.find { it.first == name }
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text(name); if (r != null) Hint("Meilleur : ${"%.1f".format(Locale.FRANCE, r.third)} s") }
            Text(r?.let { "%.1f s".format(Locale.FRANCE, it.second) } ?: "—", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        }
        HorizontalDivider()
    }
    Hint("La voiture donne sa vitesse quelques fois par seconde, au km/h près : compte quelques dixièmes d'écart. Les temps s'effacent en quittant la page.")
}

/** Enregistrer tous les réglages dans un fichier, ou les reprendre. */
@Composable
fun BackupPage(running: Boolean) {
    val context = LocalContext.current; val app = context.applicationContext as App
    var address by rememberSaveable { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf<Config?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) message = try {
            context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(Backup.write(app.store.config.value, address).toByteArray()) }; "Sauvegarde enregistrée."
        } catch (e: Exception) { "Sauvegarde impossible." }
    }
    fun open(uri: Uri) {
        val c = try {
            context.contentResolver.openInputStream(uri)!!.use { s -> val b = ByteArray(8_192); val o = java.io.ByteArrayOutputStream(); while (true) { val n = s.read(b); if (n < 0) break; o.write(b, 0, n); if (o.size() > 5_000_000) break }; Backup.read(o.toString("UTF-8")) }
        } catch (e: Exception) { null }
        if (c == null) message = "Ce fichier n'est pas une sauvegarde d'OBD2HA." else { message = ""; pending = c }
    }
    val load = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) open(uri) }
    pending?.let { c ->
        Confirm("Reprendre cette sauvegarde ?", "Elle remplace tous les réglages de ce téléphone. Elle contient : ${c.vehicles.take(1).joinToString { it.name }.ifEmpty { "aucune voiture" }} et ${c.alarms.size} alarme(s).", "Remplacer", { pending = null }) {
            app.draft.discard(); app.store.update { Backup.restore(it, c) }; app.register()
            message = "Réglages repris." + if (app.store.config.value.url.isBlank()) " Scanne maintenant le QR code de Home Assistant dans Enregistrement et envoi." else ""
        }
    }
    Hint("Voiture, alarmes et réglages dans un seul fichier.")
    SwitchLine("Inclure l'adresse de Home Assistant", "Elle contient la clé secrète : garde alors le fichier pour toi. Sinon, il faudra scanner à nouveau le QR code.", address) { address = it }
    Button({ save.launch("OBD2HA ${SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())}.json") }, Modifier.fillMaxWidth()) { Text("Enregistrer une sauvegarde") }
    OutlinedButton({ load.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth(), enabled = !running) { Text("Reprendre une sauvegarde") }
    if (running) Hint("Arrête d'abord la lecture dans Direct pour reprendre une sauvegarde.")
    if (message.isNotEmpty()) Text(message)
    Locked("Même voiture sur un autre téléphone", "Deux téléphones pour une même voiture : mêmes capteurs dans Home Assistant, et des compteurs qui s'additionnent.")
}
