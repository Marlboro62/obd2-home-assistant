package io.github.marlboro62.obd2ha

import io.github.marlboro62.obd2ha.core.*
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

    @Test fun marqueReconnue() {
        fun of(name: String, brand: String = "") = Brand.of(Vehicle("x", name, brand = brand))
        assertEquals(Brand.RENAULT, of("Renault")); assertEquals(Brand.RENAULT, of("Laguna 3")); assertEquals(Brand.MERCEDES, of("Mercedes-Benz SLK"))
        assertEquals(Brand.CITROEN, of("citroën C3")); assertEquals(Brand.VOLKSWAGEN, of("Ma VW")); assertEquals(Brand.LAND, of("Land-Rover"))
        assertEquals("la marque avant le modèle", Brand.DACIA, of("Espace Dacia"))
        assertNull("mot entier", of("Seattle")); assertNull(of("Minibus")); assertNull(of("Titine"))
        assertEquals("choix dans la fiche", Brand.AUDI, of("Titine", "audi")); assertNull(of("Renault", Brand.NONE))
        val logos = File("src/main/res/raw/logos.txt").readLines().map { it.substringBefore(';') }
        assertEquals("un logo par marque", Brand.entries.map { it.id }, logos)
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

    @Test fun excesDeVitesse() {
        val w = SpeedWatch()
        assertFalse(w.step(60.0, 50, 0)); assertFalse("le temps de ralentir", w.over)
        assertTrue("annonce", w.step(60.0, 50, 2_000)); assertTrue(w.over)
        assertFalse("une seule fois", w.step(61.0, 50, 3_000)); assertTrue(w.over)
        assertFalse(w.step(51.0, 50, 4_000)); assertTrue("encore au-dessus", w.over)
        assertFalse(w.step(50.0, 50, 5_000)); assertFalse("revenu à la limite", w.over)
        assertFalse(w.step(52.0, 50, 6_000)); assertFalse(w.step(52.0, 50, 9_000)); assertFalse("tolérance", w.over)
        assertFalse(w.step(60.0, 50, 10_000)); assertFalse("pas répété aussitôt", w.step(60.0, 50, 12_000)); assertTrue(w.over)
        assertFalse("nouveau panneau", w.step(60.0, 30, 13_000)); assertFalse(w.over)
        assertTrue("autre limite, autre annonce", w.step(60.0, 30, 15_000))
        assertFalse(w.step(60.0, null, 16_000)); assertFalse("route inconnue", w.over)
    }

    @Test fun graduations() {
        fun s(a: Double, b: Double, parts: Int = 6) = io.github.marlboro62.obd2ha.ui.step(b - a, parts)
        assertEquals(1.0, s(0.0, 7.0, 8), 1e-9); assertEquals(40.0, s(0.0, 240.0), 1e-9); assertEquals(20.0, s(40.0, 140.0), 1e-9); assertEquals(2.0, s(8.0, 16.0), 1e-9)
        val eau = io.github.marlboro62.obd2ha.ui.Scale.of("Laguna Temp liquide refroidissement", "°C")!!
        assertEquals(0.5f, eau.share(90.0), 1e-6f); assertEquals(0f, eau.share(Double.NaN), 0f); assertEquals(1f, eau.share(900.0), 0f)
        val f = eau.convert(Units(fahrenheit = true), "°C"); assertEquals(104.0, f.min, 1e-9); assertEquals(230.0, f.red!!, 1e-9); assertTrue(s(f.min, f.max) in 20.0..50.0)
        assertNull(io.github.marlboro62.obd2ha.ui.Scale.of("Correction carburant court terme", "%"))
    }

    @Test fun baremeDesExces() {
        fun p(speed: Int, limit: Int) = Speeding(speed, limit, true).penalty
        assertEquals("Amende de 135 €", p(54, 50)); assertEquals("Amende de 68 €", p(84, 80))
        assertEquals("Amende de 135 € et 1 point", p(60, 50)); assertEquals("Amende de 135 € et 1 point", p(49, 30)); assertEquals("Amende de 68 € et 1 point", p(149, 130))
        assertEquals("Amende de 135 € et 2 points", p(100, 80)); assertTrue("3 points" in p(110, 80)); assertTrue("4 points" in p(129, 80))
        assertTrue(p(130, 80).startsWith("Délit : 6 points")); assertTrue(p(100, 50).startsWith("Délit"))
        assertEquals("barème français seulement", "", Speeding(80, 50, false).penalty)
    }

    @Test fun derniersPoints() {
        val t = Trace(); fun p(lat: Double, s: Int, acc: Double = 5.0) = Fix(lat, 2.0, acc, null, 50.0, null, s * 1000L)
        for (i in 0..9) t.add(p(48.0 + i * 0.0003, i * 2)); assertEquals(5, t.points.size); assertEquals(48.0027, t.points.last().lat, 1e-9)
        t.add(p(48.00271, 19)); assertEquals("à l'arrêt", 48.0027, t.points.last().lat, 1e-9)
        t.add(p(48.0035, 20, 80.0)); assertEquals("trop imprécis", 48.0027, t.points.last().lat, 1e-9)
        t.add(p(48.2, 21)); assertEquals("saut", 1, t.points.size)
    }

    @Test fun limitationDeLaRoute() {
        var edge = ""; var kind = "matched"; var country = "FR"; var urban = "true"; var status = 200; var asked = ""; var ign = 0
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        fun reply(x: com.sun.net.httpserver.HttpExchange, s: String) { val b = s.toByteArray(); x.sendResponseHeaders(status, b.size.toLong()); x.responseBody.use { it.write(b) } }
        server.createContext("/m") { x ->
            asked = x.requestBody.reader().readText()
            reply(x, """{"edges":[{"speed_limit":130},{$edge,"end_node":{"admin_index":0}}],"matched_points":[{"type":"matched","edge_index":0},{"type":"$kind","edge_index":1,"distance_from_trace_point":3.1}],"admins":[{"country_code":"$country"}]}""")
        }
        // La route la plus proche décide, pas le sentier qui la longe
        server.createContext("/ign") { x -> ign++; reply(x, """{"features":[{"properties":{"nature":"Sentier","urbain":${urban != "true"}},"geometry":{"coordinates":[[2.0,47.9],[2.0,48.1]]}},{"properties":{"nature":"Route à 1 chaussée","urbain":${urban != "true"}},"geometry":{"coordinates":[[2.0003,47.9,1],[2.0003,48.1,1]]}},{"properties":{"nature":"Route à 1 chaussée","urbain":$urban},"geometry":{"coordinates":[[2.0001,47.9,1],[2.0001,48.1,1]]}}]}""") }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"; val s = LimitSource("$base/m", "$base/ign")
            fun find() = s.find(listOf(at(47.9995, 2.0), at(48.0, 2.0)))
            edge = """"speed_limit":30,"names":["Rue Basse"],"use":"road","road_class":"residential""""
            assertEquals(Road(30, "Rue Basse", false, true), find()); assertEquals("panneau connu", 0, ign)
            assertTrue(asked, "\"lat\":47.9995" in asked && "map_snap" in asked)
            country = "BE"; assertEquals(false, find()?.france)
            edge = """"use":"road","road_class":"unclassified""""; assertNull("règle générale de France seulement", find())
            country = "FR"; assertEquals(Road(50, "", true, true), find()); urban = "false"; assertEquals(80, find()?.limit)
            edge = """"use":"living_street","road_class":"service_other""""; assertEquals(20, find()?.limit)
            edge = """"use":"road","road_class":"motorway""""; assertEquals(130, find()?.limit)
            edge = """"use":"ramp","road_class":"motorway""""; assertNull("bretelle", find())
            edge = """"use":"parking_aisle","road_class":"service_other""""; assertNull("parking", find())
            edge = """"speed_limit":50,"use":"road","road_class":"primary""""; kind = "unmatched"; assertNull("hors route", find())
            status = 400; assertNull("aucune route", find())
            status = 429; assertThrows(java.io.IOException::class.java) { find() }
        } finally { server.stop(0) }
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
        fun p(n: String, u: String) = Pid.custom(n, n, "2101", "A", u)
        for ((n, u, k) in listOf(Triple("SLK Sonde O2 amont", "V", Kind.FUEL), Triple("SLK Tension batterie", "V", Kind.POWER), Triple("SLK Pedale accelerateur", "V", Kind.ENGINE),
            Triple("SLK Temp huile", "°C", Kind.TEMP), Triple("SLK Debit air HFM", "kg/h", Kind.AIR), Triple("SLK Vitesse essieu avant", "km/h", Kind.ROAD), Triple("SLK Couple moteur", "Nm", Kind.ENGINE)))
            assertEquals(n, k, Kind.of(p(n, u)))
        val slk = listOf(p("SLK Regime ralenti consigne", "rpm"), p("SLK Regime moteur", "rpm"), p("SLK Vitesse essieu avant", "km/h"), p("SLK Vitesse", "km/h"), p("SLK Temp huile", "°C"), p("SLK Temp liquide refroidissement", "°C"))
        val b = Board(slk)
        assertEquals("SLK Regime moteur", b.rpm!!.name); assertEquals("SLK Vitesse", b.speed!!.name); assertEquals("Regime moteur", b.name(b.rpm!!))
        assertEquals(listOf("SLK Temp liquide refroidissement", "SLK Temp huile"), b.top.map { it.name })
        assertEquals("aucune mesure perdue", slk.size, b.top.size + b.groups.values.sumOf { it.size } + 2)
        assertEquals(listOf("SLK Temp huile"), Board(slk, listOf(Readings.id(slk[4]), "disparu")).top.map { it.name })
        assertTrue(b.wheels.isEmpty())
        // Une roue se compare à l'autre du même essieu, pas à toute la voiture
        val w = Board.wheels(listOf("Pneu AVG", "Pneu avant droit", "Pression pneu ARG", "Pression pneu ar. d").map { p(it, "bar") })
        assertEquals(listOf("Avant gauche", "Avant droit", "Arrière gauche", "Arrière droit"), w.map { it.label })
        val bars = mapOf(w[0] to 2.4, w[1] to 2.4, w[2] to 2.0, w[3] to 1.6)
        assertNull(Board.low(w[2], bars)); assertEquals(0.4, Board.low(w[3], bars)!!, 1e-9); assertNull(Board.low(w[3], bars - w[2]))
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
        assertFalse("jamais effacé par une lecture", "04" in sent)
        assertFalse("moteur tournant", elm.clearFaults()); assertEquals(3, elm.faults().all.size)
        demo.engineOn = false
        assertTrue(elm.clearFaults())
        elm.faults().let { assertEquals(false, it.lamp); assertEquals(emptyList<Fault>(), it.all); assertTrue(it.complete) }
        // Aucune liste importée ne peut effacer, et une réponse absente n'est pas « aucun code »
        assertNotNull(Pid.custom("x", "x", "04", "A").problem()); assertNotNull(Pid.custom("x", "x", "03", "A").problem())
        assertThrows(IllegalArgumentException::class.java) { elm.read("04") }
        demo.ignition = false
        elm.faults().let { assertNull(it.stored); assertFalse(it.complete) }
        assertFalse(elm.clearFaults())
    }

    /** Ligne K : la voiture renvoie toutes ses mesures dans une seule réponse de près de 200 octets. */
    @Test fun longueReponseSurLigneK() {
        val bytes = IntArray(180) { (it * 37 + 11) % 256 }
        var long = false
        val car = object : Transport {
            override fun open() = Unit
            override fun close() = Unit
            override fun exchange(command: String, timeoutMs: Long): String = when (command) {
                "ATAL" -> { long = true; "OK" }
                "ATI" -> "ELM327 v1.5"
                "ATDPN" -> "A5"
                "0100" -> "4100BE3EA813"
                "2101" -> ("6101" + bytes.joinToString("") { "%02X".format(it) }).let { if (long) it else it.take(14) }
                else -> "OK"
            } + "\r\r"
        }
        val elm = ElmClient(car).apply { start() }
        assertFalse(elm.isCan)
        assertArrayEquals(bytes, elm.read("2101"))
        assertEquals(bytes[175] * 4 - 33.0, Formula.parse("FT*4-33").eval(elm.read("2101")!!)!!, 1e-9)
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

    @Test fun listesFournies() {
        val files = File("src/main/assets/pids").listFiles()!!.filter { it.extension == "csv" }
        assertTrue(files.size >= 20)
        for (file in files) {
            val r = TorqueCsv.parse(file.readText())
            assertEquals(file.name, emptyList<String>(), r.rejected)
            assertTrue(file.name, r.pids.isNotEmpty())
            assertEquals(file.name, r.pids, TorqueCsv.parse(TorqueCsv.write(r.pids)).pids)
        }
    }

    @Test fun importCsv() {
        val r = TorqueCsv.parse(
            "\uFEFFName,ShortName,ModeAndPID,Equation,Min Value,Max Value,Units,Header\r\n" +
                "\"Pneu, avant \"\"G\"\"\",PAVG,0x2176,\"(A*256+B)*0.000375\",0,5,bar,745\n" +
                "Auto,x,010C,A,,,,Auto\nEffacer,x,04,A,,,,\nCalculé,x,222001,VAL{Rpm}*2,,,,7E0\n"
        )
        assertEquals(listOf("Pneu, avant \"G\"", "Auto"), r.pids.map { it.name })
        assertEquals("k2176", r.pids[0].key)
        assertTrue(r.pids[0].slow)
        assertEquals("", r.pids[1].header)
        assertEquals(2, r.rejected.size)
        val twice = TorqueCsv.merge(r.pids, listOf(r.pids[0].copy(equation = "A")))
        assertEquals(2, twice.size); assertEquals("A", twice[0].equation)
    }

    @Test fun importLectureLente() {
        val r = TorqueCsv.parse(
            "Name,ShortName,ModeAndPID,Equation,Min Value,Max Value,Units,Header,startDiagnostic,stopDiagnostic,scale,minimumRefreshDelayMillis\n" +
                "Régime,R,222002,A,,,,7E0,,,1,0\nClim,C,222011,A,,,,7E0,,,1,10000\nVite,V,222012,A,,,,7E0,,,1,500\nCompteur,K,220202,A,,,,743,,,1,0\n"
        )
        assertEquals(emptyList<String>(), r.rejected)
        assertEquals(listOf(false, true, false, true), r.pids.map { it.slow })
        assertEquals("gardé à l'export", r.pids, TorqueCsv.parse(TorqueCsv.write(r.pids)).pids)
        // Une nouvelle importation corrige un PID déjà présent
        assertTrue(TorqueCsv.merge(listOf(r.pids[1].copy(slow = false)), r.pids)[0].slow)
    }

    @Test fun pidNormalises() {
        for (p in StandardPids.ALL) assertNull(p.name, p.problem())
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

    @Test fun trajetCsv() {
        val dir = File("build/trajets-test").apply { deleteRecursively() }
        val pid = Pid.custom("Couple, moteur", "c", "222004", "A", "Nm")
        val r = Readings()
        val log = TripLog(dir, "Ma/Voiture é", listOf(pid, Reader.VOLTAGE), 0)
        log.add(r, null, 1000)
        assertFalse("rien à écrire", log.file.exists())
        r.put(Reading(pid, 12.5, 2000)); log.add(r, Fix(49.4, 2.2, 1.0, null, null, null, 2000), 2000); log.add(r, null, 3000)
        val lines = log.file.readLines()
        assertEquals("Heure,Latitude,Longitude,\"Couple, moteur (Nm)\",Tension (adaptateur OBD) (V)", lines[0])
        assertTrue(lines[1].endsWith(",49.4,2.2,12.5,")); assertTrue(lines[2].endsWith(",,,12.5,"))
        assertTrue(log.file.name.startsWith("Ma_Voiture_é_"))
    }

    @Test fun lectureSeule() {
        val elm = ElmClient(DemoAdapter().apply { open() })
        for (bad in listOf("04", "2F1234", "3101", "2E2006", "14FF")) {
            assertThrows(bad, IllegalArgumentException::class.java) { elm.read(bad) }
        }
    }

    @Test fun correctionDUneSondeInutilisee() {
        val p = StandardPids.ALL.single { it.key == "k15" }; fun v(b: Int) = p.formula!!.eval(intArrayOf(87, b))
        assertNull(v(255)); assertEquals(98.4375, v(254)!!, 1e-9); assertEquals(0.0, v(128)!!, 1e-9); assertEquals(-3.90625, v(123)!!, 1e-9); assertEquals(-100.0, v(0)!!, 1e-9)
        assertEquals(0.435, StandardPids.ALL.single { it.key == "kff1215" }.formula!!.eval(intArrayOf(87, 255))!!, 1e-9)
    }
}

const val KEY = "cle-de-test-0123456789-0123456789-abcdef"
