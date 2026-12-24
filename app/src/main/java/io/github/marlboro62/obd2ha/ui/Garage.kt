package io.github.marlboro62.obd2ha.ui

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.marlboro62.obd2ha.R
import io.github.marlboro62.obd2ha.core.Brand
import io.github.marlboro62.obd2ha.core.Vehicle

/** Tracés des logos, une ligne « marque;tracé » chacun, sur un carré de 24. */
object Logos {
    private var raw: Map<String, String>? = null
    private val paths = mutableMapOf<String, Path>()

    @Synchronized fun path(c: Context, b: Brand): Path? = paths[b.id] ?: run {
        val all = raw ?: c.resources.openRawResource(R.raw.logos).bufferedReader().useLines { l -> l.filter { ';' in it }.associate { it.substringBefore(';') to it.substringAfter(';') } }.also { raw = it }
        all[b.id]?.let { PathParser().parsePathString(it).toPath() }?.also { paths[b.id] = it }
    }
}

/** Logo de la marque, ou une voiture si elle n'est pas connue. */
@Composable
fun BrandIcon(brand: Brand?, size: Dp) {
    val context = LocalContext.current
    val path = remember(brand) { brand?.let { Logos.path(context, it) } }
    val color = LocalContentColor.current
    if (path == null) TabIcon(1, size)
    else Canvas(Modifier.size(size)) { scale(this.size.width / 24, androidx.compose.ui.geometry.Offset.Zero) { drawPath(path, color) } }
}

/** Comme une carte de visite de la marque : claire dans les deux thèmes, entourée quand elle est choisie. */
@Composable
private fun CarTile(name: String, hint: String, chosen: Boolean, pick: () -> Unit, modifier: Modifier, icon: @Composable () -> Unit) = Surface(
    pick, modifier.semantics { selected = chosen; role = Role.Button }, shape = CARD, color = Color.White, contentColor = Color(0xFF1A1F36),
    border = if (chosen) BorderStroke(4.dp, MaterialTheme.colorScheme.primary) else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
) {
    Column(Modifier.padding(horizontal = 10.dp, vertical = 16.dp).heightIn(min = 118.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically)) {
        icon()
        Spacer(Modifier.height(2.dp))
        Text(name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (hint.isNotEmpty()) Text(hint, style = MaterialTheme.typography.bodySmall, color = Color(0xFF555B75), textAlign = TextAlign.Center)
    }
}

/** Un appui sur une tuile démarre. [go] reçoit la voiture, vide pour la première dont l'adaptateur répond, ou null s'il n'y en a qu'une. */
@Composable
fun Garage(cars: List<Vehicle>, selected: String, go: (String?) -> Unit) {
    val tiles: List<Vehicle?> = if (cars.size > 1) listOf(null) + cars else cars
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (row in tiles.chunked(2)) Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for (v in row) {
                val m = Modifier.weight(1f).fillMaxHeight()
                if (v == null) CarTile("Automatique", "La première qui répond", cars.none { it.id == selected }, { go("") }, m) { TabIcon(0, 60.dp) }
                else CarTile(v.name, "", v.id == selected || cars.size == 1, { go(v.id.takeIf { cars.size > 1 }) }, m) { BrandIcon(Brand.of(v), 60.dp) }
            }
            if (row.size == 1 && tiles.size > 1) Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
fun BrandDialog(v: Vehicle, dismiss: () -> Unit, pick: (String) -> Unit) = AlertDialog(
    dismiss, { TextButton(dismiss) { Text("Fermer") } }, title = { Text("Logo de la voiture") },
    text = {
        LazyVerticalGrid(GridCells.Adaptive(84.dp), Modifier.heightIn(max = 460.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            @Composable fun Cell(label: String, value: String, brand: Brand?) = Surface(
                { pick(value) }, shape = RoundedCornerShape(14.dp), color = Color.White, contentColor = Color(0xFF1A1F36),
                border = if (v.brand == value) BorderStroke(3.dp, MaterialTheme.colorScheme.primary) else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(Modifier.padding(6.dp).height(84.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically)) {
                    BrandIcon(brand, 36.dp); Text(label, fontSize = 12.sp, lineHeight = 14.sp, textAlign = TextAlign.Center, maxLines = 2)
                }
            }
            item { Cell("Selon le nom", "", Brand.guess(v.name)) }
            item { Cell("Aucun logo", Brand.NONE, null) }
            items(Brand.entries) { b -> Cell(b.label, b.id, b) }
        }
    },
)
