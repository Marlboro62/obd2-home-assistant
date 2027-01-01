package io.github.marlboro62.obd2ha

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.marlboro62.obd2ha.core.LinkType
import io.github.marlboro62.obd2ha.core.Vehicle
import io.github.marlboro62.obd2ha.data.Json
import io.github.marlboro62.obd2ha.data.Report
import io.github.marlboro62.obd2ha.service.CarRadio
import io.github.marlboro62.obd2ha.service.Live
import io.github.marlboro62.obd2ha.service.ObdService
import io.github.marlboro62.obd2ha.service.Status
import io.github.marlboro62.obd2ha.ui.MainActivity
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import java.net.ServerSocket
import kotlin.concurrent.thread
import org.robolectric.shadow.api.Shadow

/** Lecture démarrée par l'autoradio de la voiture, sans ouvrir l'appli. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "fr-w400dp-h860dp-xhdpi")
class CarRadioTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ApplicationProvider.getApplicationContext<App>()
    private val adapter get() = app.getSystemService(BluetoothManager::class.java).adapter
    private var service: ServiceController<ObdService>? = null

    @After fun end() { service?.let { runCatching { it.destroy() } }; ObdService.parkedAfter = null; ObdService.visible = false; Live.set { Status() } }

    private fun device(address: String, name: String): BluetoothDevice = adapter.getRemoteDevice(address).also { shadowOf(it).setName(name) }
    private fun event(action: String, address: String) = CarRadio().onReceive(app, Intent(action).putExtra(BluetoothDevice.EXTRA_DEVICE, adapter.getRemoteDevice(address)))
    private fun started(): Intent? = generateSequence { shadowOf(app).nextStartedService }.lastOrNull { it.component?.className == ObdService::class.java.name }
    private fun waitFor(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!ok()) { if (System.currentTimeMillis() > end) fail("Attendu : $what. Journal : ${Live.journal.value}"); shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(30) }
    }
    // Port fermé : l'adaptateur ne répond jamais
    private fun car(id: String, name: String, radio: String) = Vehicle(id, name, LinkType.WIFI, "127.0.0.1:1", radio = radio, radioName = "Autoradio")
    private fun one() { app.store.update { it.copy(gps = true, autoStart = false, selected = "", vehicles = listOf(car("b", "Cabriolet", R2))) }; ui.waitForIdle(); started() }
    private fun launch(i: Intent) = Robolectric.buildService(ObdService::class.java, i).also { service = it }.create().startCommand(0, 1)

    @Test fun autoradioDemarreSaVoiture() {
        one(); shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        event(BluetoothDevice.ACTION_ACL_CONNECTED, "00:11:22:33:44:99"); assertNull("une montre ne démarre rien", started())
        event(BluetoothDevice.ACTION_ACL_DISCONNECTED, R2); assertNull(started())
        event(BluetoothDevice.ACTION_ACL_CONNECTED, R2)
        val asked = started(); assertNotNull("l'autoradio démarre la lecture", asked)

        // Appli fermée, position permise seulement pendant l'utilisation : elle attend l'ouverture
        ObdService.visible = false
        launch(asked!!)
        waitFor("la voiture de cet autoradio") { Live.status.value.vehicle == "Cabriolet" }
        assertTrue(ObdService.held); assertEquals("Ouvre l'appli pour l'envoyer", Live.status.value.gps.text)
        val location = android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        assertEquals("pas de position demandée à Android", 0, service!!.get().foregroundServiceType and location)
        ObdService.visible = true
        service!!.get().onStartCommand(Intent(), 0, 2)
        assertFalse(ObdService.held); assertEquals("Recherche…", Live.status.value.gps.text)
        assertEquals(location, service!!.get().foregroundServiceType and location)

        // Court arrêt : l'autoradio revient, rien ne s'arrête
        ObdService.parkedAfter = 4_000
        event(BluetoothDevice.ACTION_ACL_DISCONNECTED, R2); Thread.sleep(1_500); event(BluetoothDevice.ACTION_ACL_CONNECTED, R2)
        assertNull("déjà en route", started()); Thread.sleep(4_500); shadowOf(android.os.Looper.getMainLooper()).idle()
        assertFalse(shadowOf(service!!.get()).isStoppedBySelf)
        // Voiture garée
        ObdService.parkedAfter = 1_000
        event(BluetoothDevice.ACTION_ACL_DISCONNECTED, R2)
        waitFor("arrêt automatique") { shadowOf(service!!.get()).isStoppedBySelf }
    }

    @Test fun demarrageManuelJamaisCoupe() {
        one(); ObdService.parkedAfter = 500
        launch(Intent()); waitFor("lecture") { Live.status.value.vehicle == "Cabriolet" }
        event(BluetoothDevice.ACTION_ACL_CONNECTED, R2); event(BluetoothDevice.ACTION_ACL_DISCONNECTED, R2)
        Thread.sleep(3_000); shadowOf(android.os.Looper.getMainLooper()).idle()
        assertFalse("démarré à la main, arrêté à la main", shadowOf(service!!.get()).isStoppedBySelf)
    }

    @Test fun choixDeLAutoradio() {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        shadowOf(adapter).setBondedDevices(setOf(device(R1, "Kit mains libres"), device(R2, "OBDII")))
        app.store.update { it.copy(gps = true, autoStart = false, vehicles = listOf(car("a", "Break", ""))) }
        ui.onNodeWithText("Voitures").performClick(); ui.onNodeWithText("Break").performClick()
        ui.onNodeWithText("Choisir le Bluetooth de la voiture").performScrollTo().performClick(); ui.waitForIdle()
        ui.onNodeWithText("OBDII").assertDoesNotExist()
        ui.onNodeWithText("Kit mains libres").performClick(); ui.waitForIdle()
        ui.onNodeWithText("Kit mains libres · $R1").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Enregistrer").performClick(); ui.waitForIdle()
        assertEquals(R1, app.store.config.value.vehicles.single().radio)
        ui.onNodeWithText("Démarrer à sa connexion").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Retirer ce Bluetooth").performScrollTo().performClick(); ui.waitForIdle()
        ui.onNodeWithText("Choisir le Bluetooth de la voiture").performScrollTo().assertIsDisplayed()
    }

    @Test fun messageRecuDuBluetoothEtReglageGarde() {
        for (a in listOf(BluetoothDevice.ACTION_ACL_CONNECTED, BluetoothDevice.ACTION_ACL_DISCONNECTED)) {
            val r = app.packageManager.queryBroadcastReceivers(Intent(a), 0).single { it.activityInfo.name == CarRadio::class.java.name }
            assertTrue("sinon Android n'appelle pas l'appli", r.activityInfo.exported)
        }
        val c = app.store.config.value.copy(vehicles = listOf(car("a", "Break", R1)))
        assertEquals(R1 to "Autoradio", Json.read(Json.write(c)).vehicles.single().let { it.radio to it.radioName })
        assertFalse("Autoradio" in Report.clean("Autoradio $R1", c)); assertFalse(R1 in Report.clean("Autoradio $R1", c))
    }

    /** Réglages changés dans Home Assistant : ils reviennent avec la réponse, et l'appli confirme. */
    @Test fun commandeDepuisHomeAssistant() {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        shadowOf(adapter).setBondedDevices(setOf(device(R1, "Kit mains libres"), device(R2, "Casque"), device("00:11:22:33:44:03", "OBDII")))
        val heard = java.util.concurrent.CopyOnWriteArrayList<String>(); var wish: String? = null
        val s = ServerSocket(0)
        thread(isDaemon = true) { runCatching { while (true) s.accept().use { c ->
            val r = c.getInputStream().bufferedReader(); val head = generateSequence { r.readLine() }.takeWhile { it.isNotEmpty() }.toList()
            val body = String(CharArray(head.first { it.startsWith("Content-Length", true) }.substringAfter(':').trim().toInt()) { r.read().toChar() })
            body.split('&').find { it.startsWith("bt=") }?.let { heard += java.net.URLDecoder.decode(it.drop(3), "UTF-8") }
            val done = heard.lastOrNull()?.let { org.json.JSONObject(it).getLong("done") } ?: 0
            val text = "OBD2HA existing:Break" + (wish?.takeIf { org.json.JSONObject(it).getLong("n") > done }?.let { "\nbt:$it" } ?: "")
            c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${text.toByteArray().size}\r\nConnection: close\r\n\r\n$text".toByteArray())
            c.shutdownOutput(); while (c.getInputStream().read() >= 0) Unit
        } } }
        try {
            app.store.update { it.copy(url = "http://127.0.0.1:${s.localPort}/api/webhook/0123456789abcdef#cle-de-test-0123456789-0123456789-abcdef", gps = false, autoStart = false, vehicles = listOf(car("a", "Break", R1).copy(radioName = "Kit mains libres", radioAuto = false, haName = "Break", adapterName = "OBDII", adapterVersion = "ELM327 v1.5"))) }
            fun now() = app.store.config.value.vehicles.single()
            // Coupé ici mais réactivé dans Home Assistant : la connexion de l'autoradio suffit à l'apprendre et à démarrer
            wish = """{"on":true,"radio":"Kit mains libres","n":7}"""; started()
            event(BluetoothDevice.ACTION_ACL_CONNECTED, R1)
            var asked: Intent? = null
            waitFor("démarrage demandé à distance") { asked = asked ?: started(); asked != null }
            assertTrue(now().radioAuto); assertEquals(7L, now().radioDone)
            waitFor("lecture confirmée") { heard.any { org.json.JSONObject(it).getLong("done") == 7L } }
            val first = org.json.JSONObject(heard.first()); assertTrue(first.getBoolean("link")); assertFalse(first.getBoolean("on"))
            assertEquals("""["Casque","Kit mains libres"]""", first.getJSONArray("list").toString()); assertEquals("OBDII", first.getString("obd")); assertEquals("ELM327 v1.5", first.getString("obd_version")); assertEquals(io.github.marlboro62.obd2ha.BuildConfig.VERSION_NAME + " Lite", first.getString("app"))
            assertTrue("aucune adresse Bluetooth ne part", heard.none { "00:11" in it })
            // Un autre appareil choisi dans la liste, puis un nom inconnu, puis aucun
            fun ask(text: String, n: Long) { wish = text; app.tellBluetooth("a", {}) {}; waitFor("demande $n lue") { now().radioDone == n } }
            ask("""{"on":true,"radio":"Casque","n":8}""", 8); assertEquals(R2 to "Casque", now().radio to now().radioName)
            ask("""{"on":false,"radio":"Vendu","n":9}""", 9); assertEquals(R2, now().radio); assertFalse(now().radioAuto)
            ask("""{"on":true,"radio":"","n":10}""", 10); assertEquals("", now().radio)
        } finally { s.close() }
    }

    private companion object { const val R1 = "00:11:22:33:44:01"; const val R2 = "00:11:22:33:44:02" }
}
