package io.github.marlboro62.obd2ha

import android.app.Application
import io.github.marlboro62.obd2ha.core.Counters
import io.github.marlboro62.obd2ha.core.HaSender
import io.github.marlboro62.obd2ha.core.Payload
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import io.github.marlboro62.obd2ha.core.Fill
import io.github.marlboro62.obd2ha.core.LimitSource
import io.github.marlboro62.obd2ha.core.Stations
import io.github.marlboro62.obd2ha.core.Vehicle
import io.github.marlboro62.obd2ha.core.ZoneSource
import io.github.marlboro62.obd2ha.data.Draft
import io.github.marlboro62.obd2ha.data.Store
import io.github.marlboro62.obd2ha.service.Live
import io.github.marlboro62.obd2ha.service.UploadJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class App : Application() {
    lateinit var store: Store
        private set

    /** Ce que montrent les écrans Voitures et Réglages, jusqu'à « Enregistrer ». */
    lateinit var draft: Draft
        private set
    var stations = Stations()
    lateinit var zones: ZoneSource
    var limits = LimitSource()
    val tiles by lazy { io.github.marlboro62.obd2ha.core.TileSource(java.io.File(cacheDir, "carte")) }

    /** Vidéos : hors de la galerie, effacées avec l'appli. */
    val clips by lazy { io.github.marlboro62.obd2ha.core.Clips(java.io.File(getExternalFilesDir(null) ?: filesDir, "dashcam")) }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()

    /** Dernière réponse de Home Assistant, par voiture. */
    val registrations = MutableStateFlow<Map<String, String>>(emptyMap())

    override fun onCreate() {
        super.onCreate()
        store = Store(this)
        zones = ZoneSource(filesDir, { resources.openRawResource(R.raw.zones) })
        draft = Draft(store).apply { onCommit = { register(); planUploads() } }
        planUploads()
    }

    /** Ce qui n'a pas pu partir, par exemple après un redémarrage du téléphone. */
    private fun planUploads() { scope.launch { if (!Live.cam.value.filming) UploadJob.plan(this@App) } }

    /** Crée dans Home Assistant les voitures qui n'y sont pas, et y reporte les PID renommés ou supprimés. Avec [fills], demande aussi les nouveaux pleins ; avec [all], renvoie tout, même déjà transmis. */
    fun register(fills: Boolean = false, all: Boolean = false) {
        scope.launch {
            lock.withLock {
                val c = store.config.value
                if (HaSender.problem(c.url) != null) return@withLock
                for (v in c.vehicles.filter { it.named && (all || it.haName.isEmpty() || it.removed.isNotEmpty() || it.synced != Payload.signature(it)) }) {
                    val r = HaSender(c.url).register(v)
                    registrations.update { it + (v.id to r.message) }
                    Live.log("${v.name} : ${r.message}")
                    // Le nom a pu changer pendant l'échange
                    if (r.name != null) store.update { now -> now.copy(vehicles = now.vehicles.map { if (it.id == v.id && it.name == v.name && now.url == c.url) it.copy(haName = r.name, synced = Payload.signature(v), removed = if (r.removed) it.removed - v.removed else it.removed) else it }) }
                }
                if (!fills) return@withLock
                for (v in store.config.value.vehicles.filter { it.named && it.haName.isNotEmpty() }) {
                    val ha = HaSender(c.url)
                    if (ha.send(listOf("profileName" to v.name, Fill.ask(v)) + Counters.ask(c.phone, v)) == HaSender.Result.Ok) receive(v.id, ha)
                }
            }
        }
    }

    /** Lecture arrêtée : Home Assistant l'apprend tout de suite, sans attendre deux minutes de silence. */
    fun cameraStopped(car: String) {
        val c = store.config.value
        if (HaSender.problem(c.url) == null) scope.launch { HaSender(c.url).sendPatiently(listOf("profileName" to car, "phone" to c.phone, "cam" to "0", "mic" to "0", "cam_info" to "Lecture arrêtée")) }
    }

    /** Reprend les compteurs des autres téléphones et compte un plein reçu, une seule fois même s'il arrive par deux envois. */
    fun receive(id: String, ha: HaSender) {
        ha.others?.let { o -> store.update { c -> c.copy(vehicles = c.vehicles.map { if (it.id == id) Counters.hear(it, o) else it }) } }
        receive(id, ha.fill)
    }

    fun receive(id: String, fill: Fill?) {
        if (fill == null) return
        var done: Vehicle? = null
        store.update { c -> c.copy(vehicles = c.vehicles.map { v -> if (v.id == id && v.fillId != fill.id) fill.applyTo(v).also { done = it } else v }) }
        done?.let { v ->
            val text = "${v.name} : plein reçu, ${v.fillText}"
            Live.log(text)
            Handler(Looper.getMainLooper()).post { Toast.makeText(this, text, Toast.LENGTH_LONG).show() }
        }
    }
}
