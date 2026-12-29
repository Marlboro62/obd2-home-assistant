package io.github.marlboro62.obd2ha

import io.github.marlboro62.obd2ha.core.*
import io.github.marlboro62.obd2ha.data.Backup
import io.github.marlboro62.obd2ha.data.Config
import org.junit.Assert.*
import org.junit.Test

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
        val i = elm.identify()
        assertEquals("VF1ABD2HADEM00001", i.vin)
        assertTrue(i.ecus.toString(), i.ecus.any { it.address == "7E0" && "P0420" in it.codes })
        assertTrue(log.none { "56 46 31" in it || "564631" in it || "VF1" in it })
        assertTrue(log.any { "numéro masqué" in it })
        // Surveillance : rien avant dix secondes, une lecture, puis plus rien tant que rien ne change
        val m = FaultMonitor(1000)
        assertFalse(m.due(50_000)); assertFalse(m.due(59_000)); assertTrue(m.due(60_000))
        assertEquals(3, m.check(elm, 60_000)!!.all.size)
        assertFalse(m.due(60_500)); assertTrue(m.due(61_000)); assertNull(m.check(elm, 61_000))
        for (bad in listOf("04", "0901", "0200", "020C01", "0904", "2101", "22F190", "ATSP")) assertFalse(bad, ElmClient.ALLOWED.matches(bad))
    }

    @Test fun moteurFroid() {
        val w = WarmWatch(); var t = 0L
        fun at(temp: Double?, r: Double?, ms: Long = 1000) = w.step(temp, r, run { t += ms; t })
        assertNull(at(20.0, 3500.0)); assertNull(at(20.0, 3500.0))
        assertEquals(WarmWatch.Event.HARD, at(20.0, 3500.0))
        repeat(10) { assertNull(at(25.0, 4000.0)) } // pas toutes les secondes
        assertNull(at(79.0, 4000.0))
        assertEquals(WarmWatch.Event.WARM, at(80.0, 1000.0)); assertNull(at(90.0, 5000.0))
        // Déjà chaud à la connexion, ou température inconnue : aucune annonce
        val hot = WarmWatch(); assertNull(hot.step(88.0, 5000.0, 1)); assertNull(hot.step(null, 5000.0, 2))
        assertEquals("k5", WarmWatch.coolant(StandardPids.ALL)!!.key); assertNull(WarmWatch.coolant(emptyList()))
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

    @Test fun pauseDuTrajet() {
        val r = Readings(); val trip = TripComputer(r); var now = 1_000_000_000L
        fun drive(seconds: Int, v: Double) = repeat(seconds) { now += 1000; r.put(Reading(speed, v, now)); trip.step(now) }
        drive(1, 0.0); drive(60, 60.0); drive(30, 0.0)
        assertEquals(0.0 to 60.0, r.extremes(speed))
        val km = r.get(TripComputer.TRIP_KM)!!.value
        // L'appli fermée puis rouverte dix minutes après : le trajet continue
        val again = TripComputer(r, trip.state()); now += 600_000
        assertTrue(again.resumable(now)); assertFalse(again.resumable(now, 120_000)); assertFalse(again.resumable(now + 1_800_000))
        r.put(Reading(speed, 0.0, now)); again.step(now)
        assertEquals(km, r.get(TripComputer.TRIP_KM)!!.value, 1e-6)
        assertFalse(TripComputer(r, "abîmé;1").resumable(now))
        r.clear(all = false); assertEquals(60.0, r.extremes(speed)!!.second, 1e-9); r.clear(); assertNull(r.extremes(speed))
    }

    @Test fun sauvegarde() {
        val url = "http://ha/api/webhook/0123456789abcdef#SECRET"
        val c = Config(url = url, remind = false, vehicles = listOf(Vehicle("m", "Mercedes", haName = "Mercedes", seen = setOf("P0420"), trip = "1.0;2.0")))
        val text = Backup.write(c, false)
        assertFalse("0123456789abcdef" in text || "SECRET" in text)
        val back = Backup.restore(Config(url = "actuelle"), Backup.read(text)!!)
        assertEquals(c.copy(url = "actuelle", vehicles = c.vehicles.map { it.copy(haName = "") }, phone = back.phone), back)
        assertTrue(back.phone.isNotEmpty())
        assertEquals(url, Backup.restore(Config(url = "actuelle"), Backup.read(Backup.write(c, true))!!).url)
        for (bad in listOf("", "{}", "[1]", "{\"app\":\"obd2ha\",\"backup\":2,\"config\":{}}", "{\"app\":\"obd2ha\",\"backup\":1}")) assertNull(bad, Backup.read(bad))
    }

}
