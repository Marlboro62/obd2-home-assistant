package io.github.marlboro62.obd2ha.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.location.LocationManager
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.marlboro62.obd2ha.App
import io.github.marlboro62.obd2ha.core.Ahead
import io.github.marlboro62.obd2ha.core.DemoRoute
import io.github.marlboro62.obd2ha.core.Fix
import io.github.marlboro62.obd2ha.core.Hazard
import io.github.marlboro62.obd2ha.core.HazardKind
import io.github.marlboro62.obd2ha.data.Config
import io.github.marlboro62.obd2ha.service.Live
import io.github.marlboro62.obd2ha.service.Status
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.ByteArrayInputStream
import java.io.IOException

private const val HOST = "appassets.androidplatform.net"

/** Réponses de la page de carte. Appelées hors du fil principal. */
class MapBridge(private val post: (() -> Unit) -> Unit) {
    var ready by mutableStateOf(false); private set
    /** Carte du combiné dessinée autour de la voiture. */
    var drawn by mutableStateOf(false); private set
    var following by mutableStateOf(true); private set
    var online by mutableStateOf(true); private set
    var touched by mutableStateOf<String?>(null)
    var held by mutableStateOf<Pair<Double, Double>?>(null)

    @JavascriptInterface fun pret() = post { ready = true }
    @JavascriptInterface fun montre() = post { drawn = true }
    @JavascriptInterface fun suivi(on: Boolean) = post { following = on }
    @JavascriptInterface fun reseau(on: Boolean) = post { online = on }
    @JavascriptInterface fun toucher(id: String) = post { touched = id }
    @JavascriptInterface fun appui(lat: Double, lon: Double) = post { if (lat in -90.0..90.0 && lon in -180.0..180.0) held = lat to lon }
}

/** La page et sa bibliothèque sont dans l'application : rien d'autre ne peut s'ouvrir ici. */
class MapClient(private val gone: () -> Unit) : WebViewClient() {
    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        if (request.url.host != HOST) return null
        val name = request.url.lastPathSegment.orEmpty()
        val type = TYPES[name.substringAfterLast('.')]
        val data = if (type == null) null else try { view.context.assets.open("carte/$name") } catch (e: IOException) { null }
        return if (data == null) WebResourceResponse("text/plain", "utf-8", 404, "Absent", emptyMap(), ByteArrayInputStream(ByteArray(0)))
        else WebResourceResponse(type, "utf-8", 200, "OK", mapOf("Cache-Control" to "no-cache"), data)
    }

    /** Les liens des sources s'ouvrent dans le navigateur. */
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        if (request.url.host == HOST) return false
        if (request.url.scheme == "https") runCatching { view.context.startActivity(Intent(Intent.ACTION_VIEW, request.url)) }
        return true
    }

    /** Sans ça, une carte qui manque de mémoire fermerait l'application, et la surveillance avec. */
    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean { gone(); return true }

    companion object { private val TYPES = mapOf("html" to "text/html", "js" to "text/javascript", "mjs" to "text/javascript", "css" to "text/css", "json" to "application/json") }
}

@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
private fun mapView(c: Context, bridge: MapBridge, night: Boolean, tone: Tone? = null, gone: () -> Unit) = WebView(c).apply {
    // Sans taille imposée, Android donne à la page une hauteur nulle : la carte resterait blanche
    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    settings.apply {
        javaScriptEnabled = true; allowFileAccess = false; allowContentAccess = false; setGeolocationEnabled(false)
        userAgentString = "OBD2HA (Android)" // ni modèle du téléphone ni version au serveur de cartes
    }
    tone?.let { setBackgroundColor(it.back.toArgb()) }
    webViewClient = MapClient(gone)
    addJavascriptInterface(bridge, "Pont")
    loadUrl("https://$HOST/index.html" + if (tone != null) "?nuit&combine=${hex(tone.main)}&fond=${hex(tone.back)}" else if (night) "?nuit" else "")
}

private fun hex(c: androidx.compose.ui.graphics.Color) = String.format("%06x", c.toArgb() and 0xFFFFFF)

/** Dangers en cours, tels que la page les attend. */
internal fun mapHazards(all: List<Hazard>): String = JSONArray().apply {
    for (h in all) h.points.firstOrNull()?.let { put(JSONArray().put(h.id).put(h.kind.name).put(it.first).put(it.second)) }
}.toString()

/** Hors trajet, la dernière position connue d'Android suffit pour ouvrir la carte au bon endroit : le GPS reste éteint. */
@SuppressLint("MissingPermission")
private fun lastPlace(c: Context): Fix? {
    if (!c.granted(Manifest.permission.ACCESS_FINE_LOCATION)) return null
    val m = c.getSystemService(LocationManager::class.java)
    return listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).mapNotNull { runCatching { m.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }?.let { Fix(it.latitude, it.longitude, 0.0, null, null, null, 0) }
}

@Composable
fun MapPage(app: App, config: Config, status: Status) {
    if (!config.liveMap) Column(Modifier.fillMaxSize().padding(24.dp), Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
        Text("Afficher la carte ?", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text("Elle montre ta position, les dangers signalés, les accidents et les travaux.")
        Hint(MAP_PRIVACY)
        Button({ app.store.update { it.copy(liveMap = true) } }, Modifier.heightIn(min = 56.dp)) { Text("Afficher la carte") }
    } else {
        var broken by rememberSaveableInt()
        // Après deux pannes de suite, inutile d'insister
        if (broken > 2) Box(Modifier.fillMaxSize(), Alignment.Center) { Column(horizontalAlignment = Alignment.CenterHorizontally) { Text("La carte s'est arrêtée. Le reste continue de veiller."); TextButton({ broken = 0 }) { Text("Réessayer") } } }
        else key(broken, LocalDark.current) { LiveMap(app, config, status) { broken++ } }
    }
}

@Composable private fun rememberSaveableInt() = androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(0) }

/** Donne à la page la position, les zones et les dangers. */
@Composable
private fun Feed(app: App, config: Config, web: WebView, tell: (List<Hazard>) -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(config.zones) {
        val list = if (config.zones) withContext(Dispatchers.IO) { JSONArray().apply { for (z in app.zones.zones().list) put(JSONArray().put(z.round(z.lat)).put(z.round(z.lon)).put(z.radius.toInt())) }.toString() } else "[]"
        web.evaluateJavascript("carte.zones($list)", null)
    }
    LaunchedEffect(config.events, config.url, config.demo) {
        var sent: List<Hazard>? = null; var place: Fix? = null; var fresh: Boolean? = null
        launch { while (true) { app.lookAround(); delay(60_000) } }
        while (true) {
            val now = System.currentTimeMillis()
            val live = Live.fix?.takeIf { Live.status.value.running && now - it.at < 15_000 }
            // Tunnel : la dernière position reste, grisée
            val f = live ?: Live.fix ?: place ?: if (config.demo) DemoRoute.at(0.0, 0) else lastPlace(context)
            if (f != null && (f != place || fresh != (live != null))) {
                place = f; fresh = live != null
                web.evaluateJavascript("carte.moi(${f.lat},${f.lon},${f.bearing?.takeIf { (f.speedKmh ?: 0.0) >= 5 }},${f.speedKmh ?: 0.0},$fresh)", null)
            }
            val all = ((if (config.events) app.events.events else emptyList()) + app.dangers).filter { it.until > now }
            if (all != sent) { sent = all; tell(all); web.evaluateJavascript("carte.dangers(${mapHazards(all)})", null) }
            delay(1_000)
        }
    }
}

/** La carte au centre du combiné : elle suit la voiture, sans bouton, aux couleurs du thème. */
@Composable
fun ClusterMap(app: App, config: Config, tone: Tone, modifier: Modifier, ready: (Boolean) -> Unit, broke: () -> Unit) {
    val context = LocalContext.current; val scope = rememberCoroutineScope()
    val bridge = remember { MapBridge { act -> scope.launch { act() } } }
    val web = remember { runCatching { mapView(context, bridge, true, tone, broke) }.getOrNull() } ?: return
    var resumed by remember { mutableStateOf(false) }
    LifecycleResumeEffect(web) { web.onResume(); resumed = true; onPauseOrDispose { resumed = false; web.onPause() } }
    LaunchedEffect(bridge.drawn) { ready(bridge.drawn) }
    DisposableEffect(Unit) { onDispose { ready(false) } }
    if (bridge.ready && resumed) Feed(app, config, web) {}
    // Sans découpe, la page peut dessiner hors de sa place, surtout après une rotation
    AndroidView({ web }, modifier.clipToBounds(), onRelease = { it.destroy() })
}

@Composable
private fun LiveMap(app: App, config: Config, status: Status, broke: () -> Unit) {
    val context = LocalContext.current
    val night = LocalDark.current
    val scope = rememberCoroutineScope()
    val bridge = remember { MapBridge { act -> scope.launch { act() } } }
    // Un téléphone sans composant WebView, ou en cours de mise à jour, n'a pas de carte
    val web = remember { runCatching { mapView(context, bridge, night, gone = broke) }.getOrNull() }
    if (web == null) { Box(Modifier.fillMaxSize().padding(24.dp), Alignment.Center) { Text("Carte indisponible : le composant « Android System WebView » manque ou se met à jour.") }; return }
    var resumed by remember { mutableStateOf(false) }
    LifecycleResumeEffect(web) { web.onResume(); resumed = true; onPauseOrDispose { resumed = false; web.onPause() } }

    var shown by remember { mutableStateOf<List<Hazard>>(emptyList()) }
    if (bridge.ready && resumed) Feed(app, config, web) { shown = it }

    Box(Modifier.fillMaxSize()) {
        AndroidView({ web }, Modifier.fillMaxSize(), onRelease = { it.destroy() })
        var slow by remember { mutableStateOf(false) }
        if (resumed && !bridge.ready) LaunchedEffect(Unit) { delay(20_000); slow = true }
        if (slow && !bridge.ready && bridge.online) Pill("La carte ne s'affiche pas. Mets à jour « Android System WebView » et Chrome.", Modifier.align(Alignment.TopCenter).padding(8.dp))
        if (!bridge.online) Pill("Pas de réseau : fond de carte incomplet", Modifier.align(Alignment.TopCenter).padding(8.dp))
        MapControls(app, config, status, bridge.following) { web.evaluateJavascript("carte.recentrer()", null) }
    }

    val linked = app.canReport
    bridge.held?.let { (lat, lon) ->
        AlertDialog({ bridge.held = null }, { if (linked) TextButton({ app.reportDanger(lat, lon); bridge.held = null }) { Text("Signaler") } else TextButton({ bridge.held = null }) { Text("Compris") } },
            dismissButton = if (linked) ({ TextButton({ bridge.held = null }) { Text("Annuler") } }) else null,
            title = { Text("Signaler un danger ici ?") },
            text = { Text(if (linked) "Tes téléphones reliés le verront sur la carte pendant une heure." else "Il faut d'abord une voiture et Home Assistant relié dans les réglages : c'est lui qui prévient tes autres téléphones.") })
    }
    bridge.touched?.let { id ->
        val h = shown.firstOrNull { it.id == id }
        if (h == null) LaunchedEffect(id) { bridge.touched = null }
        else AlertDialog({ bridge.touched = null }, { TextButton({ bridge.touched = null }) { Text("Fermer") } },
            dismissButton = if (h.kind == HazardKind.REPORTED) ({ TextButton({ app.clearDanger(id); bridge.touched = null }) { Text("Il n'y a plus rien") } }) else null,
            title = { Text(h.kind.label) }, text = { Text(about(h, System.currentTimeMillis())) })
    }
}

private fun io.github.marlboro62.obd2ha.core.Zone.round(v: Double) = Math.round(v * 1e5) / 1e5

internal fun about(h: Hazard, now: Long): String = if (h.kind == HazardKind.REPORTED) "Signalé il y a ${(60 - (h.until - now + 59_999) / 60_000).coerceIn(0, 60)} min par un téléphone de la maison. Effacé au bout d'une heure."
    else "Annoncé par Bison Futé. L'emplacement est celui du début de l'événement."

@Composable
private fun Pill(text: String, modifier: Modifier) = Surface(modifier, CircleShape, shadowElevation = 4.dp) { Text(text, Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) }

/** Par-dessus la carte : vitesse, limitation, et de gros boutons. Le bas reste libre pour les sources de la carte. */
@Composable
fun BoxScope.MapControls(app: App, config: Config, status: Status, following: Boolean, recenter: () -> Unit) {
    val tick = ticker(status.running)
    val speed = Live.fix?.takeIf { tick - it.at < 15_000 }?.speedKmh?.let { config.units.convert(it, "km/h") }
    Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 72.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
        if (!following) Button(recenter, Modifier.heightIn(min = 52.dp)) { Text("Recentrer", fontSize = 18.sp) }
        ReportNote(app)
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.Bottom) {
            if (status.running) {
                Surface(Modifier.size(84.dp), CircleShape, shadowElevation = 4.dp) {
                    Column(Modifier.fillMaxSize(), Arrangement.Center, Alignment.CenterHorizontally) { Text(speed?.first?.toInt()?.toString() ?: "--", fontSize = 32.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold); Text(speed?.second ?: "km/h", fontSize = 12.sp, lineHeight = 13.sp) }
                }
            }
            Spacer(Modifier.weight(1f))
            if (status.running && app.canReport) Button({ app.reportDanger() }, Modifier.height(72.dp), shape = RoundedCornerShape(24.dp), contentPadding = PaddingValues(horizontal = 16.dp), colors = ButtonDefaults.buttonColors(Color(0xFFFFB300), Color.Black)) { Text("Signaler", fontSize = 18.sp, fontWeight = FontWeight.Bold) }
        }
    }
}

/** Ce qu'est devenu le dernier signalement, avec de quoi l'annuler. */
@Composable
fun ReportNote(app: App) {
    val report by app.report.collectAsStateWithLifecycle()
    report?.let { (id, text) -> Surface(shape = CARD, shadowElevation = 4.dp) { Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) { Text(text, Modifier.weight(1f, false).padding(vertical = 6.dp)); if (id.isNotEmpty()) TextButton({ app.clearDanger(id) }) { Text("Annuler") } else Spacer(Modifier.width(12.dp)) } } }
}

/** Danger droit devant, sur tous les écrans. */
@Composable
fun HazardBanner(a: Ahead, gone: () -> Unit) = Surface(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }, color = Color(0xFFBF360C), contentColor = Color.White) {
    Row(Modifier.padding(16.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(a.hazard.kind.label, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text("À ${a.distance}")
        }
        if (a.hazard.kind == HazardKind.REPORTED) Button(gone, Modifier.heightIn(min = 56.dp), colors = ButtonDefaults.buttonColors(Color.White, Color(0xFFBF360C))) { Text("Plus rien") }
    }
}

const val MAP_PRIVACY = "Le fond de carte vient d'OpenFreeMap (données OpenStreetMap). Ce service voit donc l'endroit affiché, à peu près, et l'adresse Internet du téléphone. Ni ton nom, ni ta voiture, ni les dangers ne lui sont envoyés."
