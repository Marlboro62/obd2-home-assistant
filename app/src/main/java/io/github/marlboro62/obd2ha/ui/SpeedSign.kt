package io.github.marlboro62.obd2ha.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.marlboro62.obd2ha.core.Road
import io.github.marlboro62.obd2ha.core.Speeding

/** Panneau de limitation : les mêmes couleurs que sur la route, en thème clair comme sombre. */
@Composable
fun SpeedSign(limit: Int, size: Dp) = Box(
    Modifier.size(size).background(Color.White, CircleShape).border(size * 0.13f, Color(0xFFD50000), CircleShape).clearAndSetSemantics { contentDescription = "Limitation $limit" },
    contentAlignment = Alignment.Center,
) {
    val font = with(LocalDensity.current) { (size * if (limit > 99) 0.33f else 0.44f).toSp() }
    Text("$limit", color = Color.Black, fontSize = font, lineHeight = font, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
}

/** Reste en haut de tous les onglets pendant l'excès, sans rien à toucher en conduisant. */
@Composable
fun SpeedingBanner(s: Speeding) = Surface(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }, color = Color(0xFFB00020), contentColor = Color.White) {
    Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        SpeedSign(s.limit, 96.dp)
        Column(Modifier.weight(1f)) {
            Text("Excès de vitesse", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text("${s.speed} km/h", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
            if (s.penalty.isNotEmpty()) Text(s.penalty, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
fun RoadCard(road: Road) = Card(Modifier.fillMaxWidth(), shape = CARD) {
    Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        SpeedSign(road.limit, 56.dp)
        Column(Modifier.weight(1f)) {
            Text(if (road.estimated) "Limitation probable" else "Limitation de vitesse", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            if (road.name.isNotEmpty()) Text(road.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

const val LIMITS_PRIVACY = "En roulant, les derniers points GPS partent au service public d'OpenStreetMap (association FOSSGIS, Allemagne), et parfois à l'IGN. Ni ton nom ni ta voiture ne sont envoyés."

/** Demandé une fois : jusque-là, la position n'allait qu'à Home Assistant. */
@Composable
fun AskLimits(answer: (Boolean) -> Unit) = Card(Modifier.fillMaxWidth(), shape = CARD) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Afficher les limitations de vitesse ?", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text("L'appli montre le panneau de la route et te prévient en cas d'excès.")
        Hint(LIMITS_PRIVACY)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ answer(true) }) { Text("Activer") }
            TextButton({ answer(false) }) { Text("Non merci") }
        }
    }
}
