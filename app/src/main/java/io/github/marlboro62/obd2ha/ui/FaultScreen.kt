package io.github.marlboro62.obd2ha.ui

import io.github.marlboro62.obd2ha.Edition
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
import io.github.marlboro62.obd2ha.core.Units
import io.github.marlboro62.obd2ha.service.Diagnostic
import io.github.marlboro62.obd2ha.service.Light
import io.github.marlboro62.obd2ha.service.Status

/** Codes défaut du moteur : lecture à l'ouverture, effacement après confirmation. */
@Composable
fun FaultScreen(status: Status, units: Units) {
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
        s.freeze?.let { f ->
            ColorCard(Kind.AIR.colors()) {
                Text("Au moment du défaut ${f.code}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                if (f.values.isEmpty()) Text("La voiture n'a gardé aucune mesure.")
                for ((p, v) in f.values) Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                    val (x, u) = units.convert(v, p.unit)
                    Text(p.name, Modifier.weight(1f).padding(end = 8.dp)); Text("${display(x)} $u".trim(), fontWeight = FontWeight.SemiBold)
                }
            }
        }
        s.report?.let { Checks(it) }
        if (s.report?.all.orEmpty().isNotEmpty() && !Edition.lite) {
            ColorCard(Kind.ENGINE.colors()) { Text("Effacer ne répare rien : si la panne est encore là, le code reviendra. Coupe le moteur et laisse le contact.", style = MaterialTheme.typography.bodyMedium) }
            Button({ confirm = true }, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = linked && !s.busy, colors = ButtonDefaults.buttonColors(MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError)) { Text("Effacer les codes") }
        }
        if (Edition.lite) Locked("Effacer les codes", "Après réparation, elle efface les codes défaut de la voiture et éteint le voyant moteur, après ta confirmation.")
        if (linked) OutlinedButton({ Diagnostic.ask(Diagnostic.Ask.READ) }, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = !s.busy) { Text("Relire") }
        s.identity?.let { i ->
            Card(Modifier.fillMaxWidth(), shape = CARD, colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Identité de la voiture", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Hint("Numéro de série"); Text(i.vin ?: "La voiture ne le donne pas.", style = MaterialTheme.typography.titleMedium)
                    Hint("Calculateurs qui répondent")
                    for (e in i.ecus) Text(listOf(e.address, e.name, if (e.codes.isEmpty()) "" else "codes ${e.codes.joinToString()}").filter { it.isNotEmpty() }.joinToString(" · "))
                    Hint("Compare le numéro à la carte grise. Il reste sur cet écran : ni enregistré, ni envoyé.")
                }
            }
        }
        if (linked && s.identity == null) OutlinedButton({ Diagnostic.ask(Diagnostic.Ask.IDENTIFY) }, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = !s.busy) { Text("Numéro de série et calculateurs") }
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

/** Contrôles que la voiture refait en roulant après un effacement. */
@Composable
private fun Checks(r: FaultReport) {
    val left = r.checks.filter { !it.done }
    val fine = r.checks.isNotEmpty() && left.isEmpty() && r.all.isEmpty() && r.lamp != true
    ColorCard((if (fine) Kind.FUEL else Kind.POWER).colors()) {
        Text("Avant le contrôle technique", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(when {
            r.checks.isEmpty() -> "La voiture ne dit pas où en sont ses contrôles antipollution."
            left.isEmpty() -> "Contrôles antipollution terminés."
            else -> "Contrôles pas encore refaits : ${left.joinToString { it.name.replaceFirstChar(Char::lowercase) }}. Roule quelques jours, en ville et sur route."
        })
        if (r.all.isNotEmpty() || r.lamp == true) Text("Fais d'abord réparer ce que signalent les codes.")
        else if (fine) Text("Rien à signaler côté moteur.")
        Text("C'est une indication : seul le centre de contrôle décide.", Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall)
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
