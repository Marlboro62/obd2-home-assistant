package io.github.marlboro62.obd2ha

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.marlboro62.obd2ha.core.*
import io.github.marlboro62.obd2ha.data.Backup
import io.github.marlboro62.obd2ha.data.Json
import io.github.marlboro62.obd2ha.service.Light
import io.github.marlboro62.obd2ha.service.Live
import io.github.marlboro62.obd2ha.service.ObdService
import io.github.marlboro62.obd2ha.ui.*
import org.json.JSONObject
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

/** Tableaux de bord, « Mon thème » et cadrans réglés mesure par mesure. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "fr-w400dp-h860dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LookTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ApplicationProvider.getApplicationContext<App>()
    private var service: org.robolectric.android.controller.ServiceController<ObdService>? = null

    @After fun end() { runCatching { service?.destroy() }; Live.set { io.github.marlboro62.obd2ha.service.Status() } }

    private fun turn() = repeat(6) { ui.mainClock.advanceTimeBy(200); shadowOf(android.os.Looper.getMainLooper()).idle() }
    private fun shot(name: String): Bitmap {
        turn(); val v = ui.activity.window.decorView; val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        ui.runOnUiThread { v.draw(Canvas(b)) }; File("build/captures").mkdirs()
        File("build/captures/$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }; return b
    }
    /** Le défilement a besoin que l'horloge avance. */
    private fun tap(m: SemanticsMatcher) { ui.mainClock.autoAdvance = true; ui.onAllNodes(m).onFirst().performScrollTo().performClick(); ui.mainClock.autoAdvance = false; turn() }
    private fun tap(text: String) = tap(hasText(text))
    private fun reach(m: SemanticsMatcher) { ui.mainClock.autoAdvance = true; ui.onNode(hasScrollToIndexAction()).performScrollToNode(m); ui.mainClock.autoAdvance = false; turn() }

    private fun start(look: String) {
        app.store.update { it.copy(gps = false, look = look, theme = "clair", autoStart = false, selected = "d", vehicles = listOf(Vehicle("d", "Démo", LinkType.DEMO))) }
        service = Robolectric.buildService(ObdService::class.java, Intent()).create().startCommand(0, 1)
        val end = System.currentTimeMillis() + 15_000
        while (Live.status.value.car.light != Light.OK) { assertTrue("démo lue", System.currentTimeMillis() < end); shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(50) }
        Thread.sleep(3000); ui.mainClock.autoAdvance = false; turn()
    }

    @Test fun monTheme() {
        start("couleurs")
        val seen = mutableListOf(shot("look_0"))
        ui.onNodeWithText("Réglages").performClick(); turn(); tap("Thème et cadrans")
        tap("Mon thème"); assertEquals("perso", app.store.config.value.look)
        ui.onNodeWithText("Aspect").assertDoesNotExist(); shot("look_1_reglages")
        val forms = listOf("Aiguille", "Arc lumineux", "Barre", "Chiffres")
        for ((i, f) in forms.withIndex()) {
            tap(BACKS[i * 2].first); tap(hasText(f)) // premier : le grand compteur
            ui.onAllNodesWithText(f).let { all -> ui.mainClock.autoAdvance = true; all[1].performScrollTo().performClick(); ui.mainClock.autoAdvance = false; turn() }
            app.store.config.value.mine.let { assertEquals(listOf(i * 2, f, f), listOf(it.back, it.hero.label, it.tiles.label)) }
            ui.onNodeWithText("Direct").performClick(); val now = shot("look_2_$i"); assertTrue(f, seen.none { it.sameAs(now) }); seen += now
            ui.onNodeWithText("Réglages").performClick(); turn()
        }
        ui.mainClock.autoAdvance = true; ui.onNode(hasContentDescription("Couleur")).performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(20f) }
        ui.mainClock.autoAdvance = false; turn();
        assertEquals(20, app.store.config.value.mine.hue)
        assertFalse(app.draft.dirty.value); assertEquals(app.store.config.value, app.draft.config.value)
    }

    @Test fun cadranRegle() {
        start("cadrans"); shot("look_3_cadrans")
        val id = Live.status.value.groups.flatMap { it.pids }.first { it.key == "k5" }.let(Readings::id)
        fun dial() = app.store.config.value.vehicles[0].dials[id]
        reach(hasText("Personnaliser les cadrans")); ui.onNodeWithText("Personnaliser les cadrans").performClick(); turn(); shot("look_4_liste")
        val name = Live.status.value.groups.flatMap { it.pids }.first { it.key == "k5" }.name
        tap(name); shot("look_5_editeur")
        tap("Arc lumineux"); ui.mainClock.autoAdvance = true; for (i in listOf(1, 0)) ui.onAllNodes(isToggleable())[i].performScrollTo().performClick(); ui.mainClock.autoAdvance = false; turn()
        ui.onNodeWithText("Maximum").performTextInput("20"); turn()
        ui.onNodeWithText("Le maximum doit être plus grand que le minimum.").assertExists(); ui.onNodeWithText("Valider").assertIsNotEnabled()
        ui.onNodeWithText("Maximum").performTextReplacement("120"); ui.onNodeWithText("Début de la zone rouge").performTextInput("50"); turn(); shot("look_6_editeur")
        tap("Valider")
        assertEquals(Dial(DialShape.ARC, 200, null, 120.0, 50.0, true), dial())
        ui.onNodeWithText("Personnalisé : Arc lumineux").assertExists(); ui.onNodeWithText("Fermer").performClick(); turn()
        reach(hasText(name)); shot("look_7_direct")
        // Depuis la mesure elle-même, puis retour à l'origine
        ui.onNodeWithText(name).performClick(); turn(); ui.onNodeWithText("Personnaliser").performClick(); turn()
        tap("D'origine"); assertNull(dial()); ui.onNodeWithText("Fermer").performClick(); turn()
        // Vitesse et régime : l'étendue seulement
        reach(hasText("Personnaliser les cadrans")); ui.onNodeWithText("Personnaliser les cadrans").performClick(); turn(); tap("Régime moteur")
        ui.onNodeWithText("Forme").assertDoesNotExist(); ui.onNodeWithText("Maximum").performTextInput("5000"); ui.onNodeWithText("Début de la zone rouge").performTextInput("4500"); turn(); tap("Valider")
        ui.onNodeWithText("Fermer").performClick(); turn(); ui.mainClock.autoAdvance = true; ui.onNode(hasScrollToIndexAction()).performScrollToIndex(0); ui.mainClock.autoAdvance = false; shot("look_8_regime")
        assertEquals(5000.0, app.store.config.value.vehicles[0].dials.values.single().max!!, 0.0)
    }

    @Test fun reglagesGardes() {
        val dials = mapOf("k5" to Dial(DialShape.BAR, 359, -5.5, 120.0, 100.0, true), "kd" to Dial(max = 130.0))
        val c = io.github.marlboro62.obd2ha.data.Config(look = "perso", nightLook = "sport", mine = Mine(3, 42, DialShape.NEEDLE, DialShape.CURVE), vehicles = listOf(Vehicle("r", "Renault", dials = dials)))
        assertEquals(c, Json.read(Json.write(c)))
        val kept = Backup.read(Backup.write(c, false))!!; assertEquals(listOf(c.mine, dials, "perso", "sport"), listOf(kept.mine, kept.vehicles[0].dials, kept.look, kept.nightLook))
        // Sauvegarde ancienne ou abîmée : les réglages habituels
        assertEquals(Mine(), Mine.read(null)); assertEquals(Mine(), Mine.read(JSONObject("""{"back":-4,"hero":"courbe","tiles":""}""")).copy(back = 1))
        assertTrue(Dial.all(null).isEmpty()); assertEquals(mapOf("a" to Dial()), Dial.all(JSONObject("""{"a":{"shape":"?","max":"x"},"b":3}""")))
        assertEquals("couleurs", Look.of("inconnu").id)
    }

    @Test fun calculs() {
        val usual = Triple(40.0, 140.0, 110.0)
        assertEquals(usual, Dial().range(usual)); assertEquals(Triple(40.0, 120.0, 90.0), Dial(max = 120.0, red = 90.0).range(usual))
        assertNull(Dial(max = 30.0).range(usual)); assertNull(Dial(max = 30.0).range(null)); assertEquals(Triple(0.0, 30.0, null), Dial(min = 0.0, max = 30.0).range(null))
        val u = Units(miles = true, fahrenheit = true, pressure = "psi")
        for ((v, unit) in listOf(90.0 to "°C", 130.0 to "km/h", 2.3 to "bar", 14.2 to "V")) assertEquals(unit, v, u.back(u.convert(v, unit).first, unit), 1e-9)
        // Toute teinte se lit sur tout fond de « Mon thème » et sur du blanc
        for (h in 0..359 step 3) for (b in BACKS.map { raised(it.second) } + Color.White + Color(0xFF17191C)) assertTrue("$h", contrast(tint(h, b), b) >= 4.5f)
    }
}
