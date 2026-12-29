package io.github.marlboro62.obd2ha.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.marlboro62.obd2ha.App
import io.github.marlboro62.obd2ha.Edition
import io.github.marlboro62.obd2ha.core.*
import io.github.marlboro62.obd2ha.data.Config
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

/** Carnet d'une voiture. Tout s'y enregistre dès l'appui, puis part vers Home Assistant pour les autres téléphones. */
@Composable
fun BookPage(config: Config, driver: () -> Unit) {
    val app = LocalContext.current.applicationContext as App
    // Les valeurs enregistrées, pas le brouillon : la lecture les complète pendant qu'on regarde
    val saved by app.store.config.collectAsStateWithLifecycle()
    val shared by app.bookShared.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { app.shareBooks() }
    var chosen by rememberSaveable { mutableStateOf(saved.selected) }
    val v = saved.vehicles.find { it.id == chosen } ?: saved.vehicles.firstOrNull()
    if (v == null) { Hint("Ajoute d'abord une voiture dans l'onglet Voitures."); return }
    if (saved.vehicles.size > 1) Choice(saved.vehicles.map { it.id to it.name.ifBlank { "Sans nom" } }, v.id) { chosen = it }
    val b = v.book
    if (shared == false) Hint("Mets à jour l'intégration OBD2HA dans Home Assistant pour réunir les carnets de tes téléphones.")

    b.last?.let { r ->
        ColorCard(Kind.ROAD.colors()) {
            Text("Dernier trajet", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(Instant.ofEpochMilli(r.id).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("dd/MM/yyyy à HH:mm")), style = MaterialTheme.typography.bodySmall)
            Text(r.title, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.titleLarge)
            Text(r.text)
        }
    }
    SwitchLine("Résumé de fin de trajet", "Une notification deux minutes après la coupure du contact, ou dès « Arrêter ».", config.rideNote) { on -> app.draft.update { it.copy(rideNote = on) } }

    Tallies(b, config.driver.isBlank(), driver)
    Battery(b)
    Cares(app, v, b)
}

@Composable
private fun Tallies(b: Book, nameless: Boolean, driver: () -> Unit) {
    Section("Bilan par conducteur")
    val now = YearMonth.now().toString()
    val all = b.all
    val months = (all.keys + now).sorted()
    var month by rememberSaveable { mutableStateOf(now) }
    val i = months.indexOf(month).takeIf { it >= 0 } ?: months.lastIndex
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton({ month = months[i - 1] }, enabled = i > 0) { Text("Avant") }
        Text(Fr.month(months[i]).replaceFirstChar(Char::uppercase), fontWeight = FontWeight.Bold)
        TextButton({ month = months[i + 1] }, enabled = i < months.lastIndex) { Text("Après") }
    }
    val who = all[months[i]].orEmpty().entries.sortedByDescending { it.value.km }
    if (who.isEmpty()) Hint("Aucun trajet ce mois-ci. Le premier s'ajoutera deux minutes après son arrivée.")
    for ((name, t) in who) TallyCard(name.ifEmpty { "Sans prénom" }, t)
    if (who.size > 1) TallyCard("Ensemble", who.map { it.value }.reduce(Tally::plus))
    if (nameless) { Hint("Ce téléphone n'a pas de prénom : ses trajets sont comptés « Sans prénom »."); TextButton(driver) { Text("Indiquer qui conduit") } }
    if (!Edition.COSTS) Locked("Consommation et coût", "Les litres, la moyenne aux 100 km et le coût en euros s'ajoutent au bilan de chaque conducteur et au résumé de fin de trajet.")
}

@Composable
private fun TallyCard(name: String, t: Tally) = Card(Modifier.fillMaxWidth(), shape = CARD, colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer)) {
    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Hint("${t.rides} trajet${if (t.rides > 1) "s" else ""}, ${Fr.duration(t.minutes)}")
            if (Edition.COSTS && t.litres > 0) Hint("${Fr.number(t.litres, 1)} L" + (t.average?.let { ", ${Fr.number(it, 1)} L/100 km" } ?: ""))
        }
        Column(horizontalAlignment = Alignment.End) {
            Text("${Fr.number(t.km)} km", style = MaterialTheme.typography.titleLarge)
            if (Edition.COSTS && t.cost > 0) Text("${Fr.number(t.cost, 2)} €")
        }
    }
}

@Composable
private fun Battery(b: Book) {
    Section("Batterie")
    val health = b.health
    ColorCard((when (health) { Health.GOOD -> Kind.FUEL; Health.WEAK -> Kind.TEMP; else -> Kind.POWER }).colors()) {
        Text(health.label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(b.batteryText)
        val s = b.starts
        fun shown(value: Double?) = value?.let { "${Fr.number(it, 2)} V" } ?: "—"
        if (s.isNotEmpty()) {
            Text("Au repos : ${shown(s.lastOrNull { it.rest != null }?.rest)}", Modifier.padding(top = 6.dp))
            Text("Au lancement : ${shown(s.lastOrNull { it.crank != null }?.crank)}")
            Text("Moteur tournant : ${shown(s.lastOrNull { it.charge != null }?.charge)}")
        }
        val rests = s.mapNotNull { it.rest }
        if (rests.size >= 3) { Spark(rests, LocalContentColor.current, Modifier.fillMaxWidth().height(48.dp).padding(top = 6.dp)); Text("Au repos, sur les ${rests.size} derniers démarrages", style = MaterialTheme.typography.bodySmall) }
    }
    Hint("Pour la mesurer : contact mis, moteur arrêté depuis une heure, lance la lecture quelques secondes avant de démarrer. L'adaptateur peut se tromper de 0,2 V : c'est une indication.")
}

@Composable
private fun Cares(app: App, v: Vehicle, b: Book) {
    Section("Entretien")
    val today = LocalDate.now()
    var editing by remember { mutableStateOf<Care?>(null) }
    var meter by rememberSaveable { mutableStateOf(false) }
    var done by remember { mutableStateOf<Care?>(null) }
    val odo = b.odometer
    if (meter) MeterForm(odo, { meter = false }) { km -> meter = false; app.book(v.id) { it.odo(km, System.currentTimeMillis()) } }
    else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(if (odo == null) "Kilométrage non indiqué" else "Compteur : ${Fr.number(odo)} km", Modifier.weight(1f))
        TextButton({ meter = true }) { Text(if (odo == null) "Indiquer" else "Corriger") }
    }
    val form: @Composable (Care) -> Unit = { c ->
        CareForm(c, { editing = null }, { n -> editing = null; app.book(v.id) { it.care(n).copy(told = it.told - n.id) } }) { editing = null; app.book(v.id) { it.care(c.copy(gone = true, at = System.currentTimeMillis())) } }
    }
    for (d in b.dues(today)) if (editing?.id == d.care.id) form(d.care) else Card(Modifier.fillMaxWidth().clickable { editing = d.care }, shape = CARD, colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer)) {
        Row(Modifier.padding(start = 16.dp, top = 10.dp, bottom = 10.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(d.care.name, style = MaterialTheme.typography.titleMedium)
                Text(d.text, color = if (d.late) MaterialTheme.colorScheme.error else if (d.soon) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton({ done = d.care }) { Text("C'est fait") }
        }
    }
    if (b.cares.none { !it.gone }) Hint("Vidange, pneus, freins, contrôle technique : ajoute ce que tu veux suivre. L'appli te prévient 1 000 km ou 30 jours avant.")
    if (editing?.id == "") form(Care("", "")) else Button({ editing = Care("", "") }, Modifier.fillMaxWidth()) { Text("Ajouter un entretien") }

    done?.let { c -> Confirm("${c.name} : fait aujourd'hui ?", if (odo != null) "Le prochain sera compté à partir de ${Fr.number(odo)} km et de ce jour." else "Le prochain sera compté à partir de ce jour.", "Oui, c'est fait", { done = null }) {
        app.book(v.id) { it.care(c.copy(lastKm = odo ?: c.lastKm, lastDay = today.toString(), at = System.currentTimeMillis())).copy(told = it.told - c.id) }
    } }
}

private val DIGITS = KeyboardOptions(keyboardType = KeyboardType.Number)
private fun digits(s: String) = s.filter(Char::isDigit).take(7)

@Composable
private fun Form(title: String, content: @Composable ColumnScope.() -> Unit) = Card(Modifier.fillMaxWidth(), shape = CARD, colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer)) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold); content() }
}

@Composable
private fun Field(value: String, label: String, wrong: Boolean = false, words: Boolean = false, change: (String) -> Unit) =
    OutlinedTextField(value, change, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true, isError = wrong, keyboardOptions = if (words) KeyboardOptions.Default else DIGITS)

@Composable
private fun MeterForm(odo: Double?, dismiss: () -> Unit, save: (Double) -> Unit) = Form("Kilométrage au compteur") {
    var text by rememberSaveable { mutableStateOf(odo?.let { "${Math.round(it)}" }.orEmpty()) }
    Field(text, "Kilomètres") { text = digits(it) }
    Hint("L'appli y ajoute ensuite les trajets. Si la voiture donne elle-même son kilométrage, il est repris à chaque trajet.")
    Row { Button({ save(text.toDouble()) }, enabled = (text.toDoubleOrNull() ?: 0.0) >= 1) { Text("Valider") }; TextButton(dismiss) { Text("Fermer") } }
}

@Composable
private fun CareForm(c: Care, dismiss: () -> Unit, save: (Care) -> Unit, delete: () -> Unit) = Form(if (c.id.isEmpty()) "Nouvel entretien" else "Modifier l'entretien") {
    val new = c.id.isEmpty()
    var name by rememberSaveable { mutableStateOf(c.name) }
    var km by rememberSaveable { mutableStateOf(c.everyKm?.toString().orEmpty()) }
    var months by rememberSaveable { mutableStateOf(c.everyMonths?.toString().orEmpty()) }
    var lastKm by rememberSaveable { mutableStateOf(c.lastKm?.let { "${Math.round(it)}" }.orEmpty()) }
    var day by rememberSaveable { mutableStateOf(Fr.day(c.lastDay)) }
    val everyKm = km.toIntOrNull()?.takeIf { it in 1..999_999 }; val everyMonths = months.toIntOrNull()?.takeIf { it in 1..240 }
    val date = Fr.parseDay(day)
    val wrongDay = day.isNotBlank() && (date == null || date.isAfter(LocalDate.now()))
    val ok = name.isNotBlank() && (everyKm != null || everyMonths != null) && !wrongDay && (km.isEmpty() || everyKm != null) && (months.isEmpty() || everyMonths != null)
    if (new) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((n, k, m) in Care.IDEAS) FilterChip(name == n, { name = n; km = k?.toString().orEmpty(); months = m?.toString().orEmpty() }, { Text(n) })
    }
    Field(name, "Nom", words = true) { name = it.take(40) }
    Field(km, "Tous les … km") { km = digits(it) }
    Field(months, "Tous les … mois", months.isNotEmpty() && everyMonths == null) { months = digits(it).take(3) }
    Field(lastKm, "Fait la dernière fois à … km") { lastKm = digits(it) }
    Field(day, "Fait la dernière fois le (jj/mm/aaaa)", wrongDay, words = true) { day = it.take(10) }
    Hint("Les intervalles proposés sont courants : vérifie ceux du carnet de ta voiture.")
    Row {
        Button({ save(Care(c.id.ifEmpty { UUID.randomUUID().toString() }, name.trim(), everyKm, everyMonths, lastKm.toDoubleOrNull(), date?.toString().orEmpty(), System.currentTimeMillis())) }, enabled = ok) { Text("Valider") }
        TextButton(dismiss) { Text("Fermer") }
        if (!new) TextButton(delete) { Text("Supprimer", color = MaterialTheme.colorScheme.error) }
    }
}
