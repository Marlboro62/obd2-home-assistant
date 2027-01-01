package io.github.marlboro62.obd2ha.ui

import android.Manifest
import android.content.Context
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.marlboro62.obd2ha.core.Vehicle
import io.github.marlboro62.obd2ha.core.obdName

/** Position lue même si le trajet a démarré sans ouvrir l'appli : jamais dans la Lite depuis Android 10, elle ne demande pas cette autorisation. Avant Android 10, l'autorisation simple suffit. */
fun Context.alwaysLocated() = granted(Manifest.permission.ACCESS_FINE_LOCATION) && (Build.VERSION.SDK_INT < 29 || granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION))

/** Autoradio ou kit mains libres qui démarre la lecture. */
@Composable
fun RadioStart(v: Vehicle, gps: Boolean, save: (Vehicle) -> Unit) {
    val context = LocalContext.current
    var choosing by rememberSaveable { mutableStateOf(false) }
    if (choosing) RadioDialog(v, { choosing = false }) { choosing = false; save(it) }
    Section("Démarrage automatique")
    if (v.radio.isEmpty()) {
        Hint("La lecture démarre quand le téléphone se connecte à l'autoradio ou au kit mains libres, sans déverrouiller ni ouvrir l'appli.")
        OutlinedButton({ choosing = true }) { Text("Choisir le Bluetooth de la voiture") }
        return
    }
    Text(listOf(v.radioName, v.radio).filter { it.isNotBlank() }.distinct().joinToString(" · "))
    SwitchLine("Démarrer à sa connexion", "La lecture s'arrête après sa coupure, si la voiture ne répond plus.", v.radioAuto) { save(v.copy(radioAuto = it)) }
    if (gps) Hint("La position est envoyée une fois l'appli ouverte.")
    if (Build.MANUFACTURER.equals("xiaomi", ignoreCase = true)) Hint("Sur Xiaomi, Redmi et POCO : dans les réglages Android de l'appli, active « Démarrage automatique » et choisis « Aucune restriction » pour la batterie.")
    OutlinedButton({ choosing = true }) { Text("Changer de Bluetooth") }
    TextButton({ save(v.copy(radio = "", radioName = "")) }) { Text("Retirer ce Bluetooth") }
}

@Composable
private fun RadioDialog(v: Vehicle, dismiss: () -> Unit, choose: (Vehicle) -> Unit) {
    val context = LocalContext.current
    val needed = bluetoothPermissions()
    var allowed by remember { mutableStateOf(needed.all(context::granted)) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { allowed = needed.all(context::granted) }
    // L'adaptateur OBD2 ne se connecte que si l'appli tourne déjà : il ne peut pas la démarrer
    val known = remember(allowed) { if (allowed) paired(context).filter { it.address != v.address && !obdName(it.name) } else emptyList() }
    AlertDialog(dismiss, { TextButton(dismiss) { Text("Fermer") } }, title = { Text("Bluetooth de la voiture") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (!allowed) { Hint("Android doit autoriser l'accès au Bluetooth."); Button({ ask.launch(needed.toTypedArray()) }) { Text("Autoriser") } }
            else {
                Hint("Choisis l'autoradio ou le kit mains libres de cette voiture, pas ta montre ni tes écouteurs.")
                if (known.isEmpty()) Hint("Aucun appareil. Associe d'abord l'autoradio dans les réglages Bluetooth d'Android.")
                known.forEach { f -> DeviceRow(f) { choose(v.copy(radio = f.address, radioName = f.name)) } }
            }
        }
    })
}
