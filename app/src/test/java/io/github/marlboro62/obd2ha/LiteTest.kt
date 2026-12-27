package io.github.marlboro62.obd2ha

import android.Manifest
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.marlboro62.obd2ha.core.*
import io.github.marlboro62.obd2ha.data.Backup
import io.github.marlboro62.obd2ha.data.Json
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

/** Édition Lite : ses limites tiennent à l'écran, dans les réglages et dans ce qui part vers Home Assistant. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "fr-w400dp-h860dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LiteTest {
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
            val status = when { "demo=delete" in String(body) -> "deleted"; "demo=" in String(body) -> "$status+demo"; else -> status }
            c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${15 + status.length}\r\nConnection: close\r\n\r\nOBD2HA $status:Renault".toByteArray())
        }
        c.shutdownOutput(); while (c.getInputStream().read() >= 0) Unit // sinon Windows peut perdre la réponse
    }

    private fun waitFor(what: String, ms: Long = 15_000, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!ok()) { if (System.currentTimeMillis() > end) fail("$what — ${Live.status.value.copy(groups = emptyList())}\n${Live.journal.value.takeLast(15).joinToString("\n")}"); shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(50) }
    }

    private val demo = DemoAdapter()

    @Test fun limites() {
        fun locked(title: String, scroll: Boolean = true) {
            val n = ui.onNodeWithText("🔒 $title"); if (scroll) n.performScrollTo()
            n.performClick(); ui.waitForIdle()
            ui.onNodeWithText("Réservé à la version complète.", substring = true).assertExists()
            ui.onNodeWithText("Fermer").performClick(); ui.waitForIdle()
        }
        // Comme une sauvegarde de la version complète reprise ici
        val full = """{"app":"obd2ha","backup":1,"config":{"format":2,"selected":"m","cam":true,"limits":true,"logTrips":true,"look":"nuit","nightLook":"nuit","vpn":true,"vpnTunnel":"maison","theme":"sombre",
            "vehicles":[{"id":"r","name":"Renault","link":"WIFI","address":"127.0.0.1:1","adapterName":"Wi-Fi","brand":"audi","profile":{"tankL":60},"pids":[{"key":"k2176","name":"Pneu","request":"2176","equation":"A"}]},{"id":"m","name":"Mercedes"}]}}"""
        app.store.update { Backup.restore(it, Backup.read(full)!!) }
        val c = app.store.config.value
        assertEquals(listOf("Renault"), c.vehicles.map { it.name }); assertEquals("127.0.0.1:1", c.vehicles[0].address)
        assertEquals("", c.selected); assertEquals("sombre", c.theme); app.store.update { it.copy(theme = "auto") }

        ui.onNodeWithText("Voitures").performClick(); ui.waitForIdle()
        ui.onNodeWithText("Ajouter une voiture").assertDoesNotExist(); ui.onNodeWithText("Ajouter une voiture de démonstration").assertDoesNotExist()
        shot("lite_1_voitures"); locked("Ajouter une autre voiture", false)
        ui.onNodeWithText("Renault").performClick(); ui.waitForIdle()
        for (t in listOf("Options du véhicule", "Choisir le logo", "Importer un CSV", "Listes fournies")) ui.onNodeWithText(t).assertDoesNotExist()
        ui.onNodeWithText("Choisir les mesures").assertExists()
        shot("lite_2_fiche")
        assertFalse(app.store.config.value.vehicles[0].peugeot)
        ui.onNode(isToggleable()).performScrollTo().performClick(); ui.waitForIdle(); ui.onNodeWithText("Enregistrer").performClick(); ui.waitForIdle()
        ui.onNode(isToggleable()).performScrollTo(); shot("lite_2_peugeot")
        assertTrue(app.store.config.value.vehicles[0].peugeot)
        assertTrue(Backup.read(Backup.write(app.store.config.value, false))!!.vehicles[0].peugeot)
        for (t in listOf("Logo de la voiture", "Consommation et coûts", "PID constructeur")) locked(t)
        ui.onNodeWithText("Réglages").performClick(); ui.waitForIdle()
        for (t in listOf("Dashcam", "Envoi des vidéos", "Trajets")) ui.onNodeWithText(t).assertDoesNotExist()
        shot("lite_3_reglages")
        for (t in listOf("Trajets", "Dashcam", "Envoi des vidéos")) {
            ui.onNodeWithText("🔒 $t").performScrollTo().performClick(); ui.waitForIdle()
            ui.onNodeWithText("Réservé à la version complète").assertExists(); ui.onAllNodes(isToggleable()).assertCountEquals(0)
            shot("lite_8_" + t.take(5)); ui.onNodeWithText("Retour").performClick(); ui.waitForIdle()
        }
        ui.onNodeWithText("🔒 VPN").performScrollTo().performClick(); ui.waitForIdle()
        ui.onNodeWithText("Réservé à la version complète").assertExists(); ui.onNodeWithText("Passer par WireGuard").assertDoesNotExist()
        shot("lite_7_vpn")
        ui.onNodeWithText("Retour").performClick(); ui.waitForIdle()
        ui.onNodeWithText("Thème").performScrollTo().performClick(); ui.waitForIdle()
        ui.onNodeWithText("Couleur").assertExists(); ui.onNodeWithText("Tableau de bord").assertDoesNotExist(); shot("lite_9_theme"); locked("Tableaux de bord")
        ui.onNodeWithText("Retour").performClick(); ui.waitForIdle()
        ui.onNodeWithText("Vitesse et zones de danger").performScrollTo().performClick(); ui.waitForIdle()
        ui.onNodeWithText("Signaler les zones de danger").assertExists(); ui.onNodeWithText("Limitations de vitesse").assertDoesNotExist()
        shot("lite_4_zones"); locked("Limitations de vitesse")
        ui.onNodeWithText("Retour").performClick(); ui.waitForIdle()
        ui.onNodeWithText("Sauvegarde").performScrollTo().performClick(); ui.waitForIdle()
        locked("Même voiture sur un autre téléphone")
        ui.onNodeWithText("🔒 Même voiture sur un autre téléphone").performScrollTo().performClick(); ui.waitForIdle(); shot("lite_10_dialogue")
    }

    @Test fun lectureEtEnvoi() {
        app.store.update { it.copy(url = "http://127.0.0.1:${homeAssistant()}/api/webhook/0123456789abcdef#$KEY", intervalS = 1, gps = false,
            vehicles = listOf(Vehicle("r", "Renault", LinkType.WIFI, "127.0.0.1:${adapter()}", "Wi-Fi"))) }
        val service = service().create().startCommand(0, 1)
        waitFor("trois envois") { received.count { "kc=" in it } >= 3 && Live.status.value.ha.light == Light.OK }
        ui.mainClock.autoAdvance = false
        fun turn() { repeat(6) { ui.mainClock.advanceTimeBy(100); shadowOf(android.os.Looper.getMainLooper()).idle() } }
        fun shown(text: String) = waitFor(text) { turn(); ui.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
        shown("Trajet en cours"); ui.onNodeWithText("Tête haute").assertDoesNotExist()
        shot("lite_5_direct")
        ui.onNodeWithText("🔒 Tête haute").performClick(); shown("reflet du pare-brise"); ui.onNodeWithText("Fermer").performClick(); turn()
        ui.onNodeWithText("Codes").performClick()
        shown("P0420"); ui.onNodeWithText("Effacer les codes").assertDoesNotExist()
        ui.onNodeWithText("🔒 Effacer les codes").assertExists(); shot("lite_6_codes")
        val computed = Live.status.value.groups.flatMap { it.pids }.filter { it.key.startsWith("kcalc_") && it != TripComputer.FAULTS }
        assertEquals(listOf(TripComputer.TRIP_KM), computed)
        service.destroy(); Thread.sleep(500)
        val names = received.flatMap { r -> r.split('&').map { it.substringBefore('=') } }.toSet()
        assertTrue("profileName" in names)
        assertEquals(emptySet<String>(), names intersect setOf("fill", "phone", "own", "cam", "cam_on", "mic", "backup", "host"))
    }

    /** Google Play l'exige : dire à quoi sert la position avant de la demander, et mener à la politique de confidentialité. */
    @Test fun confidentialite() {
        app.store.update { it.copy(url = "http://127.0.0.1:1/api/webhook/0123456789abcdef#$KEY", autoStart = false, vehicles = listOf(Vehicle("r", "Fiat", LinkType.WIFI, "127.0.0.1:1", "Wi-Fi"))) }
        ui.waitForIdle(); ui.onNodeWithText("Démarrer").performScrollTo().performClick(); ui.waitForIdle()
        for (t in listOf("recueille la position", "même quand l'appli est fermée", "signaler les zones de danger", "détecter un accident", "à personne d'autre")) ui.onNodeWithText(t, substring = true).assertExists()
        ui.onNodeWithText("limitations", substring = true).assertDoesNotExist()
        shot("lite_12_position")
        assertNull(shadowOf(app).nextStartedService)
        ui.onNodeWithText("Continuer").performClick(); ui.waitForIdle()
        assertTrue(shadowOf(ui.activity).lastRequestedPermission.requestedPermissions.contains(Manifest.permission.ACCESS_FINE_LOCATION))
        ui.onNodeWithText("Réglages").performClick(); ui.waitForIdle()
        ui.onNodeWithText("Aide et à propos").performScrollTo().performClick(); ui.waitForIdle()
        ui.onNodeWithText("Politique de confidentialité").performScrollTo().performClick(); ui.waitForIdle()
        generateSequence { shadowOf(ui.activity).nextStartedActivity }.toList().let { l -> assertTrue("$l", l.any { it.dataString == Edition.PRIVACY }) }
        shot("lite_13_aide")
        ui.onNodeWithText("Signaler un bug").performScrollTo().performClick(); ui.waitForIdle()
        ui.onNodeWithText("Ouvrir GitHub").assertIsNotEnabled()
        ui.onNodeWithText("Titre").performTextInput("Mesures figées"); ui.waitForIdle()
        ui.onNodeWithText("Voir ce qui part").performScrollTo().performClick(); ui.waitForIdle()
        ui.onNodeWithText("- OBD2HA Lite", substring = true).assertExists()
        shot("lite_14_bug")
        ui.onNodeWithText("Ouvrir GitHub").performScrollTo().performClick(); ui.waitForIdle()
        generateSequence { shadowOf(ui.activity).nextStartedActivity }.toList().let { l -> assertTrue("$l", l.any { it.dataString.orEmpty().startsWith(io.github.marlboro62.obd2ha.data.Report.NEW + "?title=%5Bbug%5D+Mesures+fig") }) }
        ui.onNodeWithText("Proposer une idée").performScrollTo().performClick(); ui.waitForIdle()
        ui.onNodeWithText("Joindre le journal").assertDoesNotExist()
        ui.onNodeWithText("Annuler").performClick(); ui.waitForIdle()
    }

    /** La démo crée ses capteurs dans Home Assistant ; supprimée ici, elle en est retirée, même après une coupure. */
    @Test fun demo() {
        app.store.update { it.copy(url = "http://127.0.0.1:${homeAssistant()}/api/webhook/0123456789abcdef#$KEY", intervalS = 1, gps = false) }
        ui.onNodeWithText("Voitures").performClick(); ui.waitForIdle()
        ui.onNodeWithText("Ajouter une voiture de démonstration").performClick(); ui.waitForIdle()
        app.draft.commit()
        waitFor("démo créée") { app.store.config.value.vehicles.singleOrNull()?.haName == "Renault" }
        assertTrue(received.any { "demo=new" in it })
        // Sans l'avoir choisie : c'est la seule voiture
        val service = service().create().startCommand(0, 1)
        waitFor("valeurs de la démo") { received.count { "kc=" in it } >= 2 && Live.status.value.ha.light == Light.OK }
        assertTrue(received.all { "demo=" in it })
        service.destroy(); Thread.sleep(500)

        ui.onNodeWithText("Démo").performClick(); ui.waitForIdle()
        ui.onNodeWithText("envoyées à Home Assistant", substring = true).assertExists(); shot("lite_11_demo")
        haDown = true
        app.draft.delete(app.store.config.value.vehicles[0].id)
        assertEquals(setOf("Démo"), app.store.config.value.gone); assertTrue(app.store.config.value.vehicles.isEmpty())
        Thread.sleep(800); assertEquals(setOf("Démo"), app.store.config.value.gone)
        assertEquals(setOf("Démo"), Json.read(Json.write(app.store.config.value)).gone)
        haDown = false; received.clear(); app.register()
        waitFor("démo retirée") { app.store.config.value.gone.isEmpty() }
        assertEquals(1, received.size); assertTrue("demo=delete" in received[0])

        // Renommée : l'ancienne est retirée. Devenue vraie voiture : rien n'est retiré
        app.store.update { it.copy(vehicles = listOf(Vehicle("d", "Démo", LinkType.DEMO, haName = "Démo"))) }
        app.store.update { c -> c.copy(vehicles = c.vehicles.map { it.copy(name = "Essai", haName = "") }) }
        assertEquals(setOf("Démo"), app.store.config.value.gone)
        app.store.update { c -> c.copy(gone = emptySet(), vehicles = c.vehicles.map { it.copy(haName = "Essai") }) }
        app.store.update { c -> c.copy(vehicles = c.vehicles.map { it.copy(link = LinkType.WIFI, address = "127.0.0.1:1") }) }
        app.store.update { it.copy(vehicles = emptyList()) }
        assertTrue(app.store.config.value.gone.isEmpty())
    }

    /** Une intégration plus ancienne ne reconnaît pas la démo : l'appli le dit et ne lui demandera pas de la supprimer. */
    @Test fun demoRefusee() {
        val v = Vehicle("d", "Démo", LinkType.DEMO)
        fun answer(text: String): HaSender.Registration { val port = serve { c ->
            val r = c.getInputStream().bufferedReader(); val head = generateSequence { r.readLine() }.takeWhile { it.isNotEmpty() }.toList()
            repeat(head.first { it.startsWith("Content-Length", true) }.substringAfter(':').trim().toInt()) { r.read() }
            c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${text.length}\r\nConnection: close\r\n\r\n$text".toByteArray())
            c.shutdownOutput(); while (c.getInputStream().read() >= 0) Unit
        }; return HaSender("http://127.0.0.1:$port/api/webhook/0123456789abcdef#$KEY").register(v) }
        answer("OBD2HA created:Demo").let { assertNull(it.name); assertTrue(it.message.startsWith("Mets à jour")) }
        answer("OBD2HA taken").let { assertNull(it.name); assertTrue("vraie voiture" in it.message) }
        answer("OBD2HA created+demo:Demo").let { assertEquals("Demo", it.name) }
    }
}
