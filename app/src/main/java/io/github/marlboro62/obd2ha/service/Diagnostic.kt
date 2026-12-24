package io.github.marlboro62.obd2ha.service

import io.github.marlboro62.obd2ha.core.ElmClient
import io.github.marlboro62.obd2ha.core.FaultReport
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** Codes défaut, lus ou effacés entre deux tours de lecture : l'adaptateur ne traite qu'une demande à la fois. */
object Diagnostic {
    enum class Ask { READ, CLEAR }
    data class State(val busy: Boolean = false, val report: FaultReport? = null, val message: String = "")

    val state = MutableStateFlow(State())
    @Volatile private var asked: Ask? = null
    val waiting: Boolean get() = asked != null

    fun ask(a: Ask) {
        if (state.value.busy) return
        state.update { State(busy = true, report = it.report.takeIf { _ -> a == Ask.CLEAR }) }
        asked = a
    }

    fun forget() { if (!state.value.busy) state.value = State() }

    /** La liaison s'arrête : une demande en cours n'aura pas de réponse. */
    fun stop() {
        asked = null
        state.update { if (it.busy) State(message = "Liaison coupée avant la fin. Relis les codes.") else it }
    }

    suspend fun run(elm: ElmClient) {
        val a = asked ?: return
        var message = ""
        if (a == Ask.CLEAR) {
            val rpm = elm.read("010C")?.takeIf { it.size >= 2 }?.let { (it[0] * 256 + it[1]) / 4 }
            if (rpm != null && rpm > 0) message = "Rien n'est effacé : coupe le moteur en laissant le contact, puis recommence."
            else {
                Live.log("Codes avant effacement : " + state.value.report?.all.orEmpty().joinToString { "${it.code} (${it.kind.label})" })
                val done = elm.clearFaults()
                Live.log(if (done) "Codes défaut effacés" else "Effacement refusé par la voiture")
                message = if (done) "Codes effacés." else "La voiture n'a pas accepté l'effacement. Moteur coupé et contact mis, réessaie."
                // Le calculateur redémarre parfois sa surveillance
                delay(1_500)
            }
        }
        val report = elm.faults()
        if (message == "Codes effacés." && report.stored.orEmpty().isNotEmpty()) message = "Effacement accepté, mais des codes sont toujours là : la panne est sans doute encore présente."
        asked = null
        state.value = State(report = report, message = message)
    }
}
