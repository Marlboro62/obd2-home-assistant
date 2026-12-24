package io.github.marlboro62.obd2ha.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.marlboro62.obd2ha.core.Fault
import io.github.marlboro62.obd2ha.core.FaultReport
import io.github.marlboro62.obd2ha.core.Kind
import io.github.marlboro62.obd2ha.service.Diagnostic
import io.github.marlboro62.obd2ha.service.Light
import io.github.marlboro62.obd2ha.service.Status

/** Codes défaut du moteur : lecture à l'ouverture, effacement après confirmation. */
@Composable
fun FaultScreen(status: Status) {
    val s by Diagnostic.state.collectAsStateWithLifecycle()
    var confirm by rememberSaveable { mutableStateOf(false) }
    val linked = status.running && status.car.light == Light.OK
    LaunchedEffect(linked) { if (linked) Diagnostic.ask(Diagnostic.Ask.READ) else Diagnostic.forget() }
    if (confirm) Confirm(
        "Effacer les codes défaut ?",
        "Moteur coupé, contact mis. Note les codes avant : l'effacement est définitif et supprime aussi les informations enregistrées au moment de la panne. " +
            "Il ne répare rien : si la panne est encore là, le code reviendra. La voiture devra ensuite rouler pour refaire ses contrôles antipollution, à éviter juste avant un contrôle technique.",
        "Effacer", { confirm = false },
    ) { Diagnostic.ask(Diagnostic.Ask.CLEAR) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!linked) ColorCard(Kind.POWER.colors()) { Text("La voiture n'est pas lue. Dans Direct, appuie sur Démarrer, mets le contact et attends « Connectée ».") }
        if (s.busy) { LinearProgressIndicator(Modifier.fillMaxWidth()); Hint("Échange avec la voiture…") }
        s.report?.let { Summary(it) }
        if (s.message.isNotEmpty()) ColorCard(Kind.ENGINE.colors()) { Text(s.message) }
        for (f in s.report?.all.orEmpty()) FaultCard(f)
        if (s.report?.all.orEmpty().isNotEmpty()) {
            ColorCard(Kind.ENGINE.colors()) { Text("Effacer ne répare rien : si la panne est encore là, le code reviendra. Coupe le moteur et laisse le contact.", style = MaterialTheme.typography.bodyMedium) }
            Button({ confirm = true }, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = linked && !s.busy, colors = ButtonDefaults.buttonColors(MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError)) { Text("Effacer les codes") }
        }
        if (linked) OutlinedButton({ Diagnostic.ask(Diagnostic.Ask.READ) }, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = !s.busy) { Text("Relire") }
    }
}

@Composable
private fun Summary(r: FaultReport) {
    val n = r.all.size
    val title = when (r.lamp) { true -> "Voyant moteur allumé"; false -> "Voyant moteur éteint"; null -> "Calculateur moteur" }
    val detail = when {
        r.stored == null && r.announced == null -> "La voiture n'a pas donné ses codes."
        !r.complete -> "Lecture incomplète : la voiture annonce ${r.announced} code(s). Relis-les."
        n == 0 -> "Aucun code défaut."
        else -> if (n == 1) "1 code trouvé" else "$n codes trouvés"
    }
    val kind = if (r.lamp == true) Kind.TEMP else if (n > 0 || !r.complete) Kind.POWER else Kind.FUEL
    ColorCard(kind.colors()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            TabIcon(4, 44.dp)
            Column { Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold); Text(detail) }
        }
    }
}

@Composable
private fun FaultCard(f: Fault) = Card(shape = CARD, colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer), modifier = Modifier.fillMaxWidth()) {
    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        val (back, front) = (if (f.kind == Fault.Kind.PENDING) Kind.POWER else Kind.TEMP).colors()
        Surface(color = back, contentColor = front, shape = MaterialTheme.shapes.medium) { Text(f.code, Modifier.padding(horizontal = 10.dp, vertical = 12.dp), fontWeight = FontWeight.Bold) }
        Column { Text(f.text, style = MaterialTheme.typography.titleSmall); Hint(f.kind.label) }
    }
}
