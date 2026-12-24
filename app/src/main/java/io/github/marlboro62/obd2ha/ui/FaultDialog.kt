package io.github.marlboro62.obd2ha.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.marlboro62.obd2ha.core.FaultReport
import io.github.marlboro62.obd2ha.service.Diagnostic
import io.github.marlboro62.obd2ha.service.Light
import io.github.marlboro62.obd2ha.service.Status

/** Codes défaut du moteur : lecture à l'ouverture, effacement après confirmation. */
@Composable
fun FaultDialog(status: Status, dismiss: () -> Unit) {
    val s by Diagnostic.state.collectAsStateWithLifecycle()
    var confirm by rememberSaveable { mutableStateOf(false) }
    val linked = status.running && status.car.light == Light.OK
    LaunchedEffect(Unit) { if (linked && s.report == null) Diagnostic.ask(Diagnostic.Ask.READ) }
    if (confirm) Confirm(
        "Effacer les codes défaut ?",
        "Moteur coupé, contact mis. Note les codes avant : l'effacement est définitif et supprime aussi les informations enregistrées au moment de la panne. " +
            "Il ne répare rien : si la panne est encore là, le code reviendra. La voiture devra ensuite rouler pour refaire ses contrôles antipollution, à éviter juste avant un contrôle technique.",
        "Effacer", { confirm = false },
    ) { Diagnostic.ask(Diagnostic.Ask.CLEAR) }
    AlertDialog(dismiss, { TextButton(dismiss) { Text("Fermer") } }, title = { Text("Codes défaut") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (status.vehicle.isNotEmpty()) Hint("${status.vehicle}, calculateur moteur")
            if (s.message.isNotEmpty()) Text(s.message)
            if (s.busy) { LinearProgressIndicator(Modifier.fillMaxWidth()); Hint("Échange avec la voiture…") }
            s.report?.let { Report(it) }
            if (!linked) Hint("La voiture n'est pas lue : mets le contact et attends « Lecture en cours ».")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ Diagnostic.ask(Diagnostic.Ask.READ) }, enabled = linked && !s.busy) { Text("Relire") }
                if (s.report?.all.orEmpty().isNotEmpty()) Button({ confirm = true }, enabled = linked && !s.busy) { Text("Effacer les codes") }
            }
        }
    })
}

@Composable
private fun Report(r: FaultReport) {
    if (r.lamp != null) Text(if (r.lamp) "Voyant moteur : allumé" else "Voyant moteur : éteint", color = if (r.lamp) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
    if (r.stored == null && r.announced == null) Text("La voiture n'a pas donné ses codes.")
    else if (!r.complete) Text("Lecture incomplète : la voiture annonce ${r.announced} code(s). Relis-les.")
    else if (r.all.isEmpty()) Text("Aucun code défaut.")
    for (f in r.all) Column {
        Text("${f.code} · ${f.kind.label}", style = MaterialTheme.typography.titleSmall)
        Hint(f.text)
    }
}
