package io.github.marlboro62.obd2ha

import io.github.marlboro62.obd2ha.core.*
import io.github.marlboro62.obd2ha.data.Config
import io.github.marlboro62.obd2ha.data.Report
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class CoreTest {
    private fun f(eq: String, vararg b: Int) = Formula.parse(eq).eval(b)

    private val official by lazy { File("src/main/res/raw/zones.csv").readText(Charsets.ISO_8859_1) }
    private fun at(lat: Double, lon: Double, speed: Double? = 80.0) = Fix(lat, lon, 5.0, null, speed, null, 0)

    /** Chaque lieu est couvert sur la longueur prévue, sans jamais être au centre de façon devinable. */
    @Test fun zonesSansEmplacementExact() {
        val z = Zones.parse(official, "2025-12-30").list
        val rows = official.lines().drop(1).filter { it.isNotBlank() }.map { it.split(';').map(String::trim) }
        assertEquals(rows.size, z.size); assertTrue(z.size > 3000)
        val shifts = rows.zip(z).map { (c, zone) ->
            val real = at(c[4].toDouble(), c[5].toDouble()); val d = at(zone.lat, zone.lon).metersTo(real)
            assertTrue("$c", d <= zone.radius * 0.605)
            // Longueur de route couverte, dans le pire des cas où la route passe au plus loin du centre
            val length = 2 * Math.sqrt(zone.radius * zone.radius - d * d)
            val limit = c[3].toIntOrNull()
            assertTrue("$c $length", length >= 0.99 * when { limit != null && limit >= 110 -> 4000; limit != null && limit > 50 -> 2000; else -> 500 })
            d / zone.radius
        }
        assertTrue("décalées", shifts.average() > 0.3)
        assertEquals("toujours le même décalage", z[5].lat, Zones.parse(official, "x").list[5].lat, 0.0)
    }

    @Test fun entreeDansUneZone() {
        val zones = Zones(listOf(Zone(48.0, 2.0, 1250.0, false), Zone(48.02, 2.0, 1250.0, false), Zone(47.0, 2.0, 2500.0, true)), "")
        val w = ZoneWatch()
        assertFalse(w.step(zones, at(47.95, 2.0), 0)); assertFalse(w.inside)
        assertTrue("entrée", w.step(zones, at(47.995, 2.0), 1_000))
        assertFalse("une seule annonce", w.step(zones, at(48.0, 2.0), 2_000)); assertTrue(w.inside)
        assertFalse("zones qui se touchent", w.step(zones, at(48.02, 2.0), 90_000)); assertTrue(w.inside)
        assertFalse(w.step(zones, at(48.05, 2.0), 120_000)); assertFalse("sortie", w.inside)
        assertTrue("retour", w.step(zones, at(48.02, 2.0), 180_000))
        assertFalse("à l'arrêt", ZoneWatch().step(zones, at(48.0, 2.0, 0.0), 0))
        assertFalse("vitesse inconnue", ZoneWatch().step(zones, at(48.0, 2.0, null), 0))
        assertFalse("petite route près d'une voie rapide", ZoneWatch().step(zones, at(47.0, 2.0, 40.0), 0))
        assertTrue("sur la voie rapide", ZoneWatch().step(zones, at(47.0, 2.0, 110.0), 0))
    }

    @Test fun listeDesZonesMiseAJour() {
        val dir = java.nio.file.Files.createTempDirectory("zones").toFile()
        var body = official; var gets = 0
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        val base = "http://127.0.0.1:${server.address.port}/"
        fun page(path: String, text: () -> String) = server.createContext(path) { x -> gets++; val b = text().toByteArray(Charsets.ISO_8859_1); x.sendResponseHeaders(200, b.size.toLong()); x.responseBody.use { it.write(b) } }
        fun res(url: String, day: String, type: String = "main") = """{"format":"csv","type":"$type","url":"$url","last_modified":"${day}T10:00:00"}"""
        page("/api") { """{"resources":[${res(base + "f/old.csv", "2024-10-18")},${res(base + "f/new.csv", "2026-12-20")},${res("https://ailleurs.example/x.csv", "2027-01-01")},${res(base + "f/doc.csv", "2027-01-01", "documentation")}]}""" }
        page("/f/new.csv") { body }
        server.start()
        try {
            fun source() = ZoneSource(dir, { official.byteInputStream(Charsets.ISO_8859_1) }, base + "api", base + "f/")
            val s = source(); val week = 7 * 86_400_000L; val now = 100 * week
            assertEquals(ZoneSource.BUNDLED, s.zones().day)
            body = "<html>panne</html>"
            assertThrows(java.io.IOException::class.java) { s.refresh(now) }
            assertEquals("la bonne liste reste", ZoneSource.BUNDLED, s.zones().day)
            body = official
            assertTrue(s.refresh(now)); assertEquals("2026-12-20", s.zones().day)
            gets = 0
            assertFalse(s.refresh(now + week - 1)); assertEquals("une fois par semaine", 0, gets)
            assertFalse(s.refresh(now + week)); assertEquals("rien de neuf", 1, gets)
            assertEquals("gardée après redémarrage", "2026-12-20", source().zones().day)
        } finally { server.stop(0); dir.deleteRecursively() }
    }

    @Test fun classementDesMesures() {
        val b = Board(StandardPids.ALL + Reader.VOLTAGE + TripComputer.TRIP_KM)
        assertEquals("kc" to "kd", b.rpm!!.key to b.speed!!.key)
        assertEquals("tension en volts", "V", Reader.VOLTAGE.unit); assertEquals(Kind.POWER, Kind.of(Reader.VOLTAGE))
        assertEquals("k5", b.top.first().key); assertTrue(b.top.size in 2..4)
        assertEquals("aucune mesure perdue", StandardPids.ALL.size + 1, b.top.size + b.groups.values.sumOf { it.size } + 2)
        assertEquals(listOf("k4"), Board(StandardPids.ALL, listOf("k4", "disparu")).top.map { it.key })
    }

    @Test fun codesDefaut() {
        fun bytes(vararg h: String) = h.map(ElmReply::bytes)
        assertEquals(listOf("P0133", "P0420"), Fault.decode(bytes("0201330420"), true))
        assertEquals(emptyList<String>(), Fault.decode(bytes("00"), true))
        assertEquals(listOf("P0133", "C1234", "B0A1F", "U0100"), Fault.decode(bytes("013352348A1F", "C10000000000"), false))
        assertEquals("Catalyseur : efficacité insuffisante", Fault("P0420", Fault.Kind.STORED).text)
        assertEquals("Code propre au constructeur", Fault("P1525", Fault.Kind.STORED).text)
        assertEquals("Description non disponible", Fault("P0999", Fault.Kind.STORED).text)
        val sent = mutableListOf<String>()
        val demo = DemoAdapter().apply { open() }
        val elm = ElmClient(demo) { sent += it.substringAfter("> ").substringBefore(" :") }.apply { start() }
        val r = elm.faults()
        assertEquals(true, r.lamp); assertTrue(r.complete)
        assertEquals(listOf("P0133", "P0420", "P0171"), r.all.map { it.code })
        assertFalse("jamais effacé", "04" in sent)
        // Rien ne peut effacer un code, et une réponse absente n'est pas « aucun code »
        assertThrows(IllegalArgumentException::class.java) { elm.read("04") }
        demo.ignition = false
        elm.faults().let { assertNull(it.stored); assertFalse(it.complete) }
    }

    @Test fun formules() {
        assertEquals(182254.0, f("A*65536+B*256+C", 0x02, 0xC7, 0xEE)!!, 0.0)
        assertEquals(79.0, f("((A*256+B)-2730)/10", 0x0D, 0xC0)!!, 0.0)
        assertEquals(-1.0, f("SIGNED(A)", 255)!!, 0.0)
        assertEquals(-256.0 + 5, f("(SIGNED(Y)*256+Z)", *IntArray(24), 255, 5)!!, 0.0)
        assertEquals(7.0, f("AB", *IntArray(27), 7)!!, 0.0)
        assertEquals(1.0, f("{A:3}", 8)!!, 0.0)
        assertEquals(1.0, f("BIT(A;3)", 8)!!, 0.0)
        assertEquals(-9.0, f("-3^2")!!, 0.0)
        assertEquals(6.0, f("(A&12)>>1", 0x1C)!!, 0.0)
        assertEquals(2.0, f("10-5-3")!!, 0.0)
        assertNull(f("A/B", 1, 0))
        assertNull("réponse trop courte", f("C", 1, 2))
        for (bad in listOf("", "A+", "(A", "VAL{x}", "A B(", "BARO()", "A//")) assertNotNull(bad, Formula.problem(bad))
    }

    @Test fun reponses() {
        assertArrayEquals(intArrayOf(0x1A, 0xF8), ElmReply.data(ElmReply.lines("010C\r41 0C 1A F8 \r\r", "010C"), "010C"))
        val long = "00A\r0:6176010203\r1:0405060708AAAA\r\r"
        assertArrayEquals(null, ElmReply.data(ElmReply.lines("014\r0:617618E61902\r\r", "2176"), "2176"))
        assertEquals(8, ElmReply.data(ElmReply.lines(long, "2176"), "2176")!!.size)
        // Trames de deux calculateurs mêlées : rien plutôt qu'une valeur fausse
        assertNull(ElmReply.data(ElmReply.lines("00A\r0:617601020304\r0:617609090909\r1:0405060708AAAA\r\r", "2176"), "2176"))
        assertNull(ElmReply.data(ElmReply.lines("NO DATA\r\r", "010C"), "010C"))
        assertNull(ElmReply.data(ElmReply.lines("7F2212\r\r", "222006"), "222006"))
        assertArrayEquals("attente puis réponse", intArrayOf(5), ElmReply.data(ElmReply.lines("7F2278\r62200605\r\r", "222006"), "222006"))
        assertEquals(setOf(1, 3, 32), ElmReply.supported(intArrayOf(0xA0, 0, 0, 1), 0))
    }

    @Test fun pidNormalises() {
        for (p in StandardPids.ALL) { assertTrue(p.name, Pid.REQUEST.matches(p.request)); assertNotNull(p.name, p.formula) }
        assertEquals(StandardPids.ALL.size, StandardPids.ALL.map { it.key }.toSet().size)
        assertTrue(StandardPids.ALL.any { it.key == "kc" }) // comme Torque, sans zéro
    }

    @Test fun adresses() {
        assertNull(HaSender.problem("https://ha.exemple.fr/api/webhook/0123456789abcdef#$KEY"))
        assertNull(HaSender.problem(" http://192.168.1.5:8124/api/webhook/0123456789abcdef#$KEY "))
        for (bad in listOf("", "ha.exemple.fr", "https://ha.exemple.fr", "ftp://a/api/webhook/0123456789", "https:///api/webhook/0123456789", "https://ha.exemple.fr/api/webhook/0123456789abcdef", "https://ha.exemple.fr/api/webhook/0123456789abcdef#abc"))
            assertNotNull(bad, HaSender.problem(bad))
    }

    @Test fun nombres() {
        assertEquals("NaN", Payload.number(Double.NaN))
        assertEquals("0.0", Payload.number(0.0))
        assertEquals("182254.0", Payload.number(182254.0))
        assertEquals("49.4086796", Payload.number(49.40867964))
    }

    @Test fun unites() {
        val u = Units(miles = true, fahrenheit = true, pressure = "bar")
        assertEquals(62.137, u.convert(100.0, "km/h").first, 1e-3)
        assertEquals(212.0 to "°F", u.convert(100.0, "°C"))
        assertEquals(1.01, u.convert(101.0, "kPa").first, 1e-9)
        assertEquals(1.011, u.convert(1011.0, "mbar").first, 1e-9)
        assertEquals(2.4 to "bar", u.convert(2.4, "bar"))
        assertEquals(5.0 to "V", u.convert(5.0, "V"))
        assertEquals(101.0 to "kPa", Units().convert(101.0, "kPa"))
    }

    @Test fun alarmes() {
        val pid = StandardPids.ALL.first { it.key == "k5" }
        val a = Alarm("1", "r", "k5", pid.name, "°C", true, 110.0)
        val w = AlarmWatch()
        fun at(now: Long, v: Double, vehicle: String = "r", age: Long = 0) = w.check(listOf(a), vehicle, now) { Reading(pid, v, now - age) }.size
        assertEquals(0, at(1_000, 110.0))
        assertEquals("autre voiture", 0, at(1_500, 120.0, "m"))
        assertEquals("valeur périmée", 0, at(1_600, 120.0, age = 60_000))
        assertEquals("valeur inutilisable", 0, at(1_700, Double.NaN))
        assertEquals(1, at(2_000, 111.0))
        assertEquals("pas de répétition", 0, at(3_000, 115.0))
        assertEquals(0, at(4_000, 100.0))
        assertEquals("moins d'une minute", 0, at(5_000, 111.0))
        assertEquals("toujours trop haut", 1, at(63_000, 111.0))
        assertEquals(0, w.check(listOf(a.copy(enabled = false)), "r", 200_000) { Reading(pid, 200.0, 200_000) }.size)
    }

    @Test fun positionSeule() {
        val f = Fix(49.4, 2.2, 8.0, null, 0.0, null, 0)
        val form = Payload("Renault").position(f)
        assertTrue(form.containsAll(listOf("profileName" to "Renault", "kff1006" to "49.4", "kff1005" to "2.2", "kff1001" to "0.0")))
        val p = PositionPacer()
        assertTrue(p.due(f, 0)); p.sent(f, 0)
        assertFalse("immobile", p.due(f.copy(lat = 49.40005), 5_000))
        assertTrue("bouge", p.due(f.copy(lat = 49.4002), 5_000))
        assertTrue("rappel", p.due(f, 60_000))
    }

    @Test fun journalLisible() {
        val out = mutableListOf<String>()
        val f = ExchangeFilter { out += it }
        repeat(50) { f("> 010C : 410C1AF$it") }
        f("> 010C : NO DATA"); repeat(20) { f("> 010C : NO DATA") }; f("> 010C : 410C1AF8")
        assertEquals(listOf("> 010C : 410C1AF0", "> 010C : 410C1AF1", "> 010C : NO DATA", "> 010C : 410C1AF8"), out)
    }

    /** Un ticket GitHub est public : rien de personnel ne doit y rester. */
    @Test fun ticketGitHub() {
        val c = Config(url = "https://maison.exemple.org/api/webhook/abc#cle", vehicles = listOf(
            Vehicle("1", "Ma Berline", address = "AA:BB:CC:DD:EE:FF", adapterName = "OBD-Paul"), Vehicle("2", "Or", adapterName = "V")),
            sosName = "Camille", sosNumber = "0612345678")
        val vin = "VF1BG0A0525123456".map { "%02X".format(it.code) }.joinToString("")
        val log = listOf("16:34:39  — Ma Berline : connexion à OBD-Paul",
            "16:34:41  Home Assistant : Unable to resolve host \"maison.exemple.org\"", "16:34:42  Failed to connect to /192.168.7.8:8123, AA:BB:CC:DD:EE:FF, 49.41234, a.b@c.fr",
            "16:34:43  > 2181 : 6181$vin", "16:34:44  > 22F190 : 014 | 0:62F190" + vin.take(6) + " | 1:" + vin.substring(6, 20) + " | 2:" + vin.drop(20),
            "16:34:45  > ATRV : 14.2V", "16:34:46  > 010C : 410C0C30", "16:34:47  Limitations : Unable to resolve host \"valhalla1.openstreetmap.de\"", "16:34:48  Moteur à température, Or : À jour")
        val body = Report.body(true, "Camille 06 12 34 56 78", listOf("OBD2HA"), log, c)
        for (s in listOf("Berline", "Paul", "maison", "192.168", "AA:BB", "49.41", "a.b@", "VF1", vin.take(6), "Camille", "06 12", "0612")) assertFalse("$s dans\n$body", s in body)
        for (s in listOf("16:34:39  — (voiture 1) : connexion à (adaptateur)", "> 2181 : (numéro masqué)", "> 22F190 : (numéro masqué)", "> ATRV : 14.2V", "> 010C : 410C0C30", "valhalla1.openstreetmap.de", "Moteur à température, (voiture 2)")) assertTrue("$s absent de\n$body", s in body)

        fun part(url: String, name: String) = java.net.URLDecoder.decode(url.substringAfter("$name=").substringBefore("&"), "UTF-8")
        val (url, whole) = Report.link(true, "  Mesures\nfigées ", "Après une coupure", listOf("OBD2HA"), log, c)
        assertTrue(whole); assertTrue(url.startsWith("https://github.com/Marlboro62/obd2-home-assistant/issues/new?title="))
        assertEquals("[bug] Mesures figées", part(url, "title")); assertTrue("410C0C30" in part(url, "body"))
        val (long, all) = Report.link(true, "x", "é".repeat(3000), listOf("OBD2HA"), List(500) { "ligne $it " + "F".repeat(500) }, c)
        assertFalse(all); assertTrue("${long.length}", long.length <= Report.MAX_URL); assertTrue("- OBD2HA" in part(long, "body"))
        val (many, _) = Report.link(true, "x", "y", listOf("OBD2HA"), List(500) { "16:00:00  > 010C : 410C0C$it" }, c)
        assertTrue(many.length <= Report.MAX_URL); assertTrue("410C0C499" in part(many, "body")); assertFalse("410C0C0\n" in part(many, "body"))
        val (idea, _) = Report.link(false, "Thème bleu", "Pour la nuit", listOf("OBD2HA"), log, c)
        assertEquals("[request] Thème bleu", part(idea, "title")); assertFalse("Journal" in part(idea, "body"))
    }

    @Test fun lectureSeule() {
        val elm = ElmClient(DemoAdapter().apply { open() })
        for (bad in listOf("04", "2F1234", "3101", "2E2006", "14FF", "2101", "222006", "22F190")) {
            assertThrows(bad, IllegalArgumentException::class.java) { elm.read(bad) }
        }
    }

    @Test fun correctionDUneSondeInutilisee() {
        val p = StandardPids.ALL.single { it.key == "k15" }; fun v(b: Int) = p.formula!!.eval(intArrayOf(87, b))
        assertNull(v(255)); assertEquals(98.4375, v(254)!!, 1e-9); assertEquals(0.0, v(128)!!, 1e-9); assertEquals(-3.90625, v(123)!!, 1e-9); assertEquals(-100.0, v(0)!!, 1e-9)
        assertEquals(0.435, StandardPids.ALL.single { it.key == "kff1215" }.formula!!.eval(intArrayOf(87, 255))!!, 1e-9)
    }

    private fun std(key: String, vararg b: Int) = StandardPids.ALL.first { it.key == key }.formula!!.eval(b)

    /** Relevé sur un Berlingo diesel : l'huile est annoncée, mais la voiture répond toujours 00. */
    @Test fun huileSansSonde() {
        assertNull(std("k5c", 0)); assertEquals(50.0, std("k5c", 90)!!, 0.0); assertEquals(-39.0, std("k5c", 1)!!, 0.0)
    }

    @Test fun mesuresAjoutees() {
        assertEquals(1.0, std("k24", 0x80, 0, 0x40, 0)!!, 0.0)
        assertEquals(150.0, std("k70", 3, 0x12, 0x80, 0x12, 0xC0, 0, 0, 0, 0, 0)!!, 0.0)
        assertNull(std("k70", 1, 0x12, 0x80, 0, 0, 0, 0, 0, 0, 0))
        assertEquals(10.0, std("ka2", 1, 0x40)!!, 0.0)
        assertEquals("un code par mesure", StandardPids.ALL.size, StandardPids.ALL.map { it.key }.toSet().size)
    }

    @Test fun adresseLocale() {
        for (h in listOf("192.168.1.10:8123", "10.0.0.4", "172.20.1.2", "homeassistant.local:8123", "homeassistant", "[fd12::1]:8123")) assertTrue(h, HaSender.local("http://$h/api/webhook/abcdefgh#cle"))
        for (h in listOf("abc.ui.nabu.casa", "ha.exemple.fr", "172.32.1.2", "100.64.0.1")) assertFalse(h, HaSender.local("https://$h/api/webhook/abcdefgh#cle"))
        assertFalse(HaSender.local("n'importe quoi"))
    }
}

const val KEY = "cle-de-test-0123456789-0123456789-abcdef"
