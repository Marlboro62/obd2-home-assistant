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

    private val received = CopyOnWriteArrayList<String>()
    @Volatile private var haDown = false
    private fun homeAssistant(status: String = "existing", fill: String = "") = serve { c ->
        val r = c.getInputStream().bufferedReader()
        val head = generateSequence { r.readLine() }.takeWhile { it.isNotEmpty() }.toList()
        val n = head.first { it.startsWith("Content-Length", true) }.substringAfter(':').trim().toInt()
        val body = CharArray(n); var got = 0
        while (got < n) got += r.read(body, got, n - got)
        if (haDown) c.getOutputStream().write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
        else {
            received += String(body)
            val asked = String(body).split('&').any { it == "fill=" }
            c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${15 + status.length + if (asked) fill.length else 0}\r\nConnection: close\r\n\r\nOBD2HA $status:Renault${if (asked) fill else ""}".toByteArray())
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
        app.store.update { it.copy(vehicles = listOf(Vehicle("m", "Mercedes", profile = Profile(tankL = 53.0))), alarms = emptyList()) }
        ui.onNodeWithText("Voitures").performClick(); ui.onNodeWithText("Mercedes").performClick()
        ui.onNodeWithText("Enregistrer").assertDoesNotExist()
        ui.onNodeWithText("Nom du véhicule").performTextReplacement("SLK")
        fun car() = app.store.config.value.vehicles.single()
        assertEquals("Mercedes", car().name)
        app.store.update { c -> c.copy(vehicles = c.vehicles.map { it.copy(lastProtocol = "6", profile = it.profile.copy(totalKm = 12.5)) }) }
        ui.onNodeWithText("Non enregistré").assertIsDisplayed()
        shot("16_brouillon")
        ui.onNodeWithText("Annuler").performClick(); ui.waitForIdle()
        ui.onNodeWithText("Nom du véhicule").assertTextContains("Mercedes")
        ui.onNodeWithText("Enregistrer").assertDoesNotExist()
        ui.onNodeWithText("Nom du véhicule").performTextReplacement("SLK")
        app.store.update { c -> c.copy(vehicles = c.vehicles.map { it.copy(profile = it.profile.copy(totalKm = 20.0)) }) }
        enregistrer()
        assertEquals("SLK" to "6", car().name to car().lastProtocol)
        assertEquals(Profile(tankL = 53.0, totalKm = 20.0), car().profile)
        assertFalse(app.draft.dirty.value)
        // Voiture ajoutée puis annulée : rien ne reste ; supprimée : immédiat, même avec une saisie en cours
        app.draft.save(Vehicle("n", "Nouvelle")); app.store.update { it.copy(gps = false) }
        assertEquals(listOf("SLK", "Nouvelle"), app.draft.config.value.vehicles.map { it.name }); assertFalse(app.draft.config.value.gps)
        app.draft.delete("m"); assertEquals(0, app.store.config.value.vehicles.size)
        assertEquals(listOf("Nouvelle"), app.draft.config.value.vehicles.map { it.name })
        app.draft.discard(); assertEquals(app.store.config.value, app.draft.config.value)
    }

    @Test fun quitter() {
        app.store.update { it.copy(vehicles = listOf(Vehicle("m", "Mercedes"))) }
        app.draft.update { it.copy(intervalS = 5) }
        ui.onNodeWithText("Quitter").performClick()
        assertFalse(ui.activity.isFinishing)
        shot("17_quitter")
        ui.onNodeWithText("Enregistrer et quitter").performClick()
        assertEquals(5, app.store.config.value.intervalS)
        assertTrue(ui.activity.isFinishing)
    }

    @Test fun prixDesStations() {
        val port = serve { c ->
            val first = c.getInputStream().bufferedReader().let { r -> generateSequence { r.readLine() }.takeWhile { it.isNotEmpty() }.toList() }.first()
            received += first
            val body = if ("/nom/" in first) "<h3>INTERMARCHE BRESLES</h3>" else """{"results":[{"id":60510001,"adresse":"Rue A","ville":"Bresles","geom":{"lon":2.25,"lat":49.41},"e85_prix":0.789,"e85_maj":"2026-12-23T00:01:00+00:00","sp95_prix":1.85,"sp95_maj":"2026-12-22T00:01:00+00:00"}]}"""
            c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body".toByteArray())
            c.shutdownOutput(); while (c.getInputStream().read() >= 0) Unit
        }
        app.stations = Stations("http://127.0.0.1:$port/prix", "http://127.0.0.1:$port/nom/")
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        val m = app.getSystemService(android.location.LocationManager::class.java)
        shadowOf(m).setProviderEnabled("gps", true)
        shadowOf(m).setLastKnownLocation("gps", android.location.Location("gps").apply { latitude = 49.41; longitude = 2.24; time = System.currentTimeMillis() })
        app.store.update { it.copy(vehicles = listOf(Vehicle("m", "Mercedes", profile = Profile(fuel = Fuel.E85, fuel2 = Fuel.SP95)))) }
        ui.onNodeWithText("Voitures").performClick(); ui.onNodeWithText("Mercedes").performClick()
        ui.onNodeWithText("Afficher les options").performScrollTo().performClick()
        ui.onNodeWithText("Prix des stations proches").performScrollTo().performClick()
        // Certains PC Windows coupent au hasard des connexions locales : on ferme et on recommence, comme le conseille le message
        fun shown(text: String) = ui.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        for (essai in 1..9) {
            waitFor("réponse des stations") { shown("INTERMARCHE BRESLES") || shown("injoignable") || shown("Rue A") }
            Thread.sleep(500); ui.waitForIdle()
            if (shown("INTERMARCHE BRESLES")) break
            ui.onNodeWithText("Fermer").performClick(); ui.onNodeWithText("Prix des stations proches").performScrollTo().performClick()
        }
        assertTrue("station trouvée", shown("INTERMARCHE BRESLES"))
        ui.onNodeWithText("E85 : 0,789 € (le 23/12)").assertIsDisplayed()
        shot("18_stations")
        ui.onNodeWithText("INTERMARCHE BRESLES").performClick()
        shot("19_prix")
        assertNull(app.store.config.value.vehicles[0].profile.price2)
        enregistrer()
        assertEquals(Profile(fuel = Fuel.E85, fuel2 = Fuel.SP95, pricePerL = 0.789, price2 = 1.85, station = "INTERMARCHE BRESLES"), app.store.config.value.vehicles[0].profile)
    }

    /** Plein noté dans Home Assistant : reçu au retour dans l'appli, compté une fois, sans perdre une saisie en cours. */
    @Test fun pleinDeHomeAssistant() {
        val fill = """${'\n'}{"id":"2026-12-24T18:00+01:00","fuel":"SP95","litres":15.0,"price":1.909}"""
        app.store.update { it.copy(url = "http://127.0.0.1:${homeAssistant(fill = fill)}/api/webhook/0123456789abcdef#$KEY",
            vehicles = listOf(Vehicle("r", "Renault", haName = "Renault", profile = Profile(fuel = Fuel.E85, fuel2 = Fuel.SP95, tankL = 60.0, level = 25.0)))) }
        ui.onNodeWithText("Voitures").performClick(); ui.onNodeWithText("Renault").performClick()
        app.draft.save(app.draft.config.value.vehicles[0].copy(adapterName = "en cours"))
        fun car() = app.store.config.value.vehicles.single()
        // Demandé à chaque retour dans l'appli : une connexion locale perdue se rattrape au suivant
        var asked = 0L
        waitFor("plein reçu", 40_000) {
            if (System.currentTimeMillis() - asked > 6_000) {
                asked = System.currentTimeMillis()
                ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED).moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
            }
            car().fillId.isNotEmpty()
        }
        assertEquals(50.0, car().profile.level!!, 1e-9); assertEquals(1.909, car().profile.price2!!, 1e-9)
        ui.waitForIdle()
        ui.onNodeWithText("Dernier plein reçu : 15 L de SP95, le 24/12").assertExists()
        shot("20_plein")
        assertEquals("en cours", app.draft.config.value.vehicles[0].adapterName); assertTrue(app.draft.dirty.value)
        received.clear(); app.register(fills = true)
        waitFor("redemandé") { received.any { "fill=2026-12-24T18" in it } }
        app.receive("r", Fill.parse(fill.trim()))
        assertEquals(50.0, car().profile.level!!, 1e-9)
        assertEquals(app.store.config.value, Json.read(Json.write(app.store.config.value)))
    }

    @Test fun codesDefautLusEtEffaces() {
        app.store.update { it.copy(url = "", gps = false, selected = "r", vehicles = listOf(Vehicle("r", "Renault", LinkType.WIFI, "127.0.0.1:${adapter()}", "Wi-Fi"))) }
        val service = service().create().startCommand(0, 1)
        waitFor("lecture") { Live.status.value.car.light == Light.OK }
        ui.mainClock.autoAdvance = false
        fun turn() { repeat(6) { ui.mainClock.advanceTimeBy(100); shadowOf(android.os.Looper.getMainLooper()).idle() } }
        fun shown(text: String) = waitFor(text) { turn(); ui.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
        fun erase() {
            ui.onNodeWithText("Effacer les codes").performScrollTo().performClick(); turn()
            shown("Effacer les codes défaut ?")
            ui.onNodeWithText("Effacer").performClick(); turn()
        }
        shown("Connectée"); shot("22_direct")
        ui.onNodeWithText("Codes").performClick()
        shown("P0420"); shown("En attente"); shown("Voyant moteur allumé"); shown("3 codes trouvés")
        shot("21_codes")
        shown("Au moment du défaut P0420"); shown("Avant le contrôle technique"); shown("Fais d'abord réparer")
        ui.mainClock.autoAdvance = true; ui.onNodeWithText("Numéro de série et calculateurs").performScrollTo().performClick(); ui.mainClock.autoAdvance = false
        shown("VF1ABD2HADEM00001"); shown("7E0 · Moteur"); shown("P0420")
        assertFalse(Live.journal.value.any { "VF1" in it })
        shot("37_identite")
        erase()
        shown("Rien n'est effacé"); shown("P0420")
        demo.engineOn = false
        erase()
        shown("Codes effacés."); shown("Aucun code défaut."); shown("Voyant moteur éteint"); shown("Contrôles pas encore refaits : catalyseur, sondes O2")
        shot("38_apres_effacement")
        assertTrue(Live.journal.value.any { "Codes avant effacement : P0133 (Confirmé), P0420" in it })
        ui.mainClock.autoAdvance = true
        // La lecture continue après, puis tout s'arrête proprement
        val v = Live.readings.version; waitFor("lecture reprise") { Live.readings.version > v }
        service.get().onStartCommand(Intent("io.github.marlboro62.obd2ha.STOP"), 0, 2)
        service.destroy()
        waitFor("arrêt") { !Live.status.value.running }
    }

    /** Pneus : une page seulement pour la voiture qui les donne, un écart signalé, et une mesure épinglée. */
    @Test fun pneusEtMesuresEpinglees() {
        fun p(n: String, u: String, r: String = "2176") = Pid.custom(n, n, r, "A", u, header = if (r == "2176") "745" else "")
        val pids = listOf(p("Laguna Pression pneu AVG", "bar"), p("Laguna Pression pneu AVD", "bar"), p("Laguna Pression pneu ARG", "bar"), p("Laguna Pression pneu ARD", "bar"),
            p("Laguna Temp pneu AVG", "°C"), p("Laguna Regime moteur", "rpm", "222001"), p("Laguna Vitesse vehicule", "km/h", "222002"),
            p("Laguna Temp liquide refroidissement", "°C", "222003"), p("Laguna Jauge carburant L0", "L", "222004"), p("Laguna Tension batterie", "V", "222005"), p("Laguna Debit air", "kg/h", "222006"))
        app.store.update { it.copy(selected = "m", vehicles = listOf(Vehicle("m", "Mercedes", address = "00:11:22:33:44:55"), Vehicle("r", "Renault", address = "00:11:22:33:44:56", pids = pids))) }
        ui.waitForIdle(); ui.onNodeWithText("Pneus").assertDoesNotExist()
        app.store.update { it.copy(selected = "r") }; ui.waitForIdle()
        ui.onNodeWithText("Pneus").assertIsDisplayed()
        val now = System.currentTimeMillis()
        val values = listOf(2.39, 2.37, 2.31, 1.92, 19.0, 2960.0, 62.0, 84.0, 46.0, 14.6, 34.2)
        Live.readings.clear()
        for (s in 0..40) pids.forEachIndexed { i, x -> Live.readings.put(io.github.marlboro62.obd2ha.core.Reading(x, values[i] * (if (i in 5..10) 1 + kotlin.math.sin(s * 0.4 + i) * 0.1 * (40 - s) / 40 else 1.0), now - (40 - s) * 1000)) }
        assertEquals(41, Live.readings.history(pids[0]).size)
        ui.mainClock.autoAdvance = false
        fun turn() { repeat(6) { ui.mainClock.advanceTimeBy(100); shadowOf(android.os.Looper.getMainLooper()).idle() } }
        val ok = io.github.marlboro62.obd2ha.service.Line(Light.OK, "Connecté")
        Live.set { it.copy(running = true, vehicle = "Renault", adapter = ok, car = ok, ha = ok, groups = listOf(io.github.marlboro62.obd2ha.core.PidGroup(pids))) }; turn()
        ui.onNodeWithText("Temp liquide refroidissement").assertExists(); ui.onNodeWithText("Pneu le plus bas").assertExists()
        shot("23_laguna")
        ui.onNodeWithText("Tension batterie").performTouchInput { swipeUp(startY = 0f, endY = -900f, durationMillis = 300) }; repeat(4) { turn() }
        ui.onNodeWithText("Debit air").performClick(); turn()
        shot("24_detail")
        ui.onNodeWithText("Épingler en haut").performClick(); turn()
        assertEquals(4, app.store.config.value.vehicles[1].pinned.size)
        assertEquals("|222006|Laguna Debit air", app.store.config.value.vehicles[1].pinned.last())
        assertEquals(app.store.config.value, Json.read(Json.write(app.store.config.value)))
        ui.onNodeWithText("Pneus").performClick(); turn()
        ui.onNodeWithText("Arrière droit : à contrôler").assertExists(); ui.onNodeWithText("0,39 bar de moins que l'autre roue du même essieu").assertExists()
        shot("25_pneus")
        app.store.update { it.copy(theme = "sombre") }; ui.onNodeWithText("Direct").performClick(); turn()
        shot("26_sombre")
        for (l in listOf("nuit", "cadrans")) {
            app.store.update { it.copy(look = l) }; turn(); shot("37_${l}_laguna")
            ui.onNodeWithText("Pneus").performClick(); turn(); shot("38_${l}_pneus"); ui.onNodeWithText("Direct").performClick(); turn()
            ui.onNodeWithText("Codes").performClick(); turn(); shot("39_${l}_codes"); ui.onNodeWithText("Direct").performClick(); turn()
        }
        ui.mainClock.autoAdvance = true
    }

    @Test fun trajetComplet() {
        val csv = "Name,ShortName,ModeAndPID,Equation,Min Value,Max Value,Units,Header\n" +
            "Kilométrage total,Odo,222006,A*65536+B*256+C,0,999999,km,7E0\nPneu AVG,PAVG,2176,(A*256+B)*0.000375,0,5,bar,745\nPneu AVD,PAVD,2176,(C*256+D)*0.000375,0,5,bar,745\n"
        val url = "http://127.0.0.1:${homeAssistant()}/api/webhook/0123456789abcdef#$KEY"
        val v = Vehicle("r", "Renault", LinkType.WIFI, "127.0.0.1:${adapter()}", "Wi-Fi", pids = TorqueCsv.parse(csv).pids)
        // Sous Windows seulement, un renommage ne remplace pas un fichier existant
        java.io.File(app.filesDir, "config.json").delete()
        app.store.update { it.copy(url = url, intervalS = 1, vehicles = listOf(v, Vehicle("m", "Mercedes", address = "00:11:22:33:44:55"))) }
        // Ce qui est enregistré se relit à l'identique
        assertEquals(app.store.config.value, Json.read(Json.write(app.store.config.value)))
        assertEquals(app.store.config.value, Store(app).config.value)
        app.store.update { it.copy(selected = "r", logTrips = true, alarms = listOf(Alarm("a1", "r", "k5", "Température", "°C", true, 80.0)), units = Units(true, true, "bar")) }
        assertEquals(app.store.config.value, Json.read(Json.write(app.store.config.value)))

        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.POST_NOTIFICATIONS)
        ui.onNodeWithText("Démarrer").assertIsDisplayed()
        shot("1_depart")
        ui.onNodeWithText("Démarrer").performClick()
        assertEquals(ObdService::class.java.name, shadowOf(app).peekNextStartedService().component!!.className)
        val service = service().create().startCommand(0, 1)
        waitFor("trois envois") { received.count { "kc=" in it } >= 3 && Live.status.value.ha.light == Light.OK }
        assertEquals(Light.OK, Live.status.value.ha.light)
        assertTrue("les noms partent d'abord", "name.k2176_pavg=Pneu+AVG" in received.first { "k2176" in it })
        assertTrue(received.any { "k222006_odo=182254.0" in it && "k2176_pavg=" in it && "k2176_pavd=" in it && "kc=" in it && "profileName=Renault" in it })
        ui.mainClock.autoAdvance = false; ui.mainClock.advanceTimeBy(600)
        shot("2_direct")
        ui.mainClock.autoAdvance = true
        assertTrue("alarme", Live.journal.value.any { "Alarme : Température" in it && "°F" in it })
        val trip = app.store.trips.listFiles()!!.single().readLines()
        assertTrue(trip.joinToString("\n"), "Kilométrage total (km)" in trip[0] && trip.drop(1).any { "182254.0" in it })
        println("TRAJET " + trip.take(3).joinToString(" // "))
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

    /** Un PID renommé ou supprimé suit dans Home Assistant, sans toucher l'autre voiture ni attendre l'adaptateur. */
    @Test fun changementsReportes() {
        fun tyre(n: String) = Pid.custom("Pneu $n", "P$n", "2176", "A", "bar", header = "745")
        app.store.update { it.copy(url = "http://127.0.0.1:${homeAssistant("existing+removed")}/api/webhook/0123456789abcdef#$KEY", vehicles = listOf(
            Vehicle("r", "Renault", pids = listOf(tyre("AVG"), tyre("AVD"))), Vehicle("m", "Mercedes", pids = listOf(tyre("AVG"))))) }
        fun car(id: String) = app.store.config.value.vehicles.first { it.id == id }
        app.register()
        waitFor("synchronisées") { car("r").synced.isNotEmpty() && car("m").synced.isNotEmpty() }
        assertTrue(received.any { "profileName=Renault" in it && "name.k2176_pavd=Pneu+AVD" in it && "remove." !in it })
        assertTrue(received.any { "profileName=Renault" in it && "create.k2176_pavg=1" in it && "create.k2176_pavd=1" in it })
        received.clear(); app.register(); Thread.sleep(400)
        assertTrue("rien à redire", received.isEmpty())
        // « Démarrer » : tout est renvoyé, même déjà transmis
        app.register(all = true)
        waitFor("tout renvoyé") { received.count { "create.k2176_pavg=1" in it } == 2 }
        received.clear()
        // PID désactivé : son capteur n'est plus demandé
        assertTrue(Payload.sync(car("r").copy(pids = listOf(tyre("AVG").copy(enabled = false)))).none { it.first.startsWith("create.") })
        app.store.save(car("r").copy(pids = listOf(tyre("AVG").copy(name = "Avant gauche"))))
        assertEquals(setOf("k2176_pavd"), car("r").removed)
        assertEquals(app.store.config.value, Json.read(Json.write(app.store.config.value)))
        app.register()
        waitFor("retrait confirmé") { car("r").removed.isEmpty() }
        // distinct : une coupure locale de Windows peut faire répéter le même envoi
        assertTrue(received.distinct().single().let { "profileName=Renault" in it && "name.k2176_pavg=Avant+gauche" in it && "remove.k2176_pavd=1" in it })
        // Supprimé puis remis avant l'envoi : rien à retirer
        app.store.save(car("r").copy(pids = emptyList())); app.store.save(car("r").copy(pids = listOf(tyre("AVG"))))
        assertEquals(emptySet<String>(), car("r").removed)
    }

    @Test fun retraitGardeAvecUneAncienneIntegration() {
        val p = Pid.custom("a", "a", "222201", "A")
        app.store.update { it.copy(url = "http://127.0.0.1:${homeAssistant()}/api/webhook/0123456789abcdef#$KEY", vehicles = listOf(Vehicle("r", "Renault", pids = listOf(p)))) }
        app.store.save(app.store.config.value.vehicles[0].copy(pids = emptyList()))
        app.register()
        waitFor("réponse") { app.registrations.value["r"].orEmpty().startsWith("Mets à jour") }
        assertEquals(setOf("k222201_a"), app.store.config.value.vehicles[0].removed)
    }

    @Test fun optionsDuVehicule() {
        app.store.update { it.copy(vehicles = listOf(Vehicle("m", "Mercedes"), Vehicle("r", "Renault"))) }
        ui.onNodeWithText("Voitures").performClick(); ui.onNodeWithText("Mercedes").performClick()
        ui.onNodeWithText("Afficher les options").performScrollTo().performClick()
        ui.onNodeWithText("Carburant : Non indiqué").performScrollTo().performClick()
        ui.onNodeWithText("SP95").performClick()
        ui.onNodeWithText("Cylindrée").performScrollTo().performTextInput("2,3")
        ui.onNodeWithText("Capacité du réservoir").performScrollTo().performTextInput("53")
        shot("14_options")
        ui.onNodeWithText("Poids total").performScrollTo().performTextInput("9")
        ui.onNodeWithText("Entre 100 et 10000").assertExists()
        ui.onNodeWithText("Afficher les réglages avancés").performScrollTo().performClick()
        ui.onNodeWithText("Efficacité volumétrique").performScrollTo().performTextReplacement("120")
        ui.onNodeWithText("Commandes ELM327 avant connexion").performScrollTo().performTextInput("ATST64\\ATPP0CSV23")
        ui.onNodeWithText("Commande non acceptée : ATPP0CSV23").assertExists()
        shot("15_avance")
        assertEquals(Profile(), app.store.config.value.vehicles[0].profile)
        enregistrer()
        val (m, r) = app.store.config.value.vehicles
        assertEquals(Profile(fuel = Fuel.SP95, engineL = 2.3, tankL = 53.0, volumetric = 120.0), m.profile)
        assertFalse("PP" in m.elmSetup)
        assertEquals(Profile(), r.profile)
        app.store.update { c -> c.copy(vehicles = c.vehicles.map { it.copy(altHeader = true, elmSetup = "ATST64", profile = Profile("Break", 2.0, 1500.0, Fuel.DIESEL, 60.0, 25.0, 1.7, 5000.0, 0.1, 0.28, 90.0, 1.1, 0.9, 281.98, 100.0, 6.5, Fuel.E85, 0.8, 40.0, "Bresles")) }) }
        assertEquals(app.store.config.value, Json.read(Json.write(app.store.config.value)))
    }

    @Test fun choisirLesPidACopier() {
        fun p(n: String, code: String, h: String) = Pid.custom(n, n, code, "A", header = h)
        app.store.update { it.copy(vehicles = listOf(Vehicle("m", "Mercedes"), Vehicle("r", "Renault", pids = listOf(p("Pneu", "2176", "745"), p("Jauge", "222201", "743"), p("Compteur", "222006", "7E0"))))) }
        ui.onNodeWithText("Voitures").performClick()
        ui.onNodeWithText("Mercedes").performClick()
        ui.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Copier de Renault"))
        ui.onNodeWithText("Copier de Renault").performClick()
        ui.onNodeWithText("Ajouter (3)").assertIsDisplayed()
        shot("10_choix")
        ui.onNodeWithText("Pneu").performClick()
        ui.onNodeWithText("Calculateur 743 (1/1)").performClick()
        ui.onNodeWithText("Ajouter (1)").performClick()
        ui.onNodeWithText("OK").performClick(); enregistrer()
        val cars = app.store.config.value.vehicles
        assertEquals(listOf("Compteur"), cars[0].pids.map { it.name })
        assertEquals(3, cars[1].pids.size)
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

    @Test fun tuilesDesVoitures() {
        val sheet = Bitmap.createBitmap(900, 600, Bitmap.Config.ARGB_8888).also { it.eraseColor(-1) }; val pen = android.graphics.Paint().apply { isAntiAlias = true }
        Brand.entries.forEachIndexed { i, b ->
            val p = with(androidx.compose.ui.graphics.AndroidPath()) { addPath(io.github.marlboro62.obd2ha.ui.Logos.path(app, b)!!); this }
            Canvas(sheet).apply { translate(10f + i % 9 * 100, 5f + i / 9 * 100); scale(80 / 24f, 80 / 24f); drawPath((p as androidx.compose.ui.graphics.AndroidPath).internalPath, pen) }
            assertTrue("${b.id} dessiné", (0 until 80).any { sheet.getPixel(10 + i % 9 * 100 + it, 5 + i / 9 * 100 + it) != -1 || sheet.getPixel(50 + i % 9 * 100, 5 + i / 9 * 100 + it) != -1 })
        }
        File("build/captures").mkdirs(); File("build/captures/31_logos.png").outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 90, it) }
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.POST_NOTIFICATIONS)
        fun started() = generateSequence { shadowOf(app).nextStartedService }.count { it.component?.className == ObdService::class.java.name }
        app.store.update { it.copy(gps = false, selected = "", autoStart = false, vehicles = listOf(Vehicle("m", "Mercedes", address = "00:11:22:33:44:55"), Vehicle("r", "Renault", address = "00:11:22:33:44:56"), Vehicle("t", "Titine", address = "00:11:22:33:44:57"))) }
        ui.onNodeWithText("Automatique").assertIsSelected(); ui.onNodeWithText("Renault").assertIsNotSelected()
        assertEquals("rien avant l'appui", 0, started())
        ui.onNodeWithText("Renault").performClick(); ui.waitForIdle()
        assertEquals("r", app.store.config.value.selected); ui.onNodeWithText("Renault").assertIsSelected(); ui.onNodeWithText("Automatique").assertIsNotSelected()
        assertEquals("un appui démarre", 1, started())
        shot("28_tuiles")
        ui.onNodeWithText("Voitures").performClick(); shot("29_voitures")
        ui.onNodeWithText("Titine").performClick(); ui.onNodeWithText("Choisir le logo").performClick(); ui.waitForIdle()
        ui.onNode(hasScrollToNodeAction() and hasAnyAncestor(isDialog())).performScrollToNode(hasText("Audi")); ui.onNodeWithText("Audi").performClick()
        enregistrer()
        assertEquals("audi", app.store.config.value.vehicles[2].brand)
        assertEquals(app.store.config.value, Json.read(Json.write(app.store.config.value)))
        app.store.update { it.copy(theme = "sombre") }
        ui.onNodeWithText("Retour").performClick(); ui.onNodeWithText("Direct").performClick(); shot("30_tuiles_sombre")
        ui.onNodeWithText("Automatique").performClick(); ui.waitForIdle()
        assertEquals("", app.store.config.value.selected); assertEquals("Automatique démarre aussi", 1, started())
        // Une seule voiture : sa tuile démarre, sans changer le choix
        app.store.update { c -> c.copy(vehicles = c.vehicles.take(1)) }; ui.waitForIdle()
        ui.onNodeWithText("Automatique").assertDoesNotExist(); ui.onNodeWithText("Mercedes").performClick(); ui.waitForIdle()
        assertEquals(1, started()); assertEquals("", app.store.config.value.selected)
        // Quitter puis rouvrir : avec plusieurs voitures le choix est redemandé, avec une seule la lecture part
        val one = app.store.config.value.vehicles
        fun reopen(): Int { androidx.test.core.app.ActivityScenario.launch(MainActivity::class.java).use { ui.waitForIdle(); shadowOf(android.os.Looper.getMainLooper()).idle(); ui.waitForIdle() }; return started() }
        app.store.update { it.copy(autoStart = true, selected = "r", vehicles = one + Vehicle("r", "Renault", address = "00:11:22:33:44:56")) }; ui.waitForIdle()
        ui.onNodeWithText("Quelle voiture prends-tu ?").assertIsDisplayed(); shot("32_choix")
        assertEquals("pas de départ sur la voiture précédente", 0, reopen())
        app.store.update { it.copy(selected = "") }; assertEquals(0, reopen())
        app.store.update { it.copy(vehicles = one) }; assertEquals("une seule voiture démarre", 1, reopen())
        app.store.update { it.copy(autoStart = false) }; assertEquals(0, reopen())
        // Sans l'autorisation de position, l'explication passe d'abord
        app.store.update { it.copy(gps = true) }; ui.waitForIdle()
        ui.onNodeWithText("Mercedes").performClick(); ui.waitForIdle()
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

    @Test fun limitationEtExces() {
        val asked = java.util.concurrent.atomic.AtomicInteger()
        var limit = 50
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { x ->
            asked.incrementAndGet(); x.requestBody.readBytes()
            val b = """{"edges":[{"speed_limit":$limit,"names":["Avenue de la Gare"],"use":"road","road_class":"primary","end_node":{"admin_index":0}}],"matched_points":[{"type":"matched","edge_index":0,"distance_from_trace_point":2.0}],"admins":[{"country_code":"FR"}]}""".toByteArray()
            x.sendResponseHeaders(200, b.size.toLong()); x.responseBody.use { it.write(b) }
        }
        server.start(); val url = "http://127.0.0.1:${server.address.port}/"
        app.limits = LimitSource(url, url)
        app.store.update { it.copy(url = "", gps = true, autoStart = false, limits = null, vehicles = listOf(Vehicle("r", "Renault", LinkType.WIFI, "127.0.0.1:1"))) }
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        val service = service().create().startCommand(0, 1)
        val notifications = shadowOf(app.getSystemService(android.app.NotificationManager::class.java))
        var lat = 49.0; var kmh = 48f
        fun drive() { lat += 0.0003; ui.runOnUiThread { service.get().onLocationChanged(android.location.Location("gps").apply { latitude = lat; longitude = 2.2; accuracy = 5f; speed = kmh / 3.6f }) } }
        fun until(what: String, ok: () -> Boolean) = waitFor(what, 40_000) { drive(); Thread.sleep(150); ok() }
        fun picture(name: String) {
            ui.mainClock.autoAdvance = false
            repeat(5) { ui.mainClock.advanceTimeBy(300); shadowOf(android.os.Looper.getMainLooper()).idle() }
            val v = ui.activity.window.decorView; val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            ui.runOnUiThread { v.draw(Canvas(b)) }; File("build/captures/$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }
        }
        repeat(40) { drive(); shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(150) }
        assertEquals("rien ne part sans accord", 0, asked.get())
        picture("29_accord")
        ui.onNodeWithText("Afficher les limitations de vitesse ?").assertIsDisplayed()
        ui.onNodeWithText("Activer").performClick()
        assertEquals(true, app.store.config.value.limits)
        until("panneau") { Live.status.value.road?.limit == 50 }
        assertNull("48 km/h : rien à dire", Live.status.value.speeding)
        picture("30_limitation")
        ui.onNodeWithContentDescription("Limitation 50").assertIsDisplayed(); ui.onNodeWithText("Avenue de la Gare").assertIsDisplayed()
        kmh = 60.4f
        until("excès") { Live.status.value.speeding?.speed == 60 && notifications.getNotification(4) != null }
        picture("31_exces")
        ui.onNodeWithText("Excès de vitesse").assertIsDisplayed(); ui.onNodeWithText("60 km/h").assertIsDisplayed(); ui.onNodeWithText("Amende de 135 € et 1 point").assertIsDisplayed()
        ui.onNodeWithText("Voitures").performClick(); picture("32_exces_ailleurs"); ui.onNodeWithText("Excès de vitesse").assertIsDisplayed()
        kmh = 45f
        until("ralenti") { Live.status.value.speeding == null && notifications.getNotification(4) == null }
        limit = 30
        until("zone 30") { Live.status.value.speeding?.limit == 30 }
        app.store.update { it.copy(limits = false) }
        until("désactivé") { Live.status.value.road == null && Live.status.value.speeding == null }
        assertEquals(false, Json.read(Json.write(app.store.config.value)).limits); assertNull(Json.read(Json.write(app.store.config.value.copy(limits = null))).limits)
        service.destroy(); server.stop(0)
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

    @Test fun trajetSurLaCarte() {
        val asked = CopyOnWriteArrayList<String>()
        val port = serve { c ->
            asked += c.getInputStream().bufferedReader().let { r -> generateSequence { r.readLine() }.takeWhile { it.isNotEmpty() }.toList() }.first()
            val b = java.io.ByteArrayOutputStream().also { o -> Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFFDDE8D5.toInt()) }.compress(Bitmap.CompressFormat.PNG, 90, o) }.toByteArray()
            c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: image/png\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray() + b); c.shutdownOutput(); while (c.getInputStream().read() >= 0) Unit
        }
        app.tiles.url = "http://127.0.0.1:$port/"
        app.store.trips.mkdirs()
        File(app.store.trips, "Laguna_2026-12-24_180000.csv").writeText("Heure,Latitude,Longitude,Vitesse (km/h),Température du liquide (°C)\r\n" + (0..600).joinToString("\r\n") { i ->
            val a = i / 100.0; "2026-12-24 18:%02d:%02d,%.5f,%.5f,%.1f,%.1f".format(java.util.Locale.US, i / 60, i % 60, 49.40 + a * 0.004, 2.20 + Math.sin(a) * 0.012, 50 + 45 * Math.sin(a * 2), minOf(90.0, 20 + i / 4.0)) } + "\r\n")
        ui.onNodeWithText("Réglages").performClick(); ui.onNodeWithText("Trajets").performScrollTo().performClick()
        shot("39_trajets")
        ui.onNodeWithText("Voir").performScrollTo().performClick()
        fun shown(t: String) = ui.onAllNodesWithText(t, substring = true).fetchSemanticsNodes().isNotEmpty()
        waitFor("trajet lu") { shown("10 min") }
        assertTrue("rien n'est demandé sans accord", asked.isEmpty())
        popup("40_trajet_sans_fond")
        ui.onNodeWithText("Afficher le fond de carte").performScrollTo().performClick()
        waitFor("fond de carte") { shown("© IGN") }; Thread.sleep(1500); ui.waitForIdle()
        assertTrue(app.store.config.value.map); assertTrue(asked.all { "PLANIGNV2" in it })
        popup("41_trajet")
        ui.onNodeWithText("Vitesse").performScrollTo().performClick(); ui.onNodeWithText("Température du liquide").performClick(); ui.waitForIdle()
        assertTrue(shown("maximum 90 °C")); popup("42_courbe")
    }

    private fun popup(name: String) {
        ui.waitForIdle()
        val v = org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); ui.runOnUiThread { v.draw(Canvas(b)) }
        File("build/captures").mkdirs(); File("build/captures/$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    /** Vidéos, réglages d'envoi et barre de Direct ; la caméra elle-même se teste sur un appareil. */
    @Test fun dashcamEtEnvoi() {
        val got = CopyOnWriteArrayList<String>(); val stored = java.util.concurrent.atomic.AtomicInteger()
        val port = serve { c ->
            val s = c.getInputStream(); val head = StringBuilder(); while (!head.endsWith("\r\n\r\n")) head.append(s.read().toChar())
            val n = Regex("(?i)content-length: (\\d+)").find(head)?.groupValues?.get(1)?.toInt() ?: 0; if (head.startsWith("PUT")) stored.set(n); var left = n; while (left > 0) left -= s.read(ByteArray(left)).coerceAtLeast(1)
            got += head.lines().first(); c.getOutputStream().write("HTTP/1.1 ${if (head.startsWith("HEAD")) "200 OK\r\nContent-Length: ${stored.get()}" else "201 Created\r\nContent-Length: 0"}\r\nConnection: close\r\n\r\n".toByteArray()); c.shutdownOutput(); while (s.read() >= 0) Unit
        }
        app.store.update { it.copy(cloud = Cloud(CloudKind.WEBDAV, "http://127.0.0.1:$port/video", "moi", "secret", keptOnly = true)) }
        val steps = CopyOnWriteArrayList<io.github.marlboro62.obd2ha.service.UploadState>()
        val a = app.clips.finish(app.clips.begin("Laguna", 1_766_000_000_000).apply { writeBytes(ByteArray(3_000_000)) }, false)!!
        app.clips.finish(app.clips.begin("Laguna", 1_766_000_200_000).apply { writeBytes(ByteArray(2_000_000)) }, true)
        fun send(): io.github.marlboro62.obd2ha.service.Uploads.End { var r: io.github.marlboro62.obd2ha.service.Uploads.End? = null; thread { r = io.github.marlboro62.obd2ha.service.Uploads.run(app, { false }) { steps += it } }.join(); return r!! }
        // Une connexion locale coupée par Windows se rattrape à l'essai suivant, comme en vrai
        waitFor("envoi", 150_000) { send() == io.github.marlboro62.obd2ha.service.Uploads.End.DONE }
        assertEquals(listOf(false, true), app.clips.list().map { it.sent }); assertTrue(app.clips.list().last().kept); assertTrue(got.none { a.name in it } && got.any { "_gardee.mp4" in it && it.startsWith("PUT /video/OBD2HA/") })
        // De 0 à 100 %, sans reculer, et 100 % seulement à la fin
        assertEquals(1, io.github.marlboro62.obd2ha.service.Uploads.skipped(app))
        steps.drop(steps.indexOfLast { it.busy && it.percent == 0 }).let { s -> assertEquals(0, s.first().percent); assertEquals(s.map { it.percent }.sorted(), s.map { it.percent }); assertTrue(s.dropLast(1).all { it.busy && it.percent < 100 && it.total == 1 }); assertEquals(100, s.last().percent); assertEquals("1 vidéo envoyée", s.last().message) }
        app.store.update { it.copy(cloud = it.cloud.copy(keptOnly = false, delete = true)) }
        io.github.marlboro62.obd2ha.service.UploadJob.plan(app)
        val jobs = app.getSystemService(android.app.job.JobScheduler::class.java)
        assertEquals(1, jobs.allPendingJobs.size); assertTrue(jobs.allPendingJobs.single().isRequireBatteryNotLow)
        app.store.update { it.copy(cloud = it.cloud.copy(auto = false)) }; io.github.marlboro62.obd2ha.service.UploadJob.plan(app); assertEquals(0, jobs.allPendingJobs.size)

        ui.onNodeWithText("Réglages").performClick(); ui.onNodeWithText("Dashcam").performScrollTo().performClick()
        ui.onNodeWithText("2 vidéos, 5 Mo").performScrollTo(); shot("46_videos")
        Live.uploads.value = io.github.marlboro62.obd2ha.service.UploadState(true, a.name, 42, 1, 2)
        ui.onNodeWithText("Envoi de la vidéo 1 sur 2").performScrollTo(); ui.onNodeWithText("42 %").assertIsDisplayed(); shot("51_progression")
        ui.onNodeWithText("Direct").performClick(); ui.onNodeWithText("42 %").performScrollTo().assertIsDisplayed(); shot("52_progression_direct"); ui.onNodeWithText("Réglages").performClick()
        ui.onNodeWithText("Ne plus protéger").performScrollTo().performClick(); waitFor("protection levée") { app.clips.list().none { it.kept } }
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        ui.onNodeWithText("Filmer la route").performScrollTo().performClick(); ui.waitForIdle(); shot("47_dashcam")
        ui.onNodeWithText("Conducteur (facultatif)").performScrollTo().performTextInput("Camille"); ui.waitForIdle(); ui.onNodeWithText("« Mercedes Camille »", substring = true).performScrollTo(); shot("55_conducteur")
        ui.onNodeWithText("Retour").performClick(); ui.onNodeWithText("Envoi des vidéos").performScrollTo().performClick(); shot("48_envoi")
        app.store.update { it.copy(cloud = it.cloud.copy(keptOnly = true)) }; app.draft.discard(); Live.uploads.value = io.github.marlboro62.obd2ha.service.UploadState(percent = 100, message = "2 vidéos envoyées"); ui.waitForIdle()
        waitFor("raison affichée") { ui.waitForIdle(); ui.onAllNodesWithText("non protégée", substring = true).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("100 %").performScrollTo().assertIsDisplayed(); shot("53_envoi_fini"); Live.uploads.value = io.github.marlboro62.obd2ha.service.UploadState()
        waitFor("bouton renvoyer") { ui.waitForIdle(); ui.onAllNodesWithText("Tout renvoyer").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Tout renvoyer").performScrollTo(); shot("54_renvoyer"); ui.onNodeWithText("Tout renvoyer").performClick(); ui.onNodeWithText("Renvoyer").performClick()
        waitFor("tout à renvoyer") { ui.waitForIdle(); app.clips.list().none { it.sent } }
        ui.onNodeWithText("Google Drive").performClick(); ui.waitForIdle(); shot("49_drive"); ui.onNodeWithText("Amazon S3 et compatibles").performClick(); ui.waitForIdle(); shot("50_s3")
        ui.onNodeWithText("2 · Aucune").performScrollTo().performClick(); ui.waitForIdle(); ui.onNodeWithText("Clé USB du téléphone").performScrollTo().performClick(); ui.waitForIdle()
        ui.onNodeWithText("2 · USB").performScrollTo().assertIsDisplayed(); shot("57_destinations"); ui.onNodeWithText("Choisir le dossier").performScrollTo(); shot("58_usb"); ui.onNodeWithText("Pour toutes les destinations").performScrollTo(); shot("59_toutes")
        app.draft.discard()
    }

    /** Changer d'hébergeur sans voiture en marche se voit tout de suite dans Home Assistant. */
    @Test fun hebergeurAnnonce() {
        val got = CopyOnWriteArrayList<Map<String, String>>(); var code = 200
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { x ->
            val form = String(x.requestBody.readBytes()).split('&').filter { '=' in it }.associate { p -> p.split('=', limit = 2).map { java.net.URLDecoder.decode(it, "UTF-8") }.let { it[0] to it[1] } }
            if ("cam" in form) got += form
            val b = "OBD2HA existing:${form["profileName"]}".toByteArray(); x.sendResponseHeaders(code, b.size.toLong()); x.responseBody.use { it.write(b) }
        }
        server.start()
        try {
            val v = Vehicle("m", "Mercedes", LinkType.WIFI, "127.0.0.1:1", haName = "Mercedes")
            app.store.update { it.copy(url = "http://127.0.0.1:${server.address.port}/api/webhook/essai1234#${"k".repeat(40)}", cam = true, camTold = "", vehicles = listOf(v.copy(synced = io.github.marlboro62.obd2ha.core.Payload.signature(v)), Vehicle("x", "Jamais vue", LinkType.WIFI, "127.0.0.1:1")), cloud = Cloud(CloudKind.DRIVE)) }
            fun save(change: (io.github.marlboro62.obd2ha.data.Config) -> io.github.marlboro62.obd2ha.data.Config) { app.draft.update(change); app.draft.commit() }
            // Rien de réglé sur ce téléphone : il n'efface pas ce que l'autre a annoncé
            save { it.copy(cam = false, cloud = Cloud()) }; Thread.sleep(1_500); assertEquals(0, got.size)
            save { it.copy(cam = true, cloud = Cloud(CloudKind.WEBDAV, "https://nas.exemple.fr/webdav", "moi", "SECRET")) }
            waitFor("annonce") { app.store.config.value.camTold.endsWith("webdav") }
            val said = got.filter { it["profileName"] == "Mercedes" }.also { assertEquals(1, it.size) }.single()
            assertEquals(listOf("webdav", "1", "1", "0", "Lecture arrêtée"), listOf("host", "backup", "cam_on", "cam", "cam_info").map { said[it] })
            assertTrue(got.none { m -> m.values.any { "exemple" in it || "SECRET" in it } })
            // Rien de nouveau : rien ne part. Un échec sera retenté au prochain enregistrement.
            save { it.copy(driver = "Camille") }; Thread.sleep(1_500); assertEquals(1, got.count { it["profileName"] == "Mercedes" })
            code = 500; save { it.copy(cam = false) }; waitFor("essai raté") { got.count { it["profileName"] == "Mercedes" } == 2 }; Thread.sleep(300); assertTrue(app.store.config.value.camTold.startsWith("true"))
            code = 200; save { it.copy(driver = "Louise") }; waitFor("rattrapage") { app.store.config.value.camTold.startsWith("false") }
        } finally { server.stop(0) }
    }

    @Test fun conducteurEnHaut() {
        for ((w, h) in listOf(960 to 540, 540 to 960)) for (name in listOf("Camille", "")) {
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); val c = Canvas(b); c.drawColor(0xFF4A7A9C.toInt())
            io.github.marlboro62.obd2ha.service.Label().draw(c, w.toFloat(), h.toFloat(), name, "25/12/2026 17:01:49   0 km/h   744 tr/min   Mercedes")
            fun white(y: IntRange) = y.sumOf { j -> (0 until w).count { b.getPixel(it, j) == -1 } }
            assertEquals(name.isNotEmpty(), white(0 until h / 10) > 0); assertTrue(white(h * 9 / 10 until h) > 0); assertEquals("bords libres", 0, (0 until h).count { b.getPixel(w - 1, it) == -1 })
            if (name.isNotEmpty()) File("build/captures/56_image_$w.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }
        }
    }

    @Test fun batterieDuTelephone() {
        fun set(level: Int, plugged: Int) { @Suppress("DEPRECATION") app.sendStickyBroadcast(android.content.Intent(android.content.Intent.ACTION_BATTERY_CHANGED).putExtra("level", level).putExtra("scale", 200).putExtra("plugged", plugged)) }
        set(30, 0); assertEquals(15 to false, io.github.marlboro62.obd2ha.service.battery(app))
        set(100, 1); assertEquals(50 to true, io.github.marlboro62.obd2ha.service.battery(app))
    }

    @Test fun teteHauteEtNuit() {
        app.store.update { it.copy(gps = false, theme = "clair", look = "sobre", nightLook = "nuit", autoStart = false, vehicles = listOf(Vehicle("d", "Démo", LinkType.DEMO)), selected = "d") }
        val service = service().create().startCommand(0, 1)
        waitFor("démo lue") { Live.status.value.car.light == Light.OK }; Thread.sleep(3000)
        ui.mainClock.autoAdvance = false
        fun turn() = repeat(6) { ui.mainClock.advanceTimeBy(100); shadowOf(android.os.Looper.getMainLooper()).idle() }
        turn(); ui.onNodeWithText("Tête haute").performClick(); turn()
        ui.onNodeWithText("tr/min", substring = true).assertExists(); ui.onNodeWithText("Direct").assertDoesNotExist()
        shot("43_tete_haute")
        ui.onNodeWithText("Retourner").performClick(); turn(); shot("44_tete_haute_droite")
        ui.onNodeWithText("Fermer").performClick(); turn(); ui.onNodeWithText("Direct").assertExists()
        ui.onNodeWithText("Réglages").performClick(); turn()
        ui.mainClock.autoAdvance = true; ui.onNodeWithText("Chronos").performScrollTo().performClick(); ui.mainClock.autoAdvance = false; turn()
        ui.onNodeWithText("0 à 100 km/h").assertExists(); shot("45_chronos")
        service.destroy()
    }

    @Test fun themesPendantLaDemo() {
        app.store.update { it.copy(gps = false, theme = "clair", accent = 0, look = "couleurs", autoStart = false, vehicles = listOf(Vehicle("d", "Démo", LinkType.DEMO)), selected = "d") }
        val service = service().create().startCommand(0, 1)
        waitFor("démo lue") { Live.status.value.car.light == Light.OK }
        ui.mainClock.autoAdvance = false
        fun turn() = repeat(6) { ui.mainClock.advanceTimeBy(200); shadowOf(android.os.Looper.getMainLooper()).idle() }
        fun picture(name: String): Bitmap { turn(); val v = ui.activity.window.decorView; val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); ui.runOnUiThread { v.draw(Canvas(b)) }; File("build/captures/$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }; return b }
        fun choose(label: String) { // le défilement a besoin que l'horloge avance
            ui.mainClock.autoAdvance = true; ui.onAllNodesWithText(label).onFirst().performScrollTo().performClick(); ui.mainClock.autoAdvance = false; turn()
        }
        Thread.sleep(4000)
        val seen = mutableListOf(picture("33_couleurs"))
        ui.onNodeWithText("Réglages").performClick(); turn(); ui.onNodeWithText("Thème").performClick(); picture("34_choix")
        for ((l, id) in listOf("Cockpit de nuit" to "nuit", "Cadrans à aiguilles" to "cadrans", "Sport" to "sport", "Sobre" to "sobre")) {
            if (seen.size > 1) { ui.onNodeWithText("Réglages").performClick(); turn() }
            choose(l); assertEquals(id, app.store.config.value.look)
            ui.onNodeWithText("Enregistrer").assertDoesNotExist()
            ui.onNodeWithText("Direct").performClick(); val now = picture("35_$id")
            if (id == "cadrans") { ui.onNodeWithText("Démo").assertExists(); ui.onNode(hasContentDescription("Vitesse", substring = true) and hasClickAction()).performClick(); turn(); ui.onNodeWithText("Fermer").performClick(); turn() }
            if (id != "sport") { repeat(2) { ui.onNode(hasScrollAction()).performTouchInput { swipeUp(durationMillis = 300) }; turn() }; picture("35_${id}_bas") }
            assertTrue("$l se voit dans Direct", seen.none { it.sameAs(now) }); seen += now
        }
        ui.onNodeWithText("Réglages").performClick(); turn(); choose("Orange"); choose("Sombre"); choose("Cockpit de nuit"); ui.onNodeWithText("Sombre").assertDoesNotExist(); choose("Sport"); ui.onNodeWithText("Direct").performClick(); picture("36_sport")
        // Les compteurs sont enregistrés pendant la lecture : le thème reste
        app.store.update { c -> c.copy(vehicles = c.vehicles.map { it.copy(profile = it.profile.copy(totalKm = 3.0)) }) }
        val kept = Json.read(Json.write(app.store.config.value)); assertEquals(Triple("sombre", 2, "sport"), Triple(kept.theme, kept.accent, kept.look))
        assertEquals(app.store.config.value, app.draft.config.value)
        service.destroy()
    }

    @Test fun positionJamaisAuHasard() {
        val url = "http://127.0.0.1:${homeAssistant()}/api/webhook/0123456789abcdef#$KEY"
        app.store.update { it.copy(url = url, gps = true, selected = "", vehicles = listOf(Vehicle("r", "Renault"), Vehicle("m", "Mercedes"))) }
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        val service = service().create().startCommand(0, 1)
        fun here() = ui.runOnUiThread { service.get().onLocationChanged(android.location.Location("gps").apply { latitude = 49.4; longitude = 2.2; accuracy = 5f }) }
        here(); Thread.sleep(2500)
        assertFalse(received.any { "kff1006" in it })
        app.store.update { it.copy(selected = "m") }
        waitFor("voiture choisie") { received.any { "kff1006" in it } }
        assertTrue(received.filter { "kff1006" in it }.all { "profileName=Mercedes" in it })
        service.destroy()
    }

    @Test fun adaptateurAbsentPuisPresent() {
        val port = adapter()
        app.store.update { it.copy(gps = false, vehicles = listOf(Vehicle("a", "A", LinkType.WIFI, "127.0.0.1:1"), Vehicle("b", "B", LinkType.WIFI, "127.0.0.1:$port")), selected = "") }
        val service = service().create().startCommand(0, 1)
        waitFor("passe à la voiture suivante") { Live.status.value.vehicle == "B" && Live.status.value.car.light == Light.OK }
        assertEquals("6", app.store.config.value.vehicles[1].lastProtocol)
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
        ui.onNodeWithText("Listes fournies").performScrollTo().performClick()
        shot("4_listes")
        ui.onAllNodes(hasClickAction() and hasText("enault", substring = true, ignoreCase = true)).onLast().performClick()
        ui.waitForIdle()
        assertTrue("rien n'est ajouté sans choix", app.store.config.value.vehicles.single().pids.isEmpty())
        ui.onNode(hasClickAction() and hasText("Ajouter (", substring = true)).performClick()
        ui.waitForIdle()
        assertTrue(app.draft.config.value.vehicles.single().pids.let { p -> p.isNotEmpty() && p.all { it.limited && it.hasLimits } })
        shot("5_import")
        ui.onNodeWithText("OK").performClick()
        shot("3_voiture")
        enregistrer()
        ui.onNodeWithText("Réglages").performClick()
        shot("11_menu")
        for (p in io.github.marlboro62.obd2ha.ui.Page.entries) {
            ui.onNodeWithText(p.title).performScrollTo().performClick()
            shot("12_" + p.name.lowercase())
            ui.onNodeWithText("Retour").performClick()
        }
        ui.onNodeWithText("Thème").performClick(); ui.onNodeWithText("Sombre").performClick(); ui.onNodeWithText("Orange").performClick(); ui.waitForIdle()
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
    private fun dialogue(bouton: String, vararg attendus: String) {
        app.store.update { it.copy(vehicles = listOf(Vehicle("r", "Renault"))) }
        ui.onNodeWithText("Voitures").performClick(); ui.onNodeWithText("Renault").performClick()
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

    /** Mauvais appareil choisi : il se retire, et la voiture garde ses PID et ses réglages. */
    @Test fun adaptateurRetire() {
        val v = Vehicle("r", "Renault", LinkType.BLE, "02:00:00:00:00:01", adapterName = "Imprimante", lastProtocol = "6", pids = listOf(io.github.marlboro62.obd2ha.core.Pid("k2101", "Huile", "Huile", "2101", "A")))
        app.store.update { it.copy(vehicles = listOf(v)) }
        ui.onNodeWithText("Voitures").performClick(); ui.onNodeWithText("Renault").performClick()
        ui.onNodeWithText("Retirer l'adaptateur").performScrollTo(); shot("60_retirer_adaptateur"); ui.onNodeWithText("Retirer l'adaptateur").performClick()
        ui.onNodeWithText("Rechercher l'adaptateur").performScrollTo().assertIsDisplayed()
        assertEquals("Imprimante", app.store.config.value.vehicles.single().adapterName) // rien avant Enregistrer
        ui.onNodeWithText("Enregistrer").performClick(); waitFor("adaptateur retiré") { !app.store.config.value.vehicles.single().ready }
        assertEquals(v.copy(link = LinkType.CLASSIC, address = "", adapterName = "", lastProtocol = "").pids, app.store.config.value.vehicles.single().pids)
        // L'adaptateur OBD2 passe devant les autres appareils, même avec un premier caractère illisible
        assertEquals(listOf(true, true, true, false, false, false), listOf("OBDII", "\u0001BDII", "Vgate iCar", "Imprimante BT", "Casque 6", "Kit main libre").map { io.github.marlboro62.obd2ha.core.obdName(it) })
    }

    /** Renault choisie : l'adaptateur qui manque à Mercedes n'est pas le sujet. */
    @Test fun messageDeLaVoitureChoisie() {
        app.store.update { it.copy(url = "https://ha.exemple.fr/api/webhook/essai1234#" + "k".repeat(40), gps = true, selected = "r", vehicles = listOf(Vehicle("r", "Renault", LinkType.CLASSIC, "02:00:00:00:00:01"), Vehicle("m", "Mercedes"))) }
        fun shown(car: String) = ui.onAllNodesWithText("$car n'a pas encore d'adaptateur", substring = true).fetchSemanticsNodes().size
        ui.waitForIdle(); assertEquals(0, shown("Mercedes")); shot("61_voiture_choisie")
        app.store.update { it.copy(selected = "m") }; ui.waitForIdle(); assertEquals(1, shown("Mercedes"))
        app.store.update { it.copy(selected = "") }; ui.waitForIdle(); assertEquals(1, shown("Mercedes"))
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

    @Test fun ajoutPid() = dialogue("Ajouter un PID", "Nom court", "Ignorer les valeurs hors limites", "Calculateur (7E0 = moteur)", "Enregistrer")
    @Test fun mesuresStandard() = dialogue("Choisir les mesures", "Régime moteur", "Fermer")
}
