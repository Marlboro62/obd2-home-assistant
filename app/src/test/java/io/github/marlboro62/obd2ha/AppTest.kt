package io.github.marlboro62.obd2ha

import android.Manifest
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.marlboro62.obd2ha.core.*
import io.github.marlboro62.obd2ha.data.Json
import io.github.marlboro62.obd2ha.data.Store
import io.github.marlboro62.obd2ha.service.Light
import io.github.marlboro62.obd2ha.service.Live
import io.github.marlboro62.obd2ha.service.ObdService
import io.github.marlboro62.obd2ha.ui.MainActivity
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
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** L'application entière (écrans, stockage, service) avec un adaptateur Wi-Fi et un Home Assistant simulés. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "fr-w400dp-h860dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AppTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ApplicationProvider.getApplicationContext<App>()
    private val sockets = CopyOnWriteArrayList<AutoCloseable>()

    private val services = mutableListOf<org.robolectric.android.controller.ServiceController<ObdService>>()
    private fun service() = Robolectric.buildService(ObdService::class.java, Intent()).also { services += it }

    // Un test en échec ne laisse pas son service déranger les suivants
    @After fun end() { services.forEach { runCatching { it.destroy() } }; sockets.forEach { runCatching { it.close() } }; Live.set { io.github.marlboro62.obd2ha.service.Status() } }

    private fun shot(name: String) {
        ui.waitForIdle()
        val v = ui.activity.window.decorView
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        ui.runOnUiThread { v.draw(Canvas(b)) }
        File("build/captures").mkdirs()
        File("build/captures/$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    private fun serve(block: (Socket) -> Unit): Int {
        val s = ServerSocket(0).also { sockets += it }
        thread(isDaemon = true) { runCatching { while (true) { val c = s.accept(); sockets += c; thread(isDaemon = true) { runCatching { c.use(block) } } } } }
        return s.localPort
    }

    private fun adapter(): Int {
        return serve { c ->
            val buf = StringBuilder()
            while (true) {
                val b = c.getInputStream().read(); if (b < 0) break
                if (b == 13) { c.getOutputStream().write((demo.answer(buf.toString()) + ">").toByteArray()); buf.clear() } else buf.append(b.toChar())
            }
        }
    }

    /** Contact coupé : la voiture se tait, mais l'adaptateur a donné sa version. */
    @Test fun versionDeLAdaptateurSansLaVoiture() {
        val port = serve { c ->
            val buf = StringBuilder()
            while (true) {
                val b = c.getInputStream().read(); if (b < 0) break
                if (b == 13) { val q = buf.toString(); buf.clear(); c.getOutputStream().write(((if (q == "ATI") "ELM327 v2.1" else if (q.startsWith("AT")) "OK" else "NO DATA") + "\r\r>").toByteArray()) } else buf.append(b.toChar())
            }
        }
        app.store.update { it.copy(url = "", gps = false, selected = "r", vehicles = listOf(Vehicle("r", "Break", LinkType.WIFI, "127.0.0.1:$port", "Wi-Fi"))) }
        val service = service().create().startCommand(0, 1)
        try { waitFor("version") { app.store.config.value.vehicles.single().adapterVersion == "ELM327 v2.1" } } finally { service.destroy() }
        assertEquals("", app.store.config.value.vehicles.single().unplugged().adapterVersion)
    }

    private val received = CopyOnWriteArrayList<String>()
    @Volatile private var haDown = false
    private fun homeAssistant(status: String = "existing") = serve { c ->
        val r = c.getInputStream().bufferedReader()
        val head = generateSequence { r.readLine() }.takeWhile { it.isNotEmpty() }.toList()
        val n = head.first { it.startsWith("Content-Length", true) }.substringAfter(':').trim().toInt()
        val body = CharArray(n); var got = 0
        while (got < n) got += r.read(body, got, n - got)
        if (haDown) c.getOutputStream().write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
        else {
            received += String(body)
            c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${15 + status.length}\r\nConnection: close\r\n\r\nOBD2HA $status:Renault".toByteArray())
        }
        c.shutdownOutput(); while (c.getInputStream().read() >= 0) Unit // sinon Windows peut perdre la réponse
    }

    private fun waitFor(what: String, ms: Long = 15_000, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!ok()) { if (System.currentTimeMillis() > end) fail("$what — ${Live.status.value.copy(groups = emptyList())}\n${Live.journal.value.takeLast(15).joinToString("\n")}"); shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(50) }
    }

    private val demo = DemoAdapter()
    private fun enregistrer() { ui.onNodeWithText("Enregistrer").performClick(); ui.waitForIdle() }

    /** Rien n'est appliqué avant Enregistrer, et le service peut écrire pendant la saisie. */
    @Test fun brouillon() {
        app.store.update { it.copy(vehicles = listOf(Vehicle("m", "Volvo")), alarms = emptyList()) }
        ui.onNodeWithText("Voitures").performClick(); ui.onNodeWithText("Volvo").performClick()
        ui.onNodeWithText("Enregistrer").assertDoesNotExist()
        ui.onNodeWithText("Nom du véhicule").performTextReplacement("Kangoo")
        fun car() = app.store.config.value.vehicles.single()
        assertEquals("Volvo", car().name)
        app.store.update { c -> c.copy(vehicles = c.vehicles.map { it.copy(lastProtocol = "6", trip = "1.0;12.5") }) }
        ui.onNodeWithText("Non enregistré").assertIsDisplayed()
        shot("16_brouillon")
        ui.onNodeWithText("Annuler").performClick(); ui.waitForIdle()
        ui.onNodeWithText("Nom du véhicule").assertTextContains("Volvo")
        ui.onNodeWithText("Enregistrer").assertDoesNotExist()
        ui.onNodeWithText("Nom du véhicule").performTextReplacement("Kangoo")
        app.store.update { c -> c.copy(vehicles = c.vehicles.map { it.copy(trip = "1.0;20.0") }) }
        enregistrer()
        assertEquals(listOf("Kangoo", "6", "1.0;20.0"), car().run { listOf(name, lastProtocol, trip) })
        assertFalse(app.draft.dirty.value)
        // Supprimée : immédiat ; ajoutée puis annulée : rien ne reste
        app.draft.delete("m"); assertEquals(0, app.store.config.value.vehicles.size)
        app.draft.save(Vehicle("n", "Nouvelle")); app.store.update { it.copy(gps = false) }
        assertEquals(listOf("Nouvelle"), app.draft.config.value.vehicles.map { it.name }); assertFalse(app.draft.config.value.gps)
        app.draft.discard(); assertEquals(app.store.config.value, app.draft.config.value)
    }

    @Test fun quitter() {
        app.store.update { it.copy(vehicles = listOf(Vehicle("m", "Volvo"))) }
        app.draft.update { it.copy(intervalS = 5) }
        ui.onNodeWithText("Quitter").performClick()
        assertFalse(ui.activity.isFinishing)
        shot("17_quitter")
        ui.onNodeWithText("Enregistrer et quitter").performClick()
        assertEquals(5, app.store.config.value.intervalS)
        assertTrue(ui.activity.isFinishing)
    }

    @Test fun codesDefautLus() {
        app.store.update { it.copy(url = "", gps = false, selected = "r", vehicles = listOf(Vehicle("r", "Renault", LinkType.WIFI, "127.0.0.1:${adapter()}", "Wi-Fi"))) }
        val service = service().create().startCommand(0, 1)
        waitFor("lecture") { Live.status.value.car.light == Light.OK }
        assertEquals("ELM327 v1.5", app.store.config.value.vehicles.single().adapterVersion)
        ui.mainClock.autoAdvance = false
        fun turn() { repeat(6) { ui.mainClock.advanceTimeBy(100); shadowOf(android.os.Looper.getMainLooper()).idle() } }
        fun shown(text: String) = waitFor(text) { turn(); ui.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
        shown("Connectée"); shot("22_direct")
        ui.onNodeWithText("Codes").performClick()
        shown("P0420"); shown("En attente"); shown("Voyant moteur allumé"); shown("3 codes trouvés")
        shot("21_codes")
        shown("Au moment du défaut P0420"); shown("Avant le contrôle technique"); shown("Fais d'abord réparer")
        ui.mainClock.autoAdvance = true; ui.onNodeWithText("Numéro de série et calculateurs").performScrollTo().performClick(); ui.mainClock.autoAdvance = false
        shown("VF1ABD2HADEM00001"); shown("7E0 · Moteur"); shown("P0420")
        assertFalse(Live.journal.value.any { "VF1" in it })
        shot("37_identite")
        ui.mainClock.autoAdvance = true
        // La lecture continue après, puis tout s'arrête proprement
        val v = Live.readings.version; waitFor("lecture reprise") { Live.readings.version > v }
        service.get().onStartCommand(Intent("io.github.marlboro62.obd2ha.STOP"), 0, 2)
        service.destroy()
        waitFor("arrêt") { !Live.status.value.running }
    }

    /** Une mesure s'ouvre, s'épingle et reste épinglée. */
    @Test fun mesuresEpinglees() {
        app.store.update { it.copy(vehicles = listOf(Vehicle("r", "Renault", address = "00:11:22:33:44:56"))) }
        val pids = StandardPids.ALL.filter { it.key in setOf("kc", "kd", "k5", "k4", "kf", "kb") }
        val now = System.currentTimeMillis(); Live.readings.clear()
        for (s in 0..40) pids.forEach { Live.readings.put(io.github.marlboro62.obd2ha.core.Reading(it, 50.0 + s, now - (40 - s) * 1000)) }
        assertEquals(41, Live.readings.history(pids[0]).size)
        ui.mainClock.autoAdvance = false
        fun turn() { repeat(6) { ui.mainClock.advanceTimeBy(100); shadowOf(android.os.Looper.getMainLooper()).idle() } }
        val ok = io.github.marlboro62.obd2ha.service.Line(Light.OK, "Connecté")
        Live.set { it.copy(running = true, vehicle = "Renault", adapter = ok, car = ok, ha = ok, groups = listOf(io.github.marlboro62.obd2ha.core.PidGroup(pids))) }; turn()
        shot("23_direct")
        val air = pids.first { it.key == "kb" }
        ui.mainClock.autoAdvance = true; ui.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(air.name)); ui.onNodeWithText(air.name).performClick(); ui.mainClock.autoAdvance = false; turn(); shot("24_detail")
        ui.onNodeWithText("Épingler en haut").performClick(); turn()
        assertEquals("kb", app.store.config.value.vehicles[0].pinned.last()); assertTrue(app.store.config.value.vehicles[0].pinned.size > 1)
        assertEquals(app.store.config.value, Json.read(Json.write(app.store.config.value)))
        app.store.update { it.copy(theme = "sombre") }; turn(); shot("26_sombre")
        ui.mainClock.autoAdvance = true
    }

    @Test fun trajetComplet() {
        val url = "http://127.0.0.1:${homeAssistant()}/api/webhook/0123456789abcdef#$KEY"
        val v = Vehicle("r", "Renault", LinkType.WIFI, "127.0.0.1:${adapter()}", "Wi-Fi")
        // Sous Windows seulement, un renommage ne remplace pas un fichier existant
        java.io.File(app.filesDir, "config.json").delete()
        app.store.update { it.copy(url = url, intervalS = 1, vehicles = listOf(v)) }
        // Ce qui est enregistré se relit à l'identique
        assertEquals(app.store.config.value, Json.read(Json.write(app.store.config.value)))
        assertEquals(app.store.config.value, Store(app).config.value)
        app.store.update { it.copy(selected = "r", alarms = listOf(Alarm("a1", "r", "k5", "Température", "°C", true, 80.0)), units = Units(true, true, "bar")) }
        assertEquals(app.store.config.value, Json.read(Json.write(app.store.config.value)))

        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.POST_NOTIFICATIONS)
        ui.onNodeWithText("Démarrer").assertIsDisplayed()
        shot("1_depart")
        ui.onNodeWithText("Démarrer").performClick()
        assertEquals(ObdService::class.java.name, shadowOf(app).peekNextStartedService().component!!.className)
        val service = service().create().startCommand(0, 1)
        waitFor("trois envois") { received.count { "kc=" in it } >= 3 && Live.status.value.ha.light == Light.OK }
        assertEquals(Light.OK, Live.status.value.ha.light)
        assertTrue("les noms partent d'abord", "name.k5=" in received.first { "k5=" in it })
        assertTrue(received.any { "k5=89.0" in it && "kd=" in it && "kcalc_trajet_km=" in it && "kc=" in it && "profileName=Renault" in it })
        ui.mainClock.autoAdvance = false; ui.mainClock.advanceTimeBy(600)
        shot("2_direct")
        ui.mainClock.autoAdvance = true
        assertEquals("6", app.store.config.value.vehicles[0].lastProtocol)
        assertTrue("alarme", Live.journal.value.any { "Alarme : Température" in it && "°F" in it })
        // Coupure de Home Assistant, puis reprise
        haDown = true
        waitFor("erreur visible") { Live.status.value.ha.light == Light.ERROR }
        haDown = false; val before = received.size
        // Un envoi toutes les 3 s : plusieurs peuvent se perdre à la suite quand Windows coupe les connexions locales
        waitFor("reprise", 60_000) { received.size > before && Live.status.value.ha.light == Light.OK }
        assertFalse("adresse privée absente du journal", Live.journal.value.any { "0123456789abcdef" in it || KEY in it })
        service.get().onStartCommand(Intent("io.github.marlboro62.obd2ha.STOP"), 0, 2)
        service.destroy()
        waitFor("arrêt") { !Live.status.value.running }
    }

    @Test fun scanDuQrCode() {
        val url = "http://127.0.0.1:${homeAssistant()}/api/webhook/0123456789abcdef#$KEY"
        app.store.update { it.copy(url = "", vehicles = listOf(Vehicle("r", "Renault"))) }
        ui.onNodeWithText("Réglages").performClick()
        ui.onNodeWithText("Enregistrement et envoi").performClick()
        fun scan(text: String?) {
            ui.onNodeWithText("Scanner le QR code").performScrollTo().performClick(); ui.waitForIdle()
            val asked = shadowOf(ui.activity).nextStartedActivityForResult.intent
            assertEquals("com.journeyapps.barcodescanner.CaptureActivity", asked.component!!.className)
            ui.runOnUiThread { shadowOf(ui.activity).receiveResult(asked, if (text == null) 0 else -1, text?.let { Intent().putExtra("SCAN_RESULT", it) }) }
            ui.waitForIdle()
        }
        scan("https://exemple.fr/menu")
        ui.onNodeWithText("Ce QR code n'est pas celui de l'intégration OBD2HA.").assertExists()
        assertEquals("", app.store.config.value.url)
        scan(url)
        waitFor("connexion testée") { ui.onAllNodesWithText("Home Assistant répond et accepte cette application.").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(url, app.store.config.value.url)
        waitFor("voiture créée") { received.any { "profileName=Renault" in it } }
        shot("9_scan")
        scan("https://exemple.fr/menu"); scan(null)
        assertEquals("adresse gardée", url, app.store.config.value.url)
    }

    /** Image du QR code tel que Home Assistant l'affiche, lue par le décodeur que l'écran de scan utilise. */
    @Test fun qrCodeClairEtSombre() {
        val url = "https://maison.exemple.fr/api/webhook/${"0123456789abcdef".repeat(4)}#$KEY"
        val code = com.google.zxing.qrcode.QRCodeWriter().encode(url, com.google.zxing.BarcodeFormat.QR_CODE, 400, 400)
        val asked = com.journeyapps.barcodescanner.ScanContract().createIntent(app, io.github.marlboro62.obd2ha.ui.scanOptions())
        fun read(type: Int, ink: Int, paper: Int): String? {
            val pixels = IntArray(400 * 400) { if (code.get(it % 400, it / 400)) ink else paper }
            val decoder = com.journeyapps.barcodescanner.DefaultDecoderFactory(listOf(com.google.zxing.BarcodeFormat.QR_CODE), null, null, type).createDecoder(emptyMap<com.google.zxing.DecodeHintType, Any>())
            return (1..2).firstNotNullOfOrNull { decoder.decode(com.google.zxing.RGBLuminanceSource(400, 400, pixels))?.text }
        }
        val type = asked.getIntExtra("SCAN_TYPE", 0)
        assertEquals("thème clair", url, read(type, 0x212121, 0xffffff))
        assertEquals("thème sombre", url, read(type, 0xe1e1e1, 0x1c1c1c))
        assertNull("l'ancien réglage ne lisait pas le thème sombre", read(0, 0xe1e1e1, 0x1c1c1c))
    }

    @Test fun positionSansAdaptateur() {
        val url = "http://127.0.0.1:${homeAssistant()}/api/webhook/0123456789abcdef#$KEY"
        app.store.update { it.copy(url = url, gps = true, vehicles = listOf(Vehicle("r", "Renault"))) }
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        ui.onNodeWithText("Démarrer").assertIsDisplayed()
        val service = service().create().startCommand(0, 1)
        fun at(lat: Double, provider: String, accuracy: Float) = ui.runOnUiThread {
            service.get().onLocationChanged(android.location.Location(provider).apply { latitude = lat; longitude = 2.2; this.accuracy = accuracy; speed = 10f })
        }
        waitFor("création demandée") { received.any { "kff" !in it && "name." !in it && "profileName=Renault" in it } }
        at(49.0, "network", 1500f) // trop imprécise
        at(49.4, "gps", 5f)
        waitFor("position") { received.any { "kff1006=49.4" in it } }
        at(49.5, "gps", 5f)
        waitFor("déplacement") { received.any { "kff1006=49.5" in it && "kff1001=36.0" in it } }
        assertFalse(received.any { "kff1006=49.0" in it })
        service.destroy()
    }

    @Test fun tuileDeLaVoiture() {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.POST_NOTIFICATIONS)
        fun started() = generateSequence { shadowOf(app).nextStartedService }.count { it.component?.className == ObdService::class.java.name }
        app.store.update { it.copy(gps = false, selected = "", autoStart = false, vehicles = listOf(Vehicle("m", "Volvo", address = "00:11:22:33:44:55"))) }
        ui.waitForIdle(); shot("28_tuile"); assertEquals("rien avant l'appui", 0, started())
        ui.onNodeWithText("Volvo").performClick(); ui.waitForIdle(); assertEquals("un appui démarre", 1, started())
        // Quitter puis rouvrir : la lecture part, si c'est voulu
        fun reopen(): Int { androidx.test.core.app.ActivityScenario.launch(MainActivity::class.java).use { ui.waitForIdle(); shadowOf(android.os.Looper.getMainLooper()).idle(); ui.waitForIdle() }; return started() }
        app.store.update { it.copy(autoStart = true) }; ui.waitForIdle(); started(); assertEquals(1, reopen())
        app.store.update { it.copy(autoStart = false) }; assertEquals(0, reopen())
        // Sans l'autorisation de position, l'explication passe d'abord
        app.store.update { it.copy(gps = true) }; ui.waitForIdle()
        ui.onNodeWithText("Volvo").performClick(); ui.waitForIdle()
        ui.onNodeWithText("Position du véhicule").assertIsDisplayed(); assertEquals(0, started())
    }

    @Test fun zoneDeDanger() {
        app.zones = ZoneSource(app.cacheDir, { "x\n1;ETF;;80;+49.4;+2.2\n".byteInputStream() }, "http://127.0.0.1:1/", "http://127.0.0.1:1/")
        app.store.update { it.copy(url = "", gps = true, autoStart = false, vehicles = listOf(Vehicle("r", "Renault"))) }
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        val service = service().create().startCommand(0, 1)
        val notifications = shadowOf(app.getSystemService(android.app.NotificationManager::class.java))
        fun at(lat: Double) = ui.runOnUiThread { service.get().onLocationChanged(android.location.Location("gps").apply { latitude = lat; longitude = 2.2; accuracy = 5f; speed = 20f }) }
        at(49.3); Thread.sleep(1500)
        assertFalse(Live.status.value.danger); assertNull(notifications.getNotification(3))
        at(49.4)
        waitFor("zone signalée") { Live.status.value.danger && notifications.getNotification(3) != null }
        ui.mainClock.autoAdvance = false
        repeat(5) { ui.mainClock.advanceTimeBy(300); shadowOf(android.os.Looper.getMainLooper()).idle() }
        ui.onNodeWithText("Zone de danger").assertIsDisplayed()
        val v = ui.activity.window.decorView; val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        ui.runOnUiThread { v.draw(Canvas(b)) }; File("build/captures/27_zone.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }
        at(49.5)
        waitFor("sortie") { !Live.status.value.danger && notifications.getNotification(3) == null }
        app.store.update { it.copy(zones = false) }
        at(49.4); Thread.sleep(1500)
        assertFalse("désactivé", Live.status.value.danger)
        assertEquals(false, Json.read(Json.write(app.store.config.value)).zones)
        service.destroy()
    }

    /** À l'accueil : trois boutons ; le journal suit la voiture, dernière ligne visible. */
    @Test fun accueilTroisBoutons() {
        app.store.update { it.copy(autoStart = false, vehicles = listOf(Vehicle("m", "Volvo", LinkType.WIFI, "127.0.0.1:1"))) }
        ui.waitForIdle()
        listOf("Démarrer", "Quitter", "Journal").forEach { ui.onNodeWithText(it).performScrollTo().assertIsDisplayed() }
        shot("62_accueil")
        ui.onNodeWithText("Journal").performClick(); ui.waitForIdle()
        ui.runOnUiThread { repeat(80) { Live.log("> 010C : essai $it") } }; ui.waitForIdle()
        ui.onNodeWithText("essai 79", substring = true).assertIsDisplayed()
        ui.runOnUiThread { Live.log("> 010C : la suite") }; ui.waitForIdle()
        ui.onNodeWithText("la suite", substring = true).assertIsDisplayed()
        val v = org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); ui.runOnUiThread { v.draw(Canvas(b)) }
        File("build/captures/63_journal.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }
        ui.onNodeWithText("Fermer").performClick(); ui.waitForIdle()
        ui.onNodeWithText("Quitter").performClick(); ui.waitForIdle(); assertTrue(ui.activity.isFinishing)
    }

    /** Des chiffres comme sur un tableau de bord : pas de virgule là où il n'y en a pas en voiture. */
    @Test fun chiffres() {
        fun d(v: Double, u: String = "") = io.github.marlboro62.obd2ha.ui.display(v, u)
        assertEquals(listOf("781", "91", "49", "1011", "0"), listOf(d(780.6, "tr/min"), d(90.75, "°C"), d(48.9, "km/h"), d(1011.3, "mbar"), d(-0.3, "Nm")))
        assertEquals(listOf("2,29", "14,10", "40,8", "14,1"), listOf(d(2.2929, "bar"), d(14.1, "V"), d(40.754, "L"), d(14.1176, "%")))
        assertEquals("rapport engagé", listOf("0", "3", "7"), listOf(0.0, 3.0, 7.0).map { d(it) })
        assertEquals("0,21", d(0.2109)); assertEquals("—", d(Double.NaN, "bar"))
    }

    /** Un nouveau code est annoncé une seule fois, et sa liste part vers Home Assistant. */
    @Test fun surveillanceDesCodes() {
        val v = Vehicle("r", "Renault", LinkType.WIFI, "127.0.0.1:${adapter()}", "Wi-Fi", seen = setOf("P0133"))
        app.store.update { it.copy(url = "http://127.0.0.1:${homeAssistant()}/api/webhook/0123456789abcdef#$KEY", gps = false, intervalS = 1, selected = "r", vehicles = listOf(v)) }
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notes = shadowOf(app.getSystemService(android.app.NotificationManager::class.java))
        fun announced() = Live.journal.value.count { "Nouveaux codes défaut" in it }
        val before = announced()
        val first = service().create().startCommand(0, 1)
        waitFor("codes envoyés", 60_000) { received.any { "kcalc_codes=3" in it && "codes=P0133%2CP0420%2CP0171" in it && "lamp=1" in it } }
        val sent = received.last { "codes=P0133" in it }.split('&').associate { it.substringBefore('=') to java.net.URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        assertEquals("Catalyseur : efficacité insuffisante", sent["fault.P0420"]); assertTrue(sent["fault.P0171"]!!.endsWith("(en attente)"))
        assertEquals(before + 1, announced())
        assertTrue(Live.journal.value.last { "Nouveaux codes défaut" in it }.endsWith("P0420, P0171"))
        assertNotNull(notes.getNotification(5))
        assertEquals(setOf("P0133", "P0420", "P0171"), app.store.config.value.vehicles[0].seen)
        first.get().onStartCommand(Intent("io.github.marlboro62.obd2ha.STOP"), 0, 2); first.destroy()
        waitFor("arrêt") { !Live.status.value.running }
        assertNotNull("rappel de l'adaptateur", notes.getNotification(7))
        received.clear()
        val again = service().create().startCommand(0, 1)
        waitFor("codes relus", 60_000) { received.any { "kcalc_codes=3" in it } }
        assertEquals(before + 1, announced())
        again.destroy()
    }

    @Test fun chronos() {
        ui.onNodeWithText("Réglages").performClick(); ui.onNodeWithText("Chronos").performScrollTo().performClick(); ui.waitForIdle()
        ui.onNodeWithText("0 à 100 km/h").assertExists(); shot("45_chronos")
    }

    @Test fun themesPendantLaDemo() {
        app.store.update { it.copy(gps = false, theme = "clair", accent = 0, autoStart = false, vehicles = listOf(Vehicle("d", "Démo", LinkType.DEMO))) }
        val service = service().create().startCommand(0, 1)
        waitFor("démo lue") { Live.status.value.car.light == Light.OK }
        ui.mainClock.autoAdvance = false
        fun turn() = repeat(6) { ui.mainClock.advanceTimeBy(200); shadowOf(android.os.Looper.getMainLooper()).idle() }
        fun picture(name: String): Bitmap { turn(); val v = ui.activity.window.decorView; val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); ui.runOnUiThread { v.draw(Canvas(b)) }; File("build/captures/$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }; return b }
        fun choose(label: String) { ui.mainClock.autoAdvance = true; ui.onAllNodesWithText(label).onFirst().performScrollTo().performClick(); ui.mainClock.autoAdvance = false; turn() }
        Thread.sleep(3000); File("build/captures").mkdirs(); val light = picture("33_clair")
        ui.onNodeWithText("Réglages").performClick(); turn(); ui.onNodeWithText("Thème et cadrans").performClick(); picture("34_choix")
        choose("Orange"); choose("Sombre"); ui.onNodeWithText("Enregistrer").assertDoesNotExist()
        ui.onNodeWithText("Direct").performClick(); assertFalse("se voit dans Direct", light.sameAs(picture("35_sombre")))
        val kept = Json.read(Json.write(app.store.config.value)); assertEquals("sombre" to 2, kept.theme to kept.accent)
        assertEquals(app.store.config.value, app.draft.config.value)
        service.destroy()
    }

    @Test fun ecrans() {
        app.store.update { it.copy(vehicles = emptyList(), url = "") }
        shot("0_vide")
        ui.onNodeWithText("Voitures").performClick(); ui.onNodeWithText("Ajouter une voiture").performClick()
        ui.onNodeWithText("Nom du véhicule").performTextInput("Renault")
        assertEquals("rien n'est enregistré tout seul", 0, app.store.config.value.vehicles.size)
        enregistrer()
        assertEquals("Renault", app.store.config.value.vehicles.single().name)
        shot("3_voiture")
        ui.onNodeWithText("Réglages").performClick()
        shot("11_menu")
        for (p in io.github.marlboro62.obd2ha.ui.Page.entries) {
            ui.onNodeWithText((if (p.locked != null) "🔒 " else "") + p.title).performScrollTo().performClick()
            shot("12_" + p.name.lowercase())
            ui.onNodeWithText("Retour").performClick()
        }
        ui.onNodeWithText("Thème et cadrans").performClick(); ui.onNodeWithText("Sombre").performClick(); ui.onNodeWithText("Orange").performClick(); ui.waitForIdle()
        assertEquals("sombre" to 2, app.store.config.value.let { it.theme to it.accent })
        shot("13_sombre")
        ui.onNodeWithText("Retour").performClick()
        ui.onNodeWithText("Enregistrement et envoi").performClick()
        ui.onNodeWithText("Adresse privée").performTextInput("https://ha.exemple.fr")
        assertEquals("", app.store.config.value.url)
        shot("8_reglages")
    }

    /**
     * Un champ de saisie dans une fenêtre empêche Robolectric de se déclarer au repos, même avec
     * un simple champ vide : l'horloge est donc avancée à la main.
     */
    private fun dialogue(bouton: String, vararg attendus: String, page: String = "") {
        app.store.update { it.copy(vehicles = listOf(Vehicle("r", "Renault"))) }
        ui.onNodeWithText("Voitures").performClick(); ui.onNodeWithText("Renault").performClick()
        if (page.isNotEmpty()) { ui.onNodeWithText(page).performScrollTo().performClick(); ui.waitForIdle() }
        ui.onNodeWithText(bouton).performScrollTo()
        ui.mainClock.autoAdvance = false
        ui.onNodeWithText(bouton).performClick()
        repeat(5) { ui.mainClock.advanceTimeBy(100); shadowOf(android.os.Looper.getMainLooper()).idle() }
        for (texte in attendus) ui.onNodeWithText(texte).assertExists()
    }

    @Test fun choixAdaptateur() = dialogue("Rechercher l'adaptateur", "Déjà associés au téléphone", "Adresse:port", "Utiliser en Wi-Fi")
    @Test fun demoDevientVraieVoiture() {
        app.store.update { it.copy(vehicles = listOf(Vehicle("d", "Démo", LinkType.DEMO))) }
        ui.onNodeWithText("Voitures").performClick(); ui.onNodeWithText("Démo").performClick()
        ui.onNodeWithText("Rechercher l'adaptateur").assertIsDisplayed()
        ui.onNodeWithText("Protocole : Automatique, recherche approfondie").assertIsDisplayed()
        shot("10_demo")
    }

    /** Mauvais appareil choisi : il se retire, et la voiture garde ses réglages. */
    @Test fun adaptateurRetire() {
        val v = Vehicle("r", "Renault", LinkType.BLE, "02:00:00:00:00:01", adapterName = "Imprimante", lastProtocol = "6", disabledStandard = setOf("k5"))
        app.store.update { it.copy(vehicles = listOf(v)) }
        ui.onNodeWithText("Voitures").performClick(); ui.onNodeWithText("Renault").performClick()
        ui.onNodeWithText("Retirer l'adaptateur").performScrollTo(); shot("60_retirer_adaptateur"); ui.onNodeWithText("Retirer l'adaptateur").performClick()
        ui.onNodeWithText("Rechercher l'adaptateur").performScrollTo().assertIsDisplayed()
        assertEquals("Imprimante", app.store.config.value.vehicles.single().adapterName) // rien avant Enregistrer
        ui.onNodeWithText("Enregistrer").performClick(); waitFor("adaptateur retiré") { !app.store.config.value.vehicles.single().ready }
        assertEquals(setOf("k5"), app.store.config.value.vehicles.single().disabledStandard)
        // L'adaptateur OBD2 passe devant les autres appareils, même avec un premier caractère illisible
        assertEquals(listOf(true, true, true, false, false, false), listOf("OBDII", "\u0001BDII", "Vgate iCar", "Imprimante BT", "Casque 6", "Kit main libre").map { io.github.marlboro62.obd2ha.core.obdName(it) })
    }

    @Test fun adaptateurManquantSignale() {
        app.store.update { it.copy(vehicles = listOf(Vehicle("r", "Renault"))) }
        ui.onNodeWithText("Régler Renault").performClick()
        ui.onNodeWithText("Rechercher l'adaptateur").assertIsDisplayed()
    }

    @Test fun ajoutAlarme() {
        app.store.update { it.copy(vehicles = listOf(Vehicle("r", "Renault")), alarms = emptyList()) }
        ui.onNodeWithText("Réglages").performClick(); ui.onNodeWithText("Alarmes").performScrollTo().performClick()
        ui.waitForIdle()
        ui.mainClock.autoAdvance = false
        ui.onNodeWithText("Ajouter une alarme").performClick()
        repeat(5) { ui.mainClock.advanceTimeBy(100); shadowOf(android.os.Looper.getMainLooper()).idle() }
        ui.onNodeWithText("Enregistrer").performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(110.0, app.draft.config.value.alarms.single().threshold, 0.0)
    }

    @Test fun mesuresStandard() = dialogue("Choisir les mesures", "Régime moteur", "Fermer", page = "PID reconnus")

    /** La voiture annonce ses mesures : elles sont gardées, à part de celles qui sont ajoutées. */
    @Test fun pagesDePid() {
        app.store.update { it.copy(url = "", gps = false, selected = "r", vehicles = listOf(Vehicle("r", "Renault", LinkType.WIFI, "127.0.0.1:${adapter()}", "Wi-Fi"))) }
        fun car() = app.store.config.value.vehicles.single()
        fun open(card: String) { ui.onNodeWithText(card).performScrollTo().performClick(); ui.waitForIdle() }
        ui.onNodeWithText("Voitures").performClick(); ui.onNodeWithText("Renault").performClick()
        open("PID reconnus"); ui.onNodeWithText("Pas encore de liste").assertIsDisplayed(); shot("70_pid_vide")
        val service = service().create().startCommand(0, 1)
        waitFor("liste de la voiture") { car().heard.isNotEmpty() }
        ui.waitForIdle(); assertTrue(0x0C in car().heard)
        ui.onNodeWithText("Reconnus par Renault").assertIsDisplayed(); ui.onNodeWithText("PID 010C").assertIsDisplayed()
        ui.onNodeWithText("tr/min", substring = true).assertExists(); shot("70_pid_reconnus")
        service.destroy(); Live.set { io.github.marlboro62.obd2ha.service.Status() }; ui.waitForIdle()
        ui.onNodeWithText("Régime moteur").assertIsDisplayed(); ui.onNodeWithText("tr/min", substring = true).assertDoesNotExist()
        ui.onAllNodes(isToggleable())[0].performClick(); ui.waitForIdle(); ui.onNodeWithText("Enregistrer").performClick(); ui.waitForIdle()
        assertEquals(setOf("kc"), car().disabledStandard)
        assertEquals(car(), Json.read(Json.write(app.store.config.value)).vehicles.single())
        ui.onNodeWithText("Retour").performClick(); ui.waitForIdle(); ui.onNodeWithText("Nom du véhicule").assertExists()
        ui.onNodeWithText("Réglages").performClick(); ui.waitForIdle(); open("PID et capteurs"); shot("70_pid_accueil")
        open("PID reconnus"); ui.onNodeWithText("Reconnus par Renault").assertIsDisplayed()
        ui.onNodeWithText("Retour").performClick(); ui.waitForIdle(); ui.onNodeWithText("PID reconnus").assertIsDisplayed()
        ui.onNodeWithText("Retour").performClick(); ui.waitForIdle(); ui.onNodeWithText("Unités").assertExists()
    }
}
