package io.github.marlboro62.obd2ha.data

import io.github.marlboro62.obd2ha.core.Skin
import io.github.marlboro62.obd2ha.core.Vehicle
import java.util.UUID

/** Voiture affichée : celle qui est lue, sinon celle qui est choisie, sinon la seule. */
fun Config.shown(read: String?): Vehicle? = vehicles.find { read != null && it.name == read } ?: vehicles.find { it.id == selected } ?: vehicles.singleOrNull()

/** Garder, reprendre et retirer des thèmes. [car] : voiture dont les cadrans sont concernés. */
object Skins {
    fun current(c: Config, car: Vehicle?, name: String = "", id: String = ""): Skin =
        Skin(id, name, c.look, c.theme, c.accent, c.mine, (c.vehicles.find { it.id == car?.id })?.dials.orEmpty())

    fun shown(c: Config, car: Vehicle?, s: Skin): Boolean = dress(c, car, s) == c

    private fun dress(c: Config, car: Vehicle?, s: Skin) = c.copy(look = s.look, theme = s.theme, accent = s.accent, mine = s.mine,
        vehicles = c.vehicles.map { if (it.id == car?.id) it.copy(dials = Skin.dress(it.dials, s.dials)) else it })

    /** L'apparence actuelle est-elle perdue si une autre la remplace ? */
    fun unsaved(c: Config, car: Vehicle?): Boolean = current(c, car).let { now -> now != current(Config(), null) && c.skins.none { it.copy(id = "", name = "") == now } }

    /** Ajoute [s], ou remplace le thème du même nom si [replace]. */
    fun keep(c: Config, s: Skin, replace: Boolean = false): Config {
        val same = c.skins.find { it.name.equals(s.name, true) }.takeIf { replace }
        if (same != null) return c.copy(skins = c.skins.map { if (it.id == same.id) s.copy(id = same.id) else it })
        if (c.skins.size >= Skin.MAX) return c
        return c.copy(skins = c.skins + s.copy(id = s.id.ifEmpty { UUID.randomUUID().toString() }, name = Skin.free(s.name, c.skins.map { it.name })))
    }

    /** Une apparence jamais gardée l'est d'abord, sous « Avant … » : rien n'est perdu. */
    fun wear(c: Config, car: Vehicle?, s: Skin): Config = dress(if (unsaved(c, car)) keep(c, current(c, car, Skin.clean("Avant ${s.name}"))) else c, car, s)
}
