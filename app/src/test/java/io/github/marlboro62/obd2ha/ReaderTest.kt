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
    private val vehicle = Vehicle("1", "Renault", LinkType.DEMO)

    @Test fun litEtEnvoie() {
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
        assertEquals(60.0, readings.get("kd")!!.value, 0.0); assertEquals(89.0, readings.get("k5")!!.value, 0.0)
        assertEquals(14.1, readings.get(Reader.VOLTAGE)!!.value, 0.0)
        // Deuxième tour : les mesures lentes ne sont pas relues
        log.clear(); now += 1000
        reader.turn()
        assertTrue(log.any { it.startsWith("> 010C") && "410C" in it })
        assertTrue(log.none { "0105" in it })

        val payload = Payload("Renault")
        val names = payload.names(reader.groups)
        val values = payload.values(reader.groups, readings, Fix(49.4, 2.2, 4.0, 110.0, 61.0, 171.0, now), now)!!
        assertEquals("°C", names.toMap()["unit.k5"]); assertEquals("V", names.toMap()["unit." + Reader.VOLTAGE.key])
        assertEquals("89.0", values.toMap()["k5"]); assertEquals("14.1", values.toMap()[Reader.VOLTAGE.key])
        // Une mesure décochée n'est ni lue ni envoyée
        assertTrue(Reader.plan(vehicle.copy(disabledStandard = setOf("k5")), supported).none { g -> g.pids.any { it.key == "k5" } })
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

    /** Vu sur une hybride à l'arrêt : la voiture répond FF pendant 50 secondes, puis repart. */
    @Test fun valeursIndisponibles() {
        var now = 1_000_000L; var blank = false
        val demo = DemoAdapter { now }
        val car = object : Transport by demo {
            override fun exchange(command: String, timeoutMs: Long) = when (command.trim().take(4).takeIf { blank }) {
                "010C" -> "410CFFFF\r\r"
                "010D" -> "410DFF\r\r"
                "0111" -> "4111FF\r\r"
                else -> demo.exchange(command, timeoutMs)
            }
        }
        car.open()
        val elm = ElmClient(car); elm.start()
        val readings = Readings(); val reader = Reader(elm, vehicle, elm.supported(), readings) { now }; val trip = TripComputer(readings)
        reader.turn(); val speed = readings.get("kd")!!; val rpm = readings.get("kc")!!
        blank = true
        repeat(50) { now += 1000; reader.turn(); trip.step(now) }
        assertEquals(speed, readings.get("kd")); assertEquals(rpm, readings.get("kc"))
        assertTrue("pas de distance inventée", readings.get("kcalc_trajet_km")!!.value < 0.3)
        assertEquals("une pédale à fond reste valable", 100.0, readings.get("k11")!!.value, 0.0)
        assertTrue(readings.extremes(speed.pid)!!.second < 255)
        blank = false; now += 1000; reader.turn()
        assertEquals("la lecture reprend aussitôt", now, readings.get("kd")!!.at)
    }

    @Test fun octetsAuMaximum() {
        fun missing(key: String, vararg bytes: Int) = StandardPids.ALL.first { it.key == key }.let { StandardPids.missing(it, it.formula!!.eval(bytes)!!) }
        assertTrue(missing("kd", 255)); assertTrue(missing("kc", 255, 255)); assertTrue(missing("k5", 255)); assertTrue(missing("k42", 255, 255))
        assertTrue(missing("k5e", 255, 255)); assertTrue(missing("ka6", 255, 255, 255, 255)); assertTrue(missing("k70", 1, 0, 0, 255, 255))
        assertFalse(missing("kd", 254)); assertFalse(missing("kc", 255, 254)); assertFalse(missing("kc", 0, 0))
        // Maximum possible : réservoir plein, collecteur d'un turbo, compteur arrivé au bout
        assertFalse(missing("k2f", 255)); assertFalse(missing("kb", 255)); assertFalse(missing("k31", 255, 255)); assertFalse(missing("kff1214", 255, 255))
    }

    @Test fun distanceDuTrajet() {
        val readings = Readings(); val trip = TripComputer(readings); val speed = StandardPids.ALL.first { it.key == "kd" }; var now = 1_000_000L
        fun drive(seconds: Int) = repeat(seconds) { now += 1000; readings.put(Reading(speed, 60.0, now)); trip.step(now) }
        drive(601); assertEquals(10.0, readings.get(TripComputer.TRIP_KM)!!.value, 0.001)
        // Trou d'une heure : rien n'est inventé
        now += 3_600_000; drive(1); assertEquals(10.0, readings.get(TripComputer.TRIP_KM)!!.value, 0.001)
        assertEquals(listOf(TripComputer.TRIP_KM), TripComputer.available(setOf("kc", "kd"))); assertTrue(TripComputer.available(setOf("kc")).isEmpty())
    }

    @Test fun recherchesDuProtocole() {
        val sent = mutableListOf<String>()
        fun start(protocol: String) { sent.clear(); ElmClient(DemoAdapter().apply { open() }) { sent += it.substringAfter("> ").substringBefore(" :") }.start(protocol) }
        start("0"); assertTrue("ATSP0" in sent && "ATSH7E0" in sent)
        start("6"); assertTrue("ATSP6" in sent && "ATSP0" !in sent)
        start("F"); assertTrue("ATSP0" in sent)
    }

    /** Ligne K dont l'adaptateur se fige après la connexion, puis rend ses réponses en retard. Temps divisés par 50. */
    private class Stalled(val from: Int, val stallMs: Long, val lost: Boolean = false) : Transport {
        private val buffer = PromptBuffer(20)
        private val adapter = java.util.concurrent.Executors.newSingleThreadExecutor()
        private var asked = 0
        override fun open() = Unit
        override fun close() { adapter.shutdownNow() }
        override fun exchange(command: String, timeoutMs: Long): String {
            buffer.prepare()
            val stalled = command == "0100" && ++asked == from
            adapter.execute {
                if (stalled) Thread.sleep(stallMs)
                if (!stalled || !lost) buffer.append((answer(command) + "\r\r>").toByteArray())
            }
            return buffer.reply(command, timeoutMs / 50)
        }
        private fun answer(c: String) = when (c) {
            "ATI", "ATZ" -> "ELM327 V1.5"
            "ATDPN" -> "5"
            "ATRV" -> "14.3V"
            "0100" -> "4100BE1FF810"
            "010C" -> "410C0C30"
            "0105" -> "410564"
            else -> if (c.startsWith("AT")) "OK" else "NO DATA"
        }
    }

    /** Panne du 26/12/2026 : après une coupure Bluetooth, plus aucune mesure standard pour tout le trajet. */
    @Test fun reponsesEnRetard() {
        // Seconde question 0100, celle qui demande la liste des mesures : en retard de 10 s, ou perdue
        for (car in listOf(Stalled(2, 200), Stalled(2, 60), Stalled(2, 0, lost = true))) {
            val elm = ElmClient(car, 10); elm.start("5")
            val supported = elm.supported()
            assertTrue("$supported", 0x0C in supported && 0x05 in supported)
            repeat(5) {
                assertEquals(14.3, elm.voltage()!!, 0.0)
                assertArrayEquals(intArrayOf(0x0C, 0x30), elm.read("010C"))
                assertArrayEquals(intArrayOf(0x64), elm.read("0105"))
            }
            car.close()
        }
    }

    /** Voiture dont le moteur répond en plus à l'adresse Peugeot, si l'adaptateur écoute la bonne réponse. */
    private class Peugeot(val sent: MutableList<String> = mutableListOf()) : Transport {
        private val demo = DemoAdapter().apply { open() }
        private var header = ""; private var listen = ""
        var oil = "0E1A"
        override fun open() = Unit
        override fun close() = Unit
        override fun exchange(command: String, timeoutMs: Long): String {
            sent += command
            when {
                command == "ATZ" -> { header = ""; listen = "" }
                command.startsWith("ATSH") -> header = command.drop(4)
                command.startsWith("ATCRA") -> listen = command.drop(5)
                command == "ATAR" -> listen = ""
                header == "6A8" && !command.startsWith("AT") -> return if (listen != "688") "NO DATA\r\r" else when (command) {
                    "22D415" -> "62D4150E08"; "22D47D" -> "62D47D$oil"; "22D49C" -> "62D49C00023A5C"; else -> "NO DATA"
                } + "\r\r"
                // Un filtre oublié rendrait le moteur muet
                listen.isNotEmpty() && !command.startsWith("AT") -> return "NO DATA\r\r"
            }
            return demo.exchange(command, timeoutMs)
        }
    }

    @Test fun mesuresPeugeot() {
        var now = 1_000_000L
        val car = Peugeot(); val elm = ElmClient(car); elm.start(); val readings = Readings()
        val v = vehicle.copy(peugeot = true)
        val reader = Reader(elm, v, elm.supported(), readings) { now }
        repeat(2) { reader.turn(); now += 11_000 }
        assertEquals(86.1, readings.get("k22d415")!!.value, 1e-9); assertEquals(87.9, readings.get("k22d47d")!!.value, 1e-9)
        assertEquals(146012.0, readings.get("k22d49c")!!.value, 0.0)
        // Le moteur répond toujours aux mesures standard après le changement d'adresse
        assertEquals(now - 11_000, readings.get("kd")!!.at); assertEquals(2, car.sent.count { it == "ATSH6A8" })
        val names = Payload("R").names(reader.groups).toMap()
        assertEquals("km", names["unit.k22d49c"]); assertEquals("146012.0", Payload("R").values(reader.groups, readings, null, now)!!.toMap()["k22d49c"])
        // Valeur non renseignée : rien, plutôt que -273 °C
        for (raw in listOf("0000", "FFFF")) {
            car.oil = raw; val r = Readings(); val again = Reader(elm, v, elm.supported(), r) { now }; again.turn()
            assertFalse(r.get("k22d47d")?.value?.isFinite() ?: false); assertNull(Payload("R").values(again.groups, r, null, now)!!.toMap()["k22d47d"])
        }
        // Sans l'option, ou hors CAN 11 bits 500 kb/s, l'adresse Peugeot n'est jamais utilisée
        car.sent.clear(); elm.start(); Reader(elm, vehicle, elm.supported(), Readings()) { now }.turn()
        assertTrue(car.sent.none { "6A8" in it || it.startsWith("22") })
        assertTrue(Reader.plan(v, setOf(0x0C), "5").none { it.request.startsWith("22") })
        // Aucune autre lecture constructeur, ni écriture
        for (r in listOf("222006", "2ED49C", "22D422")) assertThrows(IllegalArgumentException::class.java) { elm.read(r) }
    }

    @Test fun tensionCoupee() {
        fun volts(reply: String) = ElmClient(object : Transport {
            override fun open() = Unit
            override fun close() = Unit
            override fun exchange(command: String, timeoutMs: Long) = "$reply\r\r"
        }).voltage()
        assertEquals(12.8, volts("12.8V")!!, 0.0); assertEquals(14.0, volts("14V")!!, 0.0)
        for (r in listOf(".8V", "2.8V", "?", "610198")) assertNull(r, volts(r))
    }
}
