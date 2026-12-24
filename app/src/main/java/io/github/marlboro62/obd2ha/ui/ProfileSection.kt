package io.github.marlboro62.obd2ha.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.os.CancellationSignal
import io.github.marlboro62.obd2ha.App
import io.github.marlboro62.obd2ha.core.*
import io.github.marlboro62.obd2ha.data.ConfigStore
import kotlinx.coroutines.*
import java.io.IOException
import java.util.Locale
import kotlin.coroutines.resume

/** Nombre facultatif : enregistré dès qu'il est valable, l'ancienne valeur reste sinon. */
@Composable
private fun NumberField(label: String, value: Double?, unit: String, range: ClosedFloatingPointRange<Double>, hint: String = "", empty: Double? = null, /** Comme sur les fiches des constructeurs : 2.0 */ point: Boolean = false, change: (Double?) -> Unit) {
    fun shown(v: Double?) = v?.let { String.format(Locale.US, "%.3f", it).trimEnd('0').let { s -> if (point && s.endsWith('.')) s + "0" else s.trimEnd('.') }.let { s -> if (point) s else s.replace('.', ',') } }.orEmpty()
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
fun ProfileSection(store: ConfigStore, v: Vehicle) {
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

/** Un ou deux carburants, leur prix, et le mélange qui est dans le réservoir. */
@Composable
private fun FuelOptions(p: Profile, change: ((Profile) -> Profile) -> Unit) {
    var stations by rememberSaveable { mutableStateOf(false) }
    if (stations) StationsDialog(p, { stations = false }) { s ->
        stations = false
        change { it.copy(pricePerL = s.prices[it.fuel]?.euros ?: it.pricePerL, price2 = s.prices[it.fuel2]?.euros ?: it.price2, station = s.name.ifEmpty { s.address }) }
    }
    // Un prix ne vaut que pour son carburant
    Choice("Carburant", p.fuel.label, Fuel.entries.map { it.label }) { i -> if (Fuel.entries[i] != p.fuel) change { it.copy(fuel = Fuel.entries[i], pricePerL = null, station = "") } }
    if (p.fuel != Fuel.UNKNOWN) {
        val others = listOf(Fuel.UNKNOWN) + (Fuel.entries - p.fuel - Fuel.UNKNOWN)
        fun label(f: Fuel) = if (f == Fuel.UNKNOWN) "Aucun" else f.label
        Choice("Deuxième carburant", label(p.fuel2), others.map(::label)) { i -> if (others[i] != p.fuel2) change { it.copy(fuel2 = others[i], price2 = null, share2 = 0.0) } }
        NumberField("Prix ${p.fuel.label}", p.pricePerL, "€/L", 0.0..20.0) { n -> change { it.copy(pricePerL = n, station = "") } }
        if (p.fuel2 != Fuel.UNKNOWN) {
            NumberField("Prix ${p.fuel2.label}", p.price2, "€/L", 0.0..20.0) { n -> change { it.copy(price2 = n, station = "") } }
            var share by remember(p.share2) { mutableFloatStateOf(p.share2.toFloat()) }
            Text("Dans le réservoir : ${100 - share.toInt()} % ${p.fuel.label}, ${share.toInt()} % ${p.fuel2.label}")
            Slider(share, { share = it }, valueRange = 0f..100f, onValueChangeFinished = { change { it.copy(share2 = share.toInt().toDouble()) } })
        }
        if (p.station.isNotEmpty()) Hint("Prix relevés : ${p.station}")
        OutlinedButton({ stations = true }) { Text("Prix des stations proches") }
    }
}

/** Met à jour le niveau et le mélange après un plein. */
@Composable
private fun Refuel(p: Profile, change: ((Profile) -> Profile) -> Unit) {
    var litres by rememberSaveable { mutableStateOf("") }
    var second by rememberSaveable { mutableStateOf(false) }
    val n = litres.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it in 0.1..300.0 }
    Section("J'ai fait le plein")
    if (p.tankL == null || p.level == null) Hint("Indique d'abord la capacité du réservoir et le niveau avant le plein.")
    else {
        if (p.fuel2 != Fuel.UNKNOWN) Choice("Carburant ajouté", if (second) p.fuel2.label else p.fuel.label, listOf(p.fuel.label, p.fuel2.label)) { second = it == 1 }
        OutlinedTextField(litres, { litres = it }, Modifier.fillMaxWidth(), label = { Text("Litres ajoutés") }, singleLine = true, isError = litres.isNotBlank() && n == null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
        OutlinedButton({ change { it.refuel(n!!, second && it.fuel2 != Fuel.UNKNOWN) ?: it }; litres = "" }, enabled = n != null) { Text("Ajouter ce plein") }
    }
}

@Composable
private fun StationsDialog(p: Profile, dismiss: () -> Unit, choose: (Station) -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as App
    var list by remember { mutableStateOf<List<Station>>(emptyList()) }
    var message by remember { mutableStateOf("Recherche de ta position…") }
    var allowed by remember { mutableStateOf(context.granted(Manifest.permission.ACCESS_FINE_LOCATION) || context.granted(Manifest.permission.ACCESS_COARSE_LOCATION)) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r -> allowed = r.values.any { it } }
    LaunchedEffect(allowed) {
        if (!allowed) message = "Autorise la position pour trouver les stations autour de toi."
        else {
            message = "Recherche de ta position…"
            val here = whereAmI(context)
            if (here == null) message = "Position introuvable. Active la localisation du téléphone et réessaie."
            else try {
                message = "Lecture des prix…"
                val found = withContext(Dispatchers.IO) { app.stations.near(here.latitude, here.longitude, p.fuels) }
                message = if (found.isEmpty()) "Aucune station à moins de 20 km avec ces carburants. Le service ne couvre que la France." else ""
                list = found
                list = withContext(Dispatchers.IO) { found.map { s -> async { s.copy(name = app.stations.name(s.id).orEmpty()) } }.awaitAll() }
            } catch (e: IOException) { message = "Service des prix injoignable (${e.message}). Réessaie plus tard." }
        }
    }
    AlertDialog(dismiss, { TextButton(dismiss) { Text("Fermer") } }, title = { Text("Stations proches") }, text = {
        LazyColumn {
            item {
                if (message.isNotEmpty()) Text(message)
                if (!allowed) Button({ ask.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) }) { Text("Autoriser") }
                if (list.isNotEmpty()) Hint("Touche une station pour reprendre ses prix. Source : prix-carburants.gouv.fr")
            }
            items(list, key = { it.id }) { s ->
                Column(Modifier.fillMaxWidth().clickable { choose(s) }.padding(vertical = 10.dp)) {
                    Text(s.name.ifEmpty { s.address }, style = MaterialTheme.typography.titleSmall)
                    Hint((if (s.name.isEmpty()) "" else s.address + " · ") + String.format(Locale.FRANCE, "%.1f km", s.km))
                    s.prices.forEach { (f, x) -> Text("${f.label} : ${String.format(Locale.FRANCE, "%.3f €", x.euros)}" + (if (x.day.length == 10) " (le ${x.day.substring(8)}/${x.day.substring(5, 7)})" else "")) }
                }
                HorizontalDivider()
            }
        }
    })
}

/** Dernière position récente du téléphone, sinon une nouvelle, en 20 s au plus. */
@SuppressLint("MissingPermission")
private suspend fun whereAmI(context: Context): Location? {
    val m = context.getSystemService(LocationManager::class.java)
    val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).filter { runCatching { m.isProviderEnabled(it) }.getOrDefault(false) }
    fun last() = providers.mapNotNull { runCatching { m.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }
    last()?.let { if (System.currentTimeMillis() - it.time < 5 * 60_000) return it }
    val fresh = withTimeoutOrNull(20_000) {
        suspendCancellableCoroutine<Location?> { next ->
            val signal = CancellationSignal()
            next.invokeOnCancellation { signal.cancel() }
            val provider = providers.lastOrNull()
            if (provider == null) next.resume(null)
            else try {
                LocationManagerCompat.getCurrentLocation(m, provider, signal, ContextCompat.getMainExecutor(context)) { if (next.isActive) next.resume(it) }
            } catch (e: SecurityException) { if (next.isActive) next.resume(null) }
        }
    }
    return fresh
}

@Composable
private fun MainOptions(p: Profile, change: ((Profile) -> Profile) -> Unit) {
    Choice("Type", p.type.ifEmpty { "Non indiqué" }, listOf("Non indiqué") + Profile.TYPES) { i -> change { it.copy(type = if (i == 0) "" else Profile.TYPES[i - 1]) } }
    FuelOptions(p, change)
    if (p.fuel == Fuel.DIESEL) Hint("Sur un diesel, la consommation n'est calculée que si le calculateur donne le débit de carburant ou la richesse mesurée.")
    NumberField("Cylindrée", p.engineL, "L", 0.1..10.0, "Par exemple 2.0", point = true) { n -> change { it.copy(engineL = n) } }
    NumberField("Poids total", p.weightKg, "kg", 100.0..10_000.0, "Avec conducteur et carburant, pour la puissance et le couple") { n -> change { it.copy(weightKg = n) } }
    NumberField("Capacité du réservoir", p.tankL, "L", 2.0..300.0) { n -> change { it.copy(tankL = n) } }
    var level by remember(p.level) { mutableFloatStateOf((p.level ?: 0.0).toFloat()) }
    Text("Niveau de carburant : ${if (p.level == null && level == 0f) "non indiqué" else "${level.toInt()} %"}")
    Slider(level, { level = it }, valueRange = 0f..100f, onValueChangeFinished = { change { it.copy(level = level.toInt().toDouble()) } })
    Hint("Mis à jour par la voiture si elle le donne, sinon décompté avec la consommation. À corriger après un plein.")
    Refuel(p, change)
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
