package io.github.marlboro62.obd2ha

import io.github.marlboro62.obd2ha.core.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.ServerSocket
import java.net.URLDecoder
import kotlin.concurrent.thread

class ReaderTest {
    private val tyres = listOf("AVG" to "A*256+B", "AVD" to "C*256+D", "ARG" to "E*256+F", "ARD" to "G*256+H").map { (n, e) ->
        Pid.custom("Pression pneu $n", "P$n", "2176", "($e)*0.000375", "bar", header = "745")
    }
    private val vehicle = Vehicle(
        "1", "Renault", LinkType.DEMO,
        pids = listOf(
            Pid.custom("Kilométrage total", "Odo", "222006", "A*65536+B*256+C", "km", header = "7E0"),
            Pid.custom("Jauge L", "Jauge L0", "222201", "(A*256+B)/100", "L", header = "743"),
            Pid.custom("Jauge ohms", "Jauge R", "222201", "C*256+D", "Ω", header = "743"),
        ) + tyres + Pid.custom("Absent", "Abs", "22FFFF", "A", header = "7E0"),
    )

    @Test fun litToutesLesAdresses() {
        var now = 1_000_000L
        val demo = DemoAdapter { now }.apply { open() }
        val log = mutableListOf<String>()
        val elm = ElmClient(demo) { log += it }
        assertEquals("ELM327 V1.5", elm.start())
        assertTrue(elm.isCan)
        val supported = elm.supported()
        assertTrue(0x0C in supported && 0x42 in supported)
        val readings = Readings()
        val reader = Reader(elm, vehicle, supported, readings) { now }
        assertTrue(reader.turn())
        fun v(p: Pid) = readings.get(p)?.value
        assertEquals(182254.0, v(vehicle.pids[0])!!, 0.0)
        assertEquals(40.95, v(vehicle.pids[1])!!, 1e-9)
        assertEquals(141.0, v(vehicle.pids[2])!!, 0.0)
        assertEquals(2.39025, v(tyres[0])!!, 1e-9)
        assertNull(v(vehicle.pids.last()))
        assertEquals(14.1, readings.get(Reader.VOLTAGE)!!.value, 0.0)
        // Deuxième tour : les mesures lentes ne sont pas relues, le retour au moteur marche
        log.clear(); now += 1000
        reader.turn()
        assertTrue(log.any { it.startsWith("> 010C") && "410C" in it })
        assertTrue(log.none { "2176" in it || "0105" in it })

        val payload = Payload("Renault")
        val names = payload.names(reader.groups)
        val values = payload.values(reader.groups, readings, Fix(49.4, 2.2, 4.0, 110.0, 61.0, 171.0, now), now)!!
        assertEquals("Pression pneu AVG", names.toMap()["name.k2176_pavg"])
        assertEquals("bar", names.toMap()["unit.k2176_pard"])
        assertEquals(4, values.count { it.first.startsWith("k2176_") })
        assertEquals("40.95", values.toMap()["k222201_jauge_l0"]); assertEquals("141.0", values.toMap()["k222201_jauge_r"])
        assertTrue("clés uniques", values.size == values.toMap().size && values.any { it.first == "kc" })
        assertTrue("chaque mesure a son nom", values.map { it.first }.filter { it.startsWith("k") && !it.startsWith("kff10") && it != "kff1239" }.all { "name.$it" in names.toMap() })
        File("build").mkdirs()
        val body = HaSender.body(listOf("profileName" to "Citroën C3"))
        fun list(l: List<Pair<String, String>>) = JSONArray(l.map { JSONArray(listOf(it.first, it.second)) })
        File("build/envois.json").writeText(org.json.JSONObject().put("names", list(names)).put("values", list(values))
            .put("signed", org.json.JSONObject().put("body", String(body)).put("headers", org.json.JSONObject(HaSender.sign(KEY, body, 1_800_000_000, "n1")))).toString())
        // Valeurs trop vieilles : rien n'est envoyé
        assertNull(payload.values(reader.groups, readings, null, now + 60_000))
    }

    @Test fun contactCoupe() {
        var now = 0L
        val demo = DemoAdapter { now }.apply { open() }
        val elm = ElmClient(demo); elm.start()
        val reader = Reader(elm, vehicle, elm.supported(), Readings()) { now }
        reader.turn()
        demo.ignition = false
        assertThrows(CarSilent::class.java) { repeat(10) { now += 1000; reader.turn() } }
        assertThrows(CarSilent::class.java) { ElmClient(demo).start() }
    }

    @Test fun horsLimites() {
        var now = 0L
        val demo = DemoAdapter { now }.apply { open() }
        val elm = ElmClient(demo); elm.start()
        fun read(min: Double?, max: Double?, limited: Boolean): Double? {
            val p = Pid.custom("b", "b", "222201", "D", min = min, max = max, header = "743").copy(limited = limited)
            val readings = Readings()
            Reader(elm, vehicle.copy(pids = listOf(p)), emptySet(), readings) { now }.turn()
            return readings.get(p)?.value
        }
        assertEquals(141.0, read(0.0, 100.0, false)!!, 0.0)
        assertNull(read(0.0, 100.0, true)); assertNull(read(150.0, null, true))
        assertEquals(141.0, read(0.0, 141.0, true)!!, 0.0)
        assertEquals("0 et 0 : pas de limite", 141.0, read(0.0, 0.0, true)!!, 0.0)
    }

    @Test fun mesureInvalideNonEnvoyee() {
        var now = 0L
        val demo = DemoAdapter { now }.apply { open() }
        val elm = ElmClient(demo); elm.start()
        val pids = listOf(Pid.custom("a", "a", "222201", "Z", header = "743"), Pid.custom("b", "b", "222201", "D", header = "743"))
        val readings = Readings()
        val reader = Reader(elm, vehicle.copy(pids = pids), emptySet(), readings) { now }
        reader.turn()
        assertEquals(listOf("k222201_b" to "141.0"), Payload("x").values(reader.groups, readings, null, now)!!.filter { it.first.startsWith("k222201") })
    }

    @Test fun reponseTardiveIgnoree() {
        val b = PromptBuffer(200)
        b.prepare()
        assertThrows(AdapterTimeout::class.java) { b.reply("010C", 20) }
        thread { Thread.sleep(50); b.append("410C1AF8\r>".toByteArray()) }
        b.prepare()
        b.append("410D32\r>".toByteArray())
        assertEquals("410D32\r", b.reply("010D", 100))
    }

    @Test fun envoiHttp() {
        var signed = false
        fun once(response: String, block: (String) -> HaSender.Result): Pair<HaSender.Result, String> {
            var got = ""
            ServerSocket(0).use { s ->
                // Comme un vrai serveur, il accepte aussi la nouvelle tentative qui suit une coupure
                thread(isDaemon = true) { while (!s.isClosed) runCatching {
                    s.accept().use { c ->
                        val r = c.getInputStream().bufferedReader()
                        val head = generateSequence { r.readLine() }.takeWhile { it.isNotEmpty() }.toList()
                        val n = head.first { it.startsWith("Content-Length", true) }.substringAfter(':').trim().toInt()
                        val body = CharArray(n); var read = 0
                        while (read < n) read += r.read(body, read, n - read)
                        got = head[0] + "\n" + String(body)
                        fun h(n: String) = head.first { it.startsWith("X-OBD2HA-$n: ", true) }.substringAfter(": ")
                        signed = h("Signature") == HaSender.sign(KEY, String(body).toByteArray(), h("Time").toLong(), h("Nonce"))["X-OBD2HA-Signature"] && head.none { KEY in it }
                        c.getOutputStream().write(response.toByteArray())
                        // Fermeture propre : couper aussitôt ferait perdre la réponse sous Windows
                        c.shutdownOutput(); while (c.getInputStream().read() >= 0) Unit
                    }
                } }
                val result = block("http://127.0.0.1:${s.localPort}/api/webhook/0123456789#$KEY")
                return result to got
            }
        }
        // Certains PC Windows coupent au hasard des connexions locales, sans rapport avec l'appli : on réessaie
        fun serve(response: String, block: (String) -> HaSender.Result): Pair<HaSender.Result, String> {
            repeat(9) { once(response, block).let { if (it.first != HaSender.Result.Failed("Connexion impossible")) return it } }
            return once(response, block)
        }
        val form = listOf("k2176" to "1.0", "k2176" to "2.0", "profileName" to "Laguna é&=")
        val (ok, body) = serve("HTTP/1.1 200 OK\r\nContent-Length: 9\r\nConnection: close\r\n\r\nOBD2HA ok") { HaSender(it).send(form) }
        assertEquals(HaSender.Result.Ok, ok)
        assertTrue("signature", signed)
        assertTrue(body.startsWith("POST /api/webhook/0123456789 "))
        assertEquals(form, body.substringAfter('\n').split('&').map { p -> p.split('=').let { URLDecoder.decode(it[0], "UTF-8") to URLDecoder.decode(it[1], "UTF-8") } })
        fun registered(answer: String) = answer.toByteArray().size.let { n ->
            var r: HaSender.Registration? = null
            val sent = serve("HTTP/1.1 200 OK\r\nContent-Length: $n\r\nConnection: close\r\n\r\n$answer") { r = HaSender(it).register(Vehicle("1", "Citroën C3")); if (r!!.message == "Connexion impossible") HaSender.Result.Failed(r!!.message) else HaSender.Result.Ok }.second
            assertTrue("profileName=Citro%C3%ABn+C3" in sent)
            r!!.name
        }
        assertEquals("Citroën C3", registered("OBD2HA created:Citroën C3"))
        assertEquals("Renault", registered("OBD2HA existing:Renault"))
        assertNull("intégration Torque", registered("OK!"))
        assertNull(registered("OBD2HA invalid")); assertNull(registered(""))
        for ((why, says) in listOf("signature" to "Clé refusée", "clock" to "heure")) {
            val r = serve("HTTP/1.1 403 Forbidden\r\nContent-Length: ${7 + why.length}\r\nConnection: close\r\n\r\nOBD2HA $why") { HaSender(it).send(form) }.first
            assertTrue(says in (r as HaSender.Result.Failed).reason)
        }
        assertEquals(HaSender.Result.UnknownWebhook, serve("HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n") { HaSender(it).send(form) }.first)
        assertTrue(serve("HTTP/1.1 302 Found\r\nLocation: http://127.0.0.1:1/\r\nContent-Length: 0\r\nConnection: close\r\n\r\n") { HaSender(it).send(form) }.first is HaSender.Result.Failed)
        assertTrue(HaSender("http://127.0.0.1:1/api/webhook/0123456789#$KEY").send(form) is HaSender.Result.Failed)
    }

    private class Car(val profile: Profile) {
        val readings = Readings(); val trip = TripComputer(readings); var now = 1_000_000L
        fun set(vararg v: Pair<String, Double>) = v.forEach { (k, x) -> readings.put(Reading((StandardPids.ALL + Reader.VOLTAGE).first { it.key == k }, x, now)) }
        fun value(p: Pid) = readings.get(p)?.value
        /** Avance d'une seconde à la fois, mesures renouvelées. */
        fun drive(seconds: Int, p: Profile = profile, values: (Int) -> List<Pair<String, Double>>) = repeat(seconds) { i -> now += 1000; set(*values(i).toTypedArray()); trip.step(p, now) }
    }

    @Test fun consommationCoutAutonomie() {
        val p = Profile(fuel = Fuel.SP95, tankL = 50.0, level = 50.0, pricePerL = 2.0)
        val car = Car(p)
        // 15 g/s d'air : 15*3600/(14,4*745) = 5,0336 L/h, à 60 km/h pendant 10 min
        car.drive(601) { listOf("kd" to 60.0, "kc" to 2000.0, "k10" to 15.0) }
        assertEquals(5.0336, car.value(TripComputer.FLOW)!!, 0.001)
        assertEquals(8.3893, car.value(TripComputer.INSTANT)!!, 0.001)
        assertEquals(10.0, car.value(TripComputer.TRIP_KM)!!, 0.001)
        assertEquals(0.83893, car.value(TripComputer.TRIP_L)!!, 0.001)
        assertEquals(8.3893, car.value(TripComputer.TRIP_AVG)!!, 0.001)
        assertEquals(1.67786, car.value(TripComputer.TRIP_COST)!!, 0.001)
        assertEquals(24.16107, car.value(TripComputer.LEFT)!!, 0.001)
        assertEquals(24.16107 / 0.083893, car.value(TripComputer.RANGE)!!, 0.1)
        // Compteurs gardés une seule fois
        val saved = car.trip.flush(p, car.now)
        assertEquals(10.0, saved.totalKm, 0.001); assertEquals(48.3221, saved.level!!, 0.001)
        assertEquals(saved, car.trip.flush(saved, car.now))
        // Arrêt : pas de L/100 km ; trou d'une heure : rien n'est inventé
        car.now += 3_600_000; car.drive(1, saved) { listOf("kd" to 0.0, "kc" to 800.0, "k10" to 3.0) }
        assertTrue(car.value(TripComputer.INSTANT)!!.isNaN())
        assertEquals(10.0, car.value(TripComputer.TRIP_KM)!!, 0.001)
        // La jauge de la voiture prime
        car.drive(1, saved) { listOf("k2f" to 80.0) }
        assertEquals(40.0, car.value(TripComputer.LEFT)!!, 0.001)
    }

    @Test fun consommationSansDebitmetre() {
        val v = listOf("kd" to 50.0, "kc" to 2400.0, "kb" to 50.0, "kf" to 25.0)
        val car = Car(Profile(fuel = Fuel.SP95, engineL = 2.3, volumetric = 100.0)).apply { drive(2) { v } }
        // 50*2,3*20/(0,287*298,15) = 26,88 g/s
        assertEquals(26.879 * 3600 / (14.4 * 745), car.value(TripComputer.FLOW)!!, 0.01)
        assertEquals(-0.513, car.value(TripComputer.BOOST)!!, 0.001)
        for (p in listOf(Profile(), Profile(fuel = Fuel.SP95), Profile(fuel = Fuel.DIESEL, engineL = 2.0)))
            assertNull(Car(p).apply { drive(2) { v } }.value(TripComputer.FLOW))
        assertNull("diesel à richesse fictive", Car(Profile(fuel = Fuel.DIESEL)).apply { drive(2) { v + ("k10" to 20.0) + ("k44" to 1.0) } }.value(TripComputer.FLOW))
        assertEquals(5.5, Car(Profile(fuel = Fuel.DIESEL, fuelFactor = 1.1)).apply { drive(2) { v + ("k5e" to 5.0) } }.value(TripComputer.FLOW)!!, 1e-9)
    }

    @Test fun puissance() {
        // 1500 kg, +1 m/s² autour de 20 m/s : 30 kW d'accélération, plus l'air et le roulement
        val car = Car(Profile(weightKg = 1500.0)).apply { drive(5) { i -> listOf("kd" to (18.0 + i) * 3.6, "kc" to 3000.0) } }
        assertEquals((1500 + 0.5 * 1.2 * 2.2 * 0.3 * 400 + 1500 * 9.81 * 0.012) * 20 / 735.5, car.value(TripComputer.POWER)!!, 1.5)
        val ecu = Car(Profile()).apply { drive(1) { listOf("kc" to 3000.0, "k62" to 50.0, "k63" to 400.0) } }
        assertEquals(200.0, ecu.value(TripComputer.TORQUE)!!, 1e-9); assertEquals(85.4, ecu.value(TripComputer.POWER)!!, 0.1)
    }

    @Test fun reglagesExperts() {
        val sent = mutableListOf<String>()
        fun start(protocol: String, alt: Boolean, setup: String = "") {
            sent.clear()
            ElmClient(DemoAdapter().apply { open() }) { sent += it.substringAfter("> ").substringBefore(" :") }.start(protocol, "", ElmSetup.commands(setup), alt)
        }
        start("0", false); assertTrue("ATSH7E0" in sent)
        start("F", true, "at st 64\\ATAT2\n"); assertTrue("ATSH7E0" !in sent && "ATSH7DF" in sent)
        assertTrue(sent.indexOf("ATST64") in 0 until sent.indexOf("ATSP0")); assertTrue("ATAT2" in sent)
        assertNull(ElmSetup.problem(""))
        for (bad in listOf("04", "ATPP0CSV23", "ATH1", "ATE1", "2F1234", "ATMA", "ATWS")) assertNotNull(bad, ElmSetup.problem("ATST64\\$bad"))
    }

    @Test fun vitesseCorrigeeEtCalculsPossibles() {
        val demo = DemoAdapter { 0L }.apply { open() }
        val elm = ElmClient(demo); elm.start()
        val readings = Readings()
        val v = Vehicle("1", "x", profile = Profile(speedFactor = 1.1))
        val reader = Reader(elm, v, elm.supported(), readings) { 0L }; reader.turn()
        assertEquals(66.0, readings.get("kd")!!.value, 1e-9)
        val read = reader.groups.flatMap { g -> g.pids.map { it.key } }.toSet()
        assertEquals(listOf(TripComputer.TRIP_KM, TripComputer.TRIP_MOVING, TripComputer.TRIP_STILL, TripComputer.TOTAL_KM, TripComputer.BOOST), TripComputer.available(v, read))
        val full = v.copy(profile = Profile(fuel = Fuel.SP95, tankL = 50.0, weightKg = 1500.0, pricePerL = 2.0))
        assertEquals(TripComputer.ALL.toSet(), TripComputer.available(full, read).toSet())
        assertTrue(TripComputer.ALL.all { Regex("^k[0-9a-z_]{1,60}$").matches(it.key) })
        val names = Payload("x").names(listOf(PidGroup(TripComputer.available(full, read))) + reader.groups)
        assertTrue("name.kcalc_conso" to "Consommation instantanée" in names)
    }

    @Test fun deuxCarburants() {
        val p = Profile(fuel = Fuel.E85, fuel2 = Fuel.SP95, tankL = 50.0, level = 20.0, pricePerL = 0.8, price2 = 1.8)
        assertEquals(0.8, p.price!!, 1e-9)
        // 10 L d'E85 en place, 30 L de SP95 ajoutés : 75 % de SP95
        val full = p.refuel(30.0, true)!!
        assertEquals(80.0, full.level!!, 1e-9); assertEquals(75.0, full.share2, 1e-9); assertEquals(1.55, full.price!!, 1e-9)
        assertEquals(0.25 * 9.8 * 785 + 0.75 * 14.4 * 745, full.airPerL, 1e-6)
        assertEquals(37.5, full.copy(level = 40.0).refuel(20.0, false)!!.share2, 1e-9)
        assertNull(p.copy(level = null).refuel(30.0, true)); assertNull(p.copy(price2 = null, share2 = 10.0).price)
        // L'E85 demande moins d'air par litre : on en consomme plus
        fun flow(x: Profile) = Car(x).apply { drive(2) { listOf("kc" to 2000.0, "k10" to 15.0) } }.value(TripComputer.FLOW)!!
        assertTrue(flow(p) > flow(full) && flow(full) > flow(p.copy(share2 = 100.0)))
    }

    @Test fun pleinRecu() {
        val f = Fill.parse("""{"id":"2026-12-24T18:00+01:00","fuel":"SP95","litres":15.0,"price":1.909}""")!!
        val v = Vehicle("m", "Mercedes", profile = Profile(fuel = Fuel.E85, fuel2 = Fuel.SP95, tankL = 60.0, level = 25.0, pricePerL = 0.8))
        val after = f.applyTo(v)
        assertEquals(50.0, after.profile.level!!, 1e-9); assertEquals(50.0, after.profile.share2, 1e-9); assertEquals(1.909, after.profile.price2!!, 1e-9)
        assertEquals(0.8, after.profile.pricePerL!!, 1e-9)
        assertEquals("15 L de SP95, le 24/12", after.fillText)
        assertSame("une seule fois", after, f.applyTo(after))
        // SP98 à la place du SP95, E85 dans la place libre, gazole refusé
        f.copy(id = "b", fuel = "SP98").applyTo(v).profile.let { assertEquals(Fuel.E85 to Fuel.SP98, it.fuel to it.fuel2) }
        f.copy(fuel = "E85").applyTo(v.copy(profile = Profile(fuel = Fuel.SP98))).let { assertEquals(Fuel.E85, it.profile.fuel2); assertTrue("Indique la capacité" in it.fillText) }
        assertEquals(Fuel.DIESEL, f.copy(fuel = "Gazole").applyTo(v.copy(profile = Profile())).profile.fuel)
        assertEquals(v.profile, f.copy(fuel = "Gazole").applyTo(v).profile)
        assertEquals(v.profile, f.copy(fuel = "Autre").applyTo(v).profile)
        assertNull(Fill.parse("")); assertNull(Fill.parse("""{"id":"a","fuel":"SP95","litres":-1}"""))
        assertNull(Fill.parse("""{"id":"a","fuel":"SP95","litres":5,"price":null}""")!!.price)
    }

    @Test fun stationsLues() {
        val json = """{"total_count":3,"results":[
            {"id":2,"adresse":"Rue B","ville":"Beauvais","geom":{"lon":2.10,"lat":49.43},"e85_prix":0.799,"e85_maj":"2026-12-24T00:01:00+00:00","sp95_prix":null,"sp95_maj":null},
            {"id":60510001,"adresse":"Rue A","ville":"Bresles","geom":{"lon":2.25,"lat":49.41},"e85_prix":0.789,"e85_maj":"2026-12-23T00:01:00+00:00","sp95_prix":1.85,"sp95_maj":"2026-12-22T00:01:00+00:00"},
            {"id":3,"adresse":"Rue C","ville":null,"geom":{"lon":2.2,"lat":49.4},"e85_prix":null,"sp95_prix":null}]}"""
        val s = Stations.parse(json, 49.41, 2.24, setOf(Fuel.E85, Fuel.SP95))
        assertEquals(listOf("60510001", "2"), s.map { it.id }); assertEquals(0.72, s[0].km, 0.02)
        assertEquals(mapOf(Fuel.E85 to Price(0.789, "2026-12-23"), Fuel.SP95 to Price(1.85, "2026-12-22")), s[0].prices)
        assertEquals("Rue A, Bresles", s[0].address); assertEquals(setOf(Fuel.E85), s[1].prices.keys)
        assertThrows(java.io.IOException::class.java) { Stations.parse("<html>", 0.0, 0.0, setOf(Fuel.E85)) }
        assertEquals("ESSO L'ETOILE (Esso Express)", Stations.nameIn("<h3 class=\"x\">ESSO L&#039;ETOILE</h3><strong>Esso Express</strong>"))
        assertEquals("INTERMARCHE BRESLES", Stations.nameIn("<h3>INTERMARCHE BRESLES</h3><strong>Intermarché</strong>".replace("Intermarché", "Intermarche")))
        assertNull(Stations.nameIn("<p>rien</p>"))
        val q = URLDecoder.decode(Stations("http://x/r").query(49.412345, 2.256789, setOf(Fuel.E85)), "UTF-8")
        assertTrue(q, "POINT(2.257 49.412)" in q && "49.4123" !in q && "e85_prix is not null" in q)
    }
}
