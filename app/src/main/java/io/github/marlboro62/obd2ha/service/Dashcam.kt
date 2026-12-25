package io.github.marlboro62.obd2ha.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Service
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.SystemClock
import android.view.OrientationEventListener
import android.view.Surface
import androidx.camera.core.CameraEffect
import androidx.camera.core.CameraSelector
import androidx.camera.core.UseCaseGroup
import androidx.camera.effects.Frame
import androidx.camera.effects.OverlayEffect
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import android.hardware.camera2.CaptureRequest
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.util.Range
import io.github.marlboro62.obd2ha.App
import io.github.marlboro62.obd2ha.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Ce que l'écran montre de la dashcam. */
data class CamState(/** Ce qui est vraiment filmé. */ val format: String = "", val filming: Boolean = false, val since: Long = 0, val sound: Boolean = false, val kept: Boolean = false, val problem: String = "")

/** État joint aux envois : filme-t-elle, le micro est-il ouvert, pourquoi, et où partent les vidéos. */
fun CamState.report(enabled: Boolean, clouds: List<Cloud>): List<Pair<String, String>> { val hosts = clouds.filter { it.host != "none" }; return listOf(
    "cam_on" to if (enabled) "1" else "0", "backup" to if (hosts.any { it.auto }) "1" else "0", "host" to (hosts.getOrNull(0)?.host ?: "none"), "host2" to (hosts.getOrNull(1)?.host ?: "none"), "host3" to (hosts.getOrNull(2)?.host ?: "none"),
    "cam" to if (filming) "1" else "0", "mic" to if (filming && sound) "1" else "0",
    "cam_info" to if (!enabled) "Désactivée dans l'appli" else if (filming) format else problem.ifEmpty { "Démarrage" },
) }

/** Texte écrit sur l'image : le conducteur en haut à gauche, le reste sur une ligne en bas. */
class Label {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val shade = Paint().apply { color = 0x88000000.toInt() }

    fun draw(canvas: android.graphics.Canvas, width: Float, height: Float, top: String, bottom: String) {
        // Jamais plus large que l'image
        fun fit(text: String): Float { ink.textSize = 100f; ink.textSize = minOf(height / 28, 100f * width * 0.94f / ink.measureText(text)); return ink.textSize * 1.5f }
        if (bottom.isNotEmpty()) { val line = fit(bottom); canvas.drawRect(0f, height - line, width, height, shade); canvas.drawText(bottom, width * 0.03f, height - line * 0.32f, ink) }
        if (top.isNotEmpty()) { val line = fit(top); canvas.drawRect(0f, 0f, width * 0.06f + ink.measureText(top), line, shade); canvas.drawText(top, width * 0.03f, line * 0.68f, ink) }
    }
}

/** Charge du téléphone en pour cent, ou null, et s'il est branché. */
fun battery(c: Context): Pair<Int?, Boolean> {
    val i = ContextCompat.registerReceiver(c, null, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
    val level = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1; val scale = i?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
    return (if (level >= 0 && scale > 0) level * 100 / scale else null) to ((i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0)
}

/** Filme la route en séquences de 3 minutes tant que le trajet dure. Tout se passe sur le fil principal. */
class Dashcam(private val service: Service, private val vehicle: () -> String, private val allow: (sound: Boolean) -> Boolean, private val warn: (String, String) -> Unit) : LifecycleOwner, SensorEventListener {
    private val app = service.application as App
    private val clips = app.clips
    private val config get() = app.store.config.value
    private val scope = MainScope()
    private val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = registry

    private var provider: ProcessCameraProvider? = null
    private var video: VideoCapture<Recorder>? = null
    private var overlay: OverlayEffect? = null
    private var thread: HandlerThread? = null
    private var recording: Recording? = null
    private var sound = false
    private var bound: Setup? = null
    /** Réglages refusés par le téléphone : 1, sans mode sport ni cadence ; 2, en 720p. */
    private var plain = 0
    private var asked: Setup? = null

    private data class Setup(val front: Boolean, val lens: Lens, val sport: Boolean)
    private fun setup() = config.let { Setup(it.camFront, it.camLens, it.camSport) }
    private var wanted = false
    private var opening = false
    private var failures = 0
    private var retryAt = 0L
    private var guard = Guard()
    private var previous: Triple<File, Long, Long>? = null
    private var hot = false
    private var rotation = Surface.ROTATION_0
    @Volatile private var caption = "" to ""

    private val turn = object : OrientationEventListener(service) {
        override fun onOrientationChanged(o: Int) {
            if (o == ORIENTATION_UNKNOWN) return
            rotation = when (o) { in 45..134 -> Surface.ROTATION_270; in 135..224 -> Surface.ROTATION_180; in 225..314 -> Surface.ROTATION_90; else -> Surface.ROTATION_0 }
        }
    }
    private var heat: Any? = null

    fun start() {
        registry.currentState = Lifecycle.State.RESUMED
        if (turn.canDetectOrientation()) turn.enable()
        if (Build.VERSION.SDK_INT >= 29) service.getSystemService(PowerManager::class.java).let { p ->
            val l = PowerManager.OnThermalStatusChangedListener { hot = it >= PowerManager.THERMAL_STATUS_SEVERE }
            // Certains téléphones ne donnent pas leur température
            if (runCatching { p.addThermalStatusListener(service.mainExecutor, l) }.isSuccess) heat = l
        }
        scope.launch { follow() }
    }

    /** Toutes les demi-secondes : faut-il filmer, y a-t-il eu un freinage, reste-t-il de la place. */
    private suspend fun follow() {
        val engine = EngineWatch(); val brake = BrakeWatch(); var roomAt = 0L; var room = true; var wasHot = false; var on = false
        val battery = BatteryWatch(); var batteryAt = 0L; var weak = false; var wasWeak = false
        val clock = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.FRANCE)
        withContext(Dispatchers.IO) { clips.clean() }
        while (true) {
            val now = System.currentTimeMillis(); val c = config
            val board = Board(Live.status.value.groups.flatMap { it.pids })
            fun recent(p: Pid?) = p?.let { Live.readings.get(it) }?.takeIf { it.value.isFinite() && now - it.at < 5_000 }
            val rpm = recent(board.rpm); val speed = recent(board.speed); val gps = Live.gps?.takeIf { now - it.first < 10_000 }
            val alive = engine.step(rpm?.value, gps?.second, now)
            if (on && !alive) Live.log("Moteur éteint : la dashcam s'arrête")
            on = alive
            if (c.cam && now >= roomAt) {
                roomAt = now + 20_000
                room = withContext(Dispatchers.IO) { clips.trim(c.camGb * 1_000_000_000L) { Uploads.done(c, it) }; clips.dir.mkdirs(); clips.dir.usableSpace > 500_000_000L + 2 * c.camLens.run { definition.bitRate(fps) } / 8L * LENGTH / 1000 }
            }
            if (hot && !wasHot && c.cam) warn("Dashcam en pause", "Le téléphone est trop chaud.")
            wasHot = hot
            if (now >= batteryAt) { batteryAt = now + 5_000; weak = battery(service).let { (percent, plugged) -> battery.step(percent, plugged) } }
            if (weak != wasWeak && c.cam) if (weak) warn("Dashcam arrêtée", "Batterie du téléphone faible : branche-le pour filmer. La vidéo en cours est gardée.") else Live.log("Batterie remontée ou téléphone branché : la dashcam peut reprendre")
            wasWeak = weak
            val problem = when {
                !c.cam -> ""
                ContextCompat.checkSelfPermission(service, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED -> "Autorise la caméra dans Réglages > Dashcam"
                hot -> "En pause : téléphone trop chaud"
                weak -> "Batterie du téléphone faible"
                !room -> "Plus assez de place sur le téléphone"
                !alive -> "Moteur éteint"
                else -> null
            }
            wanted = problem == null
            if (problem != null) state { it.copy(problem = problem) }
            val r = recording
            when {
                wanted && r == null && !opening && now >= retryAt -> open()
                r != null && (!wanted || sound != heard(c.camSound) || asked != setup()) -> r.stop()
            }
            if (r != null) speed?.let { if (brake.add(it.at, it.value)) keep("Freinage d'urgence") }
            caption = if (!c.camText) "" to "" else c.driver.trim() to listOfNotNull(clock.format(Date(now)), (speed?.value ?: gps?.second)?.let { "%.0f km/h".format(it) }, rpm?.let { "%.0f tr/min".format(it.value) }, vehicle().ifEmpty { null }).joinToString("   ")
            delay(500)
        }
    }

    private fun heard(asked: Boolean) = asked && ContextCompat.checkSelfPermission(service, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun state(change: (CamState) -> CamState) = Live.cam.update(change)

    private fun failed(text: String) {
        failures++; retryAt = System.currentTimeMillis() + (5_000L * failures).coerceAtMost(60_000)
        if (Live.cam.value.problem != text) Live.log("Dashcam : $text")
        state { CamState(problem = text) }
        release()
    }

    private fun open() {
        val withSound = heard(config.camSound)
        // Android n'ouvre la caméra à un service que s'il a démarré pendant que l'appli était à l'écran
        if (!allow(withSound)) return failed("Ouvre l'appli pour lancer la caméra")
        opening = true
        scope.launch {
            try {
                if (asked != setup()) plain = 0
                if (video == null || asked != setup() || plain != boundPlain) bind()
                record(withSound)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { failed("Caméra indisponible") ; Live.log("Dashcam : ${e.javaClass.simpleName}") }
            finally { opening = false }
        }
    }

    private var boundPlain = 0
    private var format = ""

    private suspend fun bind() {
        release()
        val want = setup(); asked = want; boundPlain = plain
        val p = ProcessCameraProvider.awaitInstance(service).also { provider = it }
        while (true) {
            try { attach(p, want, plain); boundPlain = plain; return }
            catch (e: IllegalArgumentException) {
                // La caméra ne sait pas tenir cette résolution, cette cadence et l'incrustation à la fois
                release(); if (plain >= 2) throw e
                plain++; Live.log("Dashcam : réglage refusé par le téléphone, essai plus simple")
            }
        }
    }

    @androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
    private fun attach(p: ProcessCameraProvider, want: Setup, plain: Int) {
        val able = Cameras.read(service, want.front)
        val lens = (if (plain >= 2) Lens() else want.lens).let { able?.closest(it) ?: it }.let { if (plain >= 1) it.copy(fps = 30) else it }
        val order = QUALITIES.dropWhile { it.first != lens.definition }.map { it.second }
        val recorder = Recorder.Builder().setQualitySelector(QualitySelector.fromOrderedList(order, FallbackStrategy.higherQualityOrLowerThan(order.last())))
            .setTargetVideoEncodingBitRate(lens.definition.bitRate(lens.fps)).build()
        val builder = VideoCapture.Builder(recorder)
        if (plain == 0) {
            Ability.range(Cameras.ranges(service, want.front), lens.fps)?.let { builder.setTargetFrameRate(Range(it.first, it.second)) }
            if (want.sport) Camera2Interop.Extender(builder).run {
                if (able?.sport == true) {
                    setCaptureRequestOption(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_USE_SCENE_MODE)
                    setCaptureRequestOption(CaptureRequest.CONTROL_SCENE_MODE, CaptureRequest.CONTROL_SCENE_MODE_SPORTS)
                }
                // Vers la route seulement : la mise au point ne s'accroche plus au pare-brise
                if (able?.far == true && !want.front) {
                    setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                    setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, 0f)
                }
            }
        }
        val v = builder.build()
        val t = HandlerThread("dashcam").apply { start() }.also { thread = it }
        val o = OverlayEffect(CameraEffect.VIDEO_CAPTURE, 0, Handler(t.looper)) { Live.log("Dashcam : texte non écrit sur l'image") }.also { overlay = it }
        o.setOnDrawListener(::draw)
        video = v
        p.bindToLifecycle(this, if (want.front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA, UseCaseGroup.Builder().addUseCase(v).addEffect(o).build())
        val size = v.resolutionInfo?.resolution
        format = listOfNotNull(size?.let { "${maxOf(it.width, it.height)} × ${minOf(it.width, it.height)}" } ?: lens.definition.label, "${lens.fps} i/s", "sport".takeIf { want.sport && plain == 0 }).joinToString(", ")
        Live.log("Dashcam : caméra ${if (want.front) "avant" else "arrière"}, $format")
    }

    private val label = Label()

    private fun draw(f: Frame): Boolean {
        val canvas = f.overlayCanvas; val seen = f.cropRect; val w = seen.width().toFloat(); val h = seen.height().toFloat()
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        val (top, bottom) = caption; if (top.isEmpty() && bottom.isEmpty()) return true
        canvas.save(); canvas.translate(seen.left.toFloat(), seen.top.toFloat())
        // L'image arrive couchée : le texte est tourné dans l'autre sens pour se lire droit
        when (f.rotationDegrees) { 90 -> { canvas.translate(0f, h); canvas.rotate(-90f) }; 180 -> { canvas.translate(w, h); canvas.rotate(180f) }; 270 -> { canvas.translate(w, 0f); canvas.rotate(90f) } }
        val flat = f.rotationDegrees % 180 == 0; val width = if (flat) w else h; val height = if (flat) h else w
        label.draw(canvas, width, height, top, bottom)
        canvas.restore()
        return true
    }

    @SuppressLint("MissingPermission") // vérifiée par heard
    private fun record(withSound: Boolean) {
        val v = video ?: return
        val begun = System.currentTimeMillis(); val part = clips.begin(config.crew(vehicle()), begun)
        v.targetRotation = rotation; sound = withSound
        var pending = v.output.prepareRecording(service, FileOutputOptions.Builder(part).setDurationLimitMillis(LENGTH).build())
        if (withSound) pending = pending.withAudioEnabled()
        if (recording == null) watchShocks(true)
        recording = pending.start(ContextCompat.getMainExecutor(service)) { e ->
            when (e) {
                is VideoRecordEvent.Start -> { failures = 0; state { CamState(format, true, begun, withSound, guard.keeps(begun, begun)) } }
                is VideoRecordEvent.Finalize -> ended(e, part, begun)
            }
        }
    }

    private fun ended(e: VideoRecordEvent.Finalize, part: File, begun: Long) {
        recording = null
        val end = System.currentTimeMillis()
        val file = if (e.error == VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA) null.also { part.delete() } else clips.finish(part, guard.keeps(begun, end))
        if (file != null) previous = Triple(file, begun, end)
        // Arrêtée aussitôt lancée, une séquence est vide sans que rien n'aille mal
        else if (end - begun > 3_000) { Live.log("Dashcam : séquence vide, $format"); warn("Vidéo non enregistrée", "La caméra n'a rien donné en $format. Essaie une résolution plus basse.") }
        val fine = !e.hasError() || e.error == VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED
        when {
            closed -> { release(); registry.currentState = Lifecycle.State.DESTROYED; state { CamState() }; scope.cancel(); UploadJob.plan(app) }
            !wanted -> { watchShocks(false); release(); state { CamState(problem = it.problem) }; UploadJob.plan(app) }
            // Une autre appli peut prendre la caméra : on réessaie
            !fine -> { watchShocks(false); if (e.error in HEAVY && plain < 2 && end - begun > 3_000) { plain++; Live.log("Dashcam : réglage trop lourd, essai plus simple") }; failed("Caméra interrompue") }
            // Une séquence vide ou un encodeur qui lâche : le réglage est trop lourd pour ce téléphone
            else -> { val s = heard(config.camSound); if (allow(s) && asked == setup()) try { record(s) } catch (x: Exception) { failed("Caméra indisponible") } else { release(); state { CamState() } } }
        }
    }

    /** Garde la séquence en cours, et la précédente si elle vient de finir. */
    fun keep(why: String) {
        if (recording == null) return
        guard.mark(System.currentTimeMillis())
        previous?.let { (f, a, b) -> if (guard.keeps(a, b)) previous = Triple(clips.keep(f, true), a, b) }
        state { it.copy(kept = true) }
        Live.log("Dashcam : séquence protégée ($why)")
    }

    private var shocks = ShockWatch(20.0)
    private fun watchShocks(on: Boolean) {
        val m = service.getSystemService(SensorManager::class.java)
        m.unregisterListener(this)
        if (on) { shocks = ShockWatch(config.camShock * 9.81); m.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)?.let { m.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) } }
    }
    override fun onSensorChanged(e: SensorEvent) { if (shocks.step(e.values[0].toDouble(), e.values[1].toDouble(), e.values[2].toDouble(), e.timestamp / 1_000_000)) keep("Choc") }
    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    private fun release() {
        video?.let { provider?.unbind(it) }; video = null
        overlay?.close(); overlay = null
        thread?.quitSafely(); thread = null
    }

    private var closed = false

    /** La dernière séquence se termine proprement avant l'envoi. */
    fun close() {
        if (closed) return
        closed = true; wanted = false
        scope.coroutineContext.cancelChildren()
        turn.disable(); watchShocks(false)
        if (Build.VERSION.SDK_INT >= 29) (heat as? PowerManager.OnThermalStatusChangedListener)?.let { runCatching { service.getSystemService(PowerManager::class.java).removeThermalStatusListener(it) } }
        val r = recording
        if (r != null) r.stop() else { release(); registry.currentState = Lifecycle.State.DESTROYED; state { CamState() }; scope.cancel(); UploadJob.plan(app) }
    }

    companion object { private const val LENGTH = 180_000L
        private val QUALITIES = listOf(Definition.UHD to Quality.UHD, Definition.FHD to Quality.FHD, Definition.HD to Quality.HD, Definition.SD to Quality.SD)
        private val HEAVY = setOf(VideoRecordEvent.Finalize.ERROR_ENCODING_FAILED, VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA, VideoRecordEvent.Finalize.ERROR_RECORDER_ERROR) }
}
