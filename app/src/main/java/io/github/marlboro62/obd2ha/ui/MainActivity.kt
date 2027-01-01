package io.github.marlboro62.obd2ha.ui

import io.github.marlboro62.obd2ha.Edition
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import io.github.marlboro62.obd2ha.App
import io.github.marlboro62.obd2ha.data.shown
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import io.github.marlboro62.obd2ha.service.Live
import io.github.marlboro62.obd2ha.service.ObdService
import androidx.compose.ui.platform.LocalContext

class MainActivity : ComponentActivity() {
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); open(intent) }

    /** Thème ouvert ou envoyé depuis une autre appli : il est montré, jamais ajouté d'office. */
    private fun open(i: Intent?) {
        if (i == null || i.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val uri = when (i.action) { Intent.ACTION_VIEW -> i.data; Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(i, Intent.EXTRA_STREAM, Uri::class.java); else -> null }?.takeIf { it.scheme == "content" } ?: return
        val app = application as App
        lifecycleScope.launch(Dispatchers.IO) { app.received.value = readSkin(app, uri) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as App
        if (savedInstanceState == null) open(intent)
        setContent {
            // Le thème choisi se voit avant d'être enregistré
            val config by app.draft.config.collectAsStateWithLifecycle()
            val night = nightNow(config.nightLook.isNotEmpty())
            AppTheme(if (night) "sombre" else config.theme, config.accent, Look.of(if (night) config.nightLook else config.look), config.mine) { Root(app) }
        }
    }
}

private val TABS = linkedMapOf(0 to "Direct", 5 to "Carte", 4 to "Codes", 1 to "Voitures", 2 to "Réglages")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Root(app: App) {
    val config by app.store.config.collectAsStateWithLifecycle()
    val status by Live.status.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var page by rememberSaveable { mutableStateOf<Page?>(null) }
    val draft by app.draft.config.collectAsStateWithLifecycle()
    val dirty by app.draft.dirty.collectAsStateWithLifecycle()
    val revision by app.draft.revision.collectAsStateWithLifecycle()
    var list by rememberSaveable { mutableStateOf<PidList?>(null) }
    var quitting by rememberSaveable { mutableStateOf(false) }
    val vehicle = draft.vehicles.find { it.id == editing }
    // Page de PID ouverte, depuis la fiche de la voiture ou depuis les réglages
    val pids = list.takeIf { tab == 1 && vehicle != null || tab == 2 && page == Page.PIDS }
    // Voiture affichée : celle qui est lue, sinon celle qui est choisie
    val shownCar = config.shown(status.vehicle.takeIf { status.running })
    val received by app.received.collectAsStateWithLifecycle()
    LaunchedEffect(received) { if (received != null) { list = null; tab = 2; page = Page.THEME } }
    var details by rememberSaveable { mutableStateOf(false) }

    val window = (androidx.activity.compose.LocalActivity.current)?.window
    LaunchedEffect(status.running, config.keepScreenOn, tab) {
        if (status.running && config.keepScreenOn && tab !in 1..2) window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
    BackHandler(tab != 0) {
        when { pids != null -> list = null; tab == 1 && vehicle != null -> editing = null; tab == 2 && page != null -> page = null; else -> tab = 0 }
    }
    val context = LocalContext.current
    val activity = androidx.activity.compose.LocalActivity.current
    fun quit() {
        quitting = false
        if (status.running) ObdService.stop(context)
        activity?.finishAndRemoveTask()
    }
    if (quitting) AlertDialog({ quitting = false }, {
        TextButton({ app.draft.commit(); quit() }) { Text("Enregistrer et quitter") }
    }, title = { Text("Modifications non enregistrées") }, text = { Text("Veux-tu les garder avant de quitter ?") }, dismissButton = {
        TextButton({ app.draft.discard(); quit() }) { Text("Quitter sans enregistrer") }
    })
    LifecycleResumeEffect(Unit) {
        app.register()
        ObdService.visible = true
        // Lecture démarrée par l'autoradio : la position peut maintenant suivre
        if (ObdService.held) ObdService.start(context)
        onPauseOrDispose { ObdService.visible = false }
    }
    var autoDone by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        // Une seule fois par ouverture : « Arrêter » n'est pas suivi d'un redémarrage
        if (!autoDone && config.autoStart && !status.running && canStart(context, config)) ObdService.start(context)
        autoDone = true
    }

    // Android n'ouvre pas toujours l'écran d'alerte lui-même quand l'appli est déjà affichée
    val alert by app.emergency.state.collectAsStateWithLifecycle()
    LaunchedEffect(alert?.crash?.id) { if (alert != null) activity?.startActivity(android.content.Intent(activity, EmergencyActivity::class.java)) }

    val look = LocalLook.current
    // Combiné numérique : tout l'écran pendant la lecture, « Mesures » ramène à l'écran habituel
    var measures by rememberSaveable { mutableStateOf(false) }
    val cluster = (look == Look.CLUSTER || look == Look.NITRO) && status.running && tab == 0
    val alone = cluster && !measures && androidx.compose.ui.platform.LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }
    BackHandler(cluster && measures) { measures = false }
    Scaffold(
        Modifier.backdrop(look), containerColor = Color.Transparent, contentColor = MaterialTheme.colorScheme.onBackground,
        topBar = {
            if (!alone) TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent, scrolledContainerColor = Color.Transparent),
                title = { Text(if (pids != null) pids.title else if (tab == 1 && vehicle != null) vehicle.name.ifBlank { "Nouvelle voiture" } else if (tab == 0) status.vehicle.takeIf { status.running && it.isNotEmpty() } ?: Edition.NAME else if (tab == 4) "Codes défaut" else if (tab == 2) page?.title ?: TABS.getValue(tab) else TABS.getValue(tab), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    if (pids != null) TextButton({ list = null }) { Text("Retour") }
                    else if (tab == 1 && vehicle != null) TextButton({ editing = null }) { Text("Retour") }
                    else if (tab == 2 && page != null) TextButton({ page = null }) { Text("Retour") }
                },
                actions = {
                    if (status.running && tab !in 1..2) StatePill(status) { tab = 0; details = !details }
                    // À l'accueil, « Quitter » est un des trois grands boutons
                    if (if (tab == 0) status.running else vehicle == null && page == null) TextButton({ if (dirty) quitting = true else quit() }) { Text("Quitter") }
                },
            )
        },
        bottomBar = {
            if (!alone) Column {
            if (dirty) Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Non enregistré", Modifier.weight(1f))
                    TextButton({ app.draft.discard() }) { Text("Annuler") }
                    Button({ app.draft.commit() }) { Text("Enregistrer") }
                }
            }
            NavigationBar(containerColor = when (look) { Look.NIGHT -> Color(0xFF0A1119); Look.DIALS -> Color(0xFF0D0E10); Look.CLUSTER, Look.NITRO -> MaterialTheme.colorScheme.background; else -> NavigationBarDefaults.containerColor }) {
                TABS.forEach { (i, label) ->
                    NavigationBarItem(tab == i, { if (tab == i) { page = null; editing = null }; list = null; tab = i }, icon = { TabIcon(i) }, label = { Text(label, maxLines = 1) })
                }
            }
            }
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(if (alone) evenPadding() else pad)) {
            status.ahead?.let { a -> HazardBanner(a) { app.clearDanger(a.hazard.id) } }
            if (config.demo && tab == 0 && (!cluster || measures)) Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) { DemoCard() }
            if (cluster && measures) OutlinedButton({ measures = false }, Modifier.fillMaxWidth().padding(horizontal = 16.dp)) { Text(if (look == Look.NITRO) "Revenir aux cadrans" else "Revenir au combiné") }
            Box(Modifier.weight(1f).fillMaxWidth()) { when {
                cluster && !measures && look == Look.NITRO -> NitroScreen(app, config, status, shownCar) { measures = true }
                cluster && !measures -> ClusterScreen(app, config, status, shownCar, { tab = it }) { measures = true }
                tab == 0 -> LiveScreen(app.store, config, status, shownCar, details, { tab = it }, { if (dirty) quitting = true else quit() }) { editing = it; tab = 1 }
                tab == 5 -> MapPage(app, config, status)
                tab == 4 -> FaultScreen(status, config.units)
                tab == 1 && vehicle != null -> key(revision) { VehicleScreen(app.draft, vehicle, status.running, list = pids, openList = { list = it }, close = { editing = null }) }
                tab == 1 -> VehiclesScreen(app.draft, draft) { editing = it }
                else -> key(revision) { SettingsScreen(app.draft, draft, status.running, page, pids, { list = it }) { page = it } }
            } }
        }
    }
}
