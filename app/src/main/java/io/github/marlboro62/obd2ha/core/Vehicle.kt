package io.github.marlboro62.obd2ha.core

import io.github.marlboro62.obd2ha.Edition

enum class LinkType { CLASSIC, BLE, WIFI, DEMO }

data class Vehicle(
    val id: String,
    /** Nom du profil : le même que celui du véhicule dans Home Assistant. */
    val name: String,
    val link: LinkType = LinkType.CLASSIC,
    /** Adresse Bluetooth, ou « ip:port » en Wi-Fi. */
    val address: String = "",
    val adapterName: String = "",
    val protocol: String = "0",
    val lastProtocol: String = "",
    val pids: List<Pid> = emptyList(),
    /** Clés des PID normalisés à ne pas lire. */
    val disabledStandard: Set<String> = emptySet(),
    /** Véhicule Home Assistant auquel le profil est relié, vide tant que ce n'est pas confirmé. */
    val haName: String = "",
    /** Capteurs à retirer de Home Assistant : leur PID a été supprimé ici. */
    val removed: Set<String> = emptySet(),
    /** Empreinte des noms et unités déjà transmis. */
    val synced: String = "",
    val profile: Profile = Profile(),
    /** Parler au moteur par l'autre adresse : générale en 11 bits, directe en 29 bits. */
    val altHeader: Boolean = false,
    /** Commandes de réglage ajoutées par l'utilisateur, voir [ElmSetup]. */
    val elmSetup: String = "",
    /** Dernier plein reçu de Home Assistant, et ce qui en est affiché. */
    val fillId: String = "",
    val fillText: String = "",
    /** Mesures épinglées en haut de Direct, dans l'ordre, voir [Readings.id]. */
    val pinned: List<String> = emptyList(),
    /** Marque choisie pour le logo, vide pour la reconnaître dans le nom, voir [Brand]. */
    val brand: String = "",
    /** Trajet en cours, voir [TripComputer.state]. */
    val trip: String = "",
    /** Codes défaut déjà signalés. */
    val seen: Set<String> = emptySet(),
    /** Compté par les autres téléphones, déjà compris dans [profile] ; null avant le premier échange. Voir [Counters]. */
    val others: Counters? = null,
    /** Variation du niveau du réservoir notée ici, pleins exclus. */
    val drift: Double = 0.0,
) {
    /** Peut être annoncée à Home Assistant et suivie par sa position, même sans adaptateur. La Lite y montre aussi sa démo. */
    val named: Boolean get() = name.isNotBlank() && (link != LinkType.DEMO || Edition.lite)
    /** Mauvais adaptateur : la voiture garde tout le reste. */
    fun unplugged() = copy(link = LinkType.CLASSIC, address = "", adapterName = "", lastProtocol = "")
    val ready: Boolean get() = name.isNotBlank() && (link == LinkType.DEMO || address.isNotBlank())
}

/** Nom courant d'un adaptateur OBD2 : il est proposé avant le casque, la montre ou l'imprimante. */
fun obdName(name: String) = Regex("obd|bdii|elm.?327|v-?link|vgate|icar|carista|konnwei|veepeak|kiwi", RegexOption.IGNORE_CASE).containsMatchIn(name)
