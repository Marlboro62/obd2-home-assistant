package io.github.marlboro62.obd2ha

import io.github.marlboro62.obd2ha.core.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

/** Carnet de la voiture : bilan, batterie, entretien. */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34])
class BookTest {
    private val t0 = 1_798_000_000_000L // 22 décembre 2026
    private val utc = ZoneOffset.UTC
    private val today = LocalDate.of(2026, 12, 29)

    @Test fun bilanParConducteur() {
        var b = Book().add(Ride(t0, t0 + 1, 10.0, 12.0, "Paul", 10.0, 0.7, 1.2), utc)
        // Repris après une pause : il remplace le premier compte
        val again = Ride(t0, t0 + 9, 25.0, 30.0, "Paul", 25.0, 1.75, 3.0, listOf("P0420"))
        b = b.add(again, utc)
        assertEquals(Tally(25.0, 25.0, 1.75, 3.0, 30.0, 1), b.months["2026-12"]!!["Paul"])
        assertEquals(b, b.add(again.copy(km = 3.0), utc)); assertEquals(b, b.add(again.copy(id = t0 - 5), utc))
        b = b.add(Ride(t0 + 100, t0 + 200, 5.0, 6.0, "Camille"), utc)
        assertEquals(30.0, b.km, 1e-9); assertEquals(7.0, b.months["2026-12"]!!["Paul"]!!.average!!, 1e-9); assertNull(b.months["2026-12"]!!["Camille"]!!.average)
        // Un an et un mois gardés
        var many = Book(); for (i in 0 until 20) many = many.add(Ride(t0 + i * 31L * 86_400_000, 0, 1.0, 1.0), utc)
        assertEquals(Book.KEEP, many.months.size); assertEquals(20.0, many.km, 1e-9)
        assertEquals("25,0 km en 30 min", again.title)
        assertEquals("Au volant : Paul · 1,75 L (7,0 L/100 km) · 3,00 € · Nouveau code défaut : P0420", again.text)
        assertEquals("Aucun nouveau code défaut", Ride(1, 2, 3.0, 4.0).text)
    }

    @Test fun relectureEtPartage() {
        val care = Care("a1", "Vidange", 15_000, 12, 170_000.0, "2026-01-10", 5)
        val b = Book().add(Ride(t0, t0 + 1, 10.0, 12.0, "Paul", 10.0, 0.7, 1.2, listOf("P0420")), utc).start(Start(t0, 12.5, 10.1, 14.2)).care(care).odo(180_000.0, 7).copy(told = mapOf("a1" to "2026-12-01"), batteryTold = 3)
        assertEquals(b, Book.read(JSONObject(b.json().toString())))
        assertEquals(Book(), Book.read(null)); assertEquals(Book(), Book.read(JSONObject("""{"km":1,"cares":[{"name":"sans numéro"}]}""")))
        assertEquals("good", JSONObject(b.ask()).getJSONObject("battery").getString("level"))

        // L'autre téléphone a roulé 30 km et noté la vidange plus tard
        val h = b.hear("""{"km":30,"months":{"2026-12":{"Camille":[30,0,0,0,40,2]}},"cares":[{"id":"a1","name":"Vidange","everyKm":15000,"lastKm":180000,"lastDay":"2026-12-20","at":9}],"odo":{"at":6,"value":1,"base":1}}""")
        assertEquals(180_030.0, h.odometer!!, 1e-6); assertEquals(180_000.0, h.cares.single().lastKm!!, 0.0)
        assertEquals(setOf("Paul", "Camille"), h.all["2026-12"]!!.keys); assertEquals(b.months, h.months)
        assertEquals(h, h.hear("illisible")); assertEquals(h, h.hear("""{"km":30,"months":{"2026-12":{"Camille":[30,0,0,0,40,2]}},"cares":[{"id":"a1","name":"Vieille","at":2}]}"""))
        // Sauvegarde reprise ailleurs : mêmes totaux, rien en propre
        val o = h.handOver(); assertEquals(0.0, o.km, 0.0); assertEquals(h.all, o.all); assertEquals(h.odometer!!, o.odometer!!, 1e-6)
    }

    @Test fun entretien() {
        val oil = Care("a", "Vidange", 15_000, 12, 170_000.0, "2026-06-01"); val mot = Care("b", "Contrôle technique", null, 24, null, "2025-01-15")
        val b = Book().odo(184_200.0, 1).care(oil).care(mot).care(Care("c", "Supprimé", 1, null, 1.0, gone = true)).care(Care("d", "Pneus", 40_000))
        val d = b.dues(today)
        assertEquals(listOf("Contrôle technique", "Vidange", "Pneus"), d.map { it.care.name })
        assertEquals("Dans 17 jours", d[0].text); assertEquals("Dans 800 km ou 5 mois", d[1].text); assertEquals("Indique quand il a été fait", d[2].text)
        assertEquals(listOf("b", "a"), b.reminders(today).map { it.care.id })
        val told = b.copy(told = mapOf("a" to "2026-12-25", "b" to "2026-12-20"))
        assertEquals(listOf("b"), told.reminders(today).map { it.care.id })
        assertEquals("À faire : dépassé de 200 km", b.odo(185_200.0, 2).dues(today).first { it.care.id == "a" }.text)
        // Les trajets font avancer le compteur
        assertEquals(184_210.0, b.add(Ride(t0, t0 + 1, 10.0, 9.0), utc).odometer!!, 1e-6)
        assertEquals(LocalDate.of(2026, 2, 28), Fr.parseDay("28/02/2026")); assertNull(Fr.parseDay("31/02/2026")); assertEquals("29/12/2026", Fr.day("2026-12-29"))
        assertEquals("décembre 2026", Fr.month("2026-12")); assertEquals("1 h 05 min".removeSuffix(" min"), Fr.duration(65.0))
    }

    private val volts = StandardPids.ALL.first()

    @Test fun demarrages() {
        val w = StartWatch(); var now = t0; var last: Start? = null
        fun feed(v: Double, rpm: Double?, n: Int, step: Long = 1000) = repeat(n) { now += step; w.step(Reading(volts, v, now), rpm, t0 - 7_200_000, now)?.let { last = it } }
        feed(12.4, 0.0, 5); assertEquals(12.4, last!!.rest!!, 1e-9); assertNull(last!!.crank)
        feed(9.8, null, 1); feed(10.4, null, 1); assertEquals(9.8, last!!.crank!!, 1e-9)
        feed(14.2, 900.0, 30, 5000); assertEquals(14.2, last!!.charge!!, 1e-9); assertEquals(12.4, last!!.rest!!, 1e-9)
        val first = last!!
        // Coupé puis relancé tout de suite : pas une mesure au repos
        feed(12.9, 0.0, 20); feed(14.0, 900.0, 40, 5000); assertEquals(first, last)
        // Le lendemain
        now += 50_000_000; feed(11.7, 0.0, 4); assertEquals(11.7, last!!.rest!!, 1e-9); assertNotEquals(first.at, last!!.at)
        // Trajet fini il y a dix minutes sur ce téléphone : ignoré
        assertNull(StartWatch().let { s -> (1..9).firstNotNullOfOrNull { s.step(Reading(volts, 12.8, t0 + it * 1000), 0.0, t0 - 600_000, t0 + it * 1000) } })
    }

    @Test fun batterie() {
        fun of(vararg s: Start) = Book(starts = s.toList())
        assertEquals(Health.UNKNOWN, Book().health)
        assertEquals(Health.GOOD, of(Start(1, 12.6, 10.4, 14.1)).health)
        assertEquals(Health.WATCH, of(Start(1, 12.1)).health); assertEquals(Health.WATCH, of(Start(1, 12.6, 9.2)).health)
        assertEquals(Health.WATCH, of(Start(1, 12.6, null, 12.5), Start(2, 12.6, null, 12.6)).health)
        val one = of(Start(1, 12.5), Start(2, 11.6)); assertFalse(one.batteryAlert)
        val two = one.start(Start(3, 11.7)); assertEquals(Health.WEAK, two.health); assertTrue(two.batteryAlert); assertFalse(two.copy(batteryTold = 3).batteryAlert)
    }

    @Test fun compteurDeLaVoiture() {
        val p = StandardPids.ALL.first()
        fun pid(name: String, unit: String = "km") = p.copy(key = name, name = name, unit = unit)
        assertEquals("Kilométrage", Book.odometer(listOf(pid("Distance du trajet"), pid("Kilométrage avant vidange"), pid("Kilométrage")))?.name)
        assertNull(Book.odometer(listOf(pid("Kilométrage du trajet"), pid("Odomètre", "mi"))))
    }
}
