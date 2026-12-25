package io.github.marlboro62.obd2ha.core

/**
 * Compteurs d'une voiture. Chaque téléphone envoie ce qu'il a compté lui-même et reçoit la somme des autres :
 * un envoi perdu ou répété ne fausse rien, et tous affichent le même total.
 */
data class Counters(val km: Double = 0.0, val fuelKm: Double = 0.0, val litres: Double = 0.0, /** Variation du niveau en %, pleins exclus. */ val level: Double = 0.0) {
    val text: String get() = listOf(km, fuelKm, litres, level).joinToString(";", transform = Payload::number)

    companion object {
        fun parse(s: String): Counters? = s.split(';').map { it.toDoubleOrNull()?.takeIf(Double::isFinite) ?: return null }.takeIf { it.size == 4 }?.let { Counters(it[0], it[1], it[2], it[3]) }

        fun newPhone(): String = java.util.UUID.randomUUID().toString()

        /** Joint à un envoi. */
        fun ask(phone: String, v: Vehicle): List<Pair<String, String>> = if (phone.isEmpty()) emptyList() else listOf("phone" to phone, "own" to own(v).text)

        /** Ce que ce téléphone a compté. */
        fun own(v: Vehicle): Counters = v.others.let { o -> Counters(v.profile.totalKm - (o?.km ?: 0.0), v.profile.fuelKm - (o?.fuelKm ?: 0.0), v.profile.fuelL - (o?.litres ?: 0.0), v.drift) }

        /** Reporte ce que les autres téléphones ont compté depuis la dernière fois. */
        fun hear(v: Vehicle, now: Counters): Vehicle {
            if (now == v.others) return v
            val old = v.others ?: Counters()
            val p = v.profile
            // Au premier contact, le niveau indiqué ici tient déjà compte des trajets passés
            val level = if (v.others == null) p.level else p.level?.let { (it + now.level - old.level).coerceIn(0.0, 100.0) }
            return v.copy(others = now, profile = p.copy(totalKm = p.totalKm + now.km - old.km, fuelKm = p.fuelKm + now.fuelKm - old.fuelKm, fuelL = p.fuelL + now.litres - old.litres, level = level))
        }

        /** Voiture reprise d'une sauvegarde : ce qui y est compté appartient aux téléphones d'avant. */
        fun handOver(v: Vehicle): Vehicle = v.copy(others = own(v).let { me -> Counters(v.profile.totalKm, v.profile.fuelKm, v.profile.fuelL, me.level + (v.others?.level ?: 0.0)) }, drift = 0.0)

        /** Note une baisse ou une correction du niveau faite ici. Un plein ne compte pas : chaque téléphone le reçoit. */
        fun follow(old: Vehicle?, new: Vehicle): Vehicle {
            val a = old?.profile?.level; val b = new.profile.level
            return if (old == null || a == null || b == null || a == b || old.fillId != new.fillId || old.others != new.others) new else new.copy(drift = old.drift + b - a)
        }
    }
}
