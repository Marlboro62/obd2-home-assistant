package io.github.marlboro62.obd2ha.ui

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.marlboro62.obd2ha.App
import io.github.marlboro62.obd2ha.service.Alert
import io.github.marlboro62.obd2ha.service.Stage
import kotlinx.coroutines.delay

/** Écran d'alerte, visible téléphone verrouillé. */
class EmergencyActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        else @Suppress("DEPRECATION") window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val app = application as App
        setContent {
            val alert by app.emergency.state.collectAsStateWithLifecycle()
            val config by app.store.config.collectAsStateWithLifecycle()
            val ready by app.alertReady.collectAsStateWithLifecycle()
            val a = alert
            if (a == null) LaunchedEffect(Unit) { finishAndRemoveTask() }
            else MaterialTheme(darkColorScheme()) {
                // Un appui involontaire sur « Retour » ne fait pas disparaître l'alerte
                BackHandler { app.emergency.close() }
                EmergencyScreen(a, io.github.marlboro62.obd2ha.core.HaSender.problem(config.url) == null && ready != false, config.sosName, config.sosNumber, { app.emergency.quiet(); unlocked { dial("112") } }, {
                    app.emergency.quiet()
                    if (!a.crash.test && granted(Manifest.permission.CALL_PHONE)) open(Intent.ACTION_CALL, config.sosNumber) || dial(config.sosNumber) else unlocked { dial(config.sosNumber) }
                }, app.emergency::fine, app.emergency::close)
            }
        }
    }

    /** Le clavier d'appel est une autre appli : Android demande d'abord de déverrouiller, et propose là aussi l'appel d'urgence. */
    private fun unlocked(then: () -> Unit) {
        val guard = getSystemService(KeyguardManager::class.java)
        if (Build.VERSION.SDK_INT < 26 || !guard.isKeyguardLocked) return then()
        guard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() { override fun onDismissSucceeded() = then() })
    }

    private fun dial(number: String): Boolean = open(Intent.ACTION_DIAL, number)
    private fun open(action: String, number: String) = runCatching { startActivity(Intent(action, Uri.fromParts("tel", number, null))) }.isSuccess
}

private val RED = Color(0xFFD50000)
private val GREEN = Color(0xFF1B7F3B)

@Composable
fun EmergencyScreen(a: Alert, relayed: Boolean, contact: String, number: String, sos: () -> Unit, call: () -> Unit, fine: () -> Unit, close: () -> Unit) = Surface(Modifier.fillMaxSize(), color = Color(0xFF160606), contentColor = Color.White) {
    val left by produceState(30L, a.until) { while (true) { value = ((a.until - System.currentTimeMillis() + 999) / 1000).coerceAtLeast(0); delay(200) } }
    var told by remember(a.crash.id) { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
        if (a.crash.test) Surface(color = Color(0xFFFFC107), contentColor = Color.Black, shape = RoundedCornerShape(12.dp)) { Text("ESSAI, aucun accident", Modifier.padding(horizontal = 16.dp, vertical = 6.dp), fontWeight = FontWeight.Bold) }
        Text(if (a.stage == Stage.FINE) "Tout va bien" else "Accident détecté ?", fontSize = 30.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        when (a.stage) {
            Stage.COUNT -> {
                Text("$left", fontSize = 84.sp, fontWeight = FontWeight.Bold)
                Text(if (relayed) "Sans réponse, tes proches seront prévenus par Home Assistant dans $left s." else "Home Assistant n'a personne à prévenir : appelle toi-même.", textAlign = TextAlign.Center, fontSize = 18.sp)
            }
            else -> Text(a.note, textAlign = TextAlign.Center, fontSize = 20.sp)
        }
        if (a.stage != Stage.FINE) {
            Button({ if (a.crash.test) told = true else sos() }, Modifier.fillMaxWidth().heightIn(min = 130.dp), shape = RoundedCornerShape(28.dp), colors = ButtonDefaults.buttonColors(RED, Color.White)) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) { Text("SOS", fontSize = 48.sp, fontWeight = FontWeight.Black); Text("Appeler le 112", fontSize = 18.sp) }
            }
            if (told) Text("Dans un vrai cas, ce bouton ouvre le téléphone avec le 112 : il reste à appuyer sur la touche verte.", textAlign = TextAlign.Center)
            if (number.isNotBlank()) Button(call, Modifier.fillMaxWidth().heightIn(min = 76.dp), shape = RoundedCornerShape(24.dp), colors = ButtonDefaults.buttonColors(Color(0xFF1565C0), Color.White)) { Text("Appeler ${contact.ifBlank { number }}", fontSize = 22.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center) }
            else Text("Aucun contact choisi : Réglages > Accident et SOS.", textAlign = TextAlign.Center)
            Button(fine, Modifier.fillMaxWidth().heightIn(min = 76.dp), shape = RoundedCornerShape(24.dp), colors = ButtonDefaults.buttonColors(GREEN, Color.White)) { Text("Je vais bien", fontSize = 24.sp, fontWeight = FontWeight.Bold) }
        }
        if (a.stage == Stage.FINE || a.crash.test && a.stage != Stage.COUNT) OutlinedButton(close, Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text("Fermer", color = Color.White) }
    }
}

/** Le téléphone peut refuser l'affichage plein écran depuis Android 14. */
fun fullScreenAllowed(c: Context) = Build.VERSION.SDK_INT < 34 || c.getSystemService(android.app.NotificationManager::class.java).canUseFullScreenIntent()
