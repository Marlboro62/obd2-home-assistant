package io.github.marlboro62.obd2ha

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.marlboro62.obd2ha.core.*
import io.github.marlboro62.obd2ha.data.Backup
import io.github.marlboro62.obd2ha.data.Json
import io.github.marlboro62.obd2ha.service.Stage
import io.github.marlboro62.obd2ha.ui.EmergencyActivity
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "fr-w400dp-h860dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CrashTest {
    @get:Rule val ui = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private val app get() = ApplicationProvider.getApplicationContext<App>()
    private var server: ServerSocket? = null
    private val received = CopyOnWriteArrayList<Map<String, String>>()
    @Volatile private var answer = "crash+told"

    @After fun end() { app.emergency.fine(); app.emergency.close(); runCatching { server?.close() } }

    /** Rejoue un trajet, mesure par mesure : secousses toutes les 10 ms, vitesses chaque seconde. */
    private class Drive(private val car: Boolean = true, private val gps: Boolean = true) {
        val watch = CrashWatch(); var now = 1_000_000L; val found = mutableListOf<Impact>()
        fun go(seconds: Double, from: Double, to: Double = from, shake: Double = 0.1, car: Boolean = this.car, gps: Boolean = this.gps) = apply {
            val steps = (seconds * 100).toInt()
            for (i in 0 until steps) {
                now += 10
                val v = from + (to - from) * i / steps
                watch.shake(0.0, 0.0, 9.81 * (1 + if (i % 2 == 0) shake else -shake), now)
                if (i % 50 == 0 && car) watch.speed(true, now, v)
                if (i % 100 == 0 && gps) watch.speed(false, now, v)
                if (i % 20 == 0) watch.step(now)?.let { found += it }
            }
        }
        /** Choc bref : force en g, pendant [ms]. */
        fun hit(g: Double, ms: Int = 80) = apply { repeat(ms / 10) { now += 10; watch.shake(0.0, 9.81 * g, 9.81, now) } }
    }

    @Test fun vraisAccidents() {
        // Contre un obstacle à 80 km/h
        val a = Drive().go(20.0, 80.0).hit(12.0).go(0.3, 40.0, 0.0).go(30.0, 0.0, shake = 0.01)
        assertEquals(1, a.found.size); assertEquals(80.0, a.found[0].speed, 1.0); assertTrue(a.found[0].g > 9)
        // Adaptateur arraché : le GPS seul, avec son retard d'une à deux secondes
        val b = Drive().go(20.0, 60.0).hit(9.0).go(2.0, 60.0, 0.0, car = false).go(20.0, 0.0, shake = 0.01, car = false)
        assertEquals(1, b.found.size)
        // Sans adaptateur du tout
        assertEquals(1, Drive(car = false).go(20.0, 50.0).hit(8.0).go(1.0, 30.0, 0.0).go(20.0, 0.0, shake = 0.01).found.size)
        // Ni adaptateur ni GPS après le choc, téléphone immobile
        assertEquals(1, Drive().go(20.0, 90.0).hit(15.0).go(25.0, 0.0, shake = 0.01, car = false, gps = false).found.size)
        // Deux chocs de suite : une seule alerte, avec la vitesse d'avant le premier
        val c = Drive().go(20.0, 90.0).hit(10.0).go(1.5, 60.0, 30.0).hit(14.0).go(0.5, 20.0, 0.0).go(40.0, 0.0, shake = 0.01)
        assertEquals(1, c.found.size); assertEquals(90.0, c.found[0].speed, 1.0); assertTrue(c.found[0].g > 12)
    }

    @Test fun rienDeGrave() {
        fun none(what: String, d: Drive) = assertEquals(what, emptyList<Impact>(), d.found)
        none("route", Drive().go(60.0, 90.0, shake = 0.3))
        none("nid-de-poule", Drive().go(10.0, 50.0).hit(6.0, 30).go(30.0, 50.0))
        none("téléphone qui tombe en roulant", Drive().go(10.0, 90.0).hit(15.0, 20).go(40.0, 90.0))
        none("téléphone qui tombe dans un tunnel, sans adaptateur", Drive(car = false).go(10.0, 90.0).hit(15.0, 20).go(40.0, 90.0, shake = 0.15, gps = false))
        none("freinage d'urgence", Drive().go(10.0, 90.0).go(3.0, 90.0, 0.0, shake = 1.2).go(30.0, 0.0, shake = 0.01))
        none("téléphone qui tombe à l'arrêt", Drive().go(10.0, 50.0).go(5.0, 50.0, 0.0).go(10.0, 0.0).hit(20.0, 20).go(30.0, 0.0, shake = 0.01))
        none("portière claquée", Drive().go(60.0, 0.0, shake = 0.01).hit(5.0).go(30.0, 0.0, shake = 0.01))
        none("manœuvre", Drive().go(20.0, 10.0).hit(6.0).go(30.0, 0.0, shake = 0.01))
        none("choc puis la voiture repart", Drive().go(10.0, 60.0).hit(7.0).go(3.0, 40.0, 0.0).go(5.0, 0.0, 40.0).go(30.0, 40.0))
    }

    private fun home() {
        val s = ServerSocket(0).also { server = it }
        thread(isDaemon = true) { runCatching { while (true) s.accept().use { c ->
            val r = c.getInputStream().bufferedReader(); val head = generateSequence { r.readLine() }.takeWhile { it.isNotEmpty() }.toList()
            val n = head.first { it.startsWith("Content-Length", true) }.substringAfter(':').trim().toInt(); val body = String(CharArray(n) { r.read().toChar() })
            val form = body.split('&').associate { java.net.URLDecoder.decode(it.substringBefore('='), "UTF-8") to java.net.URLDecoder.decode(it.substringAfter('='), "UTF-8") }
            // Réponse perdue : l'appli renvoie la même alerte, et Home Assistant la reconnaît à son identifiant (crash.py)
            if ("crash_id" !in form || form !in received) received += form
            val text = "OBD2HA $answer:Renault"
            c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${text.length}\r\nConnection: close\r\n\r\n$text".toByteArray())
            c.shutdownOutput(); while (c.getInputStream().read() >= 0) Unit
        } } }
        app.store.update { it.copy(url = "http://127.0.0.1:${s.localPort}/api/webhook/0123456789abcdef#$KEY", sosName = "Camille", sosNumber = "0600000000") }
    }

    private fun waitFor(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!ok()) { if (System.currentTimeMillis() > end) fail("$what — ${app.emergency.state.value} $received"); shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(30) }
    }

    private fun crash(test: Boolean = false, id: String = "0123456789ab") = Crash(id, "Renault", false, test, 1_800_000_000_000, 78.4, 9.5, 48.85, 2.35)
    private val stage get() = app.emergency.state.value?.stage

    @Test fun jeVaisBienAvantLaFin() {
        home(); val id = "abcdef012345"; app.emergency.raise(crash(id = id)); assertEquals(Stage.COUNT, stage)
        app.emergency.close(); assertEquals("un vrai accident ne se ferme pas d'un geste", Stage.COUNT, stage)
        app.emergency.fine(); assertNull(stage); Thread.sleep(300)
        // Le numéro distingue cet accident d'un message en retard d'un autre essai
        assertTrue("$received", received.none { it["crash_id"] == id })
    }

    @Test fun sansReponse() {
        home(); app.emergency.countdown = 300
        app.emergency.raise(crash()); app.emergency.raise(crash(test = true, id = "ffffffffffff"))
        assertFalse("un essai ne remplace pas un vrai accident", app.emergency.state.value!!.crash.test)
        waitFor("prévenus") { stage == Stage.TOLD }
        val r = received.single()
        assertEquals("alert", r["crash"]); assertEquals("0123456789ab", r["crash_id"]); assertEquals("78.4", r["crash_speed"]); assertEquals("48.85", r["crash_lat"]); assertEquals("1800000000", r["crash_at"])
        assertFalse("crash_test" in r); assertFalse("ni nom ni numéro du contact", r.values.any { "Camille" in it || "0600" in it })
        assertEquals(true, app.alertReady.value)
        app.emergency.fine()
        waitFor("rassurés") { received.size == 2 && "savent que tu vas bien" in app.emergency.state.value!!.note }
        assertEquals("fine", received[1]["crash"]); assertEquals("1", received[1]["crash_sent"])
        app.emergency.close(); assertNull(stage)
    }

    @Test fun personneAPrevenir() {
        home(); app.emergency.countdown = 100; answer = "crash"
        app.emergency.raise(crash(test = true)); waitFor("personne") { stage == Stage.ALONE }
        assertEquals("1", received.single()["crash_test"]); assertTrue("personne à prévenir" in app.emergency.state.value!!.note); assertEquals(false, app.alertReady.value)
        app.emergency.close(); answer = "existing"
        app.emergency.raise(crash(test = true, id = "aaaaaaaaaaaa")); waitFor("ancienne intégration") { stage == Stage.ALONE && "Mets à jour" in app.emergency.state.value!!.note }
        app.emergency.close(); app.store.update { it.copy(url = "") }
        app.emergency.raise(crash(id = "bbbbbbbbbbbb")); waitFor("pas relié") { stage == Stage.ALONE && "pas relié" in app.emergency.state.value!!.note }
    }

    @Test fun ecran() {
        home()
        androidx.test.core.app.ActivityScenario.launch<EmergencyActivity>(Intent(app, EmergencyActivity::class.java)).close()
        app.emergency.raise(crash())
        val s = androidx.test.core.app.ActivityScenario.launch<EmergencyActivity>(Intent(app, EmergencyActivity::class.java))
        lateinit var a: EmergencyActivity; s.onActivity { a = it }
        fun shot(name: String) { ui.waitForIdle(); val v = a.window.decorView; val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); ui.runOnUiThread { v.draw(Canvas(b)) }; File("build/captures").mkdirs(); File("build/captures/$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) } }
        fun started() = generateSequence { shadowOf(app).nextStartedActivity }.filter { it.action != null }.toList()
        ui.onNodeWithText("Appeler Camille").assertExists(); ui.onNodeWithText("Je vais bien").assertExists(); ui.onNodeWithText("ESSAI, aucun accident").assertDoesNotExist()
        shot("sos_1_alerte"); started()
        ui.onNodeWithText("tes proches seront prévenus", substring = true).assertExists()
        app.alertReady.value = false; ui.waitForIdle(); ui.onNodeWithText("appelle toi-même", substring = true).assertExists(); app.alertReady.value = null
        ui.onNodeWithText("SOS", substring = true).performClick(); ui.waitForIdle()
        started().single().let { assertEquals(Intent.ACTION_DIAL, it.action); assertEquals("tel:112", it.dataString) }
        ui.onNodeWithText("Appeler Camille").performClick(); ui.waitForIdle()
        started().single().let { assertEquals("sans autorisation, le numéro est seulement composé", Intent.ACTION_DIAL, it.action); assertEquals("tel:0600000000", it.dataString) }
        shadowOf(app).grantPermissions(android.Manifest.permission.CALL_PHONE)
        ui.onNodeWithText("Appeler Camille").performClick(); ui.waitForIdle()
        assertEquals(Intent.ACTION_CALL, started().single().action)
        ui.onNodeWithText("Je vais bien").performClick(); ui.waitForIdle(); assertNull(stage)
        s.close()
        // Pendant un essai, rien n'appelle : ni le 112, ni le contact
        app.emergency.raise(crash(test = true, id = "cccccccccccc"))
        val t = androidx.test.core.app.ActivityScenario.launch<EmergencyActivity>(Intent(app, EmergencyActivity::class.java)); t.onActivity { a = it }
        started()
        ui.onNodeWithText("ESSAI, aucun accident").assertExists()
        ui.onNodeWithText("SOS", substring = true).performClick(); ui.waitForIdle()
        assertTrue(started().isEmpty()); ui.onNodeWithText("Dans un vrai cas", substring = true).assertExists(); shot("sos_2_essai")
        ui.onNodeWithText("Appeler Camille").performClick(); ui.waitForIdle(); assertEquals(Intent.ACTION_DIAL, started().single().action)
    }

    /** Du capteur à l'alerte, avec le vrai service et le GPS seul. */
    @Test fun parLeService() {
        app.store.update { it.copy(gps = false, vehicles = listOf(Vehicle("r", "Renault", LinkType.WIFI, "127.0.0.1:1", "Wi-Fi")), selected = "r") }
        val sensors = app.getSystemService(android.hardware.SensorManager::class.java)
        val sensor = org.robolectric.shadows.ShadowSensor.newInstance(android.hardware.Sensor.TYPE_ACCELEROMETER); shadowOf(sensor).setMaximumRange(78f); shadowOf(sensors).addSensor(sensor)
        val service = org.robolectric.Robolectric.buildService(io.github.marlboro62.obd2ha.service.ObdService::class.java, Intent()).create().startCommand(0, 1)
        try {
            waitFor("capteur écouté") { shadowOf(sensors).listeners.isNotEmpty() }
            fun shake(g: Float) = ui.runOnUiThread { shadowOf(sensors).sendSensorEventToListeners(org.robolectric.shadows.SensorEventBuilder.newBuilder().setSensor(sensor).setValues(floatArrayOf(0f, 0f, 9.81f * g)).build()) }
            fun speed(v: Double) { io.github.marlboro62.obd2ha.service.Live.gps = System.currentTimeMillis() to v }
            repeat(4) { speed(70.0); shake(1f); Thread.sleep(250) }
            shake(10f)
            val end = System.currentTimeMillis() + 16_000
            while (stage == null && System.currentTimeMillis() < end) { speed(0.0); shake(1f); Thread.sleep(250) }
            val c = app.emergency.state.value!!.crash
            assertEquals("Renault", c.car); assertFalse(c.test); assertFalse(c.demo); assertEquals(70.0, c.speed!!, 0.1); assertEquals(9.0, c.g!!, 0.1)
        } finally { service.destroy(); io.github.marlboro62.obd2ha.service.Live.gps = null; io.github.marlboro62.obd2ha.service.Live.set { io.github.marlboro62.obd2ha.service.Status() } }
    }

    @Test fun demoEtPage() {
        home(); app.store.update { it.copy(gps = false, zones = false, vehicles = listOf(Vehicle("d", "Démo", LinkType.DEMO)), autoStart = false) }
        io.github.marlboro62.obd2ha.service.Live.set { it.copy(running = true, vehicle = "Démo") }
        val s = androidx.test.core.app.ActivityScenario.launch(io.github.marlboro62.obd2ha.ui.MainActivity::class.java)
        lateinit var a: android.app.Activity; s.onActivity { a = it }
        fun shot(name: String) { ui.mainClock.advanceTimeBy(500); val v = a.window.decorView; val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); ui.runOnUiThread { v.draw(Canvas(b)) }; File("build/captures/$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) } }
        File("build/captures").mkdirs(); ui.mainClock.autoAdvance = false
        fun turn() { repeat(6) { ui.mainClock.advanceTimeBy(100); shadowOf(android.os.Looper.getMainLooper()).idle() } }
        turn(); ui.onNodeWithText("Détection d'accident active").assertDoesNotExist(); shot("sos_3_demo")
        ui.onNodeWithText("Démo d'urgence : simuler un accident").performClick(); turn()
        app.emergency.state.value!!.crash.let { assertTrue(it.test && it.demo); assertEquals("Démo", it.car) }
        app.emergency.close(); io.github.marlboro62.obd2ha.service.Live.set { io.github.marlboro62.obd2ha.service.Status() }; turn(); ui.mainClock.autoAdvance = true; ui.waitForIdle()
        ui.onNodeWithText("Détection d'accident active").performScrollTo(); shot("sos_6_explication")
        ui.onNodeWithText("Compris").performScrollTo().performClick(); ui.waitForIdle(); assertTrue(app.store.config.value.crashSeen); ui.onNodeWithText("Détection d'accident active").assertDoesNotExist()
        ui.onNodeWithText("Réglages").performClick(); turn()
        ui.onNodeWithText("Accident et SOS").performScrollTo().performClick(); turn(); shot("sos_4_reglages")
        ui.onNodeWithText("Camille · 0600000000").assertExists()
        ui.onNodeWithText("Essayer l'alerte").performScrollTo(); turn(); shot("sos_5_reglages_bas")
        ui.onNodeWithText("Retirer ce contact").performScrollTo().performClick(); turn(); assertEquals("", app.store.config.value.sosNumber)
        s.close()
    }

    @Test fun reglages() {
        val c = io.github.marlboro62.obd2ha.data.Config(crash = false, sosName = "Camille", sosNumber = "0600000000", crashSeen = true)
        assertEquals(c, Json.read(Json.write(c))); assertTrue(Json.read("{}").crash)
        for (address in listOf(true, false)) { val text = Backup.write(c, address); assertFalse("Camille" in text || "0600000000" in text) }
        val back = Backup.restore(c, Backup.read(Backup.write(io.github.marlboro62.obd2ha.data.Config(), true))!!); assertEquals("Camille" to "0600000000", back.sosName to back.sosNumber)
        assertTrue(Edition.allowed(io.github.marlboro62.obd2ha.data.Config()).crash); assertEquals("0600000000", Edition.allowed(c).sosNumber)
    }
}
