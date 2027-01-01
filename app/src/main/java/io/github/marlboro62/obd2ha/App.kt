package io.github.marlboro62.obd2ha

import android.app.Application
import io.github.marlboro62.obd2ha.core.HaSender
import io.github.marlboro62.obd2ha.core.Payload
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import io.github.marlboro62.obd2ha.core.EventSource
import io.github.marlboro62.obd2ha.core.Hazard
import io.github.marlboro62.obd2ha.core.Vehicle
import io.github.marlboro62.obd2ha.core.ZoneSource
import io.github.marlboro62.obd2ha.core.reported
import io.github.marlboro62.obd2ha.data.Draft
import io.github.marlboro62.obd2ha.data.LastCrash
import io.github.marlboro62.obd2ha.data.Report
import io.github.marlboro62.obd2ha.data.Store
import io.github.marlboro62.obd2ha.service.Live
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

open class App : Application() {
    lateinit var store: Store
        private set

    /** Ce que montrent les écrans Voitures et Réglages, jusqu'à « Enregistrer ». */
    lateinit var draft: Draft
        private set
    lateinit var zones: ZoneSource
    var events = EventSource()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()

    val bluetooth by lazy { io.github.marlboro62.obd2ha.service.CarBluetooth(this) }

    val emergency by lazy { io.github.marlboro62.obd2ha.service.Emergency(this, scope) }
    /** Quelqu'un est choisi dans Home Assistant en cas d'accident ; null tant qu'il ne l'a pas dit. */
    val alertReady = MutableStateFlow<Boolean?>(null)

    /** Dernière réponse de Home Assistant, par voiture. */
    val registrations = MutableStateFlow<Map<String, String>>(emptyMap())

    lateinit var lastCrash: LastCrash
        private set
    /** L'appli s'est fermée toute seule : l'écran Direct le dit jusqu'à « Compris ». */
    val crashed = MutableStateFlow(false)
    /** Thème ouvert depuis un fichier, jusqu'à ce qu'il soit ajouté ou refusé. */
    /** Thèmes à télécharger ; remplacée dans les tests. */
    var gallery = io.github.marlboro62.obd2ha.core.Gallery()
    val received = MutableStateFlow<io.github.marlboro62.obd2ha.core.Skin.Opened?>(null)

    override fun onCreate() {
        super.onCreate()
        lastCrash = LastCrash(filesDir).apply { watch() }
        store = Store(this)
        lastCrash.read().takeIf { it.isNotEmpty() }?.let { lines ->
            Live.log("— Fermeture inattendue")
            lines.forEach { Live.log(Report.clean(it, store.config.value)) }
            crashed.value = true
        }
        zones = ZoneSource(filesDir, { resources.openRawResource(R.raw.zones) }, recent = { resources.openRawResource(R.raw.zones_osm) })
        draft = Draft(store).apply { onCommit = { register() }; onDelete = { register() } }
    }

    /** Ce que Home Assistant affiche : « VPN » s'il y en a un d'allumé sur le téléphone, « HTTPS » ou « HTTP ». */
    fun via(): String {
        val vpn = getSystemService(ConnectivityManager::class.java).let { m -> m?.getNetworkCapabilities(m.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) } == true
        return if (vpn) "VPN" else if (store.config.value.url.startsWith("https://", true)) "HTTPS" else "HTTP"
    }

    /** Crée dans Home Assistant la voiture qui n'y est pas, et en retire les démos supprimées ici. Avec [all], renvoie tout, même déjà transmis. */
    fun register(all: Boolean = false) {
        scope.launch {
            lock.withLock {
                val c = store.config.value
                if (HaSender.problem(c.url) != null) return@withLock
                val cars = c.vehicles.filter { it.named && (all || it.haName.isEmpty()) }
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
                    if (r.name != null) store.update { now -> now.copy(vehicles = now.vehicles.map { if (it.id == v.id && it.name == v.name && now.url == c.url) it.copy(haName = r.name) else it }) }
                }
                swapBooks()
            }
        }
    }

    /** Mode démo : une voiture inventée à la place des vraies, qui reviennent intactes. */
    fun demo(on: Boolean) {
        try { store.update { if (on) it.enterDemo() else it.leaveDemo() } } catch (e: IOException) { Live.log("Mode démo : réglage non enregistré, plus de place ?"); return }
        // La dernière position réelle ne doit pas rester à l'écran pendant la démo, ni l'inventée après
        Live.fix = null; Live.place = null; Live.gps = null
        register()
    }

    /** Ce que Home Assistant a répondu au carnet : null avant toute réponse, false s'il est trop ancien pour lui. */
    val bookShared = MutableStateFlow<Boolean?>(null)

    /** Échange les carnets avec Home Assistant : les autres téléphones de la voiture y retrouvent ses trajets et ses entretiens. */
    fun shareBooks() {
        scope.launch { lock.withLock { swapBooks() } }
    }

    /** Dit à Home Assistant ce qui est connecté, puis exécute [then] ; [done] est appelé au plus tard après 8 secondes, limite d'Android. */
    fun tellBluetooth(id: String, done: () -> Unit, then: () -> Unit) {
        val once = java.util.concurrent.atomic.AtomicBoolean(); val end = { if (once.compareAndSet(false, true)) done() }
        scope.launch { delay(8_000); end() }
        scope.launch { try { bluetooth.exchange(id); then() } finally { end() } }
    }

    private fun swapBooks() {
        val c = store.config.value
        if (HaSender.problem(c.url) != null) return
        for (v in c.vehicles.filter { it.named && it.haName.isNotEmpty() }) {
            val ha = HaSender(c.url)
            if (ha.sendPatiently(listOf("profileName" to v.name, "phone" to c.phone, "driver" to c.who, "book" to v.book.ask()) + bluetooth.news(v, force = true) + Payload.mark(v)) != HaSender.Result.Ok) continue
            if (bluetooth.hear(v.id, ha)) bluetooth.exchange(v.id)
            val answer = ha.book
            bookShared.value = answer != null
            if (answer != null) try { store.update { now -> now.copy(vehicles = now.vehicles.map { if (it.id == v.id && now.phone == c.phone) it.copy(book = it.book.hear(answer)) else it }) } } catch (e: IOException) { Live.log("Carnet non enregistré : plus de place ?") }
        }
    }

    /** Change le carnet d'une voiture, tout de suite, puis le partage. */
    fun book(id: String, share: Boolean = true, change: (io.github.marlboro62.obd2ha.core.Book) -> io.github.marlboro62.obd2ha.core.Book) {
        try { store.update { c -> c.copy(vehicles = c.vehicles.map { if (it.id == id) it.copy(book = change(it.book)) else it }) } } catch (e: IOException) { Live.log("Carnet non enregistré : plus de place ?") }
        if (share) shareBooks()
    }

    /** Dangers signalés par les téléphones reliés au même Home Assistant, et le numéro de cette liste. */
    @Volatile var dangers: List<Hazard> = emptyList(); private set
    @Volatile private var revision: Long? = null
    /** Signalés d'ici : inutile de les annoncer à la personne qui vient de le faire. */
    private val mine = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    val othersDangers get() = dangers.filter { it.id !in mine }
    /** Dernier signalement : son numéro pour l'annuler, et ce qu'il est devenu. */
    val report = MutableStateFlow<Pair<String, String>?>(null)
    @Volatile private var newsAt = 0L
    private val asking = java.util.concurrent.atomic.AtomicBoolean()

    /** Voiture au nom de laquelle un danger est signalé : celle du trajet, la choisie, sinon la première. */
    private val driven: Vehicle? get() {
        val c = store.config.value; val named = c.vehicles.filter { it.named }; val s = Live.status.value
        return named.find { s.running && it.name == s.vehicle } ?: named.find { it.id == c.selected } ?: named.firstOrNull()
    }
    // Un danger signalé arrive sur les autres téléphones : jamais depuis la démo
    val canReport: Boolean get() = !store.config.value.demo && HaSender.problem(store.config.value.url) == null && driven != null

    /** À chaque réponse de Home Assistant : la liste n'est relue que si son numéro a changé. */
    fun heardDangers(ha: HaSender) {
        newsAt = System.currentTimeMillis()
        val r = ha.revision
        if (r == null) { dangers = emptyList(); revision = null }
        else if (r != revision && asking.compareAndSet(false, true)) scope.launch { try { exchange("list") } finally { asking.set(false) } }
    }

    private val turn = Any()

    /** Une demande à la fois : une vieille réponse ne remplace pas une plus récente. Renvoie ce qui ne va pas, ou null. */
    private fun exchange(action: String, vararg more: Pair<String, String>): String? = synchronized(turn) {
        val url = store.config.value.url; val v = driven
        HaSender.problem(url)?.let { return it }
        if (v == null) return "ajoute d'abord une voiture."
        val ha = HaSender(url)
        when (val r = ha.sendPatiently(listOf("profileName" to v.name) + Payload.mark(v) + ("dangers" to action) + more)) {
            // Une intégration plus ancienne répond sans numéro de liste
            HaSender.Result.Ok -> { val n = ha.revision; if (n == null) "mets d'abord à jour l'intégration OBD2HA dans Home Assistant." else { dangers = reported(ha.details, System.currentTimeMillis()); revision = n; null } }
            HaSender.Result.UnknownWebhook -> HaSender.UNKNOWN
            is HaSender.Result.Failed -> r.reason
        }
    }

    /** Carte ouverte : sans envoi récent de la lecture, elle demande elle-même les nouvelles. */
    suspend fun lookAround() = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        if (store.config.value.events) try { events.refresh(now) } catch (e: IOException) { }
        if (canReport && now - newsAt !in 0 until 30_000) { newsAt = now; exchange("list") }
    }

    /** Un seul appui, au volant : le danger est là où se trouve la voiture. */
    fun reportDanger() {
        val f = Live.fix?.takeIf { System.currentTimeMillis() - it.at < 15_000 }
        if (f == null) { note = ""; report.value = "" to "Position inconnue : danger non signalé."; forgetNote(""); return }
        reportDanger(f.lat, f.lon, here = true)
    }

    /** Placé ailleurs sur la carte, il sera annoncé aussi à la personne qui l'a signalé. */
    fun reportDanger(lat: Double, lon: Double, here: Boolean = false) {
        val id = java.util.UUID.randomUUID().toString()
        if (here) mine += id
        note = id; report.value = "" to "Envoi…"
        reach {
            val problem = exchange("add", "id" to id, "lat" to Payload.number(lat), "lon" to Payload.number(lon))
            if (note == id && report.value != null) report.value = if (problem == null) id to "Danger signalé à tes autres téléphones pour une heure." else "" to "Non signalé : $problem"
            forgetNote(id)
        }
    }

    /** « Plus rien », ou signalement annulé. */
    fun clearDanger(id: String) {
        dangers = dangers.filter { it.id != id }; if (report.value?.first == id) report.value = null
        reach { exchange("clear", "id" to id) }
    }

    /** Un signalement peut partir hors trajet. */
    private fun reach(act: () -> Unit) { scope.launch { act() } }

    @Volatile private var note = ""
    private fun forgetNote(id: String) { scope.launch { delay(20_000); if (note == id) report.value = null } }
}
