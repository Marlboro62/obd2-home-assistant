package io.github.marlboro62.obd2ha.core

enum class LinkType { CLASSIC, BLE, WIFI, DEMO }

data class Vehicle(
    val id: String,
    /** Nom du profil : le même que celui du véhicule dans Home Assistant. */
    val name: String,
    val link: LinkType = LinkType.CLASSIC,
    /** Adresse Bluetooth, ou « ip:port » en Wi-Fi. */
    val address: String = "",
    val adapterName: String = "",
    /** Version annoncée par l'adaptateur à la dernière connexion. */
    val adapterVersion: String = "",
    /** Autoradio ou kit mains libres dont la connexion démarre la lecture, vide pour ne rien démarrer. */
    val radio: String = "",
    val radioName: String = "",
    /** Coupé, le choix est gardé mais ne démarre rien. */
    val radioAuto: Boolean = true,
    /** Dernière demande de Home Assistant appliquée ici, voir [io.github.marlboro62.obd2ha.service.CarBluetooth]. */
    val radioDone: Long = 0,
    val protocol: String = "0",
    val lastProtocol: String = "",
    /** Clés des PID normalisés à ne pas lire. */
    val disabledStandard: Set<String> = emptySet(),
    /** PID normalisés que la voiture a annoncés à la dernière connexion, vide avant la première. */
    val heard: Set<Int> = emptySet(),
    /** Lire aussi [PeugeotPids]. */
    val peugeot: Boolean = false,
    /** Véhicule Home Assistant auquel le profil est relié, vide tant que ce n'est pas confirmé. */
    val haName: String = "",
    /** Mesures épinglées en haut de Direct, dans l'ordre, voir [Readings.id]. */
    val pinned: List<String> = emptyList(),
    /** Cadrans réglés, par mesure, voir [Readings.id]. */
    val dials: Map<String, Dial> = emptyMap(),
    /** Seuils des voyants du combiné. */
    val guard: Bounds = Bounds(),
    /** Trajet en cours, voir [TripComputer.state]. */
    val trip: String = "",
    /** Codes défaut déjà signalés. */
    val seen: Set<String> = emptySet(),
    /** Bilan, batterie, entretien et dernier trajet. */
    val book: Book = Book(),
) {
    /** Peut être annoncée à Home Assistant et suivie par sa position, même sans adaptateur. La démo aussi. */
    val named: Boolean get() = name.isNotBlank()
    /** Mauvais adaptateur : la voiture garde tout le reste. */
    fun unplugged() = copy(link = LinkType.CLASSIC, address = "", adapterName = "", adapterVersion = "", lastProtocol = "")
    val ready: Boolean get() = name.isNotBlank() && (link == LinkType.DEMO || address.isNotBlank())
}

/** Nom courant d'un adaptateur OBD2 : il est proposé avant le casque, la montre ou l'imprimante. */
fun obdName(name: String) = Regex("obd|bdii|elm.?327|v-?link|vgate|icar|carista|konnwei|veepeak|kiwi", RegexOption.IGNORE_CASE).containsMatchIn(name)
