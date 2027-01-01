package io.github.marlboro62.obd2ha.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import io.github.marlboro62.obd2ha.core.Kind
import io.github.marlboro62.obd2ha.core.Mine
import io.github.marlboro62.obd2ha.service.Light

private val Dark = darkColorScheme(
    primary = Color(0xFFB9C3FF), onPrimary = Color(0xFF14216B), primaryContainer = Color(0xFF2B3A9E), onPrimaryContainer = Color(0xFFDEE1FF),
    secondaryContainer = Color(0xFF2D3560), onSecondaryContainer = Color(0xFFDEE1FF),
    background = Color(0xFF10131F), surface = Color(0xFF10131F), onSurface = Color(0xFFE6E8F4), onSurfaceVariant = Color(0xFFB0B7CE),
    surfaceContainer = Color(0xFF1A1F30), surfaceContainerHighest = Color(0xFF1F2539), surfaceContainerHigh = Color(0xFF1D2235),
)
private val Bright = lightColorScheme(
    primary = Color(0xFF3B4FE0), primaryContainer = Color(0xFFDFE2FC), onPrimaryContainer = Color(0xFF1A2468),
    secondaryContainer = Color(0xFFE3E6FC), onSecondaryContainer = Color(0xFF1A2468), background = Color(0xFFF4F6FB), surface = Color(0xFFF4F6FB),
    onSurface = Color(0xFF1A2033), onSurfaceVariant = Color(0xFF535C76), surfaceContainer = Color.White, surfaceContainerHighest = Color.White, surfaceContainerHigh = Color.White,
)

internal val LocalDark = staticCompositionLocalOf { false }

/** Nom, couleur en clair, couleur en sombre. */
val ACCENTS = listOf(
    Triple("Indigo", Color(0xFF3B4FE0), Color(0xFFB9C3FF)), Triple("Bleu", Color(0xFF0B57D0), Color(0xFFA8C7FA)),
    Triple("Orange", Color(0xFF9A4600), Color(0xFFFFB68A)), Triple("Rouge", Color(0xFFB3261E), Color(0xFFFFB4AB)),
    Triple("Turquoise", Color(0xFF00696B), Color(0xFF4FD1C5)),
)

private val Night = darkColorScheme(
    primary = Color(0xFF3CE7C8), onPrimary = Color(0xFF04231D), primaryContainer = Color(0xFF134A48), onPrimaryContainer = Color(0xFFC9FFF4),
    secondaryContainer = Color(0xFF16404B), onSecondaryContainer = Color(0xFFBDF5FF), background = Color(0xFF080D14), surface = Color(0xFF080D14),
    onSurface = Color(0xFFEEF4FA), onSurfaceVariant = Color(0xFF9FB3C6), surfaceContainer = Color(0xFF16212D), surfaceContainerHighest = Color(0xFF16212D), surfaceContainerHigh = Color(0xFF14202C),
)
private val Metal = darkColorScheme(
    primary = Color(0xFFFF9D2E), onPrimary = Color(0xFF2B1600), primaryContainer = Color(0xFF5A3300), onPrimaryContainer = Color(0xFFFFE0BC),
    secondaryContainer = Color(0xFF45300F), onSecondaryContainer = Color(0xFFFFDDB3), background = Color(0xFF191B1E), surface = Color(0xFF191B1E),
    onSurface = Color(0xFFF3F0EA), onSurfaceVariant = Color(0xFFB3AEA5), surfaceContainer = Color(0xFF0E0F11), surfaceContainerHighest = Color(0xFF0E0F11), surfaceContainerHigh = Color(0xFF141518),
)

val LocalLook = staticCompositionLocalOf { Look.COLORS }
val LocalMine = staticCompositionLocalOf { Mine() }

/** Fonds de « Mon thème » : tous sombres, pour ne pas éblouir en conduisant. */
val BACKS = listOf("Noir" to Color(0xFF000000), "Bleu nuit" to Color(0xFF0A1424), "Anthracite" to Color(0xFF1A1C20), "Bordeaux" to Color(0xFF22090F),
    "Vert anglais" to Color(0xFF07190F), "Violet" to Color(0xFF150B24), "Brun" to Color(0xFF1C120A), "Pétrole" to Color(0xFF05191C))

/** Carte de « Mon thème », un peu plus claire que son fond : même le noir la laisse voir. */
fun raised(back: Color) = Color.White.copy(alpha = 0.10f).compositeOver(back)

private fun mineScheme(m: Mine) = BACKS.getOrElse(m.back) { BACKS[1] }.second.let { back ->
    val card = raised(back); val main = tint(m.hue, card); val soft = main.copy(alpha = 0.28f).compositeOver(back); val ink = Color(0xFFF2F4F8)
    darkColorScheme(primary = main, onPrimary = Color(0xFF101114), primaryContainer = soft, onPrimaryContainer = ink, secondaryContainer = soft, onSecondaryContainer = ink,
        background = back, surface = back, onSurface = ink, onBackground = ink, onSurfaceVariant = Color(0xFFB9BFCB), surfaceContainer = card, surfaceContainerHighest = card, surfaceContainerHigh = card)
}

@Composable
private fun isDark(theme: String, look: Look) = look.own || when (theme) { "clair" -> false; "sombre" -> true; else -> isSystemInDarkTheme() }

/** Fond de l'écran : halo bleu ou plaque rayée pour les thèmes qui en ont un. */
@Composable
fun Modifier.backdrop(look: Look): Modifier {
    val plain = MaterialTheme.colorScheme.background; val main = MaterialTheme.colorScheme.primary
    return drawBehind {
        when (look) {
            Look.NIGHT -> drawRect(Brush.radialGradient(0f to Color(0xFF14304A), 1f to Color(0xFF080D14), center = Offset(size.width / 2, size.height * 0.26f), radius = maxOf(size.width * 0.7f, size.height * 0.46f)))
            Look.DIALS -> { val d = 7.dp.toPx(); drawRect(Brush.linearGradient(0f to Color(0xFF1F2226), 0.5f to Color(0xFF1F2226), 0.5f to Color(0xFF17191C), 1f to Color(0xFF17191C), start = Offset.Zero, end = Offset(d, d), tileMode = TileMode.Repeated)) }
            Look.MINE -> { drawRect(plain); drawRect(Brush.radialGradient(0f to main.copy(alpha = 0.16f), 1f to Color.Transparent, center = Offset(size.width / 2, size.height * 0.2f), radius = maxOf(size.width * 0.8f, 1f))) }
            else -> drawRect(plain)
        }
    }
}

@Composable
fun AppTheme(theme: String, accent: Int, look: Look, mine: Mine, content: @Composable () -> Unit) {
    val dark = isDark(theme, look)
    // Le thème choisi peut différer de celui du téléphone : les icônes système doivent suivre
    val window = LocalActivity.current?.window
    LaunchedEffect(dark) {
        window?.let { w -> WindowCompat.getInsetsController(w, w.decorView).apply { isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark } }
    }
    LookScheme(theme, accent, look, mine, content)
}

/** Couleurs d'un thème, pour toute l'appli ou pour un seul aperçu. */
@Composable
fun LookScheme(theme: String, accent: Int, look: Look, mine: Mine, content: @Composable () -> Unit) {
    val dark = isDark(theme, look)
    val base = if (dark) Dark else Bright
    val (_, light, night) = ACCENTS.getOrElse(accent) { ACCENTS[0] }
    val main = if (dark) night else light
    val soft = main.copy(alpha = if (dark) 0.25f else 0.15f).compositeOver(base.surface)
    val scheme = if (accent == 0) base else base.copy(
        primary = main, onPrimary = if (dark) Color(0xFF1B1B1B) else Color.White,
        primaryContainer = soft, onPrimaryContainer = base.onSurface, secondaryContainer = soft, onSecondaryContainer = base.onSurface,
    )
    val colors = when (look) { Look.NIGHT -> Night; Look.DIALS -> Metal; Look.MINE -> remember(mine) { mineScheme(mine) }; Look.CLUSTER -> remember(mine.tone) { toneScheme(tone(mine)) }; Look.NITRO -> remember { toneScheme(NITRO) }; else -> scheme }
    CompositionLocalProvider(LocalDark provides dark, LocalLook provides look, LocalMine provides mine) { MaterialTheme(colorScheme = colors) { CompositionLocalProvider(LocalContentColor provides colors.onSurface, content = content) } }
}

/** Fond et texte d'une famille de mesures. */
@Composable
fun Kind.colors(): Pair<Color, Color> {
    val dark = LocalDark.current
    return when (this) {
        Kind.TEMP -> if (dark) Color(0xFF4A2620) to Color(0xFFFFB7A6) else Color(0xFFFFE3DC) to Color(0xFFA3301A)
        Kind.FUEL -> if (dark) Color(0xFF173D2B) to Color(0xFF8EE3B5) else Color(0xFFD9F3E4) to Color(0xFF0F6A41)
        Kind.POWER -> if (dark) Color(0xFF45370F) to Color(0xFFFFD974) else Color(0xFFFFF0C7) to Color(0xFF7A5200)
        Kind.AIR -> if (dark) Color(0xFF16365A) to Color(0xFFA6D0FF) else Color(0xFFD9ECFF) to Color(0xFF1257A0)
        Kind.ENGINE -> if (dark) Color(0xFF2A3056) to Color(0xFFC3CAFF) else Color(0xFFE6E9FB) to Color(0xFF3441A8)
        Kind.ROAD -> if (dark) Color(0xFF3E2650) to Color(0xFFE5BBFF) else Color(0xFFF3E3FC) to Color(0xFF7A2FA3)
    }
}

/** Dégradé du compteur principal : le texte y est toujours blanc. */
@Composable
fun heroColors(accent: Int): List<Color> = if (accent == 0) listOf(Color(0xFF3B4FE0), Color(0xFF7A3FE0))
    else ACCENTS.getOrElse(accent) { ACCENTS[0] }.second.let { listOf(it, lerp(it, Color.Black, 0.35f)) }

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
