package io.github.marlboro62.obd2ha.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.marlboro62.obd2ha.App
import io.github.marlboro62.obd2ha.core.*
import io.github.marlboro62.obd2ha.data.Config
import io.github.marlboro62.obd2ha.service.Live

/** Contraste entre deux couleurs, de 1 à 21. */
fun contrast(a: Color, b: Color): Float { val x = a.luminance() + 0.05f; val y = b.luminance() + 0.05f; return maxOf(x, y) / minOf(x, y) }

/** Couleur d'une teinte, éclaircie ou assombrie jusqu'à bien se lire sur [back]. */
fun tint(hue: Int, back: Color): Color {
    val h = hue.toFloat().coerceIn(0f, 359f); val dark = back.luminance() < 0.3f
    return generateSequence(0) { it + 1 }.take(40).map { i -> if (dark) Color.hsv(h, (0.85f - i * 0.02f).coerceAtLeast(0f), 1f) else Color.hsv(h, 0.9f, (0.85f - i * 0.02f).coerceAtLeast(0f)) }.first { contrast(it, back) >= 4.5f }
}

/** Étendue d'une mesure, réglages du cadran compris, dans son unité d'origine. */
fun scaleOf(p: Pid, speed: Boolean, d: Dial?): Scale? {
    val usual = if (speed) Scale(0.0, 240.0) else Scale.of(p.name, p.unit)
    return if (d == null) usual else d.range(usual?.let { Triple(it.min, it.max, it.red) })?.let { (a, b, r) -> Scale(a, b, r) }
}

/** Un cadran dans la forme demandée ; sans étendue connue, sa courbe. */
@Composable
fun DialTile(shape: DialShape, name: String, value: Double, unit: String, old: Boolean, past: List<Double>, scale: Scale?, color: Color, modifier: Modifier = Modifier, open: () -> Unit) {
    val s = if (shape.scaled && scale == null) DialShape.CURVE else shape
    if (s == DialShape.NEEDLE) return Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        NeedleDial(short(name), value, display(value, unit), unit, scale!!, old, false, Modifier.widthIn(max = 300.dp).fillMaxWidth(), tint = tintOnBlack(color), open = open)
    }
    val hot = scale?.red != null && value >= scale.red; val red = if (LocalDark.current) Color(0xFFFF5F57) else Color(0xFFC62828)
    val strong = if (hot) red else color; val soft = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.13f)
    val at = smooth(if (value.isFinite()) scale?.share(value) ?: 0f else 0f)
    Card(open, modifier.fillMaxWidth(), shape = CARD, colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer, MaterialTheme.colorScheme.onSurface)) {
        Column(Modifier.fillMaxWidth().padding(14.dp).heightIn(min = 100.dp).alpha(if (old) 0.6f else 1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(name, Modifier.fillMaxWidth(), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = if (s == DialShape.ARC) TextAlign.Center else TextAlign.Start)
            if (s == DialShape.ARC) Box(contentAlignment = Alignment.Center) {
                Canvas(Modifier.widthIn(max = 220.dp).fillMaxWidth().aspectRatio(110f / 92f)) {
                    val k = size.width / 110; val r = 46 * k; val corner = Offset(9 * k, 8 * k); val box = Size(2 * r, 2 * r); val pen = Stroke(9 * k, cap = StrokeCap.Round); val flat = Stroke(9 * k)
                    drawArc(soft, 150f, 240f, false, corner, box, style = pen)
                    scale?.red?.let { val f = scale.share(it); if (f < 1f) drawArc(red.copy(alpha = 0.45f), 150 + 240 * f, 240 * (1 - f), false, corner, box, style = flat) }
                    if (at > 0.003f) drawArc(strong, 150f, 240 * at, false, corner, box, style = pen)
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) { Amount(value, unit, strong, false) }
            }
            else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) { Amount(value, unit, strong, s == DialShape.NUMBER) }
                if (s == DialShape.BAR) Box(Modifier.fillMaxWidth().height(12.dp).clip(CircleShape).background(soft)) { Box(Modifier.fillMaxWidth(at).fillMaxHeight().clip(CircleShape).background(strong)) }
                if (s == DialShape.CURVE) Spark(past, strong, Modifier.fillMaxWidth().height(40.dp))
            }
        }
    }
}

@Composable
private fun Amount(value: Double, unit: String, color: Color, big: Boolean) {
    Text(display(value, unit), color = color, style = if (big) MaterialTheme.typography.displayMedium else MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, maxLines = 1)
    if (unit.isNotEmpty()) Text(" $unit", Modifier.padding(bottom = if (big) 8.dp else 3.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
}

/** Le cadran à aiguille est toujours noir : sa couleur doit s'y lire. */
private fun tintOnBlack(c: Color) = if (contrast(c, Color(0xFF17191C)) >= 4.5f) c else androidx.compose.ui.graphics.lerp(c, Color.White, 0.55f)

/** Choix d'une teinte sur l'arc-en-ciel ; la glissière prend la couleur choisie. [done] : le doigt s'est levé. */
@Composable
fun HueSlider(hue: Int, done: () -> Unit = {}, change: (Int) -> Unit) = Column {
    val color = tint(hue, MaterialTheme.colorScheme.background)
    Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp).height(14.dp).clip(CircleShape).background(Brush.horizontalGradient((0..12).map { Color.hsv(it * 359f / 12, 0.75f, 0.95f) })))
    Slider(hue.toFloat(), { change(it.toInt()) }, Modifier.semantics { contentDescription = "Couleur" }, onValueChangeFinished = done, valueRange = 0f..359f, colors = SliderDefaults.colors(thumbColor = color, activeTrackColor = color))
}

/** Réglages > Thème : le choix se voit et s'enregistre dès l'appui. */
@Composable
fun ThemePage(config: Config, save: ((Config) -> Config) -> Unit) {
    val received by (LocalContext.current.applicationContext as App).received.collectAsStateWithLifecycle()
    var skins by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(received) { if (received != null) skins = true }
    if (skins) return SkinsPage(config, save) { skins = false }
    Hint("Le choix s'applique et reste enregistré tout de suite.")
    OutlinedButton({ skins = true }, Modifier.fillMaxWidth()) { Text("Mes thèmes : garder, partager, télécharger") }
    val look = Look.of(config.look)
    if (look == Look.CLUSTER) Hint("La couleur et la carte du combiné se règlent sous les aperçus, plus bas.")
    else if (look == Look.NITRO) Hint("« Nitro » s'affiche en grand pendant la lecture. « Mesures » montre toutes les autres valeurs.")
    else if (look == Look.MINE) Hint("Le fond, la couleur et les formes de ton thème se règlent sous son aperçu, plus bas.")
    else if (look.own) Hint("« ${look.label} » a son propre fond sombre et ses propres couleurs. Choisis un autre tableau de bord pour régler le clair, le sombre et la couleur.")
    else {
        Section("Aspect")
        Choice(listOf("auto" to "Comme le téléphone", "clair" to "Clair", "sombre" to "Sombre"), config.theme) { v -> save { it.copy(theme = v) } }
        Section("Couleur")
        Choice(ACCENTS.mapIndexed { i, a -> i to a.first }, config.accent) { v -> save { it.copy(accent = v) } }
    }
    Section("Tableau de bord")
    LookPicker(look, config.theme, config.accent, config.mine) { l -> save { it.copy(look = l.id) } }
    if (look == Look.MINE) MineEditor(config.mine) { m -> save { it.copy(mine = m) } }
    if (look == Look.CLUSTER || config.nightLook == Look.CLUSTER.id) ClusterSettings(config, save)
    Section("La nuit")
    Hint("Entre le coucher et le lever du soleil, en version sombre.")
    Choice(listOf("" to "Comme le jour") + Look.entries.map { it.id to it.label }, config.nightLook) { v -> save { it.copy(nightLook = v) } }
    Section("Un cadran différent pour chaque mesure")
    Hint("Pendant la lecture, sur l'écran Direct : appuie sur une mesure puis sur « Personnaliser », ou descends tout en bas jusqu'à « Personnaliser les cadrans ». Sans voiture sous la main, la voiture de démonstration suffit.")
}

@Composable
private fun MineEditor(m: Mine, save: (Mine) -> Unit) {
    var hue by remember(m.hue) { mutableIntStateOf(m.hue) }
    Section("Mon thème : le fond")
    Choice(BACKS.mapIndexed { i, b -> i to b.first }, m.back) { save(m.copy(back = it)) }
    Section("Sa couleur"); HueSlider(hue, { save(m.copy(hue = hue)) }) { hue = it }
    Section("Le grand compteur")
    Choice(Mine.HEROES.map { it to it.label }, m.hero) { save(m.copy(hero = it)) }
    Section("Les autres mesures")
    Choice(Mine.TILES.map { it to it.label }, m.tiles) { save(m.copy(tiles = it)) }
}

/** Toutes les mesures lues, pour choisir le cadran à régler. */
@Composable
fun DialList(board: Board, car: Vehicle, all: List<Pid>, name: (Pid) -> String, close: () -> Unit, open: (Pid) -> Unit) {
    BackHandler { close() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) { Text("Personnaliser les cadrans", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold); TextButton(close) { Text("Fermer") } }
        Hint("À régler à l'arrêt. Choisis une mesure.")
        for (p in listOfNotNull(board.speed, board.rpm) + board.top + board.groups.values.flatten()) {
            val d = car.dials[Readings.id(p)]
            Column(Modifier.fillMaxWidth().clickable { open(p) }.padding(vertical = 10.dp)) {
                Text(name(p), style = MaterialTheme.typography.titleMedium)
                Hint(if (d == null) "D'origine" else if (d.shape == DialShape.THEME) "Personnalisé" else "Personnalisé : ${d.shape.label}")
            }
        }
        // Une mesure que la voiture ne donne plus garderait sinon un réglage invisible
        if (car.dials.keys.any { id -> all.none { Readings.id(it) == id } }) Hint("Des cadrans réglés pour des mesures absentes en ce moment sont gardés.")
    }
}

/** Réglage d'un cadran, avec son aperçu. [main] : vitesse ou régime, dont la forme suit le thème. */
@Composable
fun DialEditor(p: Pid, name: String, main: Boolean, speed: Boolean, config: Config, now: Dial?, tick: Long, close: () -> Unit, save: (Dial?) -> Unit) {
    BackHandler { close() }
    val u = config.units; val unit = u.convert(0.0, p.unit).second
    fun shown(v: Double?) = v?.let { String.format(java.util.Locale.FRANCE, "%.2f", u.convert(it, p.unit).first).trimEnd('0').trimEnd(',') }.orEmpty()
    var shape by rememberSaveable { mutableStateOf(now?.shape ?: DialShape.THEME) }
    var own by rememberSaveable { mutableStateOf(now?.hue != null) }
    var hue by rememberSaveable { mutableIntStateOf(now?.hue ?: 200) }
    var min by rememberSaveable { mutableStateOf(shown(now?.min)) }
    var max by rememberSaveable { mutableStateOf(shown(now?.max)) }
    var red by rememberSaveable { mutableStateOf(shown(now?.red)) }
    var wide by rememberSaveable { mutableStateOf(now?.wide ?: false) }
    fun number(t: String) = t.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }
    fun wrong(t: String) = t.isNotBlank() && number(t) == null
    fun raw(t: String) = number(t)?.let { u.back(it, p.unit) }
    val dial = Dial(shape, if (own) hue else null, raw(min), raw(max), raw(red), wide)
    val scale = scaleOf(p, speed, dial); val usual = scaleOf(p, speed, null)
    val look = LocalLook.current; val mine = LocalMine.current
    val problem = when {
        listOf(min, max, red).any(::wrong) -> "Écris seulement des nombres."
        scale == null && raw(min) != null && raw(max) != null -> "Le maximum doit être plus grand que le minimum."
        scale == null && (usual != null || !main && shape.scaled) -> if (usual == null) "Indique un minimum et un maximum : ils ne sont pas connus pour cette mesure." else "Le maximum doit être plus grand que le minimum."
        scale != null && dial.red != null && dial.red !in scale.min..scale.max -> "La zone rouge doit commencer entre le minimum et le maximum."
        main && raw(max)?.let { it <= 0 } == true -> "Le maximum doit être plus grand que zéro."
        else -> ""
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).imePadding(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        if (main) Hint("La forme et la couleur du grand compteur suivent le thème.")
        else {
            val (value, _) = tick.let { u.convert(Live.readings.get(p)?.value ?: Double.NaN, p.unit) }
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Box(Modifier.width(if (wide) 340.dp else 180.dp)) { StyledTile(look, mine, dial, name, Kind.of(p), value, unit, false, Live.readings.history(p), scale?.convert(u, p.unit)) {} }
            }
            Section("Forme"); Choice(DialShape.entries.map { it to it.label }, shape) { shape = it }
            SwitchLine("Couleur à part", "Sinon, celle du thème.", own) { own = it }
            if (own) HueSlider(hue) { hue = it }
            SwitchLine("Toute la largeur", "Un cadran plus grand, seul sur sa ligne.", wide) { wide = it }
        }
        Section("Étendue" + if (unit.isEmpty()) "" else " en ${if (unit == "rpm") "tr/min" else unit}")
        @Composable fun Field(label: String, text: String, hint: Double?, change: (String) -> Unit) = OutlinedTextField(text, { change(it.take(9)) }, Modifier.fillMaxWidth(), label = { Text(label) }, placeholder = hint?.let { { Text(shown(it)) } }, isError = wrong(text), singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = if (unit in setOf("°C", "°F", "°", "%", "")) KeyboardType.Text else KeyboardType.Decimal))
        if (!main) Field("Minimum", min, usual?.min) { min = it }
        Field("Maximum", max, usual?.max) { max = it }
        Field("Début de la zone rouge", red, usual?.red) { red = it }
        Hint("Une case vide garde la valeur habituelle. La zone rouge change seulement la couleur : pour être prévenu, crée une alarme dans Réglages > Alarmes.")
        if (problem.isNotEmpty()) Text(problem, color = MaterialTheme.colorScheme.error)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ save(dial.takeIf { it != Dial() }); close() }, enabled = problem.isEmpty()) { Text("Valider") }
            TextButton(close) { Text("Fermer") }
            if (now != null) TextButton({ save(null); close() }) { Text("D'origine") }
        }
    }
}

/** Une mesure telle que le thème et ses propres réglages la veulent. */
@Composable
fun StyledTile(look: Look, mine: Mine, d: Dial?, name: String, kind: Kind, value: Double, unit: String, old: Boolean, past: List<Double>, scale: Scale?, open: () -> Unit) {
    val shape = d?.shape?.takeIf { it != DialShape.THEME } ?: if (look == Look.MINE) mine.tiles else null
    val back = MaterialTheme.colorScheme.surfaceContainer
    val own = d?.hue?.let { tint(it, if (look == Look.DIALS) Color(0xFF17191C) else back) }
    if (shape == null) ValueTile(look, name, kind, value, unit, old, past, scale, own, open)
    else DialTile(shape, name, value, unit, old, past, scale, own ?: when (look) { Look.COLORS -> kind.colors().second.let { if (contrast(it, back) >= 3f) it else MaterialTheme.colorScheme.primary }; Look.NIGHT -> nightColor(kind); else -> MaterialTheme.colorScheme.primary }, open = open)
}
