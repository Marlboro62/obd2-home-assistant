package io.github.marlboro62.obd2ha.data

import io.github.marlboro62.obd2ha.core.Alarm
import io.github.marlboro62.obd2ha.core.Book
import io.github.marlboro62.obd2ha.core.Dial
import io.github.marlboro62.obd2ha.core.Bounds
import io.github.marlboro62.obd2ha.core.LinkType
import io.github.marlboro62.obd2ha.core.Mine
import io.github.marlboro62.obd2ha.core.Skin
import io.github.marlboro62.obd2ha.core.Units
import io.github.marlboro62.obd2ha.core.Vehicle
import org.json.JSONArray
import org.json.JSONObject

data class Config(
    /** Adresse privée affichée par l'intégration, clé comprise. */
    val url: String = "",
    val intervalS: Int = 2,
    val gps: Boolean = true,
    val keepScreenOn: Boolean = true,
    /** Véhicule choisi, ou vide : l'appli essaie chaque adaptateur. */
    val selected: String = "",
    val vehicles: List<Vehicle> = emptyList(),
    /** « auto », « clair » ou « sombre ». */
    val theme: String = "auto",
    val accent: Int = 0,
    /** Tableau de bord, et celui de la nuit : vide, le même. */
    val look: String = "couleurs",
    val nightLook: String = "",
    val mine: Mine = Mine(),
    /** Centre du combiné numérique, voir [io.github.marlboro62.obd2ha.core.Center]. */
    val center: String = "carte",
    /** Thèmes gardés, voir [Skins]. */
    val skins: List<Skin> = emptyList(),
    val autoStart: Boolean = true,
    val units: Units = Units(),
    /** Intervalle des mesures lentes. */
    val slowS: Int = 10,
    val voice: Boolean = true,
    val voiceLink: Boolean = false,
    val alarms: List<Alarm> = emptyList(),
    /** Zones de danger de la Sécurité routière, en France. */
    val zones: Boolean = true,
    val voiceZones: Boolean = true,
    /** Surveillance des codes défaut et de la température du moteur. */
    val watchFaults: Boolean = true,
    val warmUp: Boolean = true,
    val voiceEngine: Boolean = true,
    /** Rappel de retirer l'adaptateur. */
    val remind: Boolean = true,
    /** Résumé à la fin de chaque trajet. */
    val rideNote: Boolean = true,
    /** Accidents et travaux de Bison Futé, sans envoyer la position. */
    val events: Boolean = true,
    /** Onglet Carte : la zone affichée est demandée à OpenFreeMap. */
    val liveMap: Boolean = false,
    /** Qui conduit avec ce téléphone. */
    val driver: String = "",
    /** Numéro tiré au hasard : distingue les téléphones d'une même voiture. */
    val phone: String = "",
    /** Démos supprimées ou renommées ici, encore à retirer de Home Assistant. */
    val gone: Set<String> = emptySet(),
    /** Détection d'accident, et personne à appeler : gardée sur ce téléphone seulement. */
    val crash: Boolean = true,
    val sosName: String = "",
    val sosNumber: String = "",
    /** L'explication du premier démarrage a été lue. */
    val crashSeen: Boolean = false,
    /** Mode démo : les vraies voitures, mises de côté telles quelles ; null hors démo. */
    val parked: List<Vehicle>? = null,
) {
    val demo: Boolean get() = parked != null

    /** Nom envoyé, noté dans le carnet et écrit sur les vidéos : pendant la démo, jamais le vrai prénom. */
    val who: String get() = if (demo) DEMO_DRIVER else driver.trim()

    /** Remplace les voitures par une voiture inventée, sans toucher aux vraies. */
    fun enterDemo(): Config = if (demo) this else copy(parked = vehicles, selected = "", vehicles = listOf(Vehicle(DEMO_ID, DEMO_NAME, LinkType.DEMO)))

    /** Rend les vraies voitures ; la voiture inventée disparaît avec ses trajets. */
    fun leaveDemo(): Config = parked?.let { copy(parked = null, selected = "", vehicles = it, alarms = alarms.filter { a -> a.vehicleId != DEMO_ID }) } ?: this

    companion object {
        const val DEMO_ID = "mode-demo"
        const val DEMO_NAME = "Voiture démo"
        /** Le vrai prénom ne part pas avec des valeurs inventées. */
        const val DEMO_DRIVER = "Camille"
    }
}

object Json {
    fun write(c: Config): String = JSONObject()
        .put("format", 2).put("url", c.url).put("intervalS", c.intervalS).put("gps", c.gps).put("keepScreenOn", c.keepScreenOn)
        .put("selected", c.selected)
        .put("theme", c.theme).put("accent", c.accent).put("look", c.look).put("nightLook", c.nightLook).put("mine", c.mine.json()).put("center", c.center).put("skins", JSONArray(c.skins.map { it.json() })).put("autoStart", c.autoStart).put("slowS", c.slowS)
        .put("miles", c.units.miles).put("fahrenheit", c.units.fahrenheit).put("pressure", c.units.pressure)
        .put("voice", c.voice).put("voiceLink", c.voiceLink)
        .put("zones", c.zones).put("voiceZones", c.voiceZones)
        .put("watchFaults", c.watchFaults).put("warmUp", c.warmUp).put("voiceEngine", c.voiceEngine)
        .put("remind", c.remind).put("rideNote", c.rideNote).put("events", c.events).put("liveMap", c.liveMap)
        .put("driver", c.driver).put("phone", c.phone).put("gone", JSONArray(c.gone.toList()))
        .put("crash", c.crash).put("sosName", c.sosName).put("sosNumber", c.sosNumber).put("crashSeen", c.crashSeen)
        .put("alarms", JSONArray(c.alarms.map(::alarm)))
        .put("vehicles", JSONArray(c.vehicles.map(::vehicle))).apply { c.parked?.let { put("parked", JSONArray(it.map(::vehicle))) } }.toString(1)

    fun read(text: String): Config {
        val o = JSONObject(text)
        return Config(
            url = o.optString("url"), intervalS = o.optInt("intervalS", 2).coerceIn(1, 60), gps = o.optBoolean("gps", true),
            keepScreenOn = o.optBoolean("keepScreenOn", true), selected = o.optString("selected"),
            vehicles = objects(o.optJSONArray("vehicles")).map(::vehicle),
            theme = o.optString("theme", "auto"), accent = o.optInt("accent"), look = o.optString("look", "couleurs"), nightLook = o.optString("nightLook"), mine = Mine.read(o.optJSONObject("mine")), center = o.optString("center", "carte"), skins = objects(o.optJSONArray("skins")).map(Skin::read).filter { it.id.isNotEmpty() && it.name.isNotEmpty() }.distinctBy { it.id }, // Avant le format 2, l'option existait à peine : elle est activée d'office
            autoStart = o.optInt("format") < 2 || o.optBoolean("autoStart", true),
            units = Units(o.optBoolean("miles"), o.optBoolean("fahrenheit"), o.optString("pressure")),
            slowS = o.optInt("slowS", 10).coerceIn(1, 300),
            voice = o.optBoolean("voice", true), voiceLink = o.optBoolean("voiceLink"),
            alarms = objects(o.optJSONArray("alarms")).map(::alarm),
            zones = o.optBoolean("zones", true), voiceZones = o.optBoolean("voiceZones", true),
            watchFaults = o.optBoolean("watchFaults", true), warmUp = o.optBoolean("warmUp", true), voiceEngine = o.optBoolean("voiceEngine", true),
            remind = o.optBoolean("remind", true), rideNote = o.optBoolean("rideNote", true), events = o.optBoolean("events", true), liveMap = o.optBoolean("liveMap"),
            driver = o.optString("driver"), phone = o.optString("phone"),
            gone = o.optJSONArray("gone")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }.orEmpty(),
            crash = o.optBoolean("crash", true), sosName = o.optString("sosName"), sosNumber = o.optString("sosNumber"), crashSeen = o.optBoolean("crashSeen"),
            parked = o.optJSONArray("parked")?.let { objects(it).map(::vehicle) },
        )
    }

    private fun alarm(a: Alarm) = JSONObject().put("id", a.id).put("vehicle", a.vehicleId).put("pid", a.pidId).put("label", a.label)
        .put("unit", a.unit).put("above", a.above).put("threshold", a.threshold).put("enabled", a.enabled)

    private fun alarm(o: JSONObject) = Alarm(
        o.getString("id"), o.optString("vehicle"), o.optString("pid"), o.optString("label"), o.optString("unit"),
        o.optBoolean("above", true), o.optDouble("threshold", 0.0), o.optBoolean("enabled", true),
    )

    private fun vehicle(v: Vehicle) = JSONObject()
        .put("id", v.id).put("name", v.name).put("link", v.link.name).put("address", v.address).put("adapterName", v.adapterName).put("adapterVersion", v.adapterVersion).put("radio", v.radio).put("radioName", v.radioName).put("radioAuto", v.radioAuto).put("radioDone", v.radioDone)
        .put("protocol", v.protocol).put("lastProtocol", v.lastProtocol).put("disabled", JSONArray(v.disabledStandard.toList())).put("heard", JSONArray(v.heard.sorted()))
        .put("peugeot", v.peugeot).put("haName", v.haName).put("pinned", JSONArray(v.pinned)).put("dials", Dial.json(v.dials)).put("guard", v.guard.json())
        .put("trip", v.trip).put("seen", JSONArray(v.seen.toList())).put("book", v.book.json())

    private fun vehicle(o: JSONObject): Vehicle = Vehicle(
        id = o.getString("id"), name = o.optString("name"),
        link = runCatching { LinkType.valueOf(o.optString("link")) }.getOrDefault(LinkType.CLASSIC),
        address = o.optString("address"), adapterName = o.optString("adapterName"), adapterVersion = o.optString("adapterVersion"), radio = o.optString("radio"), radioName = o.optString("radioName"), radioAuto = o.optBoolean("radioAuto", true), radioDone = o.optLong("radioDone"),
        protocol = o.optString("protocol", "0"), lastProtocol = o.optString("lastProtocol"),
        heard = o.optJSONArray("heard")?.let { a -> (0 until a.length()).map { a.getInt(it) }.toSet() }.orEmpty(),
        disabledStandard = o.optJSONArray("disabled")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }.orEmpty(),
        peugeot = o.optBoolean("peugeot"), haName = o.optString("haName"),
        dials = Dial.all(o.optJSONObject("dials")), guard = Bounds.read(o.optJSONObject("guard")),
        pinned = o.optJSONArray("pinned")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty(),
        book = Book.read(o.optJSONObject("book")), trip = o.optString("trip"), seen = o.optJSONArray("seen")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }.orEmpty(),
    )

    private fun objects(a: JSONArray?) = if (a == null) emptyList() else (0 until a.length()).map { a.getJSONObject(it) }
}

/** Tous les réglages dans un fichier, pour changer de téléphone. */
object Backup {
    /** Sans [address], l'adresse privée de Home Assistant n'y figure pas : le QR code la redonne. */
    fun write(c: Config, address: Boolean): String = JSONObject().put("app", "obd2ha").put("backup", 1)
        .put("config", JSONObject(Json.write(c.leaveDemo().copy(url = if (address) c.url else "", sosName = "", sosNumber = "")))).toString(1)

    /** Réglages du fichier, ou null si ce n'est pas une sauvegarde d'OBD2HA. */
    fun read(text: String): Config? = try {
        val o = JSONObject(text)
        if (o.optString("app") != "obd2ha" || o.optInt("backup") != 1) null else Json.read(o.getJSONObject("config").toString()).takeIf { c -> c.vehicles.map { it.id }.distinct().size == c.vehicles.size }
    } catch (e: org.json.JSONException) { null }

    /** Remplace tout, sauf le conducteur : la sauvegarde peut venir du téléphone d'un autre. L'adresse actuelle reste si la sauvegarde n'en contient pas, et la voiture est annoncée à nouveau. */
    fun restore(now: Config, saved: Config): Config = saved.leaveDemo().copy(url = saved.url.ifEmpty { now.url }, sosName = now.sosName, sosNumber = now.sosNumber, driver = now.driver, phone = java.util.UUID.randomUUID().toString(), gone = now.gone, vehicles = saved.leaveDemo().vehicles.map { it.copy(haName = "", book = it.book.handOver()) })
}
