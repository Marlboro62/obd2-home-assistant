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
                val t = thread {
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
                }
                val result = block("http://127.0.0.1:${s.localPort}/api/webhook/0123456789#$KEY")
                t.join(2000)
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
}
