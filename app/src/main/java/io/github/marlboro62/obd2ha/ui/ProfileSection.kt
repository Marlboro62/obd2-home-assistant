package io.github.marlboro62.obd2ha.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.marlboro62.obd2ha.core.*
import io.github.marlboro62.obd2ha.data.Store
import java.util.Locale

/** Nombre facultatif : enregistré dès qu'il est valable, l'ancienne valeur reste sinon. */
@Composable
private fun NumberField(label: String, value: Double?, unit: String, range: ClosedFloatingPointRange<Double>, hint: String = "", empty: Double? = null, change: (Double?) -> Unit) {
    fun shown(v: Double?) = v?.let { String.format(Locale.US, "%.3f", it).trimEnd('0').trimEnd('.').replace('.', ',') }.orEmpty()
    var text by remember { mutableStateOf(shown(value)) }
    var known by remember { mutableStateOf(value) }
    // Changé ailleurs (compteur qui avance) : le champ suit, sans gêner la saisie en cours
    if (known != value) { known = value; text = shown(value) }
    var bad by remember { mutableStateOf(false) }
    OutlinedTextField(text, {
        text = it
        val n = it.trim().replace(',', '.').toDoubleOrNull()
        bad = it.isNotBlank() && (n == null || n !in range)
        if (!bad) { val next = n ?: empty; if (next != value) { known = next; change(next) } }
    }, Modifier.fillMaxWidth(), label = { Text(label) }, suffix = { Text(unit) }, singleLine = true, isError = bad,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        supportingText = if (bad) ({ Text("Entre ${shown(range.start)} et ${shown(range.endInclusive)}") }) else if (hint.isNotEmpty()) ({ Text(hint) }) else null)
}

@Composable
private fun Choice(label: String, current: String, options: List<String>, pick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton({ open = true }) { Text("$label : $current") }
        DropdownMenu(open, { open = false }) { options.forEachIndexed { i, o -> DropdownMenuItem({ Text(o) }, { open = false; pick(i) }) } }
    }
}

/** Options du véhicule : caractéristiques, réservoir, compteurs, puis réglages avancés. */
@Composable
fun ProfileSection(store: Store, v: Vehicle) {
    // Sur la version la plus récente : le service avance les compteurs pendant la lecture
    val edit: ((Vehicle) -> Vehicle) -> Unit = { f -> store.update { c -> c.copy(vehicles = c.vehicles.map { if (it.id == v.id) f(it) else it }) } }
    val change: ((Profile) -> Profile) -> Unit = { f -> edit { it.copy(profile = f(it.profile)) } }
    var open by rememberSaveable(v.id) { mutableStateOf(false) }
    var advanced by rememberSaveable(v.id) { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Section("Options du véhicule")
        Hint("Elles servent à calculer la consommation, le coût, l'autonomie et la puissance. Laisse vide ce que tu ne connais pas.")
        OutlinedButton({ open = !open }) { Text(if (open) "Masquer les options" else "Afficher les options") }
        if (open) key(v.id) {
            MainOptions(v.profile, change)
            TextButton({ advanced = !advanced }) { Text(if (advanced) "Masquer les réglages avancés" else "Afficher les réglages avancés") }
            if (advanced) AdvancedOptions(v, edit, change)
        }
    }
}

@Composable
private fun MainOptions(p: Profile, change: ((Profile) -> Profile) -> Unit) {
    Choice("Type", p.type.ifEmpty { "Non indiqué" }, listOf("Non indiqué") + Profile.TYPES) { i -> change { it.copy(type = if (i == 0) "" else Profile.TYPES[i - 1]) } }
    Choice("Carburant", p.fuel.label, Fuel.entries.map { it.label }) { i -> change { it.copy(fuel = Fuel.entries[i]) } }
    if (p.fuel == Fuel.DIESEL) Hint("Sur un diesel, la consommation n'est calculée que si le calculateur donne le débit de carburant ou la richesse mesurée.")
    NumberField("Cylindrée", p.engineL, "L", 0.1..10.0, "Par exemple 2,3") { n -> change { it.copy(engineL = n) } }
    NumberField("Poids total", p.weightKg, "kg", 100.0..10_000.0, "Avec conducteur et carburant, pour la puissance et le couple") { n -> change { it.copy(weightKg = n) } }
    NumberField("Capacité du réservoir", p.tankL, "L", 2.0..300.0) { n -> change { it.copy(tankL = n) } }
    var level by remember(p.level) { mutableFloatStateOf((p.level ?: 0.0).toFloat()) }
    Text("Niveau de carburant : ${if (p.level == null && level == 0f) "non indiqué" else "${level.toInt()} %"}")
    Slider(level, { level = it }, valueRange = 0f..100f, onValueChangeFinished = { change { it.copy(level = level.toInt().toDouble()) } })
    Hint("Mis à jour par la voiture si elle le donne, sinon décompté avec la consommation. À corriger après un plein.")
    NumberField("Prix du carburant", p.pricePerL, "€/L", 0.0..20.0) { n -> change { it.copy(pricePerL = n) } }
    NumberField("Régime maximal affiché", p.maxRpm, "tr/min", 1_000.0..20_000.0, "Ajoute une barre au régime dans Direct") { n -> change { it.copy(maxRpm = n) } }
    NumberField("Distance cumulée avec OBD2HA", p.totalKm, "km", 0.0..9_999_999.0, empty = 0.0) { n -> change { it.copy(totalKm = n ?: 0.0) } }
}

@Composable
private fun AdvancedOptions(v: Vehicle, edit: ((Vehicle) -> Vehicle) -> Unit, change: ((Profile) -> Profile) -> Unit) {
    val p = v.profile
    NumberField("Ajustement de la consommation", p.fuelFactor, "×", 0.5..2.0, "1 : aucun, 0,9 réduit, 1,1 augmente", 1.0) { n -> change { it.copy(fuelFactor = n ?: 1.0) } }
    NumberField("Multiplicateur de vitesse", p.speedFactor, "×", 0.5..2.0, "Si la taille des roues n'est plus celle d'origine", 1.0) { n -> change { it.copy(speedFactor = n ?: 1.0) } }
    NumberField("Efficacité volumétrique", p.volumetric, "%", 30.0..200.0, "Habituellement 85, utilisée sans débitmètre d'air", 85.0) { n -> change { it.copy(volumetric = n ?: 85.0) } }
    NumberField("Ajustement du turbo", p.boostBar, "bar", -2.0..2.0, "0 : la pression atmosphérique est déjà déduite", 0.0) { n -> change { it.copy(boostBar = n ?: 0.0) } }
    NumberField("Coefficient de traînée (Cx)", p.drag, "", 0.1..1.5, "Habituellement 0,3", 0.3) { n -> change { it.copy(drag = n ?: 0.3) } }
    SwitchLine("En-tête OBD alternatif", "À essayer si la voiture se connecte mais ne donne rien", v.altHeader) { on -> edit { it.copy(altHeader = on) } }
    var setup by remember { mutableStateOf(v.elmSetup) }
    val problem = ElmSetup.problem(setup)
    OutlinedTextField(setup, { t -> setup = t; if (ElmSetup.problem(t) == null) edit { it.copy(elmSetup = t.trim()) } }, Modifier.fillMaxWidth(),
        label = { Text("Commandes ELM327 avant connexion") }, isError = problem != null,
        supportingText = { Text(problem ?: "Laisse vide si tu n'es pas sûr. Séparées par \\, par exemple ATST64\\ATAT2") })
}
