package io.github.marlboro62.obd2ha.data

import android.content.Context
import android.util.AtomicFile
import io.github.marlboro62.obd2ha.core.Payload
import io.github.marlboro62.obd2ha.core.Vehicle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.FileNotFoundException

/** Réglages et véhicules, dans un seul fichier privé de l'appli. */
class Store(context: Context) {
    /** Trajets enregistrés, un CSV chacun. */
    val trips = File(context.filesDir, "trajets")
    private val file = AtomicFile(File(context.filesDir, "config.json"))
    private val state = MutableStateFlow(load())
    val config: StateFlow<Config> = state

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
        return read
    }

    @Synchronized
    fun update(change: (Config) -> Config) {
        val next = change(state.value)
        if (next == state.value) return
        val out = file.startWrite()
        try {
            out.write(Json.write(next).toByteArray()); file.finishWrite(out)
        } catch (e: java.io.IOException) {
            file.failWrite(out); throw e
        }
        state.value = next
    }

    fun save(v: Vehicle) = update { c ->
        val old = c.vehicles.find { it.id == v.id }
        if (old == null) c.copy(vehicles = c.vehicles + v)
        else {
            // Un PID supprimé ici doit aussi disparaître de Home Assistant ; ajouté à nouveau, il y reste
            val now = Payload.customKeys(v.pids).keys
            val next = if (old.pids == v.pids) v else v.copy(removed = old.removed + Payload.customKeys(old.pids).keys - now)
            c.copy(vehicles = c.vehicles.map { if (it.id == v.id) next else it })
        }
    }

    fun delete(id: String) = update { c -> c.copy(vehicles = c.vehicles.filter { it.id != id }, alarms = c.alarms.filter { it.vehicleId != id }, selected = if (c.selected == id) "" else c.selected) }
}
