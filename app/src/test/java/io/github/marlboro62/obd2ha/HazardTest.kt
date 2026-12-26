package io.github.marlboro62.obd2ha

import android.graphics.Bitmap
import android.graphics.Canvas
import android.location.Location
import android.location.LocationManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.marlboro62.obd2ha.core.*
import io.github.marlboro62.obd2ha.data.Json
import io.github.marlboro62.obd2ha.service.Live
import io.github.marlboro62.obd2ha.service.ObdService
import io.github.marlboro62.obd2ha.service.Status
import io.github.marlboro62.obd2ha.ui.MainActivity
import io.github.marlboro62.obd2ha.ui.MapBridge
import io.github.marlboro62.obd2ha.ui.MapClient
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** Dangers de la route : Bison Futé, zones récentes, signalements partagés et carte. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "fr-w360dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HazardTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ApplicationProvider.getApplicationContext<App>()
    private var server: ServerSocket? = null
    private var service: org.robolectric.android.controller.ServiceController<ObdService>? = null
    private val received = CopyOnWriteArrayList<Map<String, String>>()
    @Volatile private var answer = "existing"

    @After fun end() { runCatching { service?.destroy() }; runCatching { server?.close() }; Live.status.value = Status(); Live.fix = null }

    private fun fix(lat: Double = 48.85, at: Long = System.currentTimeMillis()) = Fix(lat, 2.35, 5.0, 40.0, 78.4, 90.0, at)

    private fun record(id: String, type: String, start: String, end: String?, version: String, lat: Double, dir: String = "bothWays", extra: String = "") =
        """<d:situation id="$id"><d:situationRecord xsi:type="ns2:$type" id="$id-1" version="1"><d:situationRecordVersionTime>$version</d:situationRecordVersionTime>
        <d:validity><d:overallStartTime>$start</d:overallStartTime>${end?.let { "<d:overallEndTime>$it</d:overallEndTime>" }.orEmpty()}</d:validity>
        <d:groupOfLocations><d:tpegDirection>$dir</d:tpegDirection><d:pointCoordinates><d:latitude>$lat</d:latitude><d:longitude>2.35</d:longitude></d:pointCoordinates></d:groupOfLocations>$extra</d:situationRecord></d:situation>"""

    @Test fun evenements() {
        val now = java.time.OffsetDateTime.parse("2026-12-26T08:00:00+01:00").toInstant().toEpochMilli()
        val old = "2026-12-01T08:00:00+01:00"; val today = "2026-12-26T07:00:00+01:00"; val later = "2026-12-26T12:00:00+01:00"
        val xml = """<d:model xmlns:d="http://x" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">""" +
            record("a", "Accident", today, later, today, 48.80, "northBound") + record("fini", "Accident", old, today, old, 48.80) + record("oublie", "VehicleObstruction", old, null, old, 48.80) +
            record("futur", "MaintenanceWorks", later, null, today, 48.80) + record("travaux", "MaintenanceWorks", old, null, old, 48.70) +
            record("fermee", "RoadOrCarriagewayOrLaneManagement", today, null, today, 48.60, extra = "<d:roadOrCarriagewayOrLaneManagementType>roadClosed</d:roadOrCarriagewayOrLaneManagementType>") +
            record("voie", "RoadOrCarriagewayOrLaneManagement", today, null, today, 48.60, extra = "<d:roadOrCarriagewayOrLaneManagementType>laneClosures</d:roadOrCarriagewayOrLaneManagementType>") + "</d:model>"
        val all = EventSource.parse(xml.byteInputStream(), now)
        assertEquals(listOf(HazardKind.ACCIDENT, HazardKind.WORKS, HazardKind.CLOSED), all.map { it.kind }); assertEquals(0.0, all[0].heading!!, 0.0)
        assertThrows(java.io.IOException::class.java) { EventSource.parse("<html><p>panne".byteInputStream(), now) }
        // Le vrai fichier, s'il a été téléchargé pour l'essai
        System.getenv("SOS_FLUX")?.let { val real = EventSource.parse(File(it).inputStream(), System.currentTimeMillis()); println("FLUX ${real.groupingBy { e -> e.kind }.eachCount()}"); assertTrue(real.isNotEmpty()) }

        fun at(lat: Double, bearing: Double?, speed: Double = 90.0) = Fix(lat, 2.35, 5.0, null, speed, bearing, 0)
        val w = HazardWatch()
        assertFalse("trop loin", w.step(all, at(48.77, 0.0), now)); assertTrue(w.step(all, at(48.79, 0.0), now)); assertEquals("1,1 km", w.ahead!!.distance)
        assertFalse("une seule annonce", w.step(all, at(48.795, 0.0), now)); assertNotNull(w.ahead)
        w.step(all, at(48.795, null, 0.0), now); assertNotNull("arrêté dans le bouchon", w.ahead)
        w.step(all, at(48.801, 0.0), now); assertNull("dépassé", w.ahead)
        assertFalse("autre sens de circulation", HazardWatch().step(all, at(48.81, 180.0), now)); assertFalse("route de côté", HazardWatch().step(all, at(48.79, 90.0), now)); assertFalse("fini entre-temps", HazardWatch().step(all, at(48.79, 0.0), now + 86_400_000))
        assertEquals(listOf("x"), reported("x,48.8,2.35,60;illisible;y,1", now).map { it.id })
    }

    @Test fun zonesRecentes() {
        val csv = "a\nX;ETF;;80;48.85;2.35"
        val z = Zones.parse(csv, "2025-12-30")
        val osm = "1;48.8505;2.3501;2026-02-01T00:00:00Z;80\n2;47.0;2.0;2026-02-01T00:00:00Z;50\n3;46.0;2.0;2025-02-01T00:00:00Z;50\npanne"
        assertEquals("même lieu, trop ancien et illisible écartés", 2, z.with(osm).list.size)
        val added = z.with(osm).list.last(); assertTrue("jamais le lieu exact", added.lat != 47.0 && added.lon != 2.0)
        // Les listes fournies avec l'application
        fun raw(id: Int) = app.resources.openRawResource(id).use { it.readBytes() }.toString(Charsets.ISO_8859_1)
        val bundled = Zones.parse(raw(R.raw.zones), ZoneSource.BUNDLED); val more = bundled.with(raw(R.raw.zones_osm))
        println("ZONES ${bundled.list.size} + ${more.list.size - bundled.list.size}"); assertTrue(more.list.size - bundled.list.size in 50..400)
        // Une panne du serveur ne remplace rien
        val s = ServerSocket(0).also { server = it }; var body = "<html>trop de demandes</html>"
        thread(isDaemon = true) { runCatching { while (true) s.accept().use { c -> val r = c.getInputStream().bufferedReader(); while (r.readLine().isNotEmpty()) Unit; c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray()); c.shutdownOutput(); while (c.getInputStream().read() >= 0) Unit } } }
        val source = ZoneSource(app.cacheDir, { csv.byteInputStream() }, overpass = "http://127.0.0.1:${s.localPort}/")
        assertThrows(java.io.IOException::class.java) { source.refreshRecent(1_000_000_000_000) }; assertEquals(1, source.zones().list.size)
        body = "2;47.0;2.0;2026-02-01T00:00:00Z;50\n"; assertTrue(source.refreshRecent(1_000_000_000_000)); assertEquals(2, source.zones().list.size)
        assertFalse("une fois par semaine", source.refreshRecent(1_000_000_000_000 + 86_400_000))
    }

    /** Réponse à la demande de la liste, si elle diffère : l'appli la demande aussitôt après la position. */
    @Volatile private var listed = ""
    private fun home() {
        val s = ServerSocket(0).also { server = it }
        thread(isDaemon = true) { runCatching { while (true) s.accept().use { c ->
            val r = c.getInputStream().bufferedReader(); val head = generateSequence { r.readLine() }.takeWhile { it.isNotEmpty() }.toList()
            val n = head.first { it.startsWith("Content-Length", true) }.substringAfter(':').trim().toInt(); val body = String(CharArray(n) { r.read().toChar() })
            received += body.split('&').filter { '=' in it }.associate { java.net.URLDecoder.decode(it.substringBefore('='), "UTF-8") to java.net.URLDecoder.decode(it.substringAfter('='), "UTF-8") }
            val text = "OBD2HA " + (listed.takeIf { it.isNotEmpty() && "dangers=list" in body } ?: answer)
            c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${text.length}\r\nConnection: close\r\n\r\n$text".toByteArray())
            c.shutdownOutput(); while (c.getInputStream().read() >= 0) Unit
        } } }
        app.store.update { it.copy(url = "http://127.0.0.1:${s.localPort}/api/webhook/0123456789abcdef#$KEY", autoStart = false, vehicles = listOf(Vehicle("r", "Renault"))) }
    }

    private fun waitFor(what: String, ms: Long = 10_000, tick: () -> Unit = {}, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!ok()) { if (System.currentTimeMillis() > end) fail("$what — ${Live.status.value} $received"); tick(); shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(20) }
    }

    private fun shot(name: String) {
        ui.waitForIdle(); val v = ui.activity.window.decorView
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); ui.runOnUiThread { v.draw(Canvas(b)) }
        File("build/captures").mkdirs(); File("build/captures/$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    @Test fun signaler() {
        app.reportDanger(48.0, 2.0); waitFor("sans Home Assistant") { "Non signalé" in app.report.value?.second.orEmpty() }
        home(); answer = "dangers+r7:"; Live.fix = fix()
        app.reportDanger(); waitFor("signalé") { "signalé à" in app.report.value?.second.orEmpty() }
        val sent = received.last { it["dangers"] == "add" }; assertEquals(listOf("48.85", "2.35", "Renault"), listOf("lat", "lon", "profileName").map { sent[it] })
        // Le sien n'est pas annoncé, celui d'un autre téléphone si
        answer = "dangers+r8:${sent["id"]},48.85,2.35,3000;0123456789ab,48.86,2.35,3000"
        fun hear() = HaSender(app.store.config.value.url).also { it.send(listOf("profileName" to "Renault", "dangers" to "rev")); app.heardDangers(it) }
        hear(); waitFor("liste relue") { app.othersDangers.map { it.id } == listOf("0123456789ab") }
        val n = received.count { it["dangers"] == "list" }; hear(); Thread.sleep(300); assertEquals("liste inchangée : pas relue", n, received.count { it["dangers"] == "list" })
        app.clearDanger("0123456789ab"); assertTrue(app.othersDangers.isEmpty()); waitFor("retiré") { received.any { it["dangers"] == "clear" && it["id"] == "0123456789ab" } }
        // Une intégration plus ancienne ne connaît pas les dangers
        answer = "existing:Renault"; app.reportDanger(); waitFor("ancienne intégration") { "mets d'abord à jour" in app.report.value?.second.orEmpty() }
        hear(); assertTrue(app.dangers.isEmpty())
        Live.fix = null; app.reportDanger(); assertTrue("Position inconnue" in app.report.value!!.second)
    }

    /** Le service annonce le danger d'un autre téléphone, avec les seuls envois de position. */
    @Test fun pendantLeTrajet() {
        home(); answer = "existing+r3:Renault"; listed = "dangers+r3:0123456789ab,48.86,2.35,3000"
        shadowOf(app).grantPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION)
        val s = Robolectric.buildService(ObdService::class.java, android.content.Intent()).also { service = it }.create().startCommand(0, 1)
        val shade = shadowOf(app.getSystemService(android.app.NotificationManager::class.java))
        fun at(lat: Double, bearing: Float) = ui.runOnUiThread { s.get().onLocationChanged(Location(LocationManager.GPS_PROVIDER).apply { latitude = lat; longitude = 2.35; accuracy = 5f; speed = 25f; this.bearing = bearing }) }
        at(48.85, 0f); waitFor("numéro demandé") { received.any { "kff1006" in it && it["dangers"] == "rev" } }
        waitFor("annoncé", tick = { at(48.85, 0f) }) { Live.status.value.ahead?.hazard?.kind == HazardKind.REPORTED && shade.getNotification(11) != null }
        ui.waitForIdle(); ui.onNodeWithText("À 1,1 km").assertExists(); ui.onNodeWithText("Signaler un danger").assertExists(); shot("carte_direct")
        at(48.87, 0f); waitFor("dépassé", tick = { at(48.87, 0f) }) { Live.status.value.ahead == null && shade.getNotification(11) == null }
        val v = Vehicle("r", "Renault"); assertTrue(v.named)
    }

    @Test fun reglages() {
        val c = app.store.config.value; assertTrue(c.events); assertFalse(c.liveMap)
        val r = Json.read(Json.write(c.copy(events = false, liveMap = true))); assertFalse(r.events); assertTrue(r.liveMap)
    }

    private fun webView(v: android.view.View = ui.activity.window.decorView): android.webkit.WebView? = v as? android.webkit.WebView ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { webView(g.getChildAt(it)) } }

    @Test fun carte() {
        val name = "carte"
        home(); answer = "dangers+r9:0123456789ab,48.86,2.35,3000"
        Live.status.value = Status(true); Live.fix = fix()
        ui.waitForIdle(); ui.onNodeWithText("Carte").performClick(); ui.waitForIdle(); ui.onNodeWithText("Afficher la carte ?").assertExists(); assertNull("rien ne part avant l'accord", webView()); shot(name + "_accord")
        ui.onAllNodesWithText("Afficher la carte").onLast().performClick(); ui.waitForIdle()
        val web = webView()!!; val pont = shadowOf(web).getJavascriptInterface("Pont") as MapBridge
        assertTrue(shadowOf(web).lastLoadedUrl.startsWith("https://appassets.androidplatform.net/index.html")); assertFalse(web.settings.allowFileAccess); assertEquals("OBD2HA (Android)", web.settings.userAgentString)
        assertEquals("sinon la page a une hauteur nulle", android.view.ViewGroup.LayoutParams.MATCH_PARENT, web.layoutParams.height)
        ui.onNodeWithText("78").assertExists(); ui.onNodeWithText("Recentrer").assertDoesNotExist()
        Live.status.value = Live.status.value.copy(running = false); pont.pret()
        waitFor("liste lue hors trajet", tick = { ui.mainClock.advanceTimeBy(1_100) }) { app.dangers.isNotEmpty() && "carte.dangers([[\"0123456789ab\",\"REPORTED\",48.86,2.35]])" == shadowOf(web).lastEvaluatedJavascript }
        Live.status.value = Live.status.value.copy(running = true); Live.fix = fix(48.87)
        waitFor("position", tick = { ui.mainClock.advanceTimeBy(1_100) }) { "carte.moi(48.87,2.35,90.0,78.4,true)" == shadowOf(web).lastEvaluatedJavascript }
        pont.suivi(false); pont.reseau(false); ui.waitForIdle(); ui.onNodeWithText("Pas de réseau : fond de carte incomplet").assertExists(); shot(name)
        ui.onNodeWithText("Recentrer").performClick(); assertEquals("carte.recentrer()", shadowOf(web).lastEvaluatedJavascript)
        pont.appui(200.0, 2.0); ui.waitForIdle(); ui.onNodeWithText("Signaler un danger ici ?").assertDoesNotExist()
        pont.appui(48.9, 2.4); ui.waitForIdle(); ui.onNodeWithText("Signaler un danger ici ?").assertExists(); assertFalse(received.any { it["dangers"] == "add" })
        ui.onAllNodesWithText("Signaler").onLast().performClick(); waitFor("envoyé") { received.any { it["dangers"] == "add" && it["lat"] == "48.9" && it["lon"] == "2.4" } }
        pont.toucher("0123456789ab"); ui.waitForIdle(); ui.onNodeWithText("Signalé il y a 10 min", substring = true).assertExists()
        ui.onNodeWithText("Il n'y a plus rien").performClick(); waitFor("retiré") { received.any { it["dangers"] == "clear" } }
    }

    /** La page ne lit que ses propres fichiers. */
    @Test fun fichiersDeLaCarte() {
        val web = android.webkit.WebView(app); var gone = 0; val client = MapClient { gone++ }
        fun ask(url: String) = client.shouldInterceptRequest(web, object : android.webkit.WebResourceRequest {
            override fun getUrl() = android.net.Uri.parse(url); override fun isForMainFrame() = false; override fun isRedirect() = false; override fun hasGesture() = false; override fun getMethod() = "GET"; override fun getRequestHeaders() = emptyMap<String, String>() })
        val base = "https://appassets.androidplatform.net/"
        for ((name, type) in listOf("index.html" to "text/html", "carte.js" to "text/javascript", "maplibre-gl.mjs" to "text/javascript", "maplibre-gl-worker.mjs" to "text/javascript", "maplibre-gl.css" to "text/css", "jour.json" to "application/json", "nuit.json" to "application/json")) {
            val r = ask(base + name)!!; assertEquals(name, 200, r.statusCode); assertEquals(type, r.mimeType); assertTrue(r.data.use { it.read() } > 0)
        }
        assertEquals(404, ask(base + "reglages.json")!!.statusCode); assertEquals(404, ask(base + "..%2F..%2Freglages.json")!!.statusCode); assertNull(ask("https://tiles.openfreemap.org/planet"))
    }
}
