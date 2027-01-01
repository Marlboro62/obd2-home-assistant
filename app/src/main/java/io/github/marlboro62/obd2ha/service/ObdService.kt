package io.github.marlboro62.obd2ha.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioAttributes
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.github.marlboro62.obd2ha.App
import io.github.marlboro62.obd2ha.R
import io.github.marlboro62.obd2ha.core.*
import io.github.marlboro62.obd2ha.link.Links
import io.github.marlboro62.obd2ha.ui.MainActivity
import io.github.marlboro62.obd2ha.ui.alwaysLocated
import io.github.marlboro62.obd2ha.ui.display
import io.github.marlboro62.obd2ha.data.LastCrash
import io.github.marlboro62.obd2ha.data.Report
import kotlinx.coroutines.*
import java.io.IOException
import java.util.Locale

/** Garde la liaison avec la voiture et l'envoi vers Home Assistant quand l'écran est éteint. */
class ObdService : Service(), LocationListener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var wake: PowerManager.WakeLock? = null
    private var job: Job? = null
    @Volatile private var transport: Transport? = null
    @Volatile private var fix: Fix? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) { stop(); return START_NOT_STICKY }
        val radio = intent?.getStringExtra(RADIO)
        val fresh = job?.isActive != true
        // Démarré par l'autoradio : la position attend l'ouverture de l'appli si elle n'est pas « toujours autorisée »
        val waited = held
        held = !visible && if (fresh) radio != null && !alwaysLocated() else waited
        if (radio != null) { wanted = radio; lost = false; if (fresh) byRadio = true } else if (!waited) wanted = null
        try {
            foreground("Démarrage…")
        } catch (e: Exception) {
            // Android refuse le service si une autorisation manque ou vient d'être retirée
            Live.log("Service refusé par Android : ${e.message}")
            Live.set { Status(adapter = Line(Light.ERROR, "Autorisation manquante")) }
            stopSelf(); return START_NOT_STICKY
        }
        if (speech == null) startSpeech()
        if (fresh) job = scope.launch { run() } else if (waited && !held) startGps()
        return START_NOT_STICKY
    }

    private fun stop() {
        if (plugged && config.remind) pop(REMIND, "Pense à l'adaptateur", "Laissé branché, il peut vider la batterie d'une voiture qui roule peu.", CHANNEL, 1_800_000)
        plugged = false
        for ((id, trip) in trips.toMap()) finish(id, trip)
        transport?.close()
        scope.coroutineContext.cancelChildren()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** Démarré sans l'utilisateur : le service s'arrête aussi sans lui. */
    @Volatile private var byRadio = false
    private val chosen: String get() = wanted?.takeIf { id -> config.vehicles.any { it.id == id } } ?: config.selected

    /** Autoradio coupé et voiture muette : le trajet est fini, passé le temps d'un court arrêt. */
    private suspend fun parked() {
        var since = 0L
        while (currentCoroutineContext().isActive) {
            delay(1_000)
            val now = System.currentTimeMillis()
            if (!byRadio || !lost || reading) { since = 0; continue }
            if (since == 0L) since = now
            if (now - since >= parkedMs()) { Live.log("Voiture garée : arrêt automatique"); Handler(Looper.getMainLooper()).post(::stop); return }
        }
    }

    override fun onDestroy() {
        held = false; lost = false; wanted = null
        transport?.close()
        scope.cancel()
        runCatching { getSystemService(LocationManager::class.java).removeUpdates(this) }
        speech?.shutdown()
        wake?.takeIf { it.isHeld }?.release()
        Live.set { Status() }
        super.onDestroy()
    }

    private val config get() = (application as App).store.config.value

    @SuppressLint("WakelockTimeout") // libéré dans onDestroy, le trajet n'a pas de durée connue
    private suspend fun run() = coroutineScope {
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OBD2HA:trajet").apply { acquire() }
        Live.set { Status(running = true, adapter = Line(Light.WAIT, "Recherche…")) }
        startGps()
        (application as App).register(all = true)
        launch { presence() }
        launch { parked() }
        launch { zones() }
        launch { hazards() }
        launch { crashes() }
        launch { endings() }
        var pause = 5_000L
        while (currentCoroutineContext().isActive) {
            val candidates = config.vehicles.filter { it.ready && (chosen.isEmpty() || it.id == chosen) && (chosen.isNotEmpty() || it.link != LinkType.DEMO || config.vehicles.size == 1) }
            if (candidates.isEmpty()) {
                Live.set { it.copy(adapter = Line(Light.WAIT, "À choisir dans Voitures")) }
                delay(5_000); continue
            }
            for (v in candidates) {
                currentCoroutineContext().ensureActive()
                // Une erreur imprévue coupe cette lecture, jamais l'appli : le journal en garde la trace et on réessaie
                val worked = try { session(v) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    Live.log("Lecture arrêtée par une erreur")
                    LastCrash.short(e).lines().forEach { Live.log(Report.clean(it, config)) }
                    Live.set { it.copy(adapter = Line(Light.ERROR, "Erreur pendant la lecture : voir le journal"), car = Line()) }
                    delay(3_000)
                    false
                }
                if (worked) pause = 5_000L
            }
            Live.set { it.copy(groups = emptyList()) }
            notify("En attente de la voiture")
            delay(pause)
            pause = (pause * 2).coerceAtMost(30_000)
        }
    }

    /** Note ce que la voiture a appris à l'appli ; sans rien de neuf, rien n'est écrit. */
    private fun remember(id: String, change: (Vehicle) -> Vehicle) =
        (application as App).store.update { c -> c.copy(vehicles = c.vehicles.map { if (it.id == id) change(it) else it }) }

    /** Une connexion, du branchement à la coupure. Renvoie true si la voiture a répondu. */
    private suspend fun session(v: Vehicle): Boolean = coroutineScope {
        var worked = false
        Live.readings.clear(all = lastRead != v.id || trips[v.id]?.resumable(System.currentTimeMillis()) != true)
        if (lastRead != v.id) { report = null; Live.lamp = null }
        Live.set { it.copy(vehicle = v.name, adapter = Line(Light.WAIT, "Connexion à ${v.adapterName.ifEmpty { "l'adaptateur" }}…"), car = Line(), groups = emptyList()) }
        Live.log("— ${v.name} : connexion à ${v.adapterName.ifEmpty { v.link.name }}")
        var sender: Job? = null
        try {
            val link = Links.create(this@ObdService, v).also { transport = it }
            link.open()
            Live.set { it.copy(adapter = Line(Light.OK, "Connecté"), car = Line(Light.WAIT, "Recherche de la voiture…")) }
            val elm = ElmClient(link, log = ExchangeFilter(Live::log))
            // Contact coupé, la voiture se tait mais l'adaptateur a déjà donné sa version
            try { elm.start(v.protocol, v.lastProtocol) } finally {
                // Les réponses sont lues en majuscules
                val version = elm.version.filter { it in ' '..'~' }.replace(" V", " v").trim().take(40)
                if (version.isNotEmpty() && version != v.adapterVersion) remember(v.id) { if (it.address == v.address) it.copy(adapterVersion = version) else it }
            }
            worked = true
            if (elm.protocol.isNotEmpty() && elm.protocol != v.lastProtocol) {
                val store = (application as App).store
                store.config.value.vehicles.find { it.id == v.id }?.let { store.save(it.copy(lastProtocol = elm.protocol)) }
            }
            val heard = elm.supported()
            // Une liste vide est une réponse perdue : celle de la dernière fois reste
            if (heard.isNotEmpty()) remember(v.id) { it.copy(heard = heard) }
            val reader = Reader(elm, v, heard, Live.readings, config.slowS * 1000L)
            Live.log("${reader.groups.size} requêtes à lire en boucle")
            if (v.peugeot && elm.protocol != "6") Live.log("Mesures Peugeot et Citroën ignorées : la voiture n'est pas en CAN 11 bits 500 kb/s")
            // Les calculs s'affichent et partent comme les mesures lues
            val computed = TripComputer.available(reader.groups.flatMap { g -> g.pids.map { it.key } }.toSet())
            val extra = computed + if (config.watchFaults) listOf(TripComputer.FAULTS) else emptyList()
            val groups = (if (extra.isEmpty()) emptyList() else listOf(PidGroup(extra))) + reader.groups
            Live.set { it.copy(car = Line(Light.OK, "Lecture en cours"), groups = groups) }
            notify("${v.name} : lecture en cours")
            lastRead = v.id; reading = true; plugged = v.link != LinkType.DEMO
            val monitor = FaultMonitor()
            sender = launch {
                launch { compute(v) }
                launch { send(v, groups) }
                launch { watch(v, groups) }
            }
            if (config.voiceLink) say("${v.name} connectée")
            while (isActive) {
                if (Diagnostic.waiting) Diagnostic.run(elm)?.let { faults(v, it, false) }
                if (config.watchFaults && monitor.due(System.currentTimeMillis())) monitor.check(elm, System.currentTimeMillis())?.let { faults(v, it, true) }
                if (!reader.turn { !isActive || Diagnostic.waiting }) delay(100)
            }
        } catch (e: CarSilent) {
            Live.log(e.message.orEmpty())
            Live.set { it.copy(car = Line(Light.WAIT, e.message.orEmpty())) }
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            Live.log(e.message.orEmpty())
            Live.set { it.copy(adapter = Line(Light.ERROR, e.message.orEmpty()), car = Line()) }
        } catch (e: SecurityException) {
            Live.set { it.copy(adapter = Line(Light.ERROR, "Autorisation Bluetooth manquante")) }
        } finally {
            reading = false
            Diagnostic.stop()
            sender?.cancel()
            transport?.close(); transport = null
        }
        worked
    }

    /** L'adaptateur a servi : rappel à l'arrêt. */
    @Volatile private var plugged = false
    @Volatile private var report: FaultReport? = null

    /** Codes relus : seuls les nouveaux sont signalés, une fois. */
    private fun faults(v: Vehicle, r: FaultReport, tell: Boolean) {
        if (!r.known) return
        report = r; Live.lamp = r.lamp
        val now = r.all.map { it.code }.toSet()
        val store = (application as App).store
        val seen = store.config.value.vehicles.find { it.id == v.id }?.seen ?: return
        val next = if (r.complete) now else seen + now
        if (next != seen) try { store.update { c -> c.copy(vehicles = c.vehicles.map { if (it.id == v.id) it.copy(seen = next) else it }) } } catch (e: IOException) { Live.log("Codes non enregistrés : plus de place ?") }
        val fresh = r.all.distinctBy { it.code }.filter { it.code !in seen }
        if (!tell || fresh.isEmpty()) return
        appeared.merge(v.id, fresh.map { it.code }.toSet()) { a, b -> a + b }
        Live.log("Nouveaux codes défaut : " + fresh.joinToString { it.code })
        pop(FAULT, if (fresh.size == 1) "Nouveau code défaut ${fresh[0].code}" else "${fresh.size} nouveaux codes défaut", fresh.joinToString(". ") { "${it.code} : ${it.text}" })
        if (config.voiceEngine) say(if (fresh.size == 1) "Nouveau code défaut. ${fresh[0].text}." else "${fresh.size} nouveaux codes défaut.")
    }

    private fun pop(id: Int, title: String, text: String, channel: String = ALARMS, timeout: Long = 0) {
        val n = NotificationCompat.Builder(this, channel).setSmallIcon(R.drawable.ic_notif).setContentTitle(title).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text)).setAutoCancel(true).setTimeoutAfter(timeout)
            .setPriority(if (channel == ALARMS) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_LOW)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)).build()
        getSystemService(NotificationManager::class.java).notify(id, n)
    }

    private val warmth = mutableMapOf<String, WarmWatch>()

    /** Une voiture est lue : l'envoi des mesures contient déjà la position. */
    @Volatile private var reading = false
    @Volatile private var lastRead = ""

    /** Position envoyée dès le démarrage, sans attendre l'adaptateur ni le contact. */
    private suspend fun presence() {
        var payload: Pair<String, Payload>? = null
        var pacer = PositionPacer()
        while (currentCoroutineContext().isActive) {
            delay(1_000)
            val c = config
            // Autoradio coupé : le téléphone a pu quitter la voiture à pied
            if (reading || !c.gps || byRadio && lost) continue
            val named = c.vehicles.filter { it.named }
            // Jamais au hasard : la voiture choisie, la dernière lue, ou la seule
            val v = if (chosen.isNotEmpty()) named.find { it.id == chosen } else named.find { it.id == lastRead } ?: named.singleOrNull()
            val f = fix
            if (v == null || f == null || System.currentTimeMillis() - f.at > 60_000) continue
            val problem = HaSender.problem(c.url)
            if (problem != null) { Live.set { it.copy(ha = Line(Light.ERROR, if (c.url.isBlank()) "Adresse à saisir dans Réglages" else problem)) }; continue }
            if (payload?.first != v.name) { payload = v.name to Payload(v.name); pacer = PositionPacer() }
            val now = System.currentTimeMillis()
            if (!pacer.due(f, now)) continue
            val ha = HaSender(c.url)
            val r = ha.send(payload!!.second.position(f) + Payload.mark(v) + ("via" to (application as App).via()) + who() + (application as App).bluetooth.news(v) + NEWS)
            (application as App).bluetooth.hear(v.id, ha)
            currentCoroutineContext().ensureActive()
            when (r) {
                HaSender.Result.Ok -> { pacer.sent(f, now); (application as App).heardDangers(ha); Live.set { it.copy(ha = Line(Light.OK, if (ha.readElsewhere) "${v.name} est lue par un autre téléphone" else "Position de ${v.name} reçue"), sent = it.sent + 1) } }
                HaSender.Result.UnknownWebhook -> { error(HaSender.UNKNOWN); delay(5_000) }
                is HaSender.Result.Failed -> { error(r.reason); if (ha.missing) (application as App).register(all = true); delay(3_000) }
            }
        }
    }

    /** Prévient à l'entrée d'une zone de danger, avec ou sans adaptateur. */
    private suspend fun zones() = coroutineScope {
        val source = (application as App).zones
        launch {
            while (isActive) {
                if (config.zones && config.gps) try {
                    if (source.refresh(System.currentTimeMillis())) Live.log("Zones de danger mises à jour")
                } catch (e: IOException) { Live.log("Zones de danger : pas de mise à jour (${e.message}), liste du ${source.zones().day} gardée") }
                if (config.zones && config.gps) try { source.refreshRecent(System.currentTimeMillis()) } catch (e: IOException) { Live.log("Zones récentes : pas de mise à jour (${e.message})") }
                delay(3_600_000)
            }
        }
        var watch = ZoneWatch()
        try {
            while (isActive) {
                val now = System.currentTimeMillis()
                val f = fix
                if (!config.zones || !config.gps) { watch = ZoneWatch(); danger(false) }
                else if (f == null || now - f.at > 15_000) danger(false) // tunnel : on ne sait plus où on est
                else {
                    val entered = watch.step(source.zones(), f, now)
                    danger(watch.inside)
                    if (entered) warn()
                }
                delay(1_000)
            }
        } finally { danger(false) }
    }

    /** Accidents, obstacles et travaux en direct, et dangers signalés par les autres téléphones. */
    private suspend fun hazards() = coroutineScope {
        val app = application as App
        launch {
            while (isActive) {
                if (config.events && config.gps) try { app.events.refresh(System.currentTimeMillis()) } catch (e: IOException) { }
                delay(60_000)
            }
        }
        val watch = HazardWatch()
        try {
            while (isActive) {
                val now = System.currentTimeMillis(); val f = fix
                if (f == null || now - f.at > 15_000) ahead(null)
                else {
                    val news = watch.step((if (config.events) app.events.events else emptyList()) + app.othersDangers, f, now)
                    val a = watch.ahead
                    ahead(a)
                    if (news && a != null) {
                        pop(HAZARD, "${a.hazard.kind.label} à ${a.distance}", "Prudence, ralentis", timeout = 120_000)
                        if (config.voiceZones) say("Attention. ${a.hazard.kind.label} à ${a.distance.replace(" km", " kilomètres").replace(" m", " mètres")}.")
                    }
                }
                delay(1_000)
            }
        } finally { ahead(null) }
    }

    private fun ahead(a: Ahead?) {
        if (Live.status.value.ahead == a) return
        Live.set { it.copy(ahead = a) }
        if (a == null) getSystemService(NotificationManager::class.java).cancel(HAZARD)
    }

    /** Accident : choc du téléphone, puis arrêt, d'après la voiture et le GPS. */
    private suspend fun crashes() {
        val sensors = getSystemService(SensorManager::class.java)
        val sensor = sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: run { Live.log("Détection d'accident impossible : pas d'accéléromètre"); return }
        // Certains capteurs plafonnent à 4 g : un choc y reste juste en dessous
        val watch = CrashWatch(minOf(CrashWatch.LIMIT, sensor.maximumRange / 9.81 * 0.7).coerceAtLeast(1.4))
        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) = watch.shake(e.values[0].toDouble(), e.values[1].toDouble(), e.values[2].toDouble(), System.currentTimeMillis())
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        val speed = StandardPids.ALL.first { it.key == "kd" }
        var on = false
        try {
            while (currentCoroutineContext().isActive) {
                val c = config
                if (c.crash != on) { on = c.crash; if (on) sensors.registerListener(listener, sensor, 10_000, Handler(Looper.getMainLooper())) else sensors.unregisterListener(listener) }
                if (on) {
                    if (reading) Live.readings.get(speed)?.let { watch.speed(true, it.at, it.value) }
                    Live.gps?.let { (at, v) -> watch.speed(false, at, v) }
                    val now = System.currentTimeMillis()
                    watch.step(now)?.let { i ->
                        val v = c.vehicles.find { it.id == (if (reading) lastRead else c.selected) } ?: c.vehicles.find { it.id == lastRead } ?: c.vehicles.singleOrNull()
                        val f = fix?.takeIf { now - it.at < 300_000 }
                        (application as App).emergency.raise(Crash(java.util.UUID.randomUUID().toString(), v?.name?.ifBlank { null } ?: "Voiture", v == null || v.link == LinkType.DEMO, false, i.at, i.speed, i.g, f?.lat, f?.lon))
                    }
                }
                delay(200)
            }
        } finally { sensors.unregisterListener(listener) }
    }

    private fun danger(on: Boolean) {
        if (Live.status.value.danger == on) return
        Live.set { it.copy(danger = on) }
        if (!on) getSystemService(NotificationManager::class.java).cancel(ZONE)
    }

    private fun warn() {
        val n = NotificationCompat.Builder(this, ALARMS).setSmallIcon(R.drawable.ic_notif).setContentTitle("Zone de danger")
            .setContentText("Prudence, adapte ta vitesse").setPriority(NotificationCompat.PRIORITY_HIGH).setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setAutoCancel(true).setTimeoutAfter(300_000)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)).build()
        getSystemService(NotificationManager::class.java).notify(ZONE, n)
        if (config.voiceZones) say("Zone de danger. Prudence.")
    }

    private val trips = java.util.concurrent.ConcurrentHashMap<String, TripComputer>()

    private val starts = mutableMapOf<String, StartWatch>()
    /** Dernier kilométrage lu dans la voiture, si elle le donne. */
    private val meters = java.util.concurrent.ConcurrentHashMap<String, Reading>()
    /** Codes apparus pendant le trajet en cours, par voiture. */
    private val appeared = java.util.concurrent.ConcurrentHashMap<String, Set<String>>()
    /** Trajets déjà notés tels quels : voiture -> fin. */
    private val noted = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** La voiture se tait depuis deux minutes : le trajet est noté. S'il reprend, il sera noté de nouveau à la place. */
    private suspend fun endings() {
        while (currentCoroutineContext().isActive) {
            delay(5_000)
            for ((id, trip) in trips.toMap()) if (System.currentTimeMillis() - trip.end > 120_000) finish(id, trip)
        }
    }

    private fun rideOf(id: String, trip: TripComputer): Ride? = config.let { c -> trip.ride(c.driver.trim(), appeared[id].orEmpty().sorted()) }

    /** Note un trajet dans le carnet et en donne le résumé. */
    private fun finish(id: String, trip: TripComputer) {
        val ride = rideOf(id, trip) ?: return
        if (noted.put(id, ride.end) == ride.end) return
        val v = config.vehicles.find { it.id == id } ?: return
        // Repris sans avoir roulé : rien de neuf à dire
        if (v.book.last?.let { it.id == ride.id && ride.km - it.km < 0.05 } == true) return
        val app = application as App
        val meter = meters[id]?.takeIf { it.value.isFinite() && it.value >= 1 && it.at >= ride.id }
        app.book(id) { b -> b.add(ride).let { n -> if (meter != null) n.odo(meter.value, System.currentTimeMillis()) else n } }
        Live.log("${v.name} : trajet noté, ${ride.title}")
        if (config.rideNote) pop(RIDE, "${v.name} : ${ride.title}", ride.text, CHANNEL)
        remind(id)
    }

    /** Entretiens bientôt dus, et batterie qui faiblit. */
    private fun remind(id: String) {
        val v = config.vehicles.find { it.id == id } ?: return
        val today = java.time.LocalDate.now()
        val due = v.book.reminders(today)
        val weak = v.book.batteryAlert
        if (due.isEmpty() && !weak) return
        if (due.isNotEmpty()) pop(CARE, "${v.name} : entretien", due.joinToString("\n") { "${it.care.name} : ${it.text.replaceFirstChar(Char::lowercase)}" }, CHANNEL)
        if (weak) { pop(BATTERY, "${v.name} : batterie faible", v.book.batteryText); Live.log("${v.name} : batterie faible") }
        (application as App).book(id, share = false) { b -> b.copy(told = b.told + due.associate { it.care.id to today.toString() }, batteryTold = if (weak) b.starts.last().at else b.batteryTold) }
    }

    /** Trajet resté en suspens quand l'appli a été fermée : noté sans le redire. */
    private fun late(v: Vehicle) {
        val old = TripComputer(Readings(), v.trip)
        val ride = rideOf(v.id, old) ?: return
        if (v.book.last?.let { ride.id < it.id || ride.id == it.id && ride.km - it.km < 0.05 } != true) (application as App).book(v.id) { it.add(ride) }
    }

    /** Distance du trajet, gardée toutes les 30 s et à la coupure. */
    private suspend fun compute(v: Vehicle) {
        val now = System.currentTimeMillis()
        val fresh = config.vehicles.find { it.id == v.id } ?: v
        val trip = (trips[v.id] ?: TripComputer(Live.readings, fresh.trip)).takeIf { it.resumable(now) } ?: TripComputer(Live.readings).also { if (trips[v.id] == null) late(fresh) else trips[v.id]?.let { t -> finish(v.id, t) }; appeared.remove(v.id) }
        remind(v.id)
        trips[v.id] = trip
        val store = (application as App).store
        fun save() = try {
            store.update { c -> c.copy(vehicles = c.vehicles.map { if (it.id == v.id) it.copy(trip = trip.state()) else it }) }
        } catch (e: IOException) { Live.log("Trajet non enregistré : plus de place ?") }
        var saveAt = now + 30_000
        try {
            while (currentCoroutineContext().isActive) {
                val t = System.currentTimeMillis()
                trip.step(t)
                report?.let { r -> Live.readings.put(Reading(TripComputer.FAULTS, r.all.distinctBy { it.code }.size.toDouble(), t)) }
                if (t >= saveAt) { save(); saveAt = t + 30_000 }
                delay(500)
            }
        } finally { save() }
    }

    /** Alarmes et moteur froid, sur les mêmes valeurs que l'envoi. */
    private suspend fun watch(v: Vehicle, groups: List<PidGroup>) {
        val alarms = AlarmWatch()
        val all = groups.flatMap { it.pids }; val coolant = WarmWatch.coolant(all); val rpm = Board(all).rpm; val meter = Book.odometer(all); val warm = warmth.getOrPut(v.id) { WarmWatch() }
        fun recent(p: Pid?, age: Long) = p?.let { Live.readings.get(it) }?.takeIf { it.value.isFinite() && System.currentTimeMillis() - it.at < age }?.value
        while (currentCoroutineContext().isActive) {
            val now = System.currentTimeMillis()
            for ((a, value) in alarms.check(config.alarms, v.id, now, Live.readings::get)) alert(a, value)
            meter?.let { Live.readings.get(it) }?.let { meters[v.id] = it }
            starts.getOrPut(v.id) { StartWatch() }.step(Live.readings.get(Reader.VOLTAGE), recent(rpm, 5_000), config.vehicles.find { it.id == v.id }?.book?.last?.end ?: 0, now)?.let { s -> (application as App).book(v.id, share = false) { it.start(s) } }
            if (config.warmUp) when (warm.step(recent(coolant, 90_000), recent(rpm, 5_000), now)) {
                WarmWatch.Event.WARM -> { Live.log("Moteur à température"); if (config.voiceEngine) say("Moteur à température.") }
                WarmWatch.Event.HARD -> { pop(COLD, "Moteur encore froid", "Reste à bas régime le temps qu'il chauffe.", timeout = 60_000); if (config.voiceEngine) say("Moteur froid. Doucement.") }
                null -> {}
            }
            delay(500)
        }
    }

    private fun alert(a: Alarm, value: Double) {
        val shown = config.units.convert(value, a.unit).let { (x, u) -> "${display(x)} $u".trim() }
        Live.log("Alarme : ${a.label} $shown")
        val n = NotificationCompat.Builder(this, ALARMS).setSmallIcon(R.drawable.ic_notif).setContentTitle(a.label)
            .setContentText("${if (a.above) "Trop haut" else "Trop bas"} : $shown").setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM).setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)).build()
        getSystemService(NotificationManager::class.java).notify(a.id, 2, n)
        if (config.voice) say("Attention. ${a.label}, $shown")
    }

    private var speech: TextToSpeech? = null
    @Volatile private var speechReady = false

    private fun startSpeech() {
        speech = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                speech?.language = Locale.FRENCH
                speech?.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                speechReady = true
            }
        }
    }

    private fun say(text: String) { if (speechReady) speech?.speak(text, TextToSpeech.QUEUE_ADD, null, text) }

    private suspend fun send(v: Vehicle, groups: List<PidGroup>) {
        val payload = Payload(v.name)
        var named = false
        while (currentCoroutineContext().isActive) {
            val problem = HaSender.problem(config.url)
            if (problem != null) {
                Live.set { it.copy(ha = Line(Light.ERROR, if (config.url.isBlank()) "Adresse à saisir dans Réglages" else problem)) }
                delay(3_000); continue
            }
            val t = System.currentTimeMillis()
            val ha = HaSender(config.url)
            // Une démo supprimée pendant la lecture ne doit pas revenir dans Home Assistant
            if (v.link == LinkType.DEMO && config.vehicles.none { it.id == v.id }) return
            // Les noms partent avant les valeurs, puis si Home Assistant les redemande
            val names = if (named) null else payload.names(groups)
            var result: HaSender.Result = names?.let { ha.send(it + Payload.mark(v)) } ?: HaSender.Result.Ok
            if (result == HaSender.Result.Ok) {
                named = true
                val values = payload.values(groups, Live.readings, fix, t)
                if (values == null) { delay(500); continue }
                result = ha.send(values + Payload.mark(v) + codes() + ("via" to (application as App).via()) + who() + (application as App).bluetooth.news(config.vehicles.find { it.id == v.id } ?: v) + NEWS)
                (application as App).bluetooth.hear(v.id, ha)
                if (ha.namesWanted) named = false
            }
            currentCoroutineContext().ensureActive()
            when (val r = result) {
                HaSender.Result.Ok -> { (application as App).heardDangers(ha); Live.set { it.copy(ha = Line(Light.OK, "Données reçues"), sent = it.sent + 1) } }
                HaSender.Result.UnknownWebhook -> error(HaSender.UNKNOWN)
                is HaSender.Result.Failed -> { error(r.reason); if (ha.missing) { named = false; (application as App).register(all = true) } }
            }
            // Pas de rattrapage après une coupure : Home Assistant daterait les anciennes valeurs de maintenant
            delay((config.intervalS * 1000L - (System.currentTimeMillis() - t)).coerceAtLeast(if (result == HaSender.Result.Ok) 200 else 3_000))
        }
    }

    /** Ce téléphone, et qui conduit avec. */
    private fun who() = listOf("phone" to config.phone, "driver" to if (config.demo) io.github.marlboro62.obd2ha.data.Config.DEMO_DRIVER else config.driver.trim())

    /** Détail des codes, joint au capteur « Codes défaut » par l'intégration. */
    private fun codes() = report?.let { r -> listOfNotNull("codes" to r.all.map { it.code }.distinct().joinToString(","), r.lamp?.let { "lamp" to if (it) "1" else "0" }) + r.all.distinctBy { it.code }.map { "fault.${it.code}" to it.meaning } }.orEmpty()

    private fun error(text: String) {
        if (Live.status.value.ha.text != text) Live.log("Home Assistant : $text")
        Live.set { it.copy(ha = Line(Light.ERROR, text)) }
    }

    private fun parkedMs() = parkedAfter ?: (30 * 60_000L)
    private fun locationAllowed() = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun startGps() {
        if (!config.gps) { Live.set { it.copy(gps = Line(Light.OFF, "Désactivé")) }; return }
        if (config.demo) { scope.launch { wander() }; return }
        if (!locationAllowed()) { Live.set { it.copy(gps = Line(Light.OFF, "Non autorisé")) }; return }
        if (held) { Live.set { it.copy(gps = Line(Light.WAIT, "Ouvre l'appli pour l'envoyer")) }; return }
        try {
            val manager = getSystemService(LocationManager::class.java)
            manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, Looper.getMainLooper())
            // Au garage, sans satellite, le réseau donne une première position
            if (LocationManager.NETWORK_PROVIDER in manager.allProviders) {
                manager.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 5000L, 0f, this, Looper.getMainLooper())
            }
            Live.set { it.copy(gps = Line(Light.WAIT, "Recherche…")) }
        } catch (e: SecurityException) {
            Live.set { it.copy(gps = Line(Light.OFF, "Non autorisé")) }
        } catch (e: IllegalArgumentException) {
            Live.set { it.copy(gps = Line(Light.ERROR, "GPS indisponible")) }
        }
    }

    /** Mode démo : une position inventée, le GPS reste éteint. */
    private suspend fun wander() {
        val start = System.currentTimeMillis()
        while (currentCoroutineContext().isActive && config.demo) {
            val now = System.currentTimeMillis()
            val f = DemoRoute.at((now - start) / 1000.0, now)
            fix = f; Live.fix = f; Live.place = f.lat to f.lon; Live.gps = now to f.speedKmh!!
            Live.set { it.copy(gps = Line(Light.OK, "Position inventée")) }
            delay(1_000)
        }
    }

    private var satelliteAt = 0L

    override fun onLocationChanged(l: Location) {
        val now = System.currentTimeMillis()
        if (l.provider == LocationManager.NETWORK_PROVIDER) {
            if (now - satelliteAt < 20_000 || !l.hasAccuracy() || l.accuracy > 200) return
        } else satelliteAt = now
        fix = Fix(
            l.latitude, l.longitude, if (l.hasAccuracy()) l.accuracy.toDouble() else 0.0, if (l.hasAltitude()) l.altitude else null,
            if (l.hasSpeed()) l.speed * 3.6 else null, if (l.hasBearing()) l.bearing.toDouble() else null, System.currentTimeMillis(),
        )
        Live.fix = fix
        Live.place = l.latitude to l.longitude
        if (l.hasSpeed()) Live.gps = System.currentTimeMillis() to l.speed * 3.6
        Live.set { it.copy(gps = Line(Light.OK, "Précision ${l.accuracy.toInt()} m")) }
    }

    override fun onProviderDisabled(provider: String) = if (provider != LocationManager.GPS_PROVIDER) Unit else Live.set { it.copy(gps = Line(Light.ERROR, "Localisation coupée")) }
    override fun onProviderEnabled(provider: String) = if (provider != LocationManager.GPS_PROVIDER) Unit else Live.set { it.copy(gps = Line(Light.WAIT, "Recherche…")) }
    @Deprecated("Appelée par Android 9 et avant")
    override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, ObdService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_notif).setContentTitle("OBD2HA").setContentText(text)
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open).addAction(0, "Arrêter", stop).build()
    }

    private fun notify(text: String) = getSystemService(NotificationManager::class.java).notify(1, notification(text))

    private fun foreground(text: String) {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Liaison avec la voiture", NotificationManager.IMPORTANCE_LOW))
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(ALARMS, "Alarmes", NotificationManager.IMPORTANCE_HIGH))
        val type = if (Build.VERSION.SDK_INT >= 29) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                if (config.gps && !config.demo && locationAllowed() && !held) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
        } else 0
        ServiceCompat.startForeground(this, 1, notification(text), type)
    }

    companion object {
        private const val CHANNEL = "liaison"
        private const val ALARMS = "alarmes"
        private const val ZONE = 3
        private const val FAULT = 5
        private const val COLD = 6
        private const val REMIND = 7
        private const val HAZARD = 11
        private const val RIDE = 12
        private const val CARE = 13
        private const val BATTERY = 14
        /** Demande le numéro de la liste des dangers signalés avec la réponse. */
        private val NEWS = "dangers" to "rev"
        private const val STOP = "io.github.marlboro62.obd2ha.STOP"

        private const val RADIO = "radio"
        private const val OFFER = 15
        /** L'appli est à l'écran : Android lui donne alors la position. */
        @Volatile var visible = false
        /** Position retenue jusqu'à l'ouverture de l'appli. */
        @Volatile var held = false
            private set
        @Volatile private var lost = false
        /** Voiture désignée par son autoradio : elle passe avant celle choisie dans l'appli. */
        @Volatile private var wanted: String? = null
        /** Attente après la coupure de l'autoradio ; les tests la raccourcissent. */
        @Volatile var parkedAfter: Long? = null

        fun radio(c: Context, car: String) {
            // Déjà en route : redemander le service depuis l'arrière-plan pourrait lui retirer la position
            if (Live.status.value.running) { wanted = car; lost = false } else ContextCompat.startForegroundService(c, Intent(c, ObdService::class.java).putExtra(RADIO, car))
        }
        fun radioLost(car: String) { if (Live.status.value.running) { lost = true; Live.log("Bluetooth de la voiture coupé") } }

        /** Démarrage refusé : un appui sur la notification suffit alors. */
        fun offer(c: Context, car: String) {
            val manager = c.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(ALARMS, "Alarmes", NotificationManager.IMPORTANCE_HIGH))
            manager.notify(OFFER, NotificationCompat.Builder(c, ALARMS).setSmallIcon(R.drawable.ic_notif).setContentTitle("$car connectée")
                .setContentText("Appuie pour démarrer la lecture.").setPriority(NotificationCompat.PRIORITY_HIGH).setAutoCancel(true).setTimeoutAfter(600_000)
                .setContentIntent(PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)).build())
        }

        fun start(c: Context) = ContextCompat.startForegroundService(c, Intent(c, ObdService::class.java))
        /** Sans réveiller un service déjà arrêté. */
        fun leave(c: Context) { if (Live.status.value.running) stop(c) }
        fun stop(c: Context) { c.startService(Intent(c, ObdService::class.java).setAction(STOP)) }
    }
}
