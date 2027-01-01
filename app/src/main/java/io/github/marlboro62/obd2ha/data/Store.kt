package io.github.marlboro62.obd2ha.data

import android.content.Context
import android.util.AtomicFile
import io.github.marlboro62.obd2ha.Edition
import io.github.marlboro62.obd2ha.core.LinkType
import io.github.marlboro62.obd2ha.core.Vehicle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.FileNotFoundException

/** Réglages vus par les écrans : enregistrés tout de suite ([Store]) ou gardés en attente ([Draft]). */
interface ConfigStore {
    val config: StateFlow<Config>
    fun update(change: (Config) -> Config)
    fun commit() {}

    fun save(v: Vehicle) = update { c -> c.copy(vehicles = if (c.vehicles.any { it.id == v.id }) c.vehicles.map { if (it.id == v.id) v else it } else c.vehicles + v) }

    fun delete(id: String) = update { c -> c.copy(vehicles = c.vehicles.filter { it.id != id }, alarms = c.alarms.filter { it.vehicleId != id }, selected = if (c.selected == id) "" else c.selected) }
}

/** Réglages et véhicules, dans un seul fichier privé de l'appli. */
class Store(context: Context) : ConfigStore {
    /** Prévenu après chaque enregistrement. */
    var onChange: (Config) -> Unit = {}
    private val file = AtomicFile(File(context.filesDir, "config.json"))
    private val state = MutableStateFlow(load())
    override val config: StateFlow<Config> = state

    init { if (state.value.phone.isEmpty()) runCatching { update { it.copy(phone = java.util.UUID.randomUUID().toString()) } } }

    private fun load(): Config {
        val read = try {
            Json.read(String(file.readFully()))
        } catch (e: FileNotFoundException) {
            Config()
        } catch (e: Exception) {
            // Fichier illisible : gardé de côté plutôt qu'écrasé
            runCatching { file.baseFile.copyTo(File(file.baseFile.path + ".illisible"), overwrite = true) }
            Config()
        }
        return Edition.allowed(read)
    }

    /** Une démo créée dans Home Assistant n'y reste pas une fois supprimée ou renommée ici. Avec une autre adresse, il n'y a rien à y retirer. */
    private fun gone(old: Config, c: Config): Set<String> = if (old.url != c.url) emptySet() else c.gone +
        old.vehicles.filter { v -> v.link == LinkType.DEMO && v.haName.isNotEmpty() && c.vehicles.none { it.id == v.id && it.name == v.name } }.map { it.name }

    @Synchronized
    override fun update(change: (Config) -> Config) {
        val next = Edition.allowed(change(state.value)).let { c ->
            // Autre Home Assistant pendant la démo : les vraies voitures devront aussi s'y annoncer
            c.copy(gone = gone(state.value, c), parked = if (state.value.url == c.url) c.parked else c.parked?.map { it.copy(haName = "") })
        }
        if (next == state.value) return
        val out = file.startWrite()
        try {
            out.write(Json.write(next).toByteArray()); file.finishWrite(out)
        } catch (e: java.io.IOException) {
            file.failWrite(out); throw e
        }
        state.value = next
        onChange(next)
    }
}
