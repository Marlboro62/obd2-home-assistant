package io.github.marlboro62.obd2ha.service

import io.github.marlboro62.obd2ha.core.Ahead
import io.github.marlboro62.obd2ha.core.Fix
import io.github.marlboro62.obd2ha.core.PidGroup
import io.github.marlboro62.obd2ha.core.Readings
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
    /** Accident, obstacle ou travaux droit devant. */
    val ahead: Ahead? = null,
)

/** État partagé entre le service et l'écran. */
object Live {
    val status = MutableStateFlow(Status())
    val readings = Readings()
    /** Dernière position connue, pour l'essai de l'alerte accident ; gardée en mémoire seulement. */
    @Volatile var place: Pair<Double, Double>? = null
    /** Dernière position du trajet, en mémoire seulement. */
    @Volatile var fix: Fix? = null
    /** Le calculateur demande le voyant moteur, ou null s'il ne le dit pas. */
    @Volatile var lamp: Boolean? = null
    /** Heure et vitesse (km/h) du GPS. */
    @Volatile var gps: Pair<Long, Double>? = null
    val journal = MutableStateFlow<List<String>>(emptyList())

    fun set(change: (Status) -> Status) = status.update(change)

    fun log(text: String) {
        val stamp = SimpleDateFormat("HH:mm:ss", Locale.FRANCE).format(Date())
        journal.update { (it + "$stamp  $text").takeLast(500) }
    }
}
