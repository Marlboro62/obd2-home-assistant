package io.github.marlboro62.obd2ha.data

import io.github.marlboro62.obd2ha.core.Counters
import io.github.marlboro62.obd2ha.core.Alarm
import io.github.marlboro62.obd2ha.core.Cloud
import io.github.marlboro62.obd2ha.core.CloudKind
import io.github.marlboro62.obd2ha.core.Definition
import io.github.marlboro62.obd2ha.core.Fuel
import io.github.marlboro62.obd2ha.core.Lens
import io.github.marlboro62.obd2ha.core.LinkType
import io.github.marlboro62.obd2ha.core.Profile
import io.github.marlboro62.obd2ha.core.Units
import io.github.marlboro62.obd2ha.core.Pid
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
    /** Habillage de Direct : couleurs, nuit, cadrans, sport ou sobre. */
    val look: String = "couleurs",
    val autoStart: Boolean = true,
    val units: Units = Units(),
    /** Intervalle des mesures lentes. */
    val slowS: Int = 10,
    val logTrips: Boolean = false,
    val voice: Boolean = true,
    val voiceLink: Boolean = false,
    val alarms: List<Alarm> = emptyList(),
    /** Zones de danger de la Sécurité routière, en France. */
    val zones: Boolean = true,
    val voiceZones: Boolean = true,
    /** Limitation de vitesse de la route suivie. null : pas encore demandé, car la position part vers un service public. */
    val limits: Boolean? = null,
    val voiceLimits: Boolean = true,
    /** Surveillance des codes défaut et de la température du moteur. */
    val watchFaults: Boolean = true,
    val warmUp: Boolean = true,
    val voiceEngine: Boolean = true,
    /** Un arrêt de moins de 30 minutes ne termine pas le trajet. */
    val tripPause: Boolean = true,
    /** Rappel de retirer l'adaptateur. */
    val remind: Boolean = true,
    /** Tableau de bord entre le coucher et le lever du soleil, vide pour garder le même. */
    val nightLook: String = "",
    /** Fond de carte des trajets : la zone affichée est demandée à l'IGN. */
    val map: Boolean = false,
    /** Dashcam : filme la route pendant la lecture. */
    val cam: Boolean = false,
    val camSound: Boolean = false,
    /** Caméra avant (vers l'habitacle) au lieu de l'arrière ; chacune garde son réglage. */
    val camFront: Boolean = false,
    val camBackLens: Lens = Lens(),
    val camFrontLens: Lens = Lens(),
    /** Pour les images rapides, voir Dashcam. */
    val camSport: Boolean = false,
    /** Place réservée aux vidéos, en Go. */
    val camGb: Int = 5,
    /** Choc qui protège une séquence, en g. */
    val camShock: Double = 2.0,
    /** Date, vitesse et régime écrits sur l'image. */
    val camText: Boolean = true,
    /** Qui conduit avec ce téléphone : en haut des vidéos et dans leur nom. */
    val driver: String = "",
    /** Derniers réglages des vidéos annoncés à Home Assistant hors lecture. */
    val camTold: String = "",
    /** Destinations des vidéos : chacune reçoit sa copie. « Effacer après l'envoi » se lit sur la première et vaut pour toutes. */
    val cloud: Cloud = Cloud(),
    val cloud2: Cloud = Cloud(),
    val cloud3: Cloud = Cloud(),
    /** Passer par un tunnel de l'appli WireGuard, par son nom ; en Wi-Fi seulement si demandé. */
    val vpn: Boolean = false,
    val vpnTunnel: String = "",
    /** Prend le relais si le premier tombe. */
    val vpnTunnel2: String = "",
    val vpnWifi: Boolean = false,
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
) {
    val camLens: Lens get() = if (camFront) camFrontLens else camBackLens
    val clouds: List<Cloud> get() = listOf(cloud, cloud2, cloud3)
    fun with(slot: Int, c: Cloud) = when (slot) { 0 -> copy(cloud = c); 1 -> copy(cloud2 = c); else -> copy(cloud3 = c) }
    /** Réglages des vidéos en une ligne, pour savoir s'ils ont changé. */
    val camState: String get() = listOf(cam, clouds.any { it.auto && it.host != "none" }, clouds.map { it.host }.filter { it != "none" }.joinToString(",")).joinToString("|")
    /** Un téléphone qui n'a jamais servi à filmer n'efface pas ce que l'autre a annoncé pour la même voiture. */
    val camSilent: Boolean get() = camState == CAM_OFF && (camTold.isEmpty() || camTold == CAM_OFF)
    /** « Mercedes Camille » */
    fun crew(car: String): String = listOf(car.trim(), driver.trim()).filter { it.isNotEmpty() }.joinToString(" ")
    val pauseMs: Long get() = if (tripPause) 30 * 60_000L else 2 * 60_000L
}

object Json {
    fun write(c: Config): String = JSONObject()
        .put("format", 2).put("url", c.url).put("intervalS", c.intervalS).put("gps", c.gps).put("keepScreenOn", c.keepScreenOn)
        .put("selected", c.selected)
        .put("theme", c.theme).put("accent", c.accent).put("look", c.look).put("autoStart", c.autoStart).put("slowS", c.slowS)
        .put("miles", c.units.miles).put("fahrenheit", c.units.fahrenheit).put("pressure", c.units.pressure)
        .put("logTrips", c.logTrips).put("voice", c.voice).put("voiceLink", c.voiceLink)
        .put("zones", c.zones).put("voiceZones", c.voiceZones).put("limits", c.limits).put("voiceLimits", c.voiceLimits)
        .put("watchFaults", c.watchFaults).put("warmUp", c.warmUp).put("voiceEngine", c.voiceEngine).put("tripPause", c.tripPause)
        .put("remind", c.remind).put("nightLook", c.nightLook).put("map", c.map)
        .put("vpn", c.vpn).put("vpnTunnel", c.vpnTunnel).put("vpnTunnel2", c.vpnTunnel2).put("vpnWifi", c.vpnWifi)
        .put("cam", c.cam).put("camSound", c.camSound).put("camFront", c.camFront).put("camBackLens", lens(c.camBackLens)).put("camFrontLens", lens(c.camFrontLens)).put("camSport", c.camSport).put("camGb", c.camGb).put("camShock", c.camShock).put("camText", c.camText).put("driver", c.driver).put("camTold", c.camTold)
        .put("cloud", cloud(c.cloud)).put("cloud2", cloud(c.cloud2)).put("cloud3", cloud(c.cloud3)).put("phone", c.phone).put("gone", JSONArray(c.gone.toList()))
        .put("crash", c.crash).put("sosName", c.sosName).put("sosNumber", c.sosNumber).put("crashSeen", c.crashSeen)
        .put("alarms", JSONArray(c.alarms.map(::alarm)))
        .put("vehicles", JSONArray(c.vehicles.map(::vehicle))).toString(1)

    fun read(text: String): Config {
        val o = JSONObject(text)
        return Config(
            url = o.optString("url"), intervalS = o.optInt("intervalS", 2).coerceIn(1, 60), gps = o.optBoolean("gps", true),
            keepScreenOn = o.optBoolean("keepScreenOn", true), selected = o.optString("selected"),
            vehicles = objects(o.optJSONArray("vehicles")).map(::vehicle),
            theme = o.optString("theme", "auto"), accent = o.optInt("accent"), look = o.optString("look", "couleurs"), // Avant le format 2, l'option existait à peine : elle est activée d'office
            autoStart = o.optInt("format") < 2 || o.optBoolean("autoStart", true),
            units = Units(o.optBoolean("miles"), o.optBoolean("fahrenheit"), o.optString("pressure")),
            slowS = o.optInt("slowS", 10).coerceIn(1, 300), logTrips = o.optBoolean("logTrips"),
            voice = o.optBoolean("voice", true), voiceLink = o.optBoolean("voiceLink"),
            alarms = objects(o.optJSONArray("alarms")).map(::alarm),
            zones = o.optBoolean("zones", true), voiceZones = o.optBoolean("voiceZones", true),
            limits = if (o.has("limits")) o.optBoolean("limits") else null, voiceLimits = o.optBoolean("voiceLimits", true),
            watchFaults = o.optBoolean("watchFaults", true), warmUp = o.optBoolean("warmUp", true), voiceEngine = o.optBoolean("voiceEngine", true), tripPause = o.optBoolean("tripPause", true),
            remind = o.optBoolean("remind", true), nightLook = o.optString("nightLook"), map = o.optBoolean("map"),
            vpn = o.optBoolean("vpn"), vpnTunnel = o.optString("vpnTunnel"), vpnTunnel2 = o.optString("vpnTunnel2"), vpnWifi = o.optBoolean("vpnWifi"),
            cam = o.optBoolean("cam"), camSound = o.optBoolean("camSound"), // « camHd » : 1080p dans la 0.2.21
            camFront = o.optBoolean("camFront"), camBackLens = lens(o.optJSONObject("camBackLens"), if (o.optBoolean("camHd")) Lens(Definition.FHD) else Lens()), camFrontLens = lens(o.optJSONObject("camFrontLens"), Lens()), camSport = o.optBoolean("camSport"),
            camGb = o.optInt("camGb", 5).coerceIn(1, 500),
            camShock = o.optDouble("camShock", 2.0).coerceIn(0.5, 10.0), camText = o.optBoolean("camText", true), driver = o.optString("driver"), camTold = o.optString("camTold"), cloud = o.optJSONObject("cloud")?.let(::cloud) ?: Cloud(), cloud2 = o.optJSONObject("cloud2")?.let(::cloud) ?: Cloud(), cloud3 = o.optJSONObject("cloud3")?.let(::cloud) ?: Cloud(), phone = o.optString("phone"),
            gone = o.optJSONArray("gone")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }.orEmpty(),
            crash = o.optBoolean("crash", true), sosName = o.optString("sosName"), sosNumber = o.optString("sosNumber"), crashSeen = o.optBoolean("crashSeen"),
        )
    }

    private fun lens(l: Lens) = JSONObject().put("definition", l.definition.name).put("fps", l.fps)
    private fun lens(o: JSONObject?, default: Lens) = if (o == null) default else Lens(runCatching { Definition.valueOf(o.optString("definition")) }.getOrDefault(default.definition), o.optInt("fps", 30).coerceIn(24, 60))

    private fun cloud(c: Cloud) = JSONObject().put("kind", c.kind.name).put("url", c.url).put("user", c.user).put("secret", c.secret).put("bucket", c.bucket)
        .put("region", c.region).put("folder", c.folder).put("auto", c.auto).put("mobile", c.mobile).put("keptOnly", c.keptOnly).put("delete", c.delete)

    private fun cloud(o: JSONObject) = Cloud(
        runCatching { CloudKind.valueOf(o.optString("kind")) }.getOrDefault(CloudKind.NONE), o.optString("url"), o.optString("user"), o.optString("secret"), o.optString("bucket"),
        o.optString("region"), o.optString("folder", "OBD2HA"), o.optBoolean("auto", true), o.optBoolean("mobile"), o.optBoolean("keptOnly"), o.optBoolean("delete"),
    )

    private fun alarm(a: Alarm) = JSONObject().put("id", a.id).put("vehicle", a.vehicleId).put("pid", a.pidId).put("label", a.label)
        .put("unit", a.unit).put("above", a.above).put("threshold", a.threshold).put("enabled", a.enabled)

    private fun alarm(o: JSONObject) = Alarm(
        o.getString("id"), o.optString("vehicle"), o.optString("pid"), o.optString("label"), o.optString("unit"),
        o.optBoolean("above", true), o.optDouble("threshold", 0.0), o.optBoolean("enabled", true),
    )

    private fun vehicle(v: Vehicle) = JSONObject()
        .put("id", v.id).put("name", v.name).put("link", v.link.name).put("address", v.address).put("adapterName", v.adapterName)
        .put("protocol", v.protocol).put("lastProtocol", v.lastProtocol).put("disabled", JSONArray(v.disabledStandard.toList()))
        .put("haName", v.haName).put("synced", v.synced).put("fillId", v.fillId).put("fillText", v.fillText).put("pinned", JSONArray(v.pinned)).put("removed", JSONArray(v.removed.toList()))
        .put("trip", v.trip).putOpt("others", v.others?.text).put("drift", v.drift).put("seen", JSONArray(v.seen.toList()))
        .put("brand", v.brand).put("altHeader", v.altHeader).put("elmSetup", v.elmSetup).put("profile", profile(v.profile)).put("pids", JSONArray(v.pids.map(::pid)))

    private fun vehicle(o: JSONObject): Vehicle = Vehicle(
        id = o.getString("id"), name = o.optString("name"),
        link = runCatching { LinkType.valueOf(o.optString("link")) }.getOrDefault(LinkType.CLASSIC),
        address = o.optString("address"), adapterName = o.optString("adapterName"),
        protocol = o.optString("protocol", "0"), lastProtocol = o.optString("lastProtocol"),
        disabledStandard = o.optJSONArray("disabled")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }.orEmpty(),
        pids = objects(o.optJSONArray("pids")).map(::pid),
        haName = o.optString("haName"), synced = o.optString("synced"), fillId = o.optString("fillId"), fillText = o.optString("fillText"),
        pinned = o.optJSONArray("pinned")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty(),
        removed = o.optJSONArray("removed")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }.orEmpty(),
        trip = o.optString("trip"), others = Counters.parse(o.optString("others")), drift = o.optDouble("drift", 0.0), seen = o.optJSONArray("seen")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }.orEmpty(),
        brand = o.optString("brand"), altHeader = o.optBoolean("altHeader"), elmSetup = o.optString("elmSetup"), profile = o.optJSONObject("profile")?.let(::profile) ?: Profile(),
    )

    private fun profile(p: Profile) = JSONObject()
        .put("type", p.type).put("fuel", p.fuel.name).put("boost", p.boostBar).put("drag", p.drag).put("volumetric", p.volumetric)
        .put("fuelFactor", p.fuelFactor).put("speedFactor", p.speedFactor).put("totalKm", p.totalKm).put("fuelKm", p.fuelKm).put("fuelL", p.fuelL)
        .put("fuel2", p.fuel2.name).putOpt("price2", p.price2).put("share2", p.share2).put("station", p.station)
        .putOpt("engine", p.engineL).putOpt("weight", p.weightKg).putOpt("tank", p.tankL).putOpt("level", p.level).putOpt("price", p.pricePerL).putOpt("maxRpm", p.maxRpm)

    // « PETROL » : nom de l'essence dans la 0.2.5
    private fun fuel(name: String) = if (name == "PETROL") Fuel.SP95 else runCatching { Fuel.valueOf(name) }.getOrDefault(Fuel.UNKNOWN)

    private fun profile(o: JSONObject): Profile {
        fun n(key: String) = o.optDouble(key).takeIf { it.isFinite() }
        val d = Profile()
        return Profile(
            type = o.optString("type"), engineL = n("engine"), weightKg = n("weight"),
            fuel = fuel(o.optString("fuel")), fuel2 = fuel(o.optString("fuel2")), price2 = n("price2"), share2 = n("share2") ?: 0.0, station = o.optString("station"),
            tankL = n("tank"), level = n("level"), pricePerL = n("price"), maxRpm = n("maxRpm"),
            boostBar = n("boost") ?: d.boostBar, drag = n("drag") ?: d.drag, volumetric = n("volumetric") ?: d.volumetric,
            fuelFactor = n("fuelFactor") ?: 1.0, speedFactor = n("speedFactor") ?: 1.0,
            totalKm = n("totalKm") ?: 0.0, fuelKm = n("fuelKm") ?: 0.0, fuelL = n("fuelL") ?: 0.0,
        )
    }

    private fun pid(p: Pid) = JSONObject()
        .put("name", p.name).put("short", p.shortName).put("request", p.request).put("equation", p.equation).put("unit", p.unit)
        .put("header", p.header).put("start", p.startDiagnostic).put("enabled", p.enabled).put("slow", p.slow).put("limited", p.limited)
        .apply { p.min?.let { put("min", it) }; p.max?.let { put("max", it) } }

    private fun pid(o: JSONObject): Pid = Pid.custom(
        name = o.optString("name"), shortName = o.optString("short"), request = o.optString("request"), equation = o.optString("equation"),
        unit = o.optString("unit"), min = o.optDouble("min").takeIf { it.isFinite() }, max = o.optDouble("max").takeIf { it.isFinite() },
        header = o.optString("header"), startDiagnostic = o.optString("start"),
    ).copy(enabled = o.optBoolean("enabled", true), slow = o.optBoolean("slow"), limited = o.optBoolean("limited"))

    private fun objects(a: JSONArray?) = if (a == null) emptyList() else (0 until a.length()).map { a.getJSONObject(it) }
}

/** Tous les réglages dans un fichier, pour changer de téléphone. */
object Backup {
    /** Sans [address], ni l'adresse privée de Home Assistant ni le mot de passe du serveur de vidéos n'y figurent : le QR code la redonne. */
    fun write(c: Config, address: Boolean): String = JSONObject().put("app", "obd2ha").put("backup", 1)
        .put("config", JSONObject(Json.write(c.copy(sosName = "", sosNumber = "").let { c -> if (address) c else c.copy(url = "", cloud = c.cloud.open(), cloud2 = c.cloud2.open(), cloud3 = c.cloud3.open()) }))).toString(1)

    /** Réglages du fichier, ou null si ce n'est pas une sauvegarde d'OBD2HA. */
    fun read(text: String): Config? = try {
        val o = JSONObject(text)
        if (o.optString("app") != "obd2ha" || o.optInt("backup") != 1) null else Json.read(o.getJSONObject("config").toString()).takeIf { c -> c.vehicles.map { it.id }.distinct().size == c.vehicles.size }
    } catch (e: org.json.JSONException) { null }

    /** Le mot de passe actuel ne sert que si la destination est la même. */
    private fun own(now: Cloud, saved: Cloud) = if (saved == now.open()) now else saved

    /** Remplace tout, sauf le conducteur : la sauvegarde peut venir du téléphone d'un autre. L'adresse actuelle reste si la sauvegarde n'en contient pas, et les voitures sont annoncées à nouveau. */
    fun restore(now: Config, saved: Config): Config = saved.copy(url = saved.url.ifEmpty { now.url }, cloud = own(now.cloud, saved.cloud), cloud2 = own(now.cloud2, saved.cloud2), cloud3 = own(now.cloud3, saved.cloud3), phone = Counters.newPhone(), driver = now.driver, sosName = now.sosName, sosNumber = now.sosNumber, camTold = "", gone = now.gone, vehicles = saved.vehicles.map { Counters.handOver(it).copy(haName = "", synced = "") })
}

private const val CAM_OFF = "false|false|"
