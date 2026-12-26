package io.github.marlboro62.obd2ha.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.marlboro62.obd2ha.App
import io.github.marlboro62.obd2ha.core.Crash
import io.github.marlboro62.obd2ha.core.LinkType
import io.github.marlboro62.obd2ha.data.Config
import io.github.marlboro62.obd2ha.service.Emergency
import io.github.marlboro62.obd2ha.service.Light
import io.github.marlboro62.obd2ha.service.Live
import java.util.UUID

/** Essai complet, sans accident : tout ce qui part est marqué « ESSAI ». */
fun tryAlert(app: App) {
    val c = app.store.config.value
    val v = c.vehicles.find { it.name == Live.status.value.vehicle } ?: c.vehicles.find { it.id == c.selected } ?: c.vehicles.firstOrNull { it.name.isNotBlank() }
    app.emergency.raise(Crash(UUID.randomUUID().toString(), v?.name?.ifBlank { null } ?: "Essai", v == null || v.link == LinkType.DEMO, true, System.currentTimeMillis(), 78.0, 9.5, Live.place?.first, Live.place?.second))
}

/** Nom et numéro choisis dans le répertoire : Android ne donne accès qu'à cette fiche. */
fun contact(c: Context, uri: Uri): Pair<String, String>? = runCatching {
    c.contentResolver.query(uri, arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER), null, null, null)?.use { r -> if (r.moveToFirst()) r.getString(0).orEmpty() to r.getString(1).orEmpty() else null }
}.getOrNull()?.takeIf { it.second.isNotBlank() }

@SuppressLint("InlinedApi")
@Composable
fun CrashPage(config: Config) {
    val context = LocalContext.current
    val app = context.applicationContext as App
    // Une sécurité ne doit pas attendre « Enregistrer »
    val saved = app.store
    var problem by remember { mutableStateOf("") }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val uri = r.data?.data
        if (r.resultCode == Activity.RESULT_OK && uri != null) contact(context, uri).let { p -> if (p == null) problem = "Ce contact n'a pas de numéro lisible." else { problem = ""; saved.update { it.copy(sosName = p.first, sosNumber = p.second) } } }
    }
    var direct by remember { mutableStateOf(context.granted(Manifest.permission.CALL_PHONE)) }
    var full by remember { mutableStateOf(fullScreenAllowed(context)) }
    LifecycleResumeEffect(Unit) { direct = context.granted(Manifest.permission.CALL_PHONE); full = fullScreenAllowed(context); onPauseOrDispose { } }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { direct = it }
    val ready by app.alertReady.collectAsStateWithLifecycle()

    SwitchLine("Détecter un accident", "Pendant la lecture, même écran éteint et sans adaptateur.", config.crash) { on -> saved.update { it.copy(crash = on) } }
    Hint("Un choc fort alors que la voiture roulait à plus de 25 km/h, puis plus aucun mouvement pendant dix secondes : le téléphone sonne et affiche SOS, ton contact et « Je vais bien ». Sans réponse en 30 secondes, Home Assistant prévient les personnes choisies, avec l'heure, la vitesse et la position.")
    if (config.crash && !config.gps) Hint("Active aussi Position GPS : sans elle, l'alerte part sans position, et la détection ne marche qu'avec l'adaptateur.")
    if (!full) {
        Text("Android bloque l'affichage de l'alerte sur l'écran verrouillé.", color = Light.ERROR.color())
        OutlinedButton({ runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.fromParts("package", context.packageName, null))) } }) { Text("Autoriser le plein écran") }
    }

    Section("Contact à appeler")
    if (config.sosNumber.isBlank()) Hint("Personne pour l'instant. Choisis une personne dans ton répertoire : un bouton l'appellera depuis l'écran d'alerte.")
    else Text("${config.sosName} · ${config.sosNumber}", style = MaterialTheme.typography.titleMedium)
    Button({ problem = ""; runCatching { pick.launch(Intent(Intent.ACTION_PICK, Phone.CONTENT_URI)) }.onFailure { problem = "Aucune appli de contacts sur ce téléphone." } }) { Text(if (config.sosNumber.isBlank()) "Choisir dans le répertoire" else "Changer de contact") }
    if (problem.isNotEmpty()) Text(problem, color = Light.ERROR.color())
    if (config.sosNumber.isNotBlank()) {
        TextButton({ saved.update { it.copy(sosName = "", sosNumber = "") } }) { Text("Retirer ce contact") }
        if (direct) Hint("Un seul appui lance l'appel.")
        else { Hint("Pour l'instant, le numéro s'affiche déjà composé et il reste à appuyer sur la touche verte."); OutlinedButton({ ask.launch(Manifest.permission.CALL_PHONE) }) { Text("Appeler en un seul appui") } }
    }
    Hint("Le nom et le numéro restent sur ce téléphone : ni Home Assistant ni la sauvegarde ne les reçoivent.")

    Section("Personnes prévenues par Home Assistant")
    when {
        config.url.isBlank() -> Text("Home Assistant n'est pas relié : personne ne sera prévenu sans ton appui.", color = Light.ERROR.color())
        ready == false -> Text(Emergency.NOBODY.substringAfter("mais ").replaceFirstChar { it.uppercase() }, color = Light.ERROR.color())
        ready == true -> Text("Des téléphones sont choisis dans Home Assistant.", color = Light.OK.color())
    }
    Hint("Le choix se fait dans Home Assistant : Paramètres > Appareils et services > OBD2HA > Configurer > Prévenir en cas d'accident.")

    Section("Essayer")
    Hint("L'alerte complète, sans accident. Le bouton SOS n'appelle pas le 112 pendant un essai, et les messages commencent par « ESSAI ».")
    Button({ tryAlert(app) }, Modifier.fillMaxWidth()) { Text("Essayer l'alerte") }

    Section("Limites")
    Hint("C'est une aide en plus, pas un système de secours. Un accident peut passer inaperçu : petit choc, téléphone cassé ou éteint, pas de réseau. Un gros freinage avec un téléphone qui tombe peut déclencher une fausse alerte : réponds « Je vais bien ». Android n'autorise aucune appli ordinaire à appeler le 112 toute seule.")
}
