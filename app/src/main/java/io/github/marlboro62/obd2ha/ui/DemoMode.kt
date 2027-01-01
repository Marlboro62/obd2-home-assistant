package io.github.marlboro62.obd2ha.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.marlboro62.obd2ha.App
import io.github.marlboro62.obd2ha.data.Config
import io.github.marlboro62.obd2ha.service.ObdService

/** Toujours visible pendant la démo : des valeurs inventées ne doivent pas passer pour celles d'une voiture. */
@Composable
fun DemoCard() {
    val context = LocalContext.current
    Surface(Modifier.fillMaxWidth(), shape = CARD, color = MaterialTheme.colorScheme.tertiaryContainer) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Mode démo : tout est inventé", Modifier.weight(1f))
            TextButton({ ObdService.leave(context); (context.applicationContext as App).demo(false) }) { Text("Quitter la démo") }
        }
    }
}

@Composable
fun DemoPage(config: Config, running: Boolean) {
    val app = LocalContext.current.applicationContext as App
    val dirty by app.draft.dirty.collectAsStateWithLifecycle()
    Hint("Une voiture inventée roule autour d'un lac. Pratique pour découvrir l'appli, la montrer ou faire des captures d'écran sans rien dévoiler.")
    Hint("Ta voiture est mise de côté et revient telle quelle. Ta vraie position et ton prénom ne sont pas envoyés, et l'adaptateur n'est pas cherché.")
    Hint("Si Home Assistant est relié, « ${Config.DEMO_NAME} » y apparaît, puis en est retirée à la fin.")
    if (config.demo) DemoCard()
    else {
        if (running) Hint("Arrête d'abord la lecture en cours.") else if (dirty) Hint("Enregistre ou annule d'abord tes modifications.")
        Button({ app.demo(true) }, Modifier.fillMaxWidth(), enabled = !running && !dirty) { Text("Activer le mode démo") }
    }
}
