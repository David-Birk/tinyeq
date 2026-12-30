package com.tinyeq.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.hypot

// Nachgebautes Liquid Glass: Der Hintergrund ist ein weicher Verlauf, ein Weichzeichner sähe dort
// genauso aus. Deshalb reichen Schimmer und helle Kante, ohne Blur-Bibliothek und ohne GPU-Last.

private val CardShape = RoundedCornerShape(26.dp)
private val MenuShape = RoundedCornerShape(22.dp)

/** Dunkle Szene mit weichen Lichtern, die durch das Glas scheinen. */
fun Modifier.scene(): Modifier = drawWithCache {
    val reach = hypot(size.width, size.height)
    fun glow(color: Color, x: Float, y: Float, r: Float) = Brush.radialGradient(
        listOf(color, color.copy(alpha = 0f)),
        center = Offset(size.width * x, size.height * y),
        radius = reach * r,
    )
    val glows = listOf(
        glow(Color(0x8C2F6BFF), 0.95f, 0.06f, 0.48f),
        glow(Color(0x5C7A4DFF), 0.02f, 0.40f, 0.42f),
        glow(Color(0x4D18B6C9), 0.85f, 0.88f, 0.44f),
    )
    onDrawBehind {
        drawRect(SceneBase)
        glows.forEach { drawRect(it) }
    }
}

private val GlassShine =
    Brush.verticalGradient(0f to Color(0x24FFFFFF), 0.5f to Color(0x0FFFFFFF), 1f to Color(0x17FFFFFF))
private val GlassEdge = Brush.linearGradient(
    0f to Color(0x80FFFFFF),
    0.35f to Color(0x17FFFFFF),
    0.65f to Color(0x17FFFFFF),
    1f to Color(0x59FFFFFF),
)

/** Dieselben Lichter wie in [scene], damit das Menü wie Glas davor wirkt. */
private fun Modifier.menuGlow(): Modifier = drawWithCache {
    val reach = hypot(size.width, size.height)
    val blue = Brush.radialGradient(listOf(Color(0x662F6BFF), Color.Transparent), Offset(size.width, 0f), reach * 0.8f)
    val violet = Brush.radialGradient(listOf(Color(0x477A4DFF), Color.Transparent), Offset(0f, size.height), reach * 0.7f)
    onDrawBehind {
        drawRect(blue)
        drawRect(violet)
        drawRect(GlassShine)
    }
}

/** Glasfläche: Schimmer von oben, Lichtkante oben links und unten rechts. */
fun Modifier.glass(shape: Shape, tint: Color = Color.Transparent): Modifier = this
    .clip(shape)
    .background(tint)
    .background(GlassShine)
    .border(1.dp, GlassEdge, shape)

/** Gibt beim Berühren sofort nach. */
@Composable
fun Modifier.pressScale(source: InteractionSource): Modifier {
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.95f else 1f, spring(0.7f, 700f), label = "press")
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    padding: PaddingValues = PaddingValues(14.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.fillMaxWidth().glass(CardShape).padding(padding), content = content)
}

/** Pillenförmiger Knopf; [active] füllt ihn mit der Akzentfarbe. */
@Composable
fun GlassButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    enabled: Boolean = true,
) {
    val source = remember { MutableInteractionSource() }
    val tint by animateColorAsState(if (active) Accent else Color.Transparent, label = "tint")
    Box(
        modifier
            .pressScale(source)
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f }
            .heightIn(min = 40.dp)
            .glass(CircleShape, tint)
            .clickable(source, null, enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = Ink, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

/** Pille mit aktuellem Wert, die eine Auswahlliste öffnet. [items] bekommt eine Funktion zum Schließen. */
@Composable
fun GlassDropdown(
    label: String,
    description: String,
    modifier: Modifier = Modifier,
    dot: Boolean = false,
    fill: Boolean = false,
    items: @Composable ColumnScope.(close: () -> Unit) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val source = remember { MutableInteractionSource() }
    val turn by animateFloatAsState(if (open) 180f else 0f, spring(0.8f, 500f), label = "chevron")
    Box(modifier) {
        Row(
            Modifier
                .then(if (fill) Modifier.fillMaxWidth() else Modifier)
                .pressScale(source)
                .height(44.dp)
                .glass(CircleShape)
                .clickable(source, null, role = Role.DropdownList) { open = true }
                .semantics { contentDescription = "$description: $label" }
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                label,
                Modifier.widthIn(max = 150.dp),
                color = Ink,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (dot) Box(Modifier.size(7.dp).background(AccentLight, CircleShape))
            if (fill) Spacer(Modifier.weight(1f))
            Canvas(Modifier.size(10.dp, 6.dp).graphicsLayer { rotationZ = turn }) {
                val path = Path().apply {
                    moveTo(0f, 0f)
                    lineTo(size.width / 2, size.height)
                    lineTo(size.width, 0f)
                }
                drawPath(path, Muted, style = Stroke(1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
        GlassMenu(open, { open = false }, items)
    }
}

/** Runder Knopf mit drei Punkten und Menü. */
@Composable
fun DotsMenu(description: String, items: @Composable ColumnScope.(close: () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val source = remember { MutableInteractionSource() }
    Box {
        Canvas(
            Modifier
                .pressScale(source)
                .size(40.dp)
                .glass(CircleShape)
                .clickable(source, null, role = Role.Button) { open = true }
                .semantics { contentDescription = description },
        ) {
            for (i in -1..1) drawCircle(Ink, 1.8.dp.toPx(), center + Offset(i * 6.dp.toPx(), 0f))
        }
        GlassMenu(open, { open = false }, items)
    }
}

@Composable
fun GlassMenu(open: Boolean, close: () -> Unit, items: @Composable ColumnScope.(close: () -> Unit) -> Unit) {
    DropdownMenu(
        expanded = open,
        onDismissRequest = close,
        offset = DpOffset(0.dp, 6.dp),
        // Ein Menü liegt über Kurve und Text: dichter getönt als die Karten, damit es lesbar bleibt.
        modifier = Modifier.menuGlow().widthIn(min = 200.dp, max = 300.dp),
        shape = MenuShape,
        containerColor = Color(0xEE161A26),
        // Ein Schatten schiene durch die durchsichtige Fläche.
        shadowElevation = 0.dp,
        border = BorderStroke(1.dp, GlassEdge),
    ) { items(close) }
}

/** Auswahl nebeneinander; eine Glaslinse gleitet zur gewählten Option. */
@Composable
fun <T> Segmented(
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 40.dp,
    radius: Dp = height / 2,
    content: @Composable (option: T, color: Color) -> Unit,
) {
    val shape = RoundedCornerShape(radius)
    BoxWithConstraints(
        modifier.height(height).clip(shape).background(Color(0x40000000)).padding(3.dp).selectableGroup(),
    ) {
        val slot = maxWidth / options.size
        val x by animateDpAsState(slot * options.indexOf(selected), spring(0.8f, 380f), label = "lens")
        Box(
            Modifier
                .offset { IntOffset(x.roundToPx(), 0) }
                .width(slot)
                .fillMaxHeight()
                .glass(RoundedCornerShape(radius - 3.dp), Color(0x1FFFFFFF)),
        )
        Row {
            for (option in options) {
                val on = option == selected
                Box(
                    Modifier
                        .width(slot)
                        .fillMaxHeight()
                        .selectable(on, remember { MutableInteractionSource() }, null, role = Role.RadioButton) {
                            onSelect(option)
                        },
                    contentAlignment = Alignment.Center,
                ) { content(option, if (on) Ink else Muted) }
            }
        }
    }
}

@Composable
fun GlassSwitch(checked: Boolean, onChange: (Boolean) -> Unit, label: String, color: Color = Accent) {
    val source = remember { MutableInteractionSource() }
    val x by animateDpAsState(if (checked) 20.dp else 0.dp, spring(0.75f, 500f), label = "thumb")
    val track by animateColorAsState(if (checked) color else Color(0x2EFFFFFF), label = "track")
    Box(
        Modifier
            .toggleable(checked, source, null, role = Role.Switch, onValueChange = onChange)
            .semantics { contentDescription = label }
            .padding(vertical = 8.dp),
    ) {
        Box(Modifier.size(58.dp, 28.dp).clip(CircleShape).background(track).padding(2.dp)) {
            Box(
                Modifier
                    .offset(x = x)
                    .pressScale(source)
                    .size(34.dp, 24.dp)
                    .background(Color.White, CircleShape),
            )
        }
    }
}

/**
 * Schieber mit Glasgriff. Die Füllung beginnt bei [origin] (0..1 der Strecke), bei Gain also in der Mitte.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GlassSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    onFinished: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    range: ClosedFloatingPointRange<Float> = 0f..1f,
    origin: Float = 0f,
    color: Color = AccentLight,
    enabled: Boolean = true,
) {
    val source = remember { MutableInteractionSource() }
    val position = ((value - range.start) / (range.endInclusive - range.start)).coerceIn(0f, 1f)
    Slider(
        value = value,
        onValueChange = onValueChange,
        onValueChangeFinished = onFinished,
        valueRange = range,
        enabled = enabled,
        interactionSource = source,
        modifier = modifier
            .height(38.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.35f }
            .semantics { contentDescription = label },
        thumb = {
            Box(
                Modifier
                    .pressScale(source)
                    .size(32.dp, 22.dp)
                    .background(Brush.verticalGradient(listOf(Color.White, Color(0xFFD9DEE8))), CircleShape)
                    .border(1.dp, Color.White, CircleShape),
            )
        },
        track = {
            Box(
                Modifier.fillMaxWidth().height(5.dp).drawBehind {
                    val r = CornerRadius(size.height / 2)
                    drawRoundRect(Color(0x2EFFFFFF), cornerRadius = r)
                    drawRoundRect(
                        color,
                        topLeft = Offset(size.width * minOf(origin, position), 0f),
                        size = Size(size.width * abs(position - origin), size.height),
                        cornerRadius = r,
                    )
                },
            )
        },
    )
}
