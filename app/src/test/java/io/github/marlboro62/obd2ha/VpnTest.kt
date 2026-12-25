package io.github.marlboro62.obd2ha

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.marlboro62.obd2ha.data.Json
import io.github.marlboro62.obd2ha.service.Light
import io.github.marlboro62.obd2ha.service.Net
import io.github.marlboro62.obd2ha.service.Vpn
import io.github.marlboro62.obd2ha.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Le tunnel WireGuard : allumé au bon moment, et jamais coupé s'il n'est pas à nous. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "fr-w400dp-h860dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VpnTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ApplicationProvider.getApplicationContext<App>()
    private val orders = mutableListOf<String>()
    private var net = Net(online = true, wifi = false, vpn = false)
    private var now = 1_000_000L
    private var config = io.github.marlboro62.obd2ha.data.Config(vpn = true, vpnTunnel = "maison")
    private var ready = true

    // Portée déjà terminée : seul le test fait avancer le temps
    private fun vpn() = Vpn(app, CoroutineScope(Job().apply { cancel() })) { config }.also {
        it.net = { net }; it.ready = { ready }; it.clock = { now }; it.order = { up, t -> orders += (if (up) "+" else "-") + t }
    }

    @Test fun trajetEn4G() {
        val v = vpn(); v.hold("lecture"); v.step()
        assertEquals(listOf("+maison"), orders); assertEquals(Light.WAIT, v.state.value.light)
        now += 5_000; v.step(); assertEquals("pas d'ordre répété sans attendre", 1, orders.size)
        net = net.copy(vpn = true); v.step(); assertEquals(Light.OK, v.state.value.light)
        v.release("lecture"); now += 2_000; v.step(); assertEquals("les derniers envois passent", 1, orders.size)
        now += 4_000; v.step(); v.step(); assertEquals(listOf("+maison", "-maison"), orders)
    }

    @Test fun tunnelAllumeParLUtilisateur() {
        net = net.copy(vpn = true)
        val v = vpn(); v.hold("lecture"); v.step(); v.release("lecture"); now += 60_000; v.step()
        assertEquals(emptyList<String>(), orders)
    }

    @Test fun wifi() {
        net = net.copy(wifi = true)
        val v = vpn(); v.hold("lecture"); v.step(); assertEquals(emptyList<String>(), orders); assertEquals(Light.OK, v.state.value.light)
        net = net.copy(wifi = false); v.step(); net = net.copy(vpn = true); v.step(); assertEquals(listOf("+maison"), orders)
        // Retour à la maison pendant la lecture
        net = net.copy(wifi = true); v.step(); assertEquals(listOf("+maison", "-maison"), orders)
        orders.clear(); net = net.copy(vpn = false); v.step()
        v.hold("essai", force = true); v.step(); assertEquals(listOf("+maison"), orders)
        orders.clear(); v.release("essai"); config = config.copy(vpnWifi = true); net = net.copy(vpn = false); v.step(); now += 31_000; v.step()
        assertTrue("+maison" in orders)
    }

    @Test fun coupeApresUneFermeture() {
        val v = vpn(); v.hold("lecture"); v.step(); net = net.copy(vpn = true); v.step()
        // Android a fermé l'appli : à la réouverture, le tunnel oublié est coupé
        val again = vpn(); again.step(); assertEquals(listOf("+maison", "-maison"), orders)
    }

    @Test fun rienSansReglage() {
        config = config.copy(vpn = false); val v = vpn(); v.hold("lecture"); v.step(); assertEquals("", v.state.value.text)
        config = config.copy(vpn = true, vpnTunnel = ""); v.step(); assertEquals(Light.ERROR, v.state.value.light)
        config = config.copy(vpnTunnel = "maison"); ready = false; v.step(); assertEquals(Light.ERROR, v.state.value.light)
        ready = true; net = net.copy(online = false); v.step(); assertEquals(Light.WAIT, v.state.value.light)
        assertEquals(emptyList<String>(), orders)
        net = net.copy(online = true); v.step(); now += 31_000; v.step()
        assertEquals(2, orders.size); assertEquals("ne démarre pas" in v.state.value.text, true)
        val c = config.copy(vpnWifi = true); assertEquals(c, Json.read(Json.write(c)))
    }

    /** L'ordre part bien vers WireGuard, sous la forme qu'il attend. */
    @Test fun ordre() {
        val v = Vpn(app, CoroutineScope(Job().apply { cancel() })) { config }; v.net = { net }; v.ready = { true }
        v.hold("lecture"); v.step()
        val i = shadowOf(app).broadcastIntents.last()
        assertEquals("com.wireguard.android.action.SET_TUNNEL_UP", i.action); assertEquals("maison", i.getStringExtra("tunnel"))
        assertEquals("com.wireguard.android.model.TunnelManager\$IntentReceiver", i.component!!.className)
    }

    @Test fun page() {
        shadowOf(app.packageManager).installPackage(android.content.pm.PackageInfo().apply { packageName = Vpn.APP })
        ui.onNodeWithText("Réglages").performClick(); ui.waitForIdle()
        ui.onNodeWithText("VPN").performScrollTo().performClick(); ui.waitForIdle()
        ui.onNodeWithText("Nom du tunnel").assertDoesNotExist()
        ui.onNode(isToggleable()).performClick(); ui.waitForIdle()
        ui.onNodeWithText("Autoriser OBD2HA").assertExists()
        ui.onNodeWithText("Nom du tunnel").performScrollTo().performTextInput("mon tunnel"); ui.waitForIdle()
        ui.onNodeWithText("15 caractères au plus, sans espace ni accent").assertExists()
        ui.onNodeWithText("mon tunnel").performTextReplacement("maison"); ui.waitForIdle()
        ui.onNodeWithText("Enregistrer").performClick(); ui.waitForIdle()
        assertTrue(app.store.config.value.vpn); assertEquals("maison", app.store.config.value.vpnTunnel)
        ui.onNodeWithText("1. Dans l'appli WireGuard").performScrollTo(); ui.waitForIdle()
        val d = ui.activity.window.decorView; val b = Bitmap.createBitmap(d.width, d.height, Bitmap.Config.ARGB_8888)
        ui.runOnUiThread { d.draw(Canvas(b)) }; File("build/captures").mkdirs()
        File("build/captures/vpn.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }
}
