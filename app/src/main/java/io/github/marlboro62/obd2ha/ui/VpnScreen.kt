package io.github.marlboro62.obd2ha.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.marlboro62.obd2ha.App
import io.github.marlboro62.obd2ha.core.HaSender
import io.github.marlboro62.obd2ha.data.Config
import io.github.marlboro62.obd2ha.data.ConfigStore
import io.github.marlboro62.obd2ha.service.Light
import io.github.marlboro62.obd2ha.service.Vpn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Passer par un tunnel de l'appli WireGuard. */
@Composable
fun VpnPage(store: ConfigStore, config: Config) {
    val context = LocalContext.current; val app = context.applicationContext as App
    val scope = rememberCoroutineScope()
    var installed by remember { mutableStateOf(Vpn.installed(context)) }
    var allowed by remember { mutableStateOf(Vpn.allowed(context)) }
    LifecycleResumeEffect(Unit) { installed = Vpn.installed(context); allowed = Vpn.allowed(context); onPauseOrDispose { } }
    var refused by rememberSaveable { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> allowed = ok; refused = !ok }
    var name by rememberSaveable { mutableStateOf(config.vpnTunnel) }
    var testing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    val bad = name.isNotBlank() && !Vpn.NAME.matches(name)

    SwitchLine("Passer par WireGuard", "Le tunnel s'allume au démarrage de la lecture et pour l'envoi des vidéos vers un NAS, puis se coupe.", config.vpn) { on -> store.update { it.copy(vpn = on) } }
    Hint("Utile si Home Assistant ou ton NAS ne sont joignables que depuis la maison. OBD2HA pilote l'appli WireGuard officielle : tes clés y restent, et un tunnel que tu as allumé toi-même n'est jamais coupé.")
    if (!config.vpn) return
    if (!installed) { Text("L'appli WireGuard n'est pas installée sur ce téléphone.", color = Light.ERROR.color()); Hint("Installe-la et ajoute ton tunnel, puis reviens ici."); return }

    Section("1. Dans l'appli WireGuard")
    Hint("Dans ses paramètres, ouvre les paramètres avancés et active « Autoriser les applications de contrôle à distance ». Allume aussi ton tunnel une fois à la main, pour accepter la demande d'Android.")
    Section("2. Autorisation")
    if (allowed) Text("OBD2HA peut piloter WireGuard.", color = Light.OK.color())
    else {
        Button({ ask.launch(Vpn.PERMISSION) }) { Text("Autoriser OBD2HA") }
        if (refused) Hint("Refusé. Si Android ne demande plus rien : Paramètres du téléphone > Applications > ${io.github.marlboro62.obd2ha.Edition.name} > Autorisations.")
    }
    Section("3. Tunnel")
    OutlinedTextField(name, { v -> name = v.trim(); result = null; if (name.isEmpty() || Vpn.NAME.matches(name)) store.update { it.copy(vpnTunnel = name) } }, Modifier.fillMaxWidth(),
        label = { Text("Nom du tunnel") }, singleLine = true, isError = bad,
        supportingText = { Text(if (bad) "15 caractères au plus, sans espace ni accent" else "Exactement comme dans WireGuard, majuscules comprises") })
    SwitchLine("Aussi en Wi-Fi", "Désactivé, le tunnel ne sert qu'en 4G/5G et se coupe en arrivant à la maison.", config.vpnWifi) { on -> store.update { it.copy(vpnWifi = on) } }

    val saved = !app.draft.dirty.collectAsState().value
    OutlinedButton({
        testing = true; result = null; store.commit()
        scope.launch {
            val before = app.vpn.net().vpn
            app.vpn.hold(TRY, force = true)
            try {
                result = if (!app.vpn.await()) false to "Le tunnel n'a pas démarré. Vérifie son nom, puis « Autoriser les applications de contrôle à distance » dans WireGuard, et règle la batterie de WireGuard sur « Non restreinte »."
                else {
                    val start = if (before) "Un VPN était déjà actif" else "Le tunnel démarre"
                    val url = app.store.config.value.url
                    if (HaSender.problem(url) != null) true to "$start. Home Assistant n'est pas encore relié."
                    else when (val r = withContext(Dispatchers.IO) { HaSender(url).sendPatiently(emptyList()) }) {
                        HaSender.Result.Ok -> true to "$start et Home Assistant répond."
                        HaSender.Result.UnknownWebhook -> false to "$start, mais : ${HaSender.UNKNOWN}."
                        is HaSender.Result.Failed -> false to "$start, mais Home Assistant ne répond pas : ${r.reason}"
                    }
                }
            } finally { app.vpn.release(TRY); testing = false }
        }
    }, enabled = !testing && allowed && name.isNotBlank() && !bad) { Text(if (testing) "Essai en cours…" else if (saved) "Essayer le tunnel" else "Enregistrer et essayer") }
    result?.let { (ok, text) -> Text(text, color = (if (ok) Light.OK else Light.ERROR).color()) }
    Hint("Si le tunnel ne démarre pas écran éteint, règle aussi la batterie de WireGuard sur « Non restreinte » dans Android. Un seul VPN peut être actif à la fois sur le téléphone.")
}

private const val TRY = "essai"
