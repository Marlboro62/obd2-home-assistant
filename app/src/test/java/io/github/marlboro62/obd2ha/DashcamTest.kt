package io.github.marlboro62.obd2ha

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.github.marlboro62.obd2ha.core.*
import io.github.marlboro62.obd2ha.data.Backup
import io.github.marlboro62.obd2ha.data.Config
import io.github.marlboro62.obd2ha.data.Json
import io.github.marlboro62.obd2ha.service.CamState
import io.github.marlboro62.obd2ha.service.report
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress

/** Boucle de la dashcam, détection des chocs et envois, face à de faux serveurs. */
class DashcamTest {
    private lateinit var dir: File
    private lateinit var server: HttpServer
    private val seen = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val base get() = "http://127.0.0.1:${server.address.port}"

    @Before fun begin() { dir = kotlin.io.path.createTempDirectory("dashcam").toFile(); server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0) }
    @After fun end() { server.stop(0); dir.deleteRecursively() }

    private fun serve(answer: (HttpExchange, ByteArray) -> Pair<Int, String>) {
        server.createContext("/") { x ->
            val body = x.requestBody.readBytes(); seen += "${x.requestMethod} ${x.requestURI}"
            val (code, text) = answer(x, body); val b = text.toByteArray()
            x.sendResponseHeaders(code, if (b.isEmpty() || x.requestMethod == "HEAD") -1 else b.size.toLong()); if (b.isNotEmpty() && x.requestMethod != "HEAD") x.responseBody.write(b); x.close()
        }
        server.start()
    }
    private fun video(name: String = "v.mp4", bytes: Int = 200_000) = File(dir, name).apply { writeBytes(ByteArray(bytes) { it.toByte() }) }
    private inline fun <reified T : Throwable> refused(text: String, noinline block: () -> Unit) { val e = assertThrows(T::class.java) { block() }; assertTrue("${e.message}", text in e.message.orEmpty()) }

    @Test fun boucleEtProtection() {
        val c = Clips(dir)
        fun clip(s: Int, keep: Boolean = false) = c.finish(c.begin("Laguna / 2", 1_766_000_000_000 + s * 180_000L).apply { writeBytes(ByteArray(100)) }, keep)!!
        val a = clip(0); val b = clip(1, true); val d = clip(2); val e = clip(3)
        assertTrue(a.name, a.name.endsWith("_Laguna---2.mp4") && b.name.endsWith("_gardee.mp4"))
        assertEquals(listOf(a, b, d, e), c.list().map { it.file })
        c.sent(d); c.trim(300) // la séquence déjà envoyée part avant la plus ancienne
        assertEquals(listOf(a, b, e), c.list().map { it.file })
        c.trim(0); assertEquals(listOf(b), c.list().map { it.file })
        // Protéger ou libérer garde la trace de l'envoi
        c.sent(b); val free = c.keep(b, false); assertFalse(b.exists()); assertTrue(c.list().single().let { it.sent && !it.kept })
        assertEquals(free, c.current(b)); assertEquals(free, c.keep(free, false))
        // Reste d'une coupure
        c.begin("x", 0).writeBytes(ByteArray(5)); c.clean(); assertEquals(1, c.list().size); assertTrue(dir.listFiles()!!.none { it.name.endsWith(".part") })
        assertNull(c.finish(c.begin("x", 0).apply { createNewFile() }, false))
        c.delete(free); assertEquals(0, dir.listFiles()!!.size)
    }

    @Test fun momentsAGarder() {
        val g = Guard(); g.mark(100_000)
        assertTrue(g.keeps(0, 90_000)); assertTrue(g.keeps(90_000, 200_000)); assertFalse(g.keeps(0, 80_000)); assertFalse(g.keeps(120_000, 300_000))
        // Choc : 4 g pendant 100 ms ; un pic de 20 ms du même niveau ne compte pas
        val s = ShockWatch(2 * 9.81); var t = 1_000L; fun feed(x: Double, ms: Int) = (0 until ms / 20).map { t += 20; s.step(x, 0.0, 0.0, t) }.any { it }
        assertFalse(feed(0.0, 500)); assertFalse(feed(39.0, 20)); assertFalse(feed(0.0, 500)); assertTrue(feed(39.0, 100)); assertFalse(feed(39.0, 100))
        feed(0.0, 11_000); assertTrue(feed(-39.0, 100))
        // Freinages : 9 m/s² oui, 4 m/s² non, valeur fausse à zéro non
        fun brake(ms2: Double): Boolean { val b = BrakeWatch(); return (0..20).map { b.add(it * 200L, maxOf(0.0, 100 - ms2 * 3.6 * 0.2 * it)) }.any { it } }
        assertTrue(brake(9.0)); assertFalse(brake(4.0))
        val b = BrakeWatch(); assertFalse((0..10).map { b.add(it * 200L, 90.0) }.any { it }); assertFalse(b.add(2_200, 0.0)); assertFalse((12..20).map { b.add(it * 200L, 0.0) }.any { it })
    }

    @Test fun finDuTrajet() {
        val e = EngineWatch(120_000)
        assertTrue(e.step(null, null, 1_000)); assertTrue(e.step(null, null, 900_000)) // jamais vu tourner
        assertTrue(e.step(800.0, 0.0, 1_000_000)); assertTrue(e.step(0.0, 0.0, 1_100_000)) // feu rouge
        assertFalse(e.step(0.0, 0.0, 1_121_000)); assertTrue(e.step(900.0, null, 1_130_000))
        assertTrue(e.step(null, 60.0, 1_300_000)); assertFalse(e.step(null, null, 1_430_000)) // Bluetooth perdu en roulant
    }

    @Test fun adressesEtSauvegarde() {
        val w = Cloud(CloudKind.WEBDAV, "https://nas.exemple.fr:5006/video", "moi", "SECRET")
        assertNull(w.problem()); assertNull(w.copy(url = "http://192.168.1.5:5005/v").problem()); assertNull(w.copy(url = "http://nas:5005").problem())
        for (bad in listOf("http://nas.exemple.fr/v", "http://8.8.8.8", "http://192.168.1.5.exemple.fr", "nas", "ftp://nas")) assertNotNull(bad, w.copy(url = bad).problem())
        assertNotNull(w.copy(secret = "").problem()); assertNotNull(w.copy(kind = CloudKind.S3).problem()); assertNotNull(Cloud().problem())
        assertEquals(w, w.to(CloudKind.WEBDAV)); assertEquals(Cloud(CloudKind.S3, mobile = true), w.copy(mobile = true).to(CloudKind.S3))
        assertEquals(listOf("a", "b"), w.copy(folder = "/a/../b/").folders)
        val c = Config(cam = true, camSound = true, camGb = 20, camShock = 3.0, cloud = w.copy(bucket = "b", region = "r", mobile = true, delete = true))
        assertEquals(c, Json.read(Json.write(c))); assertFalse(Config().cam || Config().camSound)
        val text = Backup.write(c, false); assertFalse("SECRET" in text)
        assertEquals("SECRET", Backup.restore(c, Backup.read(text)!!).cloud.secret)
        assertEquals("", Backup.restore(Config(), Backup.read(text)!!).cloud.secret)
        // Un mot de passe ne suit pas une adresse changée
        assertEquals("", Backup.restore(c.copy(cloud = c.cloud.copy(url = "https://autre.fr")), Backup.read(text)!!).cloud.secret)
    }

    @Test fun webdav() {
        val store = mutableMapOf<String, ByteArray>(); val folders = mutableSetOf("/video"); var cut = false; var sizes = true; var lost = false
        serve { x, body ->
            val p = x.requestURI.path
            when {
                x.requestHeaders.getFirst("Authorization") != okhttp3.Credentials.basic("moi", "é") && x.requestHeaders.getFirst("Authorization") != okhttp3.Credentials.basic("moi", "é", Charsets.UTF_8) -> 401 to ""
                x.requestMethod == "MKCOL" -> if (p.substringBeforeLast('/') !in folders) 409 to "" else if (folders.add(p)) 201 to "" else 405 to ""
                x.requestMethod == "PUT" -> { store[p] = if (cut) body.copyOf(10) else body; 201 to "" }
                x.requestMethod == "HEAD" -> if (!sizes) 200 to "" else { x.responseHeaders.add("Content-Length", "${store[p]?.size}"); 200 to "" }
                x.requestMethod == "PROPFIND" -> if (lost) 404 to "" else 207 to "<D:multistatus><D:getcontentlength>${store[p]?.size}</D:getcontentlength></D:multistatus>"
                x.requestMethod == "GET" -> 200 to String(store[p] ?: ByteArray(0))
                else -> { store.remove(p); 204 to "" }
            }
        }
        val c = Cloud(CloudKind.WEBDAV, "$base/video/", "moi", "é", folder = "OBD2HA/Ma voiture"); val f = video()
        WebDav(c).check(); assertTrue(store.isEmpty())
        val steps = mutableListOf<Long>(); WebDav(c).send(f, "v.mp4") { steps += it }
        assertArrayEquals(f.readBytes(), store["/video/OBD2HA/Ma voiture/v.mp4"]); assertEquals(200_000L, steps.last())
        refused<Refused>("mot de passe") { WebDav(c.copy(secret = "non")).check() }
        refused<Refused>("introuvable") { WebDav(c.copy(url = "$base/autre")).check() }
        sizes = false; WebDav(c).check(); WebDav(c).send(f, "v.mp4")
        lost = true; refused<Refused>("ne confirme pas") { WebDav(c).send(f, "v.mp4") }; sizes = true; lost = false
        cut = true; refused<IOException>("incomplet") { WebDav(c).send(f, "v.mp4") }
        refused<IOException>("") { WebDav(c) { true }.send(f, "v.mp4") }
        val port = server.address.port; server.stop(0); refused<IOException>("Serveur injoignable") { WebDav(c.copy(url = "http://127.0.0.1:$port/video")).check() }
    }

    /** Un NAS dont l'adresse s'arrête avant /webdav renvoie tout vers sa page d'accueil. */
    @Test fun pageAccueil() {
        var turn = true
        serve { x, _ -> if (turn && x.requestURI.path != "/") { x.responseHeaders.add("Location", "$base/"); 302 to "" } else 200 to "<html>accueil</html>" }
        val f = video(); val w = Cloud(CloudKind.WEBDAV, base, "moi", "x", folder = "OBD2HA"); val s = w.copy(kind = CloudKind.S3, bucket = "b", region = "r")
        for (r in listOf(WebDav(w), WebDav(w.copy(folder = "")), S3(s))) { refused<Refused>("renvoie ailleurs") { r.check() }; refused<Refused>("renvoie ailleurs") { r.send(f, "v.mp4") } }
        // Une page qui répond oui à tout ne passe pas non plus
        turn = false
        for (r in listOf(WebDav(w), S3(s))) { refused<IOException>("") { r.check() }; refused<IOException>("") { r.send(f, "v.mp4") } }
    }

    @Test fun tropLourd() {
        serve { x, _ -> if (x.requestMethod == "PUT") 413 to "" else 405 to "" }
        refused<Refused>("trop lourde") { WebDav(Cloud(CloudKind.WEBDAV, base, "moi", "x")).send(video(), "v.mp4") }
    }

    @Test fun toutRenvoyer() {
        val c = Clips(dir); val f = c.finish(c.begin("SLK", 0).apply { writeText("a") }, true)!!
        c.sent(f); assertTrue(c.list().single().sent); c.forget(); assertFalse(c.list().single().sent); assertTrue(f.exists() && c.list().single().kept)
    }

    @Test fun signatureAmazon() {
        // Exemple publié par Amazon dans la documentation de « Signature Version 4 »
        val h = sortedMapOf("host" to "examplebucket.s3.amazonaws.com", "range" to "bytes=0-9", "x-amz-content-sha256" to "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", "x-amz-date" to "20130524T000000Z")
        val s = S3.sign("GET", "/test.txt", h, h.getValue("x-amz-content-sha256"), "us-east-1", "AKIAIOSFODNN7EXAMPLE", "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY")
        assertTrue(s, s.endsWith("SignedHeaders=host;range;x-amz-content-sha256;x-amz-date,Signature=f0e8bdb87c964420e857bd35b5d6ed310bd44f0170aba48dd91039c6036bdb41"))
    }

    @Test fun amazon() {
        var got = ByteArray(0); var error = ""; var tag = true
        serve { x, body ->
            // Le serveur refait la signature d'après ce qu'il reçoit vraiment
            val h = java.util.TreeMap(listOf("host", "x-amz-content-sha256", "x-amz-date").associateWith { x.requestHeaders.getFirst(it) })
            val right = S3.sign(x.requestMethod, x.requestURI.rawPath, h, "UNSIGNED-PAYLOAD", "eu-west-3", "CLE", "SECRET")
            when { error.isNotEmpty() -> 403 to "<Error><Code>$error</Code></Error>"; x.requestHeaders.getFirst("Authorization") != right -> 403 to "<Error><Code>SignatureDoesNotMatch</Code></Error>"; else -> { if (x.requestMethod == "PUT") { got = body; if (tag) x.responseHeaders.add("ETag", "\"a\"") }; 200 to "" } }
        }
        val c = Cloud(CloudKind.S3, base, "CLE", "SECRET", "videos", "eu-west-3", "Été (1)"); val f = video()
        S3(c).check(); S3(c).send(f, "v é.mp4"); assertArrayEquals(f.readBytes(), got)
        assertEquals("PUT /videos/%C3%89t%C3%A9%20%281%29/v%20%C3%A9.mp4", seen.last())
        refused<Refused>("clé secrète refusée") { S3(c.copy(secret = "x")).check() }
        tag = false; refused<Refused>("ne confirme pas") { S3(c).send(f, "v.mp4") }; tag = true
        error = "AccessDenied"; refused<Refused>("pas le droit") { S3(c).check() }; error = "NoSuchBucket"; refused<Refused>("Compartiment") { S3(c).check() }
    }

    @Test fun googleDrive() {
        var got = ByteArray(0); var made = 0; var error: Pair<Int, String>? = null
        serve { x, body ->
            val p = x.requestURI.path; val q = x.requestURI.query.orEmpty()
            when {
                error != null -> error!!
                p == "/session" -> { got = body; 200 to """{"id":"v","size":"${body.size}"}""" }
                x.requestHeaders.getFirst("Authorization") != "Bearer jeton" -> 401 to "{}"
                p == "/upload/drive/v3/files" -> { assertTrue(String(body), "\"parents\":[\"d1\"]" in String(body) && x.requestHeaders.getFirst("X-Upload-Content-Length") == "200000"); x.responseHeaders.add("Location", "$base/session"); 200 to "" }
                x.requestMethod == "GET" -> { assertTrue(q, "name = 'L\\'auto'" in q && "'root' in parents" in q); 200 to if (made == 0) """{"files":[]}""" else """{"files":[{"id":"d1"}]}""" }
                else -> { made++; 200 to """{"id":"d1"}""" }
            }
        }
        val c = Cloud(CloudKind.DRIVE, folder = "L'auto"); val f = video(); val d = DriveRemote(c, { "jeton" }, api = base)
        d.send(f, "v.mp4"); d.send(f, "w.mp4"); assertEquals(1, made); assertArrayEquals(f.readBytes(), got)
        refused<Refused>("Connecte à nouveau") { DriveRemote(c, { "vieux" }, api = base).check() }
        error = 403 to """{"error":{"errors":[{"reason":"storageQuotaExceeded"}]}}"""; refused<Refused>("Plus de place") { d.send(f, "v.mp4") }
        error = 403 to """{"error":{"errors":[{"reason":"userRateLimitExceeded"}]}}"""; val e = assertThrows(IOException::class.java) { d.send(f, "v.mp4") }; assertFalse(e is Refused)
    }

    @Test fun reglagesDeLaCamera() {
        val ranges = listOf(15 to 30, 30 to 30, 7 to 60, 60 to 60, 15 to 15, 120 to 120)
        assertEquals(listOf(30, 60), Ability.rates(ranges, 60.0)); assertEquals(listOf(30), Ability.rates(ranges, 30.0)); assertEquals(listOf(30), Ability.rates(emptyList(), 60.0))
        assertEquals(60 to 60, Ability.range(ranges, 60)); assertEquals(30 to 30, Ability.range(ranges, 30)); assertNull(Ability.range(ranges, 24))
        val a = Ability(mapOf(Definition.UHD to listOf(30), Definition.FHD to listOf(30, 60), Definition.SD to listOf(30)))
        assertEquals(Definition.UHD, a.best)
        assertEquals(Lens(Definition.UHD, 30), a.closest(Lens(Definition.UHD, 60))); assertEquals(Lens(Definition.FHD, 60), a.closest(Lens(Definition.FHD, 60)))
        assertEquals(Lens(Definition.SD, 30), a.closest(Lens(Definition.HD, 60)))
        assertEquals(Lens(Definition.FHD, 30), Ability(mapOf(Definition.FHD to listOf(30))).closest(Lens(Definition.SD, 60)))
        val c = Config(camFront = true, camSport = true, camBackLens = Lens(Definition.UHD, 60), camFrontLens = Lens(Definition.FHD, 30))
        assertEquals(c, Json.read(Json.write(c))); assertEquals(Definition.FHD, c.camLens.definition)
        // Réglage 1080p de la 0.2.21
        assertEquals(Lens(Definition.FHD, 30), Json.read("""{"camHd":true}""").camBackLens)
    }

    @Test fun etatPourHomeAssistant() {
        fun r(s: CamState, on: Boolean = true) = s.report(on, listOf(Cloud())).map { it.second }.takeLast(3)
        assertEquals(listOf("cam_on", "backup", "host", "host2", "host3", "cam", "mic", "cam_info"), CamState().report(true, listOf(Cloud())).map { it.first })
        fun sent(c: Cloud, on: Boolean = true) = CamState().report(on, listOf(c)).take(3).map { it.second }
        assertEquals(listOf("0", "0", "none"), sent(Cloud(), false)); assertEquals(listOf("1", "1", "drive"), sent(Cloud(CloudKind.DRIVE))); assertEquals(listOf("1", "0", "drive"), sent(Cloud(CloudKind.DRIVE, auto = false)))
        val w = Cloud(CloudKind.WEBDAV, "https://nas.exemple.fr:5006/v", "moi", "SECRET", "b", "r")
        assertEquals(listOf("synology", "synology", "webdav", "none"), listOf(w, w.copy(url = "https://moi.synology.me/v"), w.copy(url = "https://nuage.fr/dav"), w.copy(secret = "")).map { it.host })
        assertEquals(listOf("amazon_s3", "s3"), listOf("https://s3.eu-west-3.amazonaws.com", "https://s3.fr-par.scw.cloud").map { w.copy(kind = CloudKind.S3, url = it).host })
        val usb = Cloud(CloudKind.USB, "content://fournisseur/tree/ABCD-1234%3AVideos")
        assertEquals(listOf("1", "synology", "usb", "none"), CamState().report(true, listOf(w.copy(auto = false), Cloud(), usb)).map { it.second }.subList(1, 5))
        assertTrue(CamState().report(true, listOf(usb)).none { "ABCD" in it.second })
        assertTrue(CamState().report(true, listOf(w)).none { "exemple" in it.second || "moi" in it.second || "SECRET" in it.second })
        assertEquals(listOf("0", "0", "Désactivée dans l'appli"), r(CamState(), false))
        assertEquals(listOf("1", "1", "720p"), r(CamState("720p", true, 5, sound = true))); assertEquals(listOf("1", "0", "720p"), r(CamState("720p", true, 5)))
        assertEquals(listOf("0", "0", "Moteur éteint"), r(CamState(sound = true, problem = "Moteur éteint")))
    }

    @Test fun telephoneSansDashcam() {
        val drive = listOf(Cloud(CloudKind.DRIVE))
        assertTrue(Config().camSilent); assertTrue(Config(camTold = Config().camState).camSilent)
        assertFalse(Config(cam = true).camSilent); assertFalse(Config(cloud = drive[0]).camSilent)
        // Tout vient d'être coupé : il faut le dire une fois
        assertFalse(Config(camTold = Config(cam = true, cloud = drive[0]).camState).camSilent)
    }

    @Test fun batterieFaible() {
        val b = BatteryWatch()
        assertFalse(b.step(null, false)); assertFalse(b.step(16, false)); assertTrue(b.step(15, false))
        assertTrue("pas de va-et-vient", b.step(17, false)); assertFalse("branché", b.step(15, true)); assertTrue("débranché", b.step(15, false)); assertFalse(b.step(20, false))
        assertFalse(b.step(6, true)); assertTrue("branché mais presque vide", b.step(5, true)); assertTrue(b.step(7, true)); assertFalse(b.step(8, true))
        assertEquals("Batterie du téléphone faible", CamState(problem = "Batterie du téléphone faible").report(true, listOf(Cloud())).last().second)
    }

    @Test fun conducteur() {
        val c = Config(driver = " Camille "); assertEquals("Mercedes Camille", c.crew("Mercedes")); assertEquals("Mercedes", Config().crew("Mercedes")); assertEquals("Camille", c.crew(""))
        assertEquals("Camille", Json.read(Json.write(Config(driver = "Camille"))).driver); assertEquals("", Json.read("{}").driver)
        assertTrue(Clips(dir).begin(c.crew("Mercedes"), 0).name.endsWith("_Mercedes-Camille.part"))
        // La sauvegarde d'un téléphone ne donne pas son conducteur à l'autre
        val saved = Backup.read(Backup.write(Config(driver = "Camille"), false))!!
        assertEquals("Louise", Backup.restore(Config(driver = "Louise"), saved).driver); assertEquals("", Backup.restore(Config(), saved).driver)
    }
}
