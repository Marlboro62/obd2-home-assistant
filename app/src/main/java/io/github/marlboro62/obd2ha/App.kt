package io.github.marlboro62.obd2ha

import android.app.Application
import io.github.marlboro62.obd2ha.core.HaSender
import io.github.marlboro62.obd2ha.core.Payload
import io.github.marlboro62.obd2ha.core.Stations
import io.github.marlboro62.obd2ha.data.Draft
import io.github.marlboro62.obd2ha.data.Store
import io.github.marlboro62.obd2ha.service.Live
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

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()

    /** Dernière réponse de Home Assistant, par voiture. */
    val registrations = MutableStateFlow<Map<String, String>>(emptyMap())

    override fun onCreate() {
        super.onCreate()
        store = Store(this)
        draft = Draft(store).apply { onCommit = ::register }
    }

    /** Crée dans Home Assistant les voitures qui n'y sont pas, et y reporte les PID renommés ou supprimés. */
    fun register() {
        scope.launch {
            lock.withLock {
                val c = store.config.value
                if (HaSender.problem(c.url) != null) return@withLock
                for (v in c.vehicles.filter { it.named && (it.haName.isEmpty() || it.removed.isNotEmpty() || it.synced != Payload.signature(it)) }) {
                    val r = HaSender(c.url).register(v)
                    registrations.update { it + (v.id to r.message) }
                    Live.log("${v.name} : ${r.message}")
                    // Le nom a pu changer pendant l'échange
                    if (r.name != null) store.update { now -> now.copy(vehicles = now.vehicles.map { if (it.id == v.id && it.name == v.name && now.url == c.url) it.copy(haName = r.name, synced = Payload.signature(v), removed = if (r.removed) it.removed - v.removed else it.removed) else it }) }
                }
            }
        }
    }
}
