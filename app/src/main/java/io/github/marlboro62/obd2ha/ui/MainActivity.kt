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
import io.github.marlboro62.obd2ha.core.Board
import io.github.marlboro62.obd2ha.service.Live
import io.github.marlboro62.obd2ha.service.ObdService
import androidx.compose.ui.platform.LocalContext

class MainActivity : ComponentActivity() {
    /** Une clé USB branchée depuis la dernière fois reçoit ses copies. */
    override fun onStart() { super.onStart(); (application as App).run { planUploads(); vpn.watch() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as App
        setContent {
            // Le thème choisi se voit avant d'être enregistré
            val config by app.draft.config.collectAsStateWithLifecycle()
            val night = nightNow(config.nightLook.isNotEmpty())
            AppTheme(if (night) "sombre" else config.theme, config.accent, Look.of(if (night) config.nightLook else config.look)) { Root(app) }
        }
    }
}

private val TABS = listOf("Direct", "Voitures", "Réglages", "Pneus", "Codes")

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
    var quitting by rememberSaveable { mutableStateOf(false) }
    val vehicle = draft.vehicles.find { it.id == editing }
    // Voiture affichée : celle qui est lue, sinon celle qui est choisie
    val shownCar = config.vehicles.find { status.running && it.name == status.vehicle } ?: config.vehicles.find { it.id == config.selected } ?: config.vehicles.singleOrNull()
    val wheels = remember(shownCar?.pids) { Board.wheels(shownCar?.pids.orEmpty().filter { it.enabled }) }
    val tabs = if (wheels.isEmpty()) listOf(0, 4, 1, 2) else listOf(0, 3, 4, 1, 2)
    LaunchedEffect(tabs) { if (tab !in tabs) tab = 0 }
    var headUp by rememberSaveable { mutableStateOf(false) }
    if (headUp && !status.running) headUp = false
    var details by rememberSaveable { mutableStateOf(false) }

    val window = (androidx.activity.compose.LocalActivity.current)?.window
    LaunchedEffect(status.running, config.keepScreenOn, tab) {
        if (status.running && config.keepScreenOn && tab !in 1..2) window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
    BackHandler(tab != 0) {
        when { tab == 1 && vehicle != null -> editing = null; tab == 2 && page != null -> page = null; else -> tab = 0 }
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
    // À chaque retour dans l'appli : un plein a pu être noté entre-temps
    LifecycleResumeEffect(Unit) { app.register(fills = true); onPauseOrDispose { } }
    var autoDone by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        // Une seule fois par ouverture : « Arrêter » n'est pas suivi d'un redémarrage
        if (!autoDone && config.autoStart && !status.running && canStart(context, config)) ObdService.start(context)
        autoDone = true
    }

    // Android n'ouvre pas toujours l'écran d'alerte lui-même quand l'appli est déjà affichée
    val alert by app.emergency.state.collectAsStateWithLifecycle()
    LaunchedEffect(alert?.crash?.id) { if (alert != null) activity?.startActivity(android.content.Intent(activity, EmergencyActivity::class.java)) }

    if (headUp) { HeadUp(status, config) { headUp = false }; return }
    val look = LocalLook.current
    Scaffold(
        Modifier.backdrop(look), containerColor = Color.Transparent, contentColor = MaterialTheme.colorScheme.onBackground,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent, scrolledContainerColor = Color.Transparent),
                title = { Text(if (tab == 1 && vehicle != null) vehicle.name.ifBlank { "Nouvelle voiture" } else if (tab == 0) status.vehicle.takeIf { status.running && it.isNotEmpty() } ?: Edition.name else if (tab == 4) "Codes défaut" else if (tab == 2) page?.title ?: TABS[tab] else TABS[tab], maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    if (tab == 1 && vehicle != null) TextButton({ editing = null }) { Text("Retour") }
                    if (tab == 2 && page != null) TextButton({ page = null }) { Text("Retour") }
                },
                actions = {
                    if (status.running && tab !in 1..2) StatePill(status) { tab = 0; details = !details }
                    if (vehicle == null && page == null || tab == 0) TextButton({ if (dirty) quitting = true else quit() }) { Text("Quitter") }
                },
            )
        },
        bottomBar = {
            Column {
            if (dirty) Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Non enregistré", Modifier.weight(1f))
                    TextButton({ app.draft.discard() }) { Text("Annuler") }
                    Button({ app.draft.commit() }) { Text("Enregistrer") }
                }
            }
            NavigationBar(containerColor = when (look) { Look.NIGHT -> Color(0xFF0A1119); Look.DIALS -> Color(0xFF0D0E10); else -> NavigationBarDefaults.containerColor }) {
                tabs.forEach { i ->
                    NavigationBarItem(tab == i, { if (tab == i) { page = null; editing = null }; tab = i }, icon = { TabIcon(i) }, label = { Text(TABS[i], maxLines = 1) })
                }
            }
            }
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            status.speeding?.let { SpeedingBanner(it) }
            Box(Modifier.weight(1f).fillMaxWidth()) { when {
                tab == 0 -> LiveScreen(app.store, config, status, shownCar, details, { tab = it }, { headUp = true }) { editing = it; tab = 1 }
                tab == 3 -> TyreScreen(wheels, config.units, status.running)
                tab == 4 -> FaultScreen(status, config.units)
                tab == 1 && vehicle != null -> key(revision) { VehicleScreen(app.draft, vehicle, status.running, close = { editing = null }) }
                tab == 1 -> VehiclesScreen(app.draft, draft) { editing = it }
                else -> key(revision) { SettingsScreen(app.draft, draft, status.running, page) { page = it } }
            } }
        }
    }
}
