package io.github.marlboro62.obd2ha

import io.github.marlboro62.obd2ha.core.*
import io.github.marlboro62.obd2ha.data.Backup
import io.github.marlboro62.obd2ha.data.Config
import io.github.marlboro62.obd2ha.data.Json
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Fonctions de la 0.2.20 qui n'ont pas besoin d'écran. */
class CheckupTest {
    private val rpm = StandardPids.ALL.first { it.key == "kc" }
    private val speed = StandardPids.ALL.first { it.key == "kd" }

    @Test fun controlesAntipollution() {
        // Essence : catalyseur, sondes et chauffage pas refaits, vapeurs refaites
        val c = Readiness.decode(intArrayOf(0x00, 0x07, 0x65, 0x61))
        assertEquals(listOf("Ratés d'allumage", "Circuit de carburant", "Composants", "Catalyseur", "Vapeurs d'essence", "Sondes O2", "Chauffage des sondes O2"), c.map { it.name })
        assertEquals(listOf("Catalyseur", "Sondes O2", "Chauffage des sondes O2"), c.filter { !it.done }.map { it.name })
        // Diesel : bit 3 de l'octet B ; les composants restent à faire
        val d = Readiness.decode(intArrayOf(0x00, 0x4C, 0xC0, 0x40))
        assertEquals(listOf("Composants" to false, "Filtre à particules" to false, "EGR ou calage variable" to true), d.map { it.name to it.done })
        assertTrue(Readiness.decode(intArrayOf(1, 2)).isEmpty())
    }

    @Test fun numeroDeSerie() {
        val vin = "VF1ABD2HADEM00001".map { it.code }
        assertEquals("VF1ABD2HADEM00001", Vin.decode(listOf((listOf(1) + vin).toIntArray())))
        // Ligne K : cinq morceaux numérotés, complétés au début
        assertEquals("VF1ABD2HADEM00001", Vin.decode((listOf(0, 0, 0) + vin).chunked(4).mapIndexed { i, p -> (listOf(i + 1) + p).toIntArray() }))
        assertNull(Vin.decode(emptyList())); assertNull(Vin.decode(listOf(IntArray(18) { 0xFF })))
    }

    @Test fun codesConditionsEtCalculateurs() {
        val log = mutableListOf<String>()
        val demo = DemoAdapter { 0L }.apply { open() }
        val elm = ElmClient(demo) { log += it }; elm.start()
        val f = elm.freeze()!!
        assertEquals("P0420", f.code)
        assertEquals(3000.0, f.values.first { it.first.key == "kc" }.second, 1e-9)
        assertEquals(90.0, f.values.first { it.first.key == "kd" }.second, 1e-9)
        assertEquals(85.0, f.values.first { it.first.key == "k5" }.second, 1e-9)
        val i = elm.identify(listOf(Pid.custom("Jauge", "J", "222201", "A", header = "743"), Pid.custom("Rien", "R", "222299", "A", header = "746")))
        assertEquals("VF1ABD2HADEM00001", i.vin)
        assertTrue(i.ecus.toString(), i.ecus.any { it.address == "7E0" && "P0420" in it.codes } && i.ecus.any { it.address == "743" } && i.ecus.none { it.address == "746" })
        assertTrue(log.none { "56 46 31" in it || "564631" in it || "VF1" in it })
        assertTrue(log.any { "numéro masqué" in it })
        // Surveillance : rien avant dix secondes, une lecture, puis plus rien tant que rien ne change
        val m = FaultMonitor(1000)
        assertFalse(m.due(50_000)); assertFalse(m.due(59_000)); assertTrue(m.due(60_000))
        assertEquals(3, m.check(elm, 60_000)!!.all.size)
        assertFalse(m.due(60_500)); assertTrue(m.due(61_000)); assertNull(m.check(elm, 61_000))
        demo.engineOn = false; assertTrue(elm.clearFaults()); demo.engineOn = true
        assertTrue(m.check(elm, 63_000)!!.all.isEmpty())
        assertNull(elm.freeze())
        for (bad in listOf("0901", "0200", "020C01", "0904")) assertFalse(bad, ElmClient.ALLOWED.matches(bad))
    }

    @Test fun moteurFroid() {
        val w = WarmWatch(); var t = 0L
        fun at(temp: Double?, r: Double?, ms: Long = 1000) = w.step(temp, r, 3000.0, run { t += ms; t })
        assertNull(at(20.0, 3500.0)); assertNull(at(20.0, 3500.0))
        assertEquals(WarmWatch.Event.HARD, at(20.0, 3500.0))
        repeat(10) { assertNull(at(25.0, 4000.0)) } // pas toutes les secondes
        assertNull(at(79.0, 4000.0))
        assertEquals(WarmWatch.Event.WARM, at(80.0, 1000.0)); assertNull(at(90.0, 5000.0))
        // Déjà chaud à la connexion, ou température inconnue : aucune annonce
        val hot = WarmWatch(); assertNull(hot.step(88.0, 5000.0, 3000.0, 1)); assertNull(hot.step(null, 5000.0, 3000.0, 2))
        assertEquals(3250.0, WarmWatch.limit(Profile(maxRpm = 6500.0)), 1e-9); assertEquals(2500.0, WarmWatch.limit(Profile(fuel = Fuel.DIESEL)), 1e-9)
        assertEquals("Température eau", WarmWatch.coolant(listOf(Pid.custom("Température habitacle", "h", "2101", "A", "°C"), Pid.custom("Température eau", "e", "2101", "A", "°C")))!!.name)
    }

    @Test fun chronos() {
        val s = Sprint(); var t = 0L
        // Accélération constante de 10 km/h par seconde, puis freinage de 25 km/h par seconde
        repeat(5) { s.add(t, 0.0); t += 100 }
        val start = t - 100
        while ((t - start) / 100.0 <= 130) { s.add(t, (t - start) / 100.0); t += 100 }
        assertEquals(5.0, s.last.getValue("0 à 50 km/h"), 0.11); assertEquals(10.0, s.last.getValue("0 à 100 km/h"), 0.11)
        assertEquals(4.0, s.last.getValue("80 à 120 km/h"), 0.01)
        var v = 130.0; while (v > 0) { v -= 2.5; s.add(t, maxOf(v, 0.0)); t += 100 }
        assertEquals(4.0, s.last.getValue("100 à 0 km/h"), 0.11)
        assertNull(s.last["400 m départ arrêté"]) // 235 m seulement
        // Vitesse constante après un départ : 400 m
        s.add(t, 0.0); t += 100; for (i in 1..210) { s.add(t, 72.0); t += 100 }
        assertEquals(20.0, s.last.getValue("400 m départ arrêté"), 0.2)
        // Un trou dans les mesures annule l'essai
        val gap = Sprint(); gap.add(0, 0.0); gap.add(100, 5.0); gap.add(5000, 110.0); assertTrue(gap.last.isEmpty())
    }

    @Test fun nuit() {
        fun at(s: String) = java.time.Instant.parse(s).toEpochMilli()
        // Paris : coucher vers 15 h 56 UTC le 25 décembre, vers 19 h 58 UTC le 21 juin ; lever vers 7 h 43 UTC
        assertFalse(Sun.night(48.85, 2.35, at("2026-12-25T15:45:00Z"))); assertTrue(Sun.night(48.85, 2.35, at("2026-12-25T16:10:00Z")))
        assertTrue(Sun.night(48.85, 2.35, at("2026-12-25T07:30:00Z"))); assertFalse(Sun.night(48.85, 2.35, at("2026-12-25T07:55:00Z")))
        assertFalse(Sun.night(48.85, 2.35, at("2026-06-21T19:45:00Z"))); assertTrue(Sun.night(48.85, 2.35, at("2026-06-21T20:10:00Z")))
    }

    @Test fun pauseDuTrajet() {
        val r = Readings(); val trip = TripComputer(r); var now = 1_000_000_000L; val p = Profile()
        fun drive(seconds: Int, v: Double) = repeat(seconds) { now += 1000; r.put(Reading(speed, v, now)); trip.step(p, now) }
        drive(1, 0.0); drive(60, 60.0); drive(30, 0.0)
        assertEquals(1.0, r.get(TripComputer.TRIP_MOVING)!!.value, 0.03); assertEquals(0.5, r.get(TripComputer.TRIP_STILL)!!.value, 0.03)
        assertEquals(0.0 to 60.0, r.extremes(speed))
        val km = r.get(TripComputer.TRIP_KM)!!.value
        // L'appli fermée puis rouverte dix minutes après : le trajet continue
        val again = TripComputer(r, trip.state()); now += 600_000
        assertTrue(again.resumable(now)); assertFalse(again.resumable(now, 120_000)); assertFalse(again.resumable(now + 1_800_000))
        r.put(Reading(speed, 0.0, now)); again.step(p, now)
        assertEquals(km, r.get(TripComputer.TRIP_KM)!!.value, 1e-6); assertEquals(0.5, r.get(TripComputer.TRIP_STILL)!!.value, 0.03)
        assertFalse(TripComputer(r, "abîmé;1").resumable(now))
        r.clear(all = false); assertEquals(60.0, r.extremes(speed)!!.second, 1e-9); r.clear(); assertNull(r.extremes(speed))
    }

    @Test fun fichierDuTrajet() {
        val dir = kotlin.io.path.createTempDirectory("trajets").toFile()
        try {
            val now = System.currentTimeMillis() / 1000 * 1000; val pids = listOf(speed, rpm)
            fun fix(i: Int) = Fix(49.4 + i * 0.001, 2.2, 5.0, null, 60.0, null, now + i * 1000L)
            val a = TripLog(dir, "Ma voiture", pids, now, 1_800_000); val r = Readings()
            fun put(log: TripLog, i: Int) { r.put(Reading(speed, 60.0 + i, now + i * 1000)); r.put(Reading(rpm, 2000.0, now + i * 1000)); log.add(r, fix(i), now + i * 1000) }
            for (i in 0..4) put(a, i)
            val b = TripLog(dir, "Ma voiture", pids, now + 60_000, 1_800_000); assertEquals(a.file, b.file); put(b, 60)
            assertNotEquals(a.file, TripLog(dir, "Ma voiture", listOf(speed), now + 60_000, 1_800_000).file) // autres mesures
            assertNotEquals(a.file, TripLog(dir, "Ma", pids, now + 60_000, 1_800_000).file) // autre voiture
            assertNotEquals(a.file, TripLog(dir, "Ma voiture", pids, now + 4_000_000, 1_800_000).file) // trop tard
            val t = TripFile.read(a.file)
            assertEquals(6, t.times.size); assertEquals(1L, t.minutes); assertEquals(120.0, t.speed!!.values.last(), 1e-9)
            assertEquals(6.67, t.km!!, 0.05); assertEquals("tr/min", t.columns.first { it.name == rpm.name }.unit.let { if (it == "rpm") "tr/min" else it })
            // Un très long trajet est allégé, fin comprise
            val long = File(dir, "long.csv").apply { writeText("Heure,Latitude,Longitude,Vitesse (km/h)\r\n" + (0 until 40_000).joinToString("\r\n") { "2026-12-25 %02d:%02d:%02d,,,%d".format(it / 3600, it / 60 % 60, it % 60, it % 100) } + "\r\n") }
            val l = TripFile.read(long); assertTrue(l.times.size in 1400..1501); assertEquals(666L, l.minutes); assertNull(l.km)
        } finally { dir.deleteRecursively() }
    }

    @Test fun carte() {
        assertEquals(2074, (Mercator.x(2.35) * 4096).toInt()); assertEquals(1409, (Mercator.y(48.85) * 4096).toInt())
        assertEquals(17, Mercator.zoom(listOf(48.0 to 2.0, 48.0 to 2.0), 1.0, 1.0)); assertTrue(Mercator.zoom(listOf(43.3 to 5.4, 50.6 to 3.0), 1.4, 1.0) in 5..6)
        val dir = kotlin.io.path.createTempDirectory("carte").toFile(); var hits = 0; var code = 200; var asked = ""
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { x -> hits++; asked = x.requestURI.query + " " + x.requestHeaders.getFirst("User-Agent"); x.sendResponseHeaders(code, if (code == 200) 3 else -1); if (code == 200) x.responseBody.write(byteArrayOf(1, 2, 3)); x.close() }
        server.start()
        try {
            val s = TileSource(dir, "http://127.0.0.1:${server.address.port}/")
            assertArrayEquals(byteArrayOf(1, 2, 3), s.get(12, 2074, 1409)); s.get(12, 2074, 1409); assertEquals(1, hits)
            assertTrue(asked, "TILEMATRIX=12&TILEROW=1409&TILECOL=2074" in asked && asked.endsWith("OBD2HA"))
            code = 404; assertNull(s.get(12, 1, 1)); code = 500; assertThrows(java.io.IOException::class.java) { s.get(12, 1, 2) }
            assertNull(s.get(3, 0, 9)); assertEquals(1, dir.listFiles()!!.size)
        } finally { server.stop(0); dir.deleteRecursively() }
    }

    @Test fun sauvegarde() {
        val url = "http://ha/api/webhook/0123456789abcdef#SECRET"
        val c = Config(url = url, nightLook = "nuit", remind = false, vehicles = listOf(Vehicle("m", "Mercedes", haName = "Mercedes", synced = "x", seen = setOf("P0420"), trip = "1;2;3;4;1;5;6", profile = Profile(totalKm = 12.0))))
        val text = Backup.write(c, false)
        assertFalse("0123456789abcdef" in text || "SECRET" in text)
        val back = Backup.restore(Config(url = "actuelle"), Backup.read(text)!!)
        assertEquals(c.copy(url = "actuelle", phone = back.phone, vehicles = c.vehicles.map { it.copy(haName = "", synced = "", others = Counters(12.0)) }), back)
        assertTrue(back.phone.isNotEmpty())
        assertEquals(url, Backup.restore(Config(url = "actuelle"), Backup.read(Backup.write(c, true))!!).url)
        for (bad in listOf("", "{}", "[1]", "{\"app\":\"obd2ha\",\"backup\":2,\"config\":{}}", "{\"app\":\"obd2ha\",\"backup\":1}")) assertNull(bad, Backup.read(bad))
    }

    /** Deux téléphones sur la même voiture, avec un faux Home Assistant qui additionne. */
    @Test fun deuxTelephones() {
        val server = mutableMapOf<String, Counters>()
        fun sync(phone: String, v: Vehicle): Vehicle {
            val sent = Counters.ask(phone, v); assertEquals(listOf("phone", "own"), sent.map { it.first })
            server[phone] = Counters.parse(sent[1].second)!!
            val o = server.filterKeys { it != phone }.values
            return Counters.hear(v, Counters(o.sumOf { it.km }, o.sumOf { it.fuelKm }, o.sumOf { it.litres }, o.sumOf { it.level }))
        }
        fun drive(v: Vehicle, km: Double, litres: Double, percent: Double) = Counters.follow(v, v.copy(profile = v.profile.run { copy(totalKm = totalKm + km, fuelKm = fuelKm + km, fuelL = fuelL + litres, level = level!! - percent) }))
        fun check(v: Vehicle, km: Double, litres: Double, level: Double) { assertEquals(km, v.profile.totalKm, 1e-5); assertEquals(litres, v.profile.fuelL, 1e-5); assertEquals(level, v.profile.level!!, 1e-5) }

        var a = sync("a", Vehicle("1", "Laguna", profile = io.github.marlboro62.obd2ha.core.Profile(totalKm = 1000.0, fuelKm = 1000.0, fuelL = 60.0, level = 80.0, tankL = 60.0)))
        check(a, 1000.0, 60.0, 80.0)
        // Le deuxième téléphone reprend la sauvegarde du premier
        val config = Config(phone = "a", vehicles = listOf(a))
        val copy = Backup.restore(Config(phone = "z"), Backup.read(Backup.write(config, false))!!)
        assertTrue(copy.phone.length > 30 && copy.phone != "a")
        var b = sync("b", copy.vehicles.single()); check(b, 1000.0, 60.0, 80.0)
        a = drive(a, 50.0, 3.0, 5.0); a = sync("a", a); a = sync("a", a)
        b = drive(b, 10.0, 0.6, 1.0) // sans réseau, puis les deux se retrouvent
        b = sync("b", b); a = sync("a", a); check(a, 1060.0, 63.6, 74.0); check(b, 1060.0, 63.6, 74.0)
        // Un plein arrive sur chaque téléphone : il n'est pas compté deux fois
        val fill = Fill("2026-12-25T10:00", "SP95", 6.0, 1.8)
        fun full(v: Vehicle) = Counters.follow(v, fill.applyTo(v.copy(profile = v.profile.copy(fuel = Fuel.SP95))))
        a = full(a); b = full(b); a = sync("a", a); b = sync("b", b); check(a, 1060.0, 63.6, 84.0); check(b, 1060.0, 63.6, 84.0)
        // Voiture créée à la main : son niveau reste, les kilomètres se rejoignent ; un niveau corrigé suit
        var c = sync("c", Vehicle("9", "Laguna", profile = io.github.marlboro62.obd2ha.core.Profile(level = 84.0))); check(c, 1060.0, 63.6, 84.0)
        a = Counters.follow(a, a.copy(profile = a.profile.copy(level = 70.0))); a = sync("a", a); c = sync("c", c); check(c, 1060.0, 63.6, 70.0)
        assertEquals(config, Json.read(Json.write(config)))
    }
}
