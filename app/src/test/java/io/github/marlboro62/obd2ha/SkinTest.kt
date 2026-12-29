package io.github.marlboro62.obd2ha

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.marlboro62.obd2ha.core.*
import io.github.marlboro62.obd2ha.data.Backup
import io.github.marlboro62.obd2ha.data.Json
import io.github.marlboro62.obd2ha.data.Skins
import io.github.marlboro62.obd2ha.ui.MainActivity
import io.github.marlboro62.obd2ha.ui.readSkin
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import io.github.marlboro62.obd2ha.data.Config as Settings

/** « Mes thèmes » : garder, reprendre, partager et importer. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [SkinTest.WindowsPaths::class], qualifiers = "fr-w400dp-h860dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SkinTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ApplicationProvider.getApplicationContext<App>()
    private val now get() = app.store.config.value

    private fun shot(name: String) {
        ui.waitForIdle(); val v = ui.activity.window.decorView; val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        ui.runOnUiThread { v.draw(Canvas(b)) }; File("build/captures").mkdirs(); File("build/captures/$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }
    private fun tap(text: String) { ui.onNodeWithText(text).performScrollTo().performClick(); ui.waitForIdle() }

    /** FileProvider cherche « / » dans les chemins et refuse donc tout sous Windows : seul ce calcul est remplacé. */
    @org.robolectric.annotation.Implements(androidx.core.content.FileProvider::class)
    class WindowsPaths {
        companion object {
            var last: File? = null
            @JvmStatic @org.robolectric.annotation.Implementation fun getUriForFile(c: android.content.Context, authority: String, f: File): Uri {
                val p = c.packageManager.resolveContentProvider(authority, 0)!!; assertFalse(p.exported); assertTrue(p.grantUriPermissions); assertEquals(File(c.cacheDir, "themes"), f.parentFile)
                last = f; return Uri.parse("content://$authority/themes/${Uri.encode(f.name)}").also { u -> shadowOf(c.contentResolver).registerInputStreamSupplier(u) { f.inputStream() } }
            }
        }
    }

    private val water = Dial(DialShape.BAR, 10, 40.0, 130.0, 100.0, true)
    private val racing = Skin("a", "Course", "perso", "sombre", 2, Mine(3, 20, DialShape.NEEDLE, DialShape.CURVE), mapOf("k5" to water, "kc" to Dial(max = 6000.0, red = 5000.0)))

    @Test fun gardePartageImporte() {
        val car = Vehicle("r", "Renault", dials = mapOf("k5" to water))
        app.store.update { it.copy(autoStart = false, look = "sport", vehicles = listOf(car), selected = "r") }
        ui.onNodeWithText("Réglages").performClick(); ui.waitForIdle(); tap("Thème et cadrans"); tap("Mes thèmes : garder, partager, importer")
        ui.onNodeWithText("Garder ce thème").performScrollTo().assertIsNotEnabled(); shot("skin_1_vide")
        ui.onNodeWithText("Nom du thème").performTextInput("Piste"); tap("Garder ce thème")
        assertEquals(listOf("Piste" to "sport"), now.skins.map { it.name to it.look }); assertEquals(car.dials, now.skins[0].dials)

        // Le fichier partagé se relit et redonne le même thème
        tap("Piste"); shot("skin_2_ouvert"); tap("Partager")
        val sent = shadowOf(ui.activity).nextStartedActivity.let { @Suppress("DEPRECATION") it.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!! }
        @Suppress("DEPRECATION") val uri = sent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!
        assertEquals("content", uri.scheme); assertNotEquals(0, sent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertEquals(now.skins[0].copy(id = ""), readSkin(app, uri).skin)

        // Un thème reçu d'une autre appli est montré, puis ajouté sur demande
        val from = Uri.parse("content://ailleurs/theme"); val text = racing.file()
        shadowOf(app.contentResolver).registerInputStreamSupplier(from) { text.byteInputStream() }
        fun send() { ui.runOnUiThread { org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(ui.activity, "onNewIntent", org.robolectric.util.ReflectionHelpers.ClassParameter.from(Intent::class.java, Intent(Intent.ACTION_VIEW, from))) }
            ui.waitUntil(10_000) { app.received.value != null }; ui.waitForIdle() }
        ui.onNodeWithText("Direct").performClick(); send()
        ui.onNodeWithText("Thème reçu : Course").assertExists(); assertEquals(1, now.skins.size); assertEquals("sport", now.look); shot("skin_3_recu")
        app.store.update { it.copy(accent = 1) } // apparence jamais gardée
        tap("Ajouter et utiliser")
        assertEquals(listOf("Piste", "Course", "Avant Course"), now.skins.map { it.name }); assertEquals(1, now.skins[2].accent)
        assertEquals(listOf("perso", "sombre", 2, racing.mine, racing.dials), listOf(now.look, now.theme, now.accent, now.mine, now.vehicles[0].dials)); assertNull(app.received.value)
        shot("skin_4_utilise")

        // Reprendre l'ancienne apparence ne la garde pas une seconde fois
        tap("Avant Course"); tap("Utiliser"); assertEquals("sport", now.look); assertEquals(1, now.accent); assertEquals(car.dials, now.vehicles[0].dials); assertEquals(3, now.skins.size)
        // Même thème reçu deux fois, puis un fichier quelconque
        send(); tap("Ajouter à ma liste"); assertEquals("Course 2", now.skins.last().name); assertEquals("sport", now.look)
        shadowOf(app.contentResolver).registerInputStreamSupplier(from) { "bonjour".byteInputStream() }; send()
        ui.onNodeWithText("Ce fichier n'est pas un thème d'OBD2HA.").assertExists(); tap("Compris")
        tap("Course 2"); tap("Supprimer"); ui.onAllNodesWithText("Supprimer").onLast().performClick(); ui.waitForIdle(); assertEquals(3, now.skins.size)
        assertFalse(app.draft.dirty.value)
    }

    @Test fun rienDePersonnel() {
        val s = racing.copy(dials = racing.dials + mapOf("743|222006|Pneu de Camille" to Dial(hue = 3), "|2176|Pneu" to Dial(hue = 4)))
        assertEquals(2, s.kept); val f = s.file(); assertFalse(f, "Camille" in f || "Pneu" in f || "2176" in f)
        assertEquals(setOf("app", "kind", "version", "name", "look", "theme", "accent", "mine", "dials"), JSONObject(f).keys().asSequence().toSet())
        assertEquals(racing.copy(id = ""), Skin.open(f).skin)
        // Les cadrans de PID constructeur ne sont pas perdus en changeant de thème
        val car = Vehicle("m", "Peugeot", dials = mapOf("743|222006|Pneu" to Dial(hue = 3), "k4" to Dial(hue = 5))); val c = Settings(vehicles = listOf(car, Vehicle("n", "Autre", dials = mapOf("k4" to Dial(hue = 6)))))
        val worn = Skins.wear(c, car, racing); assertEquals(racing.dials + ("743|222006|Pneu" to Dial(hue = 3)), worn.vehicles[0].dials); assertEquals(c.vehicles[1], worn.vehicles[1])
        assertTrue(Skins.shown(worn, worn.vehicles[0], racing)); assertEquals(listOf("Avant Course"), worn.skins.map { it.name })
        // Sans voiture choisie : l'apparence seulement
        assertEquals(c.vehicles, Skins.wear(c, null, racing).vehicles)
    }

    @Test fun fichiersDouteux() {
        fun open(change: JSONObject.() -> Unit) = Skin.open(JSONObject(racing.file()).apply(change).toString())
        for (t in listOf("", "[]", "{}", "{\"app\":\"obd2ha\"}", "[".repeat(60_000), "{\"a\":".repeat(10_000), "\u0000PNG")) { val r = Skin.open(t); assertNull(r.skin); assertEquals("Ce fichier n'est pas un thème d'OBD2HA.", r.problem) }
        assertTrue("sauvegarde" in Skin.open(Backup.write(Settings(), false)).problem); assertTrue("plus récente" in open { put("version", 2) }.problem)
        assertEquals("Thème reçu", open { put("name", " \u202E\n ") }.skin!!.name); assertEquals(30, open { put("name", "a".repeat(999)) }.skin!!.name.length)
        val odd = open { put("look", "?"); put("theme", 4); put("accent", -7); put("mine", "x"); put("dials", JSONObject("""{"k5":{"min":9,"max":1},"kc":{"max":1e300},"<b>":{"hue":1},"k4":{"hue":9999,"shape":"zz"},"kd":7}""")) }.skin!!
        assertEquals(listOf("couleurs", "auto", 0, Mine(), mapOf("k4" to Dial(hue = 359))), listOf(odd.look, odd.theme, odd.accent, odd.mine, odd.dials))
        assertEquals(200, open { put("dials", JSONObject().also { o -> for (i in 0 until 900) o.put("k" + i.toString(16), JSONObject()) }) }.skin!!.dials.size)
        assertEquals("OBD2HA a b.json", racing.copy(name = "../a\\b?").fileName); assertEquals("OBD2HA theme.json", racing.copy(name = "???").fileName)
        val big = Uri.parse("content://ailleurs/gros"); shadowOf(app.contentResolver).registerInputStreamSupplier(big) { ByteArray(5_000_000).inputStream() }; assertTrue("trop gros" in readSkin(app, big).problem)
    }

    @Test fun gardesDansLesReglages() {
        val c = Settings(skins = listOf(racing, Skin("b", "Nuit")))
        assertEquals(c, Json.read(Json.write(c))); assertEquals(c.skins, Backup.read(Backup.write(c, false))!!.skins); assertTrue(Json.read("{}").skins.isEmpty())
        assertEquals(listOf("Course", "Course 2"), Skins.keep(c.copy(skins = listOf(racing)), racing.copy(id = "")).skins.map { it.name })
        assertEquals(listOf("a" to "sobre"), Skins.keep(c.copy(skins = listOf(racing)), Skin("", "course", "sobre"), true).skins.map { it.id to it.look })
        val full = Settings(skins = (1..Skin.MAX).map { Skin("$it", "T$it") }); assertEquals(full, Skins.keep(full, Skin("", "x")))
        assertFalse(Skins.unsaved(Settings(), null))
    }
}
