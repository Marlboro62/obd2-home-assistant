package io.github.marlboro62.obd2ha

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.marlboro62.obd2ha.core.*
import io.github.marlboro62.obd2ha.data.Json
import io.github.marlboro62.obd2ha.service.Light
import io.github.marlboro62.obd2ha.service.Live
import io.github.marlboro62.obd2ha.service.ObdService
import io.github.marlboro62.obd2ha.ui.*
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

/** Combiné numérique : place des éléments, voyants, choix du centre. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "fr-w393dp-h873dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ClusterTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ApplicationProvider.getApplicationContext<App>()
    private var service: org.robolectric.android.controller.ServiceController<ObdService>? = null

    @After fun end() { runCatching { service?.destroy() }; Live.set { io.github.marlboro62.obd2ha.service.Status() }; Live.lamp = null
    }

    private fun turn() = repeat(6) { ui.mainClock.advanceTimeBy(200); shadowOf(android.os.Looper.getMainLooper()).idle() }
    private fun shot(name: String) {
        turn(); val v = ui.activity.window.decorView; val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        ui.runOnUiThread { v.draw(Canvas(b)) }; File("build/captures").mkdirs(); File("build/captures/$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }
    private fun start(guard: Bounds = Bounds()) {
        app.store.update { it.copy(gps = false, look = "combine", theme = "clair", autoStart = false, selected = "d", vehicles = listOf(Vehicle("d", "Démo", LinkType.DEMO, guard = guard))) }
        service = Robolectric.buildService(ObdService::class.java, Intent()).create().startCommand(0, 1)
        val end = System.currentTimeMillis() + 15_000
        while (Live.status.value.car.light != Light.OK) { assertTrue("démo lue", System.currentTimeMillis() < end); shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(50) }
        Thread.sleep(3000); ui.mainClock.autoAdvance = false; turn()
    }
    private fun press(text: String) { ui.onNodeWithText(text).performClick(); turn() }

    @Test fun enHauteur() {
        start(); shot("combine_1_hauteur")
        ui.onNode(hasContentDescription("Vitesse", substring = true) and hasContentDescription("Carburant", substring = true)).assertExists()
        for (t in listOf("Mesures", "Centre", "Arrêter", "Réglages")) ui.onNodeWithText(t).assertIsDisplayed()
        // Les autres mesures, puis retour
        press("Mesures"); ui.onNodeWithText("Revenir au combiné").assertIsDisplayed(); shot("combine_2_mesures"); press("Revenir au combiné"); ui.onNodeWithText("Mesures").assertIsDisplayed()
        press("Centre"); press("Route dessinée"); assertEquals("route", app.store.config.value.center); shot("combine_3_centre"); press("Fermer")
        press("Arrêter"); ui.mainClock.autoAdvance = true; shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    @Config(qualifiers = "fr-w873dp-h393dp-land-xhdpi")
    @Test fun enLargeur() {
        start(); shot("combine_4_largeur"); ui.onNodeWithText("Réglages").assertDoesNotExist(); ui.onNodeWithText("Arrêter").assertIsDisplayed()
        press("Mesures"); ui.onNodeWithText("Réglages").assertIsDisplayed()
    }

    /** La caméra n'est que d'un côté : le combiné reste au milieu de l'écran. */
    @Config(qualifiers = "fr-w873dp-h393dp-land-xhdpi")
    @Test fun cameraDUnCote() {
        start()
        val cut = android.view.DisplayCutout(android.graphics.Insets.of(88, 0, 0, 0), android.graphics.Rect(0, 340, 88, 440), null, null, null)
        ui.runOnUiThread { ui.activity.window.decorView.dispatchApplyWindowInsets(android.view.WindowInsets.Builder().setDisplayCutout(cut).setInsets(android.view.WindowInsets.Type.displayCutout(), android.graphics.Insets.of(88, 0, 0, 0)).build()) }
        shot("combine_11_camera")
        val left = ui.onNodeWithText("Mesures").getUnclippedBoundsInRoot().left.value; val right = ui.onNodeWithText("Arrêter").getUnclippedBoundsInRoot().right.value
        assertTrue("marge appliquée : $left", left >= 44f); assertEquals(873f, left + right, 2f)
    }

    @Config(qualifiers = "fr-w873dp-h393dp-land-xhdpi")
    @Test fun voyantsEnLargeur() {
        start(Bounds(percent = 60.0, water = 85.0)); Live.lamp = true; shot("combine_5_voyants")
        ui.onNode(hasContentDescription("Moteur trop chaud, Voyant moteur allumé, Réserve")).assertExists()
    }

    @Test fun voyantsEnHauteur() { start(Bounds(percent = 60.0)); Live.lamp = true; shot("combine_6_voyants"); ui.onNode(hasContentDescription("Voyant moteur allumé, Réserve")).assertExists() }

    @Config(qualifiers = "fr-w360dp-h640dp-xhdpi")
    @Test fun petitEcran() { start(); shot("combine_7_petit"); ui.onNodeWithText("Arrêter").assertIsDisplayed() }

    @Test fun reglages() {
        app.store.update { it.copy(autoStart = false, look = "combine", vehicles = listOf(Vehicle("d", "Démo", LinkType.DEMO))) }
        ui.onNodeWithText("Réglages").performClick(); ui.onNodeWithText("Thème et cadrans").performScrollTo().performClick()
        ui.onNodeWithText("Ambre").performScrollTo().performClick(); assertEquals(3, app.store.config.value.mine.tone)
        assertFalse(app.store.config.value.liveMap); ui.onNodeWithText("Afficher la carte").performScrollTo().performClick(); assertTrue(app.store.config.value.liveMap)
        ui.mainClock.autoAdvance = false; shot("combine_8_reglages"); ui.mainClock.autoAdvance = true
        ui.onNodeWithText("🔒 Flèches de Google Maps").performScrollTo().assertExists()
        ui.onNodeWithText("Voitures").performClick(); ui.onNodeWithText("Démo").performClick()
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Réserve de carburant"))
        ui.onNodeWithText("Réserve de carburant").performTextInput("15"); ui.onNodeWithText("Température d'eau maximale").performTextInput("105,5"); shot("combine_9_seuils")
        assertEquals(Bounds(percent = 15.0, water = 105.5), app.draft.config.value.vehicles[0].guard)
    }

    @Test fun regles() {
        fun signs(g: Bounds = Bounds(), water: Double? = 90.0, lamp: Double? = null, lit: Boolean? = null, codes: Int = 0, fuel: Double? = 30.0, unit: String = "L", low: Boolean = false, danger: Boolean = false) = ClusterRules.warnings(g, water, lamp, lit, codes, danger, fuel, unit, low)
        assertTrue(signs().isEmpty()); assertTrue(signs(water = null, fuel = null).isEmpty()); assertTrue(signs(lit = false, lamp = 0.0).isEmpty())
        assertEquals(listOf(Warning(Sign.WATER, "Moteur trop chaud", true)), signs(water = 110.0)); assertTrue(signs(Bounds(water = 120.0), water = 115.0).isEmpty())
        assertEquals("Voyant clignotant", signs(lamp = 2.0, fuel = 3.0).first().text); assertEquals("1 code défaut", signs(codes = 1).single().text); assertEquals(Sign.ENGINE, signs(lit = true).single().sign)
        assertEquals(listOf(Sign.WATER, Sign.DANGER, Sign.FUEL), signs(water = 115.0, danger = true, low = true).map { it.sign }); assertEquals(listOf(Sign.FUEL), signs(fuel = 7.0).map { it.sign }); assertEquals(listOf(Sign.FUEL), signs(low = true).map { it.sign }); assertTrue(signs(fuel = 13.0, unit = "%").isEmpty()); assertEquals(1, signs(fuel = 12.0, unit = "%").size)
        val c = io.github.marlboro62.obd2ha.data.Config(look = "combine", center = "route", mine = Mine(tone = 2), vehicles = listOf(Vehicle("r", "Auto", guard = Bounds(litres = 8.0, water = 112.0))))
        assertEquals(c, Json.read(Json.write(c))); assertEquals(Center.MAP, Center.of("inconnu")); assertEquals("combine", Skin.read(org.json.JSONObject("""{"look":"combine"}""")).look)
    }

    /** Rien ne se chevauche ni ne sort de l'écran, du petit téléphone à la tablette. */
    @Test fun places() {
        for ((w, h) in listOf(352 to 480, 385 to 690, 404 to 730, 865 to 365, 915 to 385, 640 to 310, 800 to 1100, 1200 to 720)) for (foot in listOf(58f, 116f)) {
            if (w > h && foot > 58) continue
            val p = ClusterPlan(w.toFloat(), h.toFloat(), foot); val all = listOf(p.map, p.left, p.right)
            for (r in all) assertTrue("$w x $h : $r", r.left >= 0 && r.top >= 0 && r.right <= w && r.bottom <= h && r.width > 90)
            for (i in 0..2) for (j in 0 until i) assertTrue("$w x $h : $i et $j", (all[i].center - all[j].center).getDistance() >= (all[i].width + all[j].width) / 2 - 1)
            for (s in p.slots) for (r in all) assertTrue("$w x $h : voyant $s sur $r", (s - r.center).getDistance() >= r.width / 2 + 14)
        }
    }
}
