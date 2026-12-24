package io.github.marlboro62.obd2ha.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.core.view.WindowCompat
import io.github.marlboro62.obd2ha.service.Light

private val Dark = darkColorScheme(
    primary = Color(0xFF4FD1C5), onPrimary = Color(0xFF00302C), primaryContainer = Color(0xFF0F3A45), onPrimaryContainer = Color(0xFFCDEFEB),
    secondaryContainer = Color(0xFF1F3A42), onSecondaryContainer = Color(0xFFD5E8EC),
    background = Color(0xFF0E1518), surface = Color(0xFF0E1518), onSurface = Color(0xFFE3EAEC), onSurfaceVariant = Color(0xFFA9B8BD),
    surfaceContainer = Color(0xFF162025), surfaceContainerHighest = Color(0xFF1C282E), surfaceContainerHigh = Color(0xFF19242A),
)
private val Bright = lightColorScheme(
    primary = Color(0xFF00696B), primaryContainer = Color(0xFFCDEFEB), onPrimaryContainer = Color(0xFF00302C),
    secondaryContainer = Color(0xFFD5E8EC), background = Color(0xFFF6FAFB), surface = Color(0xFFF6FAFB),
    surfaceContainer = Color(0xFFEAF1F3), surfaceContainerHighest = Color(0xFFE2EBED), surfaceContainerHigh = Color(0xFFE6EEF0),
)

private val LocalDark = staticCompositionLocalOf { false }

/** Nom, couleur en clair, couleur en sombre. */
val ACCENTS = listOf(
    Triple("Turquoise", Color(0xFF00696B), Color(0xFF4FD1C5)), Triple("Bleu", Color(0xFF0B57D0), Color(0xFFA8C7FA)),
    Triple("Orange", Color(0xFF9A4600), Color(0xFFFFB68A)), Triple("Rouge", Color(0xFFB3261E), Color(0xFFFFB4AB)),
)

@Composable
fun AppTheme(theme: String, accent: Int, content: @Composable () -> Unit) {
    val dark = when (theme) { "clair" -> false; "sombre" -> true; else -> isSystemInDarkTheme() }
    val base = if (dark) Dark else Bright
    val (_, light, night) = ACCENTS.getOrElse(accent) { ACCENTS[0] }
    val main = if (dark) night else light
    val soft = main.copy(alpha = if (dark) 0.25f else 0.15f).compositeOver(base.surface)
    val scheme = if (accent == 0) base else base.copy(
        primary = main, onPrimary = if (dark) Color(0xFF1B1B1B) else Color.White,
        primaryContainer = soft, onPrimaryContainer = base.onSurface, secondaryContainer = soft, onSecondaryContainer = base.onSurface,
    )
    // Le thème choisi peut différer de celui du téléphone : les icônes système doivent suivre
    val window = LocalActivity.current?.window
    LaunchedEffect(dark) {
        window?.let { w -> WindowCompat.getInsetsController(w, w.decorView).apply { isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark } }
    }
    CompositionLocalProvider(LocalDark provides dark) { MaterialTheme(colorScheme = scheme, content = content) }
}

@Composable
fun Light.color(): Color {
    val dark = LocalDark.current
    return when (this) {
        Light.OK -> if (dark) Color(0xFF6BD68A) else Color(0xFF1B7F3B)
        Light.WAIT -> if (dark) Color(0xFFF2B84B) else Color(0xFF9A6200)
        Light.ERROR -> if (dark) Color(0xFFFF8A80) else Color(0xFFB3261E)
        Light.OFF -> MaterialTheme.colorScheme.outline
    }
}
