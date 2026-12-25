package io.github.marlboro62.obd2ha.service

import io.github.marlboro62.obd2ha.core.PidGroup
import io.github.marlboro62.obd2ha.core.Readings
import io.github.marlboro62.obd2ha.core.Road
import io.github.marlboro62.obd2ha.core.Speeding
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class Light { OFF, WAIT, OK, ERROR }

data class Line(val light: Light = Light.OFF, val text: String = "")

data class Status(
    val running: Boolean = false,
    val vehicle: String = "",
    val adapter: Line = Line(),
    val car: Line = Line(),
    val ha: Line = Line(),
    val gps: Line = Line(),
    val groups: List<PidGroup> = emptyList(),
    val sent: Int = 0,
    /** Dans une zone de danger. */
    val danger: Boolean = false,
    /** Route suivie, quand sa limitation est connue. */
    val road: Road? = null,
    val speeding: Speeding? = null,
)

/** État partagé entre le service et l'écran. */
object Live {
    val status = MutableStateFlow(Status())
    val readings = Readings()
    /** Dernière position connue, pour savoir s'il fait nuit ; gardée en mémoire seulement. */
    @Volatile var place: Pair<Double, Double>? = null
    /** Heure et vitesse (km/h) du GPS. */
    @Volatile var gps: Pair<Long, Double>? = null
    val cam = MutableStateFlow(CamState())
    val uploads = MutableStateFlow(UploadState())
    val journal = MutableStateFlow<List<String>>(emptyList())

    fun set(change: (Status) -> Status) = status.update(change)

    fun log(text: String) {
        val stamp = SimpleDateFormat("HH:mm:ss", Locale.FRANCE).format(Date())
        journal.update { (it + "$stamp  $text").takeLast(500) }
    }
}
