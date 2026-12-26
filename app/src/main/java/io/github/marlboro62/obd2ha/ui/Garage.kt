package io.github.marlboro62.obd2ha.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** La voiture, claire dans les deux thèmes : un appui démarre. */
@Composable
fun CarTile(name: String, start: () -> Unit) = Surface(
    start, Modifier.fillMaxWidth().semantics { role = Role.Button }, shape = CARD, color = Color.White, contentColor = Color(0xFF1A1F36), border = BorderStroke(4.dp, MaterialTheme.colorScheme.primary),
) {
    Column(Modifier.padding(horizontal = 10.dp, vertical = 16.dp).heightIn(min = 118.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)) {
        TabIcon(1, 60.dp)
        Text(name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
