package com.tinyeq.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tinyeq.Band
import com.tinyeq.GAIN_RANGE
import com.tinyeq.MAX_FREQ
import com.tinyeq.MIN_FREQ
import com.tinyeq.activeCoeffs
import com.tinyeq.coeffs
import com.tinyeq.responseDb
import kotlin.math.exp
import kotlin.math.ln

private const val CURVE_POINTS = 200
private val GRID_FREQS = listOf(50f, 100f, 200f, 500f, 1000f, 2000f, 5000f, 10000f)
private val GRID_DB = listOf(-12f, -6f, 0f, 6f, 12f)

/** Abbildung Frequenz/Gain ↔ Pixel: x logarithmisch 20 Hz–20 kHz, y ±GAIN_RANGE. */
private class Geo(val width: Float, val height: Float) {
    private val logSpan = ln(MAX_FREQ / MIN_FREQ)
    private val halfRange = height / 2f * 0.88f

    fun x(freq: Float) = ln(freq / MIN_FREQ) / logSpan * width
    fun freq(x: Float) = MIN_FREQ * exp(x.coerceIn(0f, width) / width * logSpan)
    fun y(db: Float) = height / 2f - db.coerceIn(-GAIN_RANGE * 1.1f, GAIN_RANGE * 1.1f) / GAIN_RANGE * halfRange
    fun gain(y: Float) = ((height / 2f - y) / halfRange * GAIN_RANGE).coerceIn(-GAIN_RANGE, GAIN_RANGE)
    fun handle(band: Band) = Offset(x(band.freq), y(if (band.type.hasGain) band.gain else 0f))
}

/**
 * Frequenzkurve mit ziehbaren Bändern. Ein Finger zieht ein Band (Frequenz und Gain),
 * zwei Finger spreizen oder stauchen das ausgewählte Band (Q).
 *
 * [bands] sind die Bänder des bearbeiteten Kanals. Ist [otherBands] gesetzt, wird die
 * Kurve des anderen Kanals dünn dahinter gezeichnet.
 */
@Composable
fun EqCurve(
    bands: List<Band>,
    bypass: Boolean,
    otherBands: List<Band>?,
    selected: Int,
    onSelect: (Int) -> Unit,
    onDragStart: (Int) -> Unit,
    onDrag: (index: Int, freq: Float, gain: Float) -> Unit,
    onQ: (index: Int, q: Float) -> Unit,
    onDragEnd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val textMeasurer = rememberTextMeasurer()
    val current by rememberUpdatedState(bands)
    val currentSelected by rememberUpdatedState(selected)
    val select by rememberUpdatedState(onSelect)
    val dragStart by rememberUpdatedState(onDragStart)
    val drag by rememberUpdatedState(onDrag)
    val pinch by rememberUpdatedState(onQ)
    val dragEnd by rememberUpdatedState(onDragEnd)

    val coeffs = remember(bands) { bands.activeCoeffs() }
    val otherCoeffs = remember(otherBands) { otherBands?.activeCoeffs() }
    val selectedCoeffs = remember(bands, selected) {
        bands.getOrNull(selected)?.takeIf { it.enabled }?.coeffs()
    }

    Canvas(
        modifier
            .semantics {
                contentDescription = "Frequenzkurve, Band ${selected + 1} von ${bands.size} ausgewählt"
                // Ohne Sicht lassen sich die Punkte nicht antippen.
                customActions = listOf(1 to "Nächstes Band", -1 to "Voriges Band").map { (step, label) ->
                    CustomAccessibilityAction(label) {
                        select((currentSelected + step).mod(current.size))
                        true
                    }
                }
            }
            .pointerInput(Unit) {
                val touchRadius = 32.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val geo = Geo(size.width.toFloat(), size.height.toFloat())
                    val bands = current
                    // Liegen Punkte genau übereinander, gewinnt der sichtbare, also der ausgewählte.
                    val hit = bands.indices.sortedByDescending { it == currentSelected }
                        .minByOrNull { (geo.handle(bands[it]) - down.position).getDistance() }
                        ?.takeIf { (geo.handle(bands[it]) - down.position).getDistance() < touchRadius }
                    if (hit != null) select(hit)
                    val index = hit ?: currentSelected
                    // Abstand Finger ↔ Punkt merken, damit der Punkt beim Greifen nicht springt.
                    val grab = hit?.let { geo.handle(bands[it]) - down.position }
                    dragStart(index)

                    var pinchStart: Float? = null
                    var qStart = bands[index].q
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) break
                        if (pressed.size >= 2) {
                            val distance = (pressed[0].position - pressed[1].position).getDistance()
                            val start = pinchStart ?: distance.also {
                                pinchStart = it
                                qStart = current[index].q
                            }
                            // Finger auseinander = breiteres Band = kleineres Q.
                            if (distance > 0f) pinch(index, qStart * start / distance)
                        } else if (pinchStart == null && grab != null) {
                            val p = pressed[0].position + grab
                            drag(index, geo.freq(p.x), geo.gain(p.y))
                        }
                        event.changes.forEach { it.consume() }
                    }
                    dragEnd()
                }
            },
    ) {
        val geo = Geo(size.width, size.height)
        drawGrid(geo, textMeasurer)

        val curveColor = if (bypass) BypassCurveColor else Accent
        val lineColor = if (bypass) BypassCurveColor else AccentLight
        val zeroY = geo.y(0f)

        otherCoeffs?.let { other ->
            val path = curvePath(geo) { other.responseDb(it) }
            drawPath(path, lineColor.copy(alpha = 0.4f), style = Stroke(1.5.dp.toPx()))
        }

        selectedCoeffs?.let { c ->
            val path = curvePath(geo) { c.magnitudeDb(it) }
            drawPath(path, bandColor(selected).copy(alpha = 0.45f), style = Stroke(1.5.dp.toPx()))
        }

        val curve = curvePath(geo) { coeffs.responseDb(it) }
        val fill = Path().apply {
            addPath(curve)
            lineTo(size.width, zeroY)
            lineTo(0f, zeroY)
            close()
        }
        // Zur Nulllinie hin ausblenden, in beide Richtungen.
        val edge = curveColor.copy(alpha = 0.55f)
        drawPath(fill, Brush.verticalGradient(0.25f to edge, 0.5f to curveColor.copy(alpha = 0.12f), 0.75f to edge))
        // Weicher Schein hinter der Linie.
        drawPath(curve, curveColor.copy(alpha = 0.25f), style = Stroke(9.dp.toPx(), join = StrokeJoin.Round))
        drawPath(
            curve,
            lineColor,
            style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )

        bands.forEachIndexed { i, band -> if (i != selected) drawHandle(geo.handle(band), i, band.enabled, false) }
        // Zuletzt, damit der gewählte Punkt nie verdeckt ist.
        bands.getOrNull(selected)?.let { drawHandle(geo.handle(it), selected, it.enabled, true) }
    }
}

private inline fun DrawScope.curvePath(geo: Geo, responseDb: (Double) -> Double): Path {
    val path = Path()
    for (i in 0..CURVE_POINTS) {
        val x = size.width * i / CURVE_POINTS
        val y = geo.y(responseDb(geo.freq(x).toDouble()).toFloat())
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    return path
}

private fun DrawScope.drawGrid(geo: Geo, textMeasurer: TextMeasurer) {
    val labelStyle = TextStyle(color = LabelColor, fontSize = 10.sp)
    for (f in GRID_FREQS) {
        val x = geo.x(f)
        drawLine(GridColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
        val label = if (f >= 1000f) "${(f / 1000f).toInt()}k" else f.toInt().toString()
        val layout = textMeasurer.measure(label, labelStyle)
        drawText(layout, topLeft = Offset(x + 3.dp.toPx(), size.height - layout.size.height - 2.dp.toPx()))
    }
    for (db in GRID_DB) {
        val y = geo.y(db)
        drawLine(if (db == 0f) ZeroLineColor else GridColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
        val label = if (db > 0) "+${db.toInt()}" else db.toInt().toString()
        val layout = textMeasurer.measure(label, labelStyle)
        drawText(layout, topLeft = Offset(4.dp.toPx(), y - layout.size.height - 1.dp.toPx()))
    }
}

/** Punkt auf der Kurve; der ausgewählte ist größer, mit weißem Kern und Schein in der Bandfarbe. */
private fun DrawScope.drawHandle(center: Offset, index: Int, enabled: Boolean, selected: Boolean) {
    val alpha = if (enabled) 1f else 0.35f
    val color = bandColor(index)
    if (selected) {
        drawCircle(color.copy(alpha = 0.28f * alpha), 20.dp.toPx(), center)
        drawCircle(color.copy(alpha = alpha), 11.dp.toPx(), center)
        drawCircle(Color.White.copy(alpha = alpha), 6.dp.toPx(), center)
    } else {
        // Dunkler Rand trennt den Punkt von der Linie.
        drawCircle(SceneBase.copy(alpha = 0.55f * alpha), 8.dp.toPx(), center)
        drawCircle(color.copy(alpha = alpha), 6.dp.toPx(), center)
    }
}
