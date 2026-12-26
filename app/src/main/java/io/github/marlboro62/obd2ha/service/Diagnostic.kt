package io.github.marlboro62.obd2ha.service

import io.github.marlboro62.obd2ha.core.ElmClient
import io.github.marlboro62.obd2ha.core.FaultReport
import io.github.marlboro62.obd2ha.core.FreezeFrame
import io.github.marlboro62.obd2ha.core.Identity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** Codes défaut, lus entre deux tours de lecture : l'adaptateur ne traite qu'une demande à la fois. */
object Diagnostic {
    enum class Ask { READ, IDENTIFY }
    data class State(val busy: Boolean = false, val report: FaultReport? = null, val message: String = "", val freeze: FreezeFrame? = null, val identity: Identity? = null)

    val state = MutableStateFlow(State())
    @Volatile private var asked: Ask? = null
    val waiting: Boolean get() = asked != null

    fun ask(a: Ask) {
        if (state.value.busy) return
        state.update { it.copy(busy = true, message = "", report = it.report.takeIf { _ -> a != Ask.READ }, freeze = it.freeze.takeIf { _ -> a != Ask.READ }) }
        asked = a
    }

    fun forget() { if (!state.value.busy) state.value = State() }

    /** La liaison s'arrête : une demande en cours n'aura pas de réponse. */
    fun stop() {
        asked = null
        state.update { if (it.busy) State(message = "Liaison coupée avant la fin. Relis les codes.") else it }
    }

    /** Renvoie les codes lus, ou null si la demande portait sur autre chose. */
    fun run(elm: ElmClient): FaultReport? {
        val a = asked ?: return null
        if (a == Ask.IDENTIFY) {
            val found = elm.identify()
            asked = null; state.update { it.copy(busy = false, identity = found) }
            return null
        }
        val report = elm.faults()
        val freeze = if (report.all.isEmpty()) null else elm.freeze()
        asked = null
        state.update { State(report = report, freeze = freeze, identity = it.identity) }
        return report
    }
}
