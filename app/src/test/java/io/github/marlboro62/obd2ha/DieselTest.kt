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

/** Voiture diesel qui annonce beaucoup de mesures, dont certaines vides : l'appli entière doit tenir. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "fr-w400dp-h4200dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DieselTest {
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

    /** Réponses d'un diesel : huile à 00, turbo en plusieurs trames, lambda et carburant injecté. */
    private val car = mapOf(0x01 to "83076500", 0x04 to "40", 0x05 to "5A", 0x0B to "64", 0x0C to "0CE4", 0x0D to "00", 0x0F to "3C", 0x10 to "0190", 0x11 to "FF",
        0x1F to "0040", 0x21 to "0000", 0x23 to "0BB8", 0x24 to "80008000", 0x2C to "20", 0x2D to "80", 0x30 to "10", 0x31 to "0400", 0x33 to "64", 0x42 to "0000",
        0x45 to "10", 0x46 to "32", 0x49 to "20", 0x4C to "20", 0x5C to "00", 0x5D to "6900", 0x5E to "0014", 0x61 to "7D", 0x62 to "80", 0x63 to "00E6",
        0x70 to "030FA00D200000000000", 0xA2 to "0100")
    private fun diesel(c: String): String {
        if (c.startsWith("AT")) return when (c) { "ATZ", "ATI" -> "ELM327 v1.5"; "ATRV" -> "14.2V"; "ATDPN" -> "A6"; else -> "OK" }
        if (c == "03") return "43010133"
        if (!c.startsWith("01") || c.length != 4) return "NO DATA"
        val n = c.substring(2).toInt(16)
        val data = if (n % 32 == 0) { var m = 0L; for (k in car.keys) if (k in n + 1..n + 32) m = m or (1L shl (32 - (k - n))); if (car.keys.any { it > n + 32 }) m = m or 1L; "%08X".format(m) } else car[n] ?: return "NO DATA"
        val r = "41" + c.substring(2) + data
        if (r.length <= 14) return r
        return "%03X\r".format(r.length / 2) + (listOf(r.take(12)) + r.drop(12).chunked(14).map { it.padEnd(14, 'A') }).mapIndexed { i, f -> "$i:$f" }.joinToString("\r")
    }

    private fun berline() = serve { c -> val b = StringBuilder(); while (true) { val x = c.getInputStream().read(); if (x < 0) break
        if (x == 13) { c.getOutputStream().write((diesel(b.toString()) + "\r\r>").toByteArray()); b.clear() } else b.append(x.toChar()) } }

    @Test fun connexionDiesel() {
        val ha = maison()
        val port = berline()
        app.store.update { it.copy(url = "http://127.0.0.1:$ha/api/webhook/0123456789abcdef#$KEY", intervalS = 1, gps = false, vehicles = listOf(Vehicle("r", "Berline", LinkType.WIFI, "127.0.0.1:$port", "Wi-Fi"))) }
        val crash = java.util.concurrent.atomic.AtomicReference<Throwable>(); val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> crash.set(e) }
        try {
            ui.mainClock.autoAdvance = false
            val s = service().create().startCommand(0, 1)
            val end = System.currentTimeMillis() + 8_000
            fun turn() { repeat(3) { ui.mainClock.advanceTimeBy(100); shadowOf(android.os.Looper.getMainLooper()).idle() } }
            while (System.currentTimeMillis() < end && crash.get() == null) { turn(); Thread.sleep(100) }
            crash.get()?.let { throw AssertionError("plantage\n" + it.stackTraceToString().take(3000), it) }
            assertEquals(105.0, Live.readings.get("k70")!!.value, 0.0); assertNull(Live.readings.get("k5c"))
            // Écran assez haut pour dessiner toutes les tuiles, puis chaque mesure est ouverte en grand
            shot("diesel")
            for (p in Live.status.value.groups.flatMap { it.pids }.filter { it.key in setOf("k5c", "k70", "k24", "ka2") }) {
                ui.onAllNodesWithText(p.name)[0].performClick(); turn(); ui.onNodeWithText("Fermer").performClick(); turn()
            }
            crash.get()?.let { throw AssertionError("plantage\n" + it.stackTraceToString().take(3000), it) }
            s.destroy()
        } finally { Thread.setDefaultUncaughtExceptionHandler(before) }
    }

    /** Une erreur imprévue pendant la lecture : l'appli reste ouverte, le journal dit où, et la lecture reprend. */
    @Test fun erreurPendantLaLecture() {
        ui.mainClock.autoAdvance = false
        // Un protocole abîmé dans les réglages est refusé avant l'envoi, par une erreur que la lecture n'attend pas
        app.store.update { it.copy(url = "", gps = false, vehicles = listOf(Vehicle("r", "Berline", LinkType.WIFI, "127.0.0.1:${berline()}", "Wi-Fi", protocol = "Z"))) }
        val s = service().create().startCommand(0, 1)
        val end = System.currentTimeMillis() + 10_000
        while (Live.journal.value.none { "Lecture arrêtée par une erreur" in it } && System.currentTimeMillis() < end) Thread.sleep(100)
        assertTrue(Live.journal.value.joinToString("\n"), Live.journal.value.any { "IllegalArgumentException" in it })
        assertTrue(Live.status.value.running); s.destroy()
    }

    @Test fun traceGardee() {
        val f = File.createTempFile("plantage", ".txt"); val c = io.github.marlboro62.obd2ha.data.LastCrash(f, "0.2.50")
        c.write("main", IllegalStateException("essai", ArithmeticException("dedans")))
        val t = c.read(); assertTrue(t[0].startsWith("0.2.50 ")); assertTrue(t.any { "IllegalStateException : essai" in it }); assertTrue(t.any { "Cause : java.lang.ArithmeticException" in it }); assertTrue(t.any { "DieselTest.traceGardee" in it })
        // Une trace d'une autre version ne dit plus rien d'utile
        assertTrue(io.github.marlboro62.obd2ha.data.LastCrash(f, "0.2.51").read().isEmpty()); c.forget(); assertTrue(c.read().isEmpty())
        ui.onNodeWithText("L'appli s'est fermée toute seule").assertDoesNotExist()
        app.crashed.value = true; ui.waitForIdle(); ui.onNodeWithText("L'appli s'est fermée toute seule").assertExists(); shot("plantage")
        ui.onNodeWithText("Compris").performClick(); ui.waitForIdle(); ui.onNodeWithText("L'appli s'est fermée toute seule").assertDoesNotExist()
    }

    private fun maison() = serve { c ->
        val r = c.getInputStream().bufferedReader(); val head = generateSequence { r.readLine() }.takeWhile { it.isNotEmpty() }.toList()
        repeat(head.first { it.startsWith("Content-Length", true) }.substringAfter(':').trim().toInt()) { r.read() }
        c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 23\r\nConnection: close\r\n\r\nOBD2HA existing:Berline".toByteArray()); c.shutdownOutput(); while (c.getInputStream().read() >= 0) Unit
    }

    /** Réponses abîmées, comme en donnent certains adaptateurs : la mesure manque, mais rien ne plante. */
    @Test fun reponsesAbimees() {
        val rnd = java.util.Random(7); val hex = "0123456789ABCDEF"
        for (p in StandardPids.ALL) repeat(400) { k ->
            val answer = "41" + p.request.substring(2) + String(CharArray(rnd.nextInt(24)) { hex[rnd.nextInt(16)] })
            val raw = when (k % 5) { 0 -> answer; 1 -> "00A\r0:$answer\r1:${answer.drop(4)}"; 2 -> "$answer\rSTOPPED"; 3 -> "0:$answer\r00A\r2:"; else -> String(CharArray(rnd.nextInt(40)) { "0123456789ABCDEF:<> \r?R".random(kotlin.random.Random(rnd.nextInt())) }) }
            val e = ElmClient(object : Transport { override fun open() = Unit; override fun close() = Unit; override fun exchange(command: String, timeoutMs: Long) = "$raw\r\r" })
            val v = e.read(p.request)?.let { p.formula!!.eval(it) }
            if (v != null) { assertTrue(v.isFinite()); io.github.marlboro62.obd2ha.ui.display(v, p.unit); Payload.number(v) }
        }
    }
}
