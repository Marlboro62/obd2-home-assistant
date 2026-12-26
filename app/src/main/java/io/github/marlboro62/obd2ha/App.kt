package io.github.marlboro62.obd2ha

import android.app.Application
import io.github.marlboro62.obd2ha.core.Counters
import io.github.marlboro62.obd2ha.core.HaSender
import io.github.marlboro62.obd2ha.core.Payload
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import io.github.marlboro62.obd2ha.core.CloudKind
import io.github.marlboro62.obd2ha.core.Fill
import io.github.marlboro62.obd2ha.core.LimitSource
import io.github.marlboro62.obd2ha.core.Stations
import io.github.marlboro62.obd2ha.core.Vehicle
import io.github.marlboro62.obd2ha.core.ZoneSource
import io.github.marlboro62.obd2ha.data.Draft
import io.github.marlboro62.obd2ha.data.Store
import io.github.marlboro62.obd2ha.service.CamState
import io.github.marlboro62.obd2ha.service.Live
import io.github.marlboro62.obd2ha.service.UploadJob
import io.github.marlboro62.obd2ha.service.report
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
    val vpn by lazy { io.github.marlboro62.obd2ha.service.Vpn(this, scope) { store.config.value } }

    val emergency by lazy { io.github.marlboro62.obd2ha.service.Emergency(this, scope) }
    /** Quelqu'un est choisi dans Home Assistant en cas d'accident ; null tant qu'il ne l'a pas dit. */
    val alertReady = MutableStateFlow<Boolean?>(null)

    /** Dernière réponse de Home Assistant, par voiture. */
    val registrations = MutableStateFlow<Map<String, String>>(emptyMap())

    override fun onCreate() {
        super.onCreate()
        store = Store(this)
        zones = ZoneSource(filesDir, { resources.openRawResource(R.raw.zones) })
        kinds = store.config.value.clouds.map { it.kind }
        draft = Draft(store).apply { onCommit = { register(); tellCamera(); renewed(); planUploads() }; onDelete = { register() } }
        planUploads()
    }

    /** Ce qui n'a pas pu partir, par exemple après un redémarrage du téléphone. */
    fun planUploads() { scope.launch { if (!Live.cam.value.filming && !Live.uploads.value.busy) UploadJob.plan(this@App) } }

    @Volatile private var kinds = emptyList<CloudKind>()

    /** Un autre service n'a encore rien reçu : les vidéos encore sur le téléphone sont à lui envoyer. */
    private fun renewed() {
        val now = store.config.value.clouds.map { it.kind }; val old = kinds; kinds = now
        now.forEachIndexed { i, k -> if (k != old.getOrNull(i) && k != CloudKind.NONE) clips.forget(i) }
    }

    /** Crée dans Home Assistant les voitures qui n'y sont pas, et y reporte les PID renommés ou supprimés. Avec [fills], demande aussi les nouveaux pleins ; avec [all], renvoie tout, même déjà transmis. */
    fun register(fills: Boolean = false, all: Boolean = false) {
        scope.launch {
            lock.withLock {
                val c = store.config.value
                if (HaSender.problem(c.url) != null) return@withLock
                val cars = c.vehicles.filter { it.named && (all || it.haName.isEmpty() || it.removed.isNotEmpty() || it.synced != Payload.signature(it)) }
                if (cars.isNotEmpty() || c.gone.isNotEmpty()) { vpn.hold("fiche"); vpn.await() }
                try {
                    // D'abord les retraits : une démo recréée sous le même nom ne doit pas disparaître ensuite
                    for (name in c.gone) {
                        if (!HaSender(c.url).forget(name)) return@withLock
                        store.update { if (it.url == c.url) it.copy(gone = it.gone - name) else it }
                        Live.log("$name : retirée de Home Assistant")
                    }
                    for (v in cars) {
                    val ha = HaSender(c.url); val r = ha.register(v)
                    ha.heard?.let { alertReady.value = it }
                    registrations.update { it + (v.id to r.message) }
                    Live.log("${v.name} : ${r.message}")
                    // Le nom a pu changer pendant l'échange
                    if (r.name != null) store.update { now -> now.copy(vehicles = now.vehicles.map { if (it.id == v.id && it.name == v.name && now.url == c.url) it.copy(haName = r.name, synced = Payload.signature(v), removed = if (r.removed) it.removed - v.removed else it.removed) else it }) }
                } } finally { vpn.release("fiche") }
                if (!fills || Edition.lite) return@withLock
                for (v in store.config.value.vehicles.filter { it.named && it.haName.isNotEmpty() }) {
                    val ha = HaSender(c.url)
                    if (ha.send(listOf("profileName" to v.name, Fill.ask(v)) + Counters.ask(c.phone, v)) == HaSender.Result.Ok) receive(v.id, ha)
                }
            }
        }
    }

    /** Hébergeur ou dashcam changés : Home Assistant l'apprend dès l'enregistrement, sans attendre le prochain trajet. Pendant une lecture, chaque envoi le dit déjà. */
    private fun tellCamera() {
        scope.launch {
            lock.withLock {
                val c = store.config.value; val cars = c.vehicles.filter { it.named && it.haName.isNotEmpty() }
                val now = c.camState
                if (HaSender.problem(c.url) != null || Live.status.value.running || cars.isEmpty() || now == c.camTold || c.camSilent) return@withLock
                val said = CamState(problem = "Lecture arrêtée").report(c.cam, c.clouds)
                if (cars.all { HaSender(c.url).sendPatiently(listOf("profileName" to it.name, "phone" to c.phone) + Payload.mark(it) + said) == HaSender.Result.Ok }) store.update { it.copy(camTold = now) }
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
