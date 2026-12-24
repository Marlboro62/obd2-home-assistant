package io.github.marlboro62.obd2ha.core

import org.json.JSONException
import org.json.JSONObject
import java.util.Locale

/** Plein noté dans Home Assistant. [id] est sa date : le même plein n'est jamais compté deux fois. */
data class Fill(val id: String, val fuel: String, val litres: Double, val price: Double?) {
    /** Voiture après ce plein ; inchangée s'il est déjà compté. */
    fun applyTo(v: Vehicle): Vehicle {
        if (v.fillId == id) return v
        val day = if (id.length >= 10) ", le ${id.substring(8, 10)}/${id.substring(5, 7)}" else ""
        val text = String.format(Locale.FRANCE, "%.2f", litres).trimEnd('0').trimEnd(',') + " L de $fuel$day"
        val f = Fuel.entries.find { it != Fuel.UNKNOWN && (it.label.equals(fuel, true) || it.code.equals(fuel, true)) }
        val slot = f?.let { slot(v.profile, it) }
        if (f == null || slot == null) return v.copy(fillId = id, fillText = "$text. Carburant non prévu pour cette voiture : niveau et prix inchangés.")
        val second = slot == 2
        val p = v.profile.let { if (second) it.copy(fuel2 = f) else it.copy(fuel = f) }
        val priced = when {
            price == null -> p
            second -> p.copy(price2 = price, station = "")
            else -> p.copy(pricePerL = price, station = "")
        }
        val filled = priced.refuel(litres, second)
        return v.copy(profile = filled ?: priced, fillId = id, fillText = if (filled != null) text else "$text. Indique la capacité et le niveau du réservoir pour qu'il soit compté.")
    }

    /** Le même carburant, sinon une autre essence sans plomb à sa place, sinon une place libre. */
    private fun slot(p: Profile, f: Fuel): Int? = when {
        p.fuel == f -> 1
        p.fuel2 == f -> 2
        f in UNLEADED && p.fuel in UNLEADED -> 1
        f in UNLEADED && p.fuel2 in UNLEADED -> 2
        p.fuel == Fuel.UNKNOWN -> 1
        p.fuel2 == Fuel.UNKNOWN && f != Fuel.DIESEL && p.fuel != Fuel.DIESEL -> 2
        else -> null
    }

    companion object {
        private val UNLEADED = setOf(Fuel.SP95, Fuel.SP98, Fuel.E10)

        /** Question jointe à un envoi : y a-t-il un plein plus récent que celui-ci ? */
        fun ask(v: Vehicle) = "fill" to v.fillId

        fun parse(line: String): Fill? = try {
            val o = JSONObject(line)
            Fill(o.getString("id"), o.getString("fuel"), o.getDouble("litres"), o.optDouble("price").takeIf { it > 0 && it <= 20 })
                .takeIf { it.id.isNotEmpty() && it.litres > 0 && it.litres <= 300 }
        } catch (e: JSONException) { null }
    }
}
