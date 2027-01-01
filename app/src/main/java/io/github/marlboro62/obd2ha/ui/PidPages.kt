package io.github.marlboro62.obd2ha.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.marlboro62.obd2ha.App
import io.github.marlboro62.obd2ha.core.*
import io.github.marlboro62.obd2ha.service.Live

/** Les deux listes d'une voiture : ce qu'elle annonce par le protocole, et ce qui lui a été ajouté. */
enum class PidList(val title: String) { KNOWN("PID reconnus"), ADDED("PID ajoutés") }

/** Mesures de l'appli que la voiture a annoncées. */
fun Vehicle.known(): List<Pid> = StandardPids.ALL.filter { StandardPids.number(it) in heard }

/** Annoncés par la voiture mais sans mesure dans l'appli. 01 est l'état du voyant, lu avec les codes défaut ; 20, 40… annoncent la suite de la liste. */
fun Vehicle.unread(): List<Int> = (heard - StandardPids.ALL.map(StandardPids::number).toSet()).filter { it != 1 && it % 0x20 != 0 }.sorted()

@Composable
private fun ListCard(kind: Kind, title: String, hint: String, count: String, open: (() -> Unit)?) = kind.colors().let { (back, ink) ->
    Card(if (open == null) Modifier.fillMaxWidth() else Modifier.fillMaxWidth().clickable(onClick = open), shape = CARD, colors = CardDefaults.cardColors(back, ink)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) { Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold); Text(hint, style = MaterialTheme.typography.bodyMedium) }
            Text(count, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun KnownCard(v: Vehicle, open: () -> Unit) {
    val all = v.known()
    ListCard(Kind.FUEL, PidList.KNOWN.title, if (v.heard.isEmpty()) "La liste arrive à la prochaine connexion" else "Annoncés par la voiture, ${all.count { it.key !in v.disabledStandard }} lus sur ${all.size}", if (v.heard.isEmpty()) "" else "${all.size}", open)
}

/** Dernière valeur, seulement pendant que cette voiture est lue. */
@Composable
private fun value(v: Vehicle, p: Pid, live: Boolean, tick: Long): String {
    val units = (androidx.compose.ui.platform.LocalContext.current.applicationContext as App).store.config.collectAsStateWithLifecycle().value.units
    if (!live || tick == 0L) return ""
    val n = Live.readings.get(p)?.value?.takeIf { it.isFinite() } ?: return ""
    return units.convert(n, p.unit).let { (x, u) -> "${display(x, u)} $u".trim() }
}

@Composable
private fun reading(v: Vehicle, running: Boolean): Pair<Boolean, Long> {
    val status by Live.status.collectAsStateWithLifecycle()
    val live = running && status.vehicle == v.name && status.groups.isNotEmpty()
    return live to ticker(live)
}

@Composable
fun KnownPage(v: Vehicle, running: Boolean, choose: () -> Unit, save: (Vehicle) -> Unit) {
    val (live, tick) = reading(v, running)
    var more by rememberSaveable { mutableStateOf(false) }
    val all = remember(v.heard) { v.known() }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val car = v.name.ifBlank { "la voiture" }
            if (v.heard.isEmpty()) {
                ListCard(Kind.FUEL, "Pas encore de liste", "Connecte l'appli à $car une fois, contact mis : ce qu'elle annonce s'affichera ici et y restera.", "", null)
                OutlinedButton(choose) { Text("Choisir les mesures") }
            } else ListCard(Kind.FUEL, "Reconnus par $car", if (live) "Liste lue à cette connexion" else "Liste de la dernière connexion", "${all.size}", null)
            if (running) Hint("Les changements s'appliquent au prochain démarrage.")
        } }
        items(all, key = { it.key }) { p ->
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) { Text(p.name); Hint("PID ${p.request}") }
                Text(value(v, p, live, tick), Modifier.padding(end = 10.dp), fontWeight = FontWeight.Bold)
                Switch(p.key !in v.disabledStandard, { on -> save(v.copy(disabledStandard = if (on) v.disabledStandard - p.key else v.disabledStandard + p.key)) })
            }
        }
        if (v.heard.isNotEmpty()) {
            item { TextButton({ more = !more }) { Text(if (more) "Masquer les PID non proposés" else "Voir les PID non proposés par la voiture") } }
            if (more) {
                v.unread().takeIf { it.isNotEmpty() }?.let { n -> item { Hint("Annoncés aussi, mais l'appli ne sait pas les lire : " + n.joinToString { "01%02X".format(it) }) } }
                items(StandardPids.ALL.filter { StandardPids.number(it) !in v.heard }, key = { "x" + it.key }) { p -> Hint(p.name) }
            }
        }
    }
}
