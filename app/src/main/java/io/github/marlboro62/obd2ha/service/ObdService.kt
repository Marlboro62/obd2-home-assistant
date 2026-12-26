package io.github.marlboro62.obd2ha.service

import io.github.marlboro62.obd2ha.Edition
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
import io.github.marlboro62.obd2ha.ui.display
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
        if (intent?.action == KEEP) { cam?.keep("à la main"); return START_NOT_STICKY }
        try {
            foreground("Démarrage…")
        } catch (e: Exception) {
            // Android refuse le service si une autorisation manque ou vient d'être retirée
            Live.log("Service refusé par Android : ${e.message}")
            Live.set { Status(adapter = Line(Light.ERROR, "Autorisation manquante")) }
            stopSelf(); return START_NOT_STICKY
        }
        if (speech == null) startSpeech()
        if (cam == null) cam = Dashcam(this, { Live.status.value.vehicle }, ::film) { title, text -> pop(CAM, title, text) }.also { c -> runCatching { c.start() }.onFailure { Live.log("Dashcam indisponible : ${it.javaClass.simpleName}") } }
        if (job?.isActive != true) job = scope.launch { run() }
        return START_NOT_STICKY
    }

    private fun stop() {
        if (plugged && config.remind) pop(REMIND, "Pense à l'adaptateur", "Laissé branché, il peut vider la batterie d'une voiture qui roule peu.", CHANNEL, 1_800_000)
        plugged = false
        cam?.close()
        told?.let { (application as App).cameraStopped(it) }; told = null
        transport?.close()
        scope.coroutineContext.cancelChildren()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        cam?.close(); cam = null
        transport?.close()
        scope.cancel()
        runCatching { getSystemService(LocationManager::class.java).removeUpdates(this) }
        speech?.shutdown()
        (application as App).vpn.release("lecture")
        wake?.takeIf { it.isHeld }?.release()
        Live.set { Status() }
        super.onDestroy()
    }

    private var cam: Dashcam? = null
    private var types = 0

    /** Ajoute la caméra, et le micro si le son est voulu, aux droits du service. Android peut refuser si l'appli n'est pas à l'écran. */
    private fun film(sound: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < 30) return true
        val more = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or if (sound) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        if (more == types) return true
        return try { ServiceCompat.startForeground(this, 1, notification("Dashcam en marche"), more); types = more; true } catch (e: Exception) { false }
    }

    private val config get() = (application as App).store.config.value

    @SuppressLint("WakelockTimeout") // libéré dans onDestroy, le trajet n'a pas de durée connue
    private suspend fun run() = coroutineScope {
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OBD2HA:trajet").apply { acquire() }
        Live.set { Status(running = true, adapter = Line(Light.WAIT, "Recherche…")) }
        startGps()
        (application as App).vpn.hold("lecture")
        (application as App).register(all = true)
        launch { presence() }
        launch { zones() }
        launch { limits() }
        launch { crashes() }
        var pause = 5_000L
        while (currentCoroutineContext().isActive) {
            val candidates = config.vehicles.filter { it.ready && (config.selected.isEmpty() || it.id == config.selected) && (config.selected.isNotEmpty() || it.link != LinkType.DEMO || config.vehicles.size == 1) }
            if (candidates.isEmpty()) {
                Live.set { it.copy(adapter = Line(Light.WAIT, "À choisir dans Voitures")) }
                delay(5_000); continue
            }
            for (v in candidates) {
                currentCoroutineContext().ensureActive()
                val worked = session(v)
                if (worked) pause = 5_000L
            }
            Live.set { it.copy(groups = emptyList()) }
            notify("En attente de la voiture")
            delay(pause)
            pause = (pause * 2).coerceAtMost(30_000)
        }
    }

    /** Une connexion, du branchement à la coupure. Renvoie true si la voiture a répondu. */
    private suspend fun session(v: Vehicle): Boolean = coroutineScope {
        var worked = false
        Live.readings.clear(all = lastRead != v.id || trips[v.id]?.resumable(System.currentTimeMillis(), config.pauseMs) != true)
        if (lastRead != v.id) report = null
        Live.set { it.copy(vehicle = v.name, adapter = Line(Light.WAIT, "Connexion à ${v.adapterName.ifEmpty { "l'adaptateur" }}…"), car = Line(), groups = emptyList()) }
        Live.log("— ${v.name} : connexion à ${v.adapterName.ifEmpty { v.link.name }}")
        var sender: Job? = null
        try {
            val link = Links.create(this@ObdService, v).also { transport = it }
            link.open()
            Live.set { it.copy(adapter = Line(Light.OK, "Connecté"), car = Line(Light.WAIT, "Recherche de la voiture…")) }
            val elm = ElmClient(link, ExchangeFilter(Live::log))
            elm.start(v.protocol, v.lastProtocol, ElmSetup.commands(v.elmSetup).filter(ElmSetup.ALLOWED::matches), v.altHeader)
            worked = true
            if (elm.protocol.isNotEmpty() && elm.protocol != v.lastProtocol) {
                val store = (application as App).store
                store.config.value.vehicles.find { it.id == v.id }?.let { store.save(it.copy(lastProtocol = elm.protocol)) }
            }
            val reader = Reader(elm, v, elm.supported(), Live.readings, config.slowS * 1000L)
            Live.log("${reader.groups.size} requêtes à lire en boucle")
            // Les calculs s'affichent et partent comme les mesures lues
            val computed = TripComputer.available(v, reader.groups.flatMap { g -> g.pids.filter { !it.custom }.map { it.key } }.toSet())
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
                if (Diagnostic.waiting) Diagnostic.run(elm, v.pids)?.let { faults(v, it, false) }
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
        report = r
        val now = r.all.map { it.code }.toSet()
        val store = (application as App).store
        val seen = store.config.value.vehicles.find { it.id == v.id }?.seen ?: return
        val next = if (r.complete) now else seen + now
        if (next != seen) try { store.update { c -> c.copy(vehicles = c.vehicles.map { if (it.id == v.id) it.copy(seen = next) else it }) } } catch (e: IOException) { Live.log("Codes non enregistrés : plus de place ?") }
        val fresh = r.all.distinctBy { it.code }.filter { it.code !in seen }
        if (!tell || fresh.isEmpty()) return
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
            if (reading || !c.gps) continue
            val named = c.vehicles.filter { it.named }
            // Jamais au hasard : la voiture choisie, la dernière lue, ou la seule
            val v = if (c.selected.isNotEmpty()) named.find { it.id == c.selected } else named.find { it.id == lastRead } ?: named.singleOrNull()
            val f = fix
            if (v == null || f == null || System.currentTimeMillis() - f.at > 60_000) continue
            val problem = HaSender.problem(c.url)
            if (problem != null) { Live.set { it.copy(ha = Line(Light.ERROR, if (c.url.isBlank()) "Adresse à saisir dans Réglages" else problem)) }; continue }
            if (payload?.first != v.name) { payload = v.name to Payload(v.name); pacer = PositionPacer() }
            val now = System.currentTimeMillis()
            if (!pacer.due(f, now)) continue
            val ha = HaSender(c.url)
            val r = ha.send(payload!!.second.position(f) + Payload.mark(v) + ("via" to (application as App).vpn.via()) + camera(v.name) + shared(v))
            (application as App).receive(v.id, ha)
            currentCoroutineContext().ensureActive()
            when (r) {
                HaSender.Result.Ok -> { pacer.sent(f, now); Live.set { it.copy(ha = Line(Light.OK, if (ha.readElsewhere) "${v.name} est lue par un autre téléphone" else "Position de ${v.name} reçue"), sent = it.sent + 1) } }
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

    /** Limitation de la route suivie, et alerte tant qu'elle est dépassée. */
    private suspend fun limits() = coroutineScope {
        val trace = Trace()
        fun on() = config.limits == true && config.gps
        fun fresh() = fix?.takeIf { System.currentTimeMillis() - it.at <= 8_000 }
        launch {
            var asked: Fix? = null; var found: Fix? = null; var pause = PACE
            while (isActive) {
                delay(pause)
                val f = trace.points.lastOrNull()
                if (!on() || f == null) { asked = null; pause = PACE; continue }
                if (trace.points.size < 2 || asked?.let { it.metersTo(f) < 25 } == true) continue
                try {
                    val road = (application as App).limits.find(trace.points)
                    if (pause > PACE) Live.log("Limitations de vitesse : service de nouveau joignable")
                    asked = f; found = f; pause = PACE
                    Live.set { it.copy(road = road.takeIf { on() }) }
                } catch (e: IOException) {
                    if (pause == PACE) Live.log("Limitations de vitesse : service injoignable (${e.message})")
                    pause = (pause * 2).coerceAtMost(60_000)
                    // Plus loin, la route a pu changer : aucun panneau vaut mieux qu'un faux
                    if (found?.let { it.metersTo(f) > 400 } == true) Live.set { it.copy(road = null) }
                }
            }
        }
        val watch = SpeedWatch()
        try {
            while (isActive) {
                val f = fresh()
                if (!on() || f == null) { if (!on()) trace.clear(); watch.step(null, null, 0); Live.set { if (it.road == null) it else it.copy(road = null) }; speeding(null) }
                else {
                    trace.add(f)
                    val road = Live.status.value.road
                    val say = watch.step(f.speedKmh, road?.limit, System.currentTimeMillis())
                    val now = if (watch.over && road != null && f.speedKmh != null) Speeding(f.speedKmh.toInt(), road.limit, road.france) else null
                    speeding(now)
                    if (say && now != null) tooFast(now)
                }
                delay(500)
            }
        } finally { Live.set { it.copy(road = null) }; speeding(null) }
    }

    private fun speeding(s: Speeding?) {
        val was = Live.status.value.speeding
        if (was == s) return
        Live.set { it.copy(speeding = s) }
        if (s == null) getSystemService(NotificationManager::class.java).cancel(SPEED)
    }

    private fun tooFast(s: Speeding) {
        val n = NotificationCompat.Builder(this, ALARMS).setSmallIcon(R.drawable.ic_notif).setContentTitle("Excès de vitesse : limite ${s.limit} km/h")
            .setContentText(listOf("Tu roules à ${s.speed} km/h", s.penalty).filter { it.isNotEmpty() }.joinToString(". "))
            .setPriority(NotificationCompat.PRIORITY_HIGH).setCategory(NotificationCompat.CATEGORY_NAVIGATION).setAutoCancel(true).setTimeoutAfter(60_000)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)).build()
        getSystemService(NotificationManager::class.java).notify(SPEED, n)
        if (config.voiceLimits) say("Trop vite. Limite ${s.limit}.")
    }

    /** Pleins et compteurs communs à plusieurs téléphones : version complète seulement. */
    private fun shared(v: Vehicle): List<Pair<String, String>> = if (Edition.lite) emptyList() else listOf(Fill.ask(v)) + Counters.ask(config.phone, v)

    private val trips = mutableMapOf<String, TripComputer>()

    /** Consommation, autonomie, puissance… et compteurs de la voiture, gardés toutes les 30 s et à la coupure. */
    private suspend fun compute(v: Vehicle) {
        val now = System.currentTimeMillis()
        val trip = (trips[v.id] ?: TripComputer(Live.readings, v.trip)).takeIf { it.resumable(now, config.pauseMs) } ?: TripComputer(Live.readings)
        trips[v.id] = trip
        val store = (application as App).store
        fun save() = try {
            store.update { c -> c.copy(vehicles = c.vehicles.map { if (it.id == v.id) it.copy(profile = trip.flush(it.profile, System.currentTimeMillis()), trip = trip.state()) else it }) }
        } catch (e: IOException) { Live.log("Compteurs non enregistrés : plus de place ?") }
        var saveAt = now + 30_000
        try {
            while (currentCoroutineContext().isActive) {
                val t = System.currentTimeMillis()
                trip.step(config.vehicles.find { it.id == v.id }?.profile ?: return, t)
                report?.let { r -> Live.readings.put(Reading(TripComputer.FAULTS, r.all.distinctBy { it.code }.size.toDouble(), t)) }
                if (t >= saveAt) { save(); saveAt = t + 30_000 }
                delay(500)
            }
        } finally { save() }
    }

    /** Alarmes et enregistrement du trajet, sur les mêmes valeurs que l'envoi. */
    private suspend fun watch(v: Vehicle, groups: List<PidGroup>) {
        val alarms = AlarmWatch()
        var trip: TripLog? = null
        var logAt = 0L
        val all = groups.flatMap { it.pids }; val coolant = WarmWatch.coolant(all); val rpm = Board(all).rpm; val warm = warmth.getOrPut(v.id) { WarmWatch() }
        fun recent(p: Pid?, age: Long) = p?.let { Live.readings.get(it) }?.takeIf { it.value.isFinite() && System.currentTimeMillis() - it.at < age }?.value
        while (currentCoroutineContext().isActive) {
            val now = System.currentTimeMillis()
            for ((a, value) in alarms.check(config.alarms, v.id, now, Live.readings::get)) alert(a, value)
            if (config.warmUp) when (warm.step(recent(coolant, 90_000), recent(rpm, 5_000), WarmWatch.limit(v.profile), now)) {
                WarmWatch.Event.WARM -> { Live.log("Moteur à température"); if (config.voiceEngine) say("Moteur à température.") }
                WarmWatch.Event.HARD -> { pop(COLD, "Moteur encore froid", "Reste à bas régime le temps qu'il chauffe.", timeout = 60_000); if (config.voiceEngine) say("Moteur froid. Doucement.") }
                null -> {}
            }
            if (config.logTrips && now >= logAt) {
                logAt = now + config.intervalS * 1000L
                try {
                    val t = trip ?: TripLog((application as App).store.trips, v.name, all + Reader.VOLTAGE, now, config.pauseMs).also { trip = it }
                    t.add(Live.readings, fix, now)
                } catch (e: IOException) {
                    Live.log("Trajet non enregistré : plus de place ?"); logAt = now + 60_000
                }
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
        if (v.link == LinkType.DEMO && !Edition.lite) { Live.set { it.copy(ha = Line(Light.OFF, "Démo : rien n'est envoyé")) }; return }
        var pids = v.pids
        var payload = Payload(v.name, pids)
        var named = false
        while (currentCoroutineContext().isActive) {
            val problem = HaSender.problem(config.url)
            if (problem != null) {
                Live.set { it.copy(ha = Line(Light.ERROR, if (config.url.isBlank()) "Adresse à saisir dans Réglages" else problem)) }
                delay(3_000); continue
            }
            val t = System.currentTimeMillis()
            val ha = HaSender(config.url)
            // Un PID supprimé pendant la lecture ne doit pas recréer son capteur
            val current = config.vehicles.find { it.id == v.id }
            if (v.link == LinkType.DEMO && current == null) return
            val now = current?.pids ?: emptyList()
            if (now !== pids) { pids = now; payload = Payload(v.name, pids) }
            // Les noms partent avant les valeurs, puis si Home Assistant les redemande
            val names = if (named) null else payload.names(groups)
            var result: HaSender.Result = names?.let { ha.send(it + Payload.mark(v)) } ?: HaSender.Result.Ok
            if (result == HaSender.Result.Ok) {
                named = true
                val values = payload.values(groups, Live.readings, fix, t)
                if (values == null) { delay(500); continue }
                result = ha.send(values + Payload.mark(v) + codes() + ("via" to (application as App).vpn.via()) + camera(v.name) + shared(current ?: v))
                (application as App).receive(v.id, ha)
                if (ha.namesWanted) named = false
            }
            currentCoroutineContext().ensureActive()
            when (val r = result) {
                HaSender.Result.Ok -> Live.set { it.copy(ha = Line(Light.OK, "Données reçues"), sent = it.sent + 1) }
                HaSender.Result.UnknownWebhook -> error(HaSender.UNKNOWN)
                is HaSender.Result.Failed -> { error(r.reason); if (ha.missing) { named = false; (application as App).register(all = true) } }
            }
            // Pas de rattrapage après une coupure : Home Assistant daterait les anciennes valeurs de maintenant
            delay((config.intervalS * 1000L - (System.currentTimeMillis() - t)).coerceAtLeast(if (result == HaSender.Result.Ok) 200 else 3_000))
        }
    }

    /** Détail des codes, joint au capteur « Codes défaut » par l'intégration. */
    private fun codes() = report?.let { r -> listOfNotNull("codes" to r.all.map { it.code }.distinct().joinToString(","), r.lamp?.let { "lamp" to if (it) "1" else "0" }) + r.all.distinctBy { it.code }.map { "fault.${it.code}" to it.meaning } }.orEmpty()

    /** Voiture dont Home Assistant a reçu l'état de la dashcam. */
    @Volatile private var told: String? = null
    private fun camera(car: String): List<Pair<String, String>> { if (Edition.lite) return emptyList(); told = car; val c = config; return Live.cam.value.report(c.cam, c.clouds).filterNot { c.camSilent && (it.first == "cam_on" || it.first == "backup" || it.first.startsWith("host")) } }

    private fun error(text: String) {
        if (Live.status.value.ha.text != text) Live.log("Home Assistant : $text")
        Live.set { it.copy(ha = Line(Light.ERROR, text)) }
    }

    private fun locationAllowed() = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun startGps() {
        if (!config.gps) { Live.set { it.copy(gps = Line(Light.OFF, "Désactivé")) }; return }
        if (!locationAllowed()) { Live.set { it.copy(gps = Line(Light.OFF, "Non autorisé")) }; return }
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
                if (config.gps && locationAllowed()) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
        } else 0
        types = types or type
        ServiceCompat.startForeground(this, 1, notification(text), types)
    }

    companion object {
        private const val CHANNEL = "liaison"
        private const val ALARMS = "alarmes"
        private const val ZONE = 3
        private const val SPEED = 4
        private const val FAULT = 5
        private const val COLD = 6
        private const val REMIND = 7
        private const val CAM = 10
        private const val KEEP = "io.github.marlboro62.obd2ha.KEEP"
        /** Une question toutes les 4 s au plus : le service est public et gratuit. */
        private const val PACE = 4_000L
        private const val STOP = "io.github.marlboro62.obd2ha.STOP"

        fun start(c: Context) = ContextCompat.startForegroundService(c, Intent(c, ObdService::class.java))
        fun keepClip(c: Context) { c.startService(Intent(c, ObdService::class.java).setAction(KEEP)) }

        /** Canal discret, créé au besoin : un envoi peut partir sans que la lecture ait démarré. */
        fun channel(c: Context): String {
            c.getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, "Liaison avec la voiture", NotificationManager.IMPORTANCE_LOW))
            return CHANNEL
        }

        fun stop(c: Context) { c.startService(Intent(c, ObdService::class.java).setAction(STOP)) }
    }
}
