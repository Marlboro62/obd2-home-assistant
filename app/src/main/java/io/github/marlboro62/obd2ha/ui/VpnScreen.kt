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
import io.github.marlboro62.obd2ha.service.Live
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
    var testing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    SwitchLine("Passer par WireGuard", "Le tunnel s'allume au démarrage de la lecture et pour l'envoi des vidéos vers un NAS, puis se coupe.", config.vpn) { on -> store.update { it.copy(vpn = on) } }
    Hint("Utile si Home Assistant ou ton NAS ne sont joignables que depuis la maison. OBD2HA pilote l'appli WireGuard officielle : tes clés y restent, et un tunnel que tu as allumé toi-même n'est jamais coupé.")
    if (!config.vpn) return
    if (!installed) { Text("L'appli WireGuard n'est pas installée sur ce téléphone.", color = Light.ERROR.color()); Hint("Installe-la et ajoute ton tunnel, puis reviens ici."); return }

    Section("1. Dans l'appli WireGuard")
    Hint("Menu ⋮ > Paramètres : active « Autoriser les applications de contrôle à distance ». Allume aussi ton tunnel une fois à la main, pour accepter la demande d'Android.")
    Section("2. Autorisation")
    if (allowed) Text("OBD2HA peut piloter WireGuard.", color = Light.OK.color())
    else {
        Button({ ask.launch(Vpn.PERMISSION) }) { Text("Autoriser OBD2HA") }
        if (refused) Hint("Refusé. Si Android ne demande plus rien : Paramètres du téléphone > Applications > ${io.github.marlboro62.obd2ha.Edition.name} > Autorisations.")
    }
    Section("3. Tunnels")
    Hint("Leurs noms exactement comme dans WireGuard, majuscules comprises.")
    TunnelField("Nom du tunnel", config.vpnTunnel, "") { v -> result = null; store.update { it.copy(vpnTunnel = v) } }
    TunnelField("Tunnel de secours", config.vpnTunnel2, "Facultatif : prend le relais si le premier ne démarre pas ou ne mène plus à Home Assistant") { v -> result = null; store.update { it.copy(vpnTunnel2 = v) } }
    if (config.url.startsWith("https://", true)) Hint("Si aucun tunnel ne marche, l'appli se connecte directement en HTTPS et réessaie les tunnels toutes les 5 minutes.")
    SwitchLine("Aussi en Wi-Fi", "Désactivé, le tunnel ne sert qu'en 4G/5G et se coupe en arrivant à la maison.", config.vpnWifi) { on -> store.update { it.copy(vpnWifi = on) } }

    val saved = !app.draft.dirty.collectAsState().value
    val running = Live.status.collectAsState().value.running
    OutlinedButton({
        testing = true; result = null; store.commit()
        scope.launch {
            val c = app.store.config.value
            val names = listOf(c.vpnTunnel, c.vpnTunnel2).filter { it.isNotBlank() }.distinct()
            try {
                result = if (app.vpn.net().vpn) false to "Un VPN est déjà actif : coupe-le dans WireGuard, puis recommence. Sinon, l'essai ne prouve rien."
                else names.map { n -> tryTunnel(app, n, c.url) }.let { all -> all.all { it.first } to all.joinToString("\n") { it.second } }
            } finally { app.vpn.release(TRY); testing = false }
        }
    }, enabled = !testing && !running && allowed && config.vpnTunnel.isNotBlank()) { Text(if (testing) "Essai en cours…" else (if (saved) "Essayer" else "Enregistrer et essayer") + if (config.vpnTunnel2.isBlank()) " le tunnel" else " les tunnels") }
    if (running) Hint("Arrête d'abord la lecture dans Direct pour faire un essai.")
    result?.let { (ok, text) -> Text(text, color = (if (ok) Light.OK else Light.ERROR).color()) }
    Hint("Si le tunnel ne démarre pas écran éteint, règle aussi la batterie de WireGuard sur « Non restreinte » dans Android. Un seul VPN peut être actif à la fois sur le téléphone.")
}

private const val TRY = "essai"

/** Allume un tunnel, demande une réponse à Home Assistant, puis le coupe. */
private suspend fun tryTunnel(app: App, name: String, url: String): Pair<Boolean, String> {
    app.vpn.hold(TRY, force = true, only = name)
    try {
        val up = app.vpn.await(20_000)
        if (!up && !app.vpn.net().vpn) return false to "$name n'a pas démarré. Vérifie son nom, puis « Autoriser les applications de contrôle à distance » dans WireGuard, et règle la batterie de WireGuard sur « Non restreinte »."
        if (HaSender.problem(url) != null) return true to "$name démarre. Home Assistant n'est pas encore relié."
        return when (val r = withContext(Dispatchers.IO) { HaSender(url).sendPatiently(emptyList()) }) {
            HaSender.Result.Ok -> true to "$name démarre et Home Assistant répond."
            HaSender.Result.UnknownWebhook -> false to "$name démarre, mais : ${HaSender.UNKNOWN}."
            is HaSender.Result.Failed -> false to "$name démarre, mais Home Assistant ne répond pas : ${r.reason}"
        }
    } finally { app.vpn.cut(TRY) }
}

/** Nom d'un tunnel, gardé seulement s'il est possible dans WireGuard. */
@Composable
private fun TunnelField(label: String, value: String, hint: String, change: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf(value) }
    val bad = text.isNotBlank() && !Vpn.NAME.matches(text)
    OutlinedTextField(text, { v -> text = v.trim(); if (text.isEmpty() || Vpn.NAME.matches(text)) change(text) }, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true, isError = bad,
        supportingText = if (bad) ({ Text("15 caractères au plus, sans espace ni accent") }) else if (hint.isNotEmpty()) ({ Text(hint) }) else null)
}
