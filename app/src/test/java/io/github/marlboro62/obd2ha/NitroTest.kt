package io.github.marlboro62.obd2ha

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.marlboro62.obd2ha.core.*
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
import java.io.IOException

/** Tableau de bord « Nitro » et thèmes à télécharger. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "fr-w393dp-h873dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NitroTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ApplicationProvider.getApplicationContext<App>()
    private val now get() = app.store.config.value
    private var service: org.robolectric.android.controller.ServiceController<ObdService>? = null

    @After fun end() { runCatching { service?.destroy() }; Live.set { io.github.marlboro62.obd2ha.service.Status() }; Live.lamp = null }

    private fun turn() = repeat(6) { ui.mainClock.advanceTimeBy(200); shadowOf(android.os.Looper.getMainLooper()).idle() }
    private fun shot(name: String) {
        turn(); val v = ui.activity.window.decorView; val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        ui.runOnUiThread { v.draw(Canvas(b)) }; File("build/captures").mkdirs(); File("build/captures/$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }
    private fun start(guard: Bounds = Bounds()) {
        app.store.update { it.copy(gps = false, look = "nitro", autoStart = false, selected = "d", vehicles = listOf(Vehicle("d", "Démo", LinkType.DEMO, guard = guard, dials = mapOf("kc" to Dial(max = 7000.0, red = 6000.0))))) }
        service = Robolectric.buildService(ObdService::class.java, Intent()).create().startCommand(0, 1)
        val end = System.currentTimeMillis() + 15_000
        while (Live.status.value.car.light != Light.OK) { assertTrue("démo lue", System.currentTimeMillis() < end); shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(50) }
        Thread.sleep(3000); ui.mainClock.autoAdvance = false; turn()
    }

    @Test fun enHauteur() {
        start(); shot("nitro_1_hauteur")
        ui.onNode(hasContentDescription("Vitesse", substring = true) and hasContentDescription("Carburant", substring = true)).assertExists()
        for (t in listOf("Mesures", "Arrêter", "Réglages")) ui.onNodeWithText(t).assertIsDisplayed()
        ui.onNodeWithText("Mesures").performClick(); turn(); ui.onNodeWithText("Revenir aux cadrans").assertIsDisplayed(); shot("nitro_2_mesures"); ui.onNodeWithText("Revenir aux cadrans").performClick(); turn(); ui.onNodeWithText("Mesures").assertIsDisplayed()
    }

    @Config(qualifiers = "fr-w873dp-h393dp-land-xhdpi")
    @Test fun enLargeur() { start(); shot("nitro_3_largeur"); ui.onNodeWithText("Réglages").assertDoesNotExist(); ui.onNodeWithText("Arrêter").assertIsDisplayed() }

    @Config(qualifiers = "fr-w873dp-h393dp-land-xhdpi")
    @Test fun alertesEnLargeur() { start(Bounds(percent = 60.0, water = 85.0)); shot("nitro_4_alertes"); ui.onNode(hasContentDescription("Moteur trop chaud, Réserve")).assertExists() }

    @Test fun alerteEnHauteur() { start(Bounds(water = 85.0)); shot("nitro_5_alerte"); ui.onNode(hasContentDescription("Moteur trop chaud")).assertExists() }

    @Config(qualifiers = "fr-w360dp-h640dp-xhdpi")
    @Test fun petitEcran() { start(); shot("nitro_6_petit"); ui.onNodeWithText("Arrêter").assertIsDisplayed() }

    private val theme = Skin("x", "Nitro", "nitro").file()
    private fun tap(text: String) { ui.onNodeWithText(text).performScrollTo().performClick(); ui.waitForIdle() }

    @Test fun telecharge() {
        var offline = true; val asked = mutableListOf<String>()
        app.gallery = Gallery { f -> asked += f; if (offline) throw IOException("coupé") else if (f == "index.json") """{"themes":[{"name":"Nitro","file":"nitro.json","by":"M62 Apps","about":"Cadrans reliés."}]}""" else theme }
        app.store.update { it.copy(autoStart = false, look = "sport", vehicles = listOf(Vehicle("r", "Fiat")), selected = "r") }
        ui.onNodeWithText("Réglages").performClick(); ui.waitForIdle(); tap("Thème et cadrans"); tap("Mes thèmes : garder, partager, télécharger")
        assertTrue("rien sans appui", asked.isEmpty())
        tap("Voir les thèmes à télécharger"); ui.waitUntil(5_000) { ui.onAllNodesWithText(Gallery.OFFLINE).fetchSemanticsNodes().isNotEmpty() }
        offline = false; tap("Voir les thèmes à télécharger"); ui.waitUntil(5_000) { ui.onAllNodesWithText("Voir « Nitro »").fetchSemanticsNodes().isNotEmpty() }; shot("nitro_7_liste")
        assertEquals("sport", now.look); tap("Voir « Nitro »"); ui.waitUntil(5_000) { app.received.value != null }; ui.waitForIdle()
        ui.onNodeWithText("Thème reçu : Nitro").performScrollTo().assertExists(); assertEquals("sport", now.look); shot("nitro_8_recu")
        tap("Ajouter et utiliser"); assertEquals("nitro", now.look); assertEquals(listOf("Nitro", "Avant Nitro"), now.skins.map { it.name }); assertEquals(listOf("index.json", "index.json", "nitro.json"), asked)
    }

    @Test fun regles() {
        // Une version plus ancienne demande une mise à jour au lieu d'afficher autre chose
        assertEquals(2, org.json.JSONObject(theme).getInt("version")); assertEquals(1, org.json.JSONObject(Skin("x", "S", "sport").file()).getInt("version")); assertEquals("nitro", Skin.open(theme).skin!!.look)
        val list = Gallery.read("""{"themes":[{"name":"A","file":"a.json"},{"name":"B","file":"../b.json"},{"name":"C","file":"https://x.fr/c.json"},{"name":"","file":"d.json"},{"name":"E","file":"a.json"},{"name":"F","file":"index.json"},3]}""")
        assertEquals(listOf("a.json"), list.map { it.file })
        for (bad in listOf("", "[]", "{}", "{\"a\":".repeat(10_000))) try { Gallery.read(bad); fail(bad.take(9)) } catch (e: IOException) { }
        assertEquals(-0.463, NitroRules.boost(55.0, "kPa", null)!!, 1e-6); assertEquals(1.0, NitroRules.boost(2.0, "bar", 100.0)!!, 1e-9); assertEquals(0.487, NitroRules.boost(1500.0, "mbar", 5.0)!!, 1e-6); assertNull(NitroRules.boost(3.0, "°C", null))
        // Le dossier du dépôt : chaque thème annoncé existe et s'ouvre, et aucun n'est oublié
        val folder = File("../themes"); val shelf = Gallery.read(File(folder, "index.json").readText())
        assertEquals(folder.listFiles()!!.filter { it.extension == "json" && it.name != "index.json" }.map { it.name }.sorted(), shelf.map { it.file }.sorted())
        for (e in shelf) { val s = Skin.open(File(folder, e.file).readText()); assertEquals(s.problem, e.name, s.skin?.name) }
    }
}
