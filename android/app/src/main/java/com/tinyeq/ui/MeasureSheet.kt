package com.tinyeq.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tinyeq.Channel
import com.tinyeq.MIC_ECM8000
import com.tinyeq.MIC_NONE
import com.tinyeq.MeasureState
import com.tinyeq.Measuring
import com.tinyeq.SERIAL_MICS
import com.tinyeq.activeCoeffs
import com.tinyeq.corrected
import com.tinyeq.measureFreqs
import com.tinyeq.responseDb
import com.tinyeq.targetCurve
import kotlin.math.ln

private val LeftColor = AccentLight
private val RightColor = Color(0xFFFF9F45)
private val Warning = Color(0xFFFFD426)

/** Einmessen: Mikrofon wählen, Pegel einstellen, messen, Vorschlag übernehmen. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MeasureSheet(
    state: MeasureState,
    measuring: Measuring,
    applied: Boolean,
    onApply: () -> Unit,
    onUndo: () -> Unit,
    onDismiss: () -> Unit,
) {
    val links = LocalUriHandler.current
    // Dateimanager kennen den Typ von .cal nicht, geprüft wird der Inhalt.
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(measuring::importMic) }
    val running = state.running
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = Ink,
    ) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Einmessen", color = Ink, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Hint("Mikrofon ans Interface am Rechner anschließen, Phantomspeisung (48 V) einschalten und am Hörplatz auf Ohrhöhe aufstellen.")

            Setting("Interface") {
                GlassDropdown(state.inputs.find { it.name == state.input }?.label ?: "Keins gefunden", "Interface") { close ->
                    for (input in state.inputs) {
                        ChoiceItem(input.label, selected = input.name == state.input) {
                            close()
                            measuring.chooseInput(input.name)
                        }
                    }
                }
            }
            Setting("Mikrofon") {
                GlassDropdown(state.mic, "Mikrofon") { close ->
                    for (mic in listOf(MIC_ECM8000) + state.imported + MIC_NONE) {
                        ChoiceItem(mic, selected = mic == state.mic) {
                            close()
                            measuring.chooseMic(mic)
                        }
                    }
                    HorizontalDivider(color = GridColor)
                    for ((name, url) in SERIAL_MICS) {
                        ChoiceItem("$name ↗") {
                            close()
                            runCatching { links.openUri(url) }
                        }
                    }
                    ChoiceItem("Datei importieren …") {
                        close()
                        open.launch(arrayOf("*/*"))
                    }
                }
            }
            when (state.mic) {
                MIC_ECM8000 -> Hint("Allgemeine Kurve von Behringer. Einzelne ECM8000 weichen vor allem über 5 kHz ab; im Bass ist sie verlässlich.")
                MIC_NONE -> Hint("Für UMIK und EMM-6 gibt es beim Hersteller (↗) die Datei zur Seriennummer: laden, dann importieren.")
                else -> TextButton({ measuring.removeMic(state.mic) }) { Text("„${state.mic}“ entfernen", color = Muted) }
            }

            Setting("Lautstärke ${state.level.toInt()} dB") {
                GlassSlider(
                    state.level,
                    measuring::setLevel,
                    {},
                    "Lautstärke des Messtons",
                    Modifier.weight(1f),
                    range = -60f..-10f,
                    enabled = running == null,
                )
            }
            Hint("Leise anfangen. Pro Seite läuft etwa 8 Sekunden ein Ton von 20 Hz bis 20 kHz, die Musik pausiert so lange.", Warning)

            if (running != null) {
                Text(if (running == Channel.LEFT) "Links wird gemessen, bitte leise sein …" else "Rechts wird gemessen, bitte leise sein …", color = Ink)
                LinearProgressIndicator(Modifier.fillMaxWidth())
                GlassButton("Abbrechen", measuring::stop, Modifier.fillMaxWidth())
            } else {
                val again = state.results.isNotEmpty()
                GlassButton(if (again) "Neu messen" else "Messen", measuring::start, Modifier.fillMaxWidth(), active = !again, enabled = state.inputs.isNotEmpty())
            }
            state.error?.let { Text(it, color = ClipColor) }

            if (state.results.size == Channel.entries.size) Result(state, measuring::setRange, applied, onApply, onUndo)
        }
    }
}

@Composable
private fun Result(state: MeasureState, onRange: (Float) -> Unit, applied: Boolean, onApply: () -> Unit, onUndo: () -> Unit) {
    Segmented(listOf(300f, 20_000f), state.upTo, onRange, Modifier.fillMaxWidth()) { option, color ->
        Text(if (option == 300f) "Nur Bass (bis 300 Hz)" else "Alles", color = color, style = MaterialTheme.typography.labelLarge)
    }
    ResultChart(state)
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Links", color = LeftColor, style = MaterialTheme.typography.bodySmall)
        Text("Rechts", color = RightColor, style = MaterialTheme.typography.bodySmall)
        Text("dünn: gemessen, dick: mit EQ, gestrichelt: Ziel", color = Muted, style = MaterialTheme.typography.bodySmall)
    }
    if (state.upTo > 300f) Hint("Oberhalb von 300 Hz zählt der genaue Platz des Mikrofons stark. Im Zweifel nur den Bass korrigieren.")
    if (applied) {
        Hint("Übernommen, der Preamp ist angepasst. Zum Behalten als Preset sichern.")
        GlassButton("Zurück zu vorher", onUndo, Modifier.fillMaxWidth())
    }
    GlassButton("Übernehmen", onApply, Modifier.fillMaxWidth(), active = true, enabled = state.suggestion != null)
    if (!applied) Hint("Ersetzt alle Bänder auf beiden Seiten. Presets bleiben, und du kannst es hier zurücknehmen.")
}

/** Beide Seiten vor und nach der Korrektur, jeweils auf ihre eigene Ziellautstärke bezogen. */
@Composable
private fun ResultChart(state: MeasureState) {
    val text = rememberTextMeasurer()
    val curves = remember(state.results, state.calibration, state.suggestion) {
        Channel.entries.map { ch ->
            val measured = state.results.getValue(ch).corrected(state.calibration)
            val target = targetCurve(measured)
            val middle = target[target.size * 56 / 100] // etwa 1 kHz
            val coeffs = state.suggestion?.get(ch.index)?.activeCoeffs()
            val freqs = measureFreqs(measured.size)
            Triple(
                measured.map { it - middle },
                coeffs?.let { c -> measured.mapIndexed { i, db -> db - middle + c.responseDb(freqs[i]) } },
                target.map { it - middle },
            )
        }
    }
    Canvas(Modifier.fillMaxWidth().height(220.dp).semantics { contentDescription = "Gemessener Frequenzgang und Ergebnis mit EQ" }) {
        val style = TextStyle(color = LabelColor, fontSize = 10.sp)
        fun y(db: Double) = (size.height * (0.4 - db.coerceIn(-30.0, 20.0) / 50)).toFloat()
        for (f in listOf(50, 100, 200, 500, 1000, 2000, 5000, 10_000)) {
            val x = size.width * (ln(f / 20f) / ln(1000f))
            drawLine(GridColor, Offset(x, 0f), Offset(x, size.height))
            val label = text.measure(if (f >= 1000) "${f / 1000}k" else "$f", style)
            drawText(label, topLeft = Offset(x + 3.dp.toPx(), size.height - label.size.height))
        }
        for (db in listOf(-20, -10, 0, 10)) {
            drawLine(GridColor, Offset(0f, y(db.toDouble())), Offset(size.width, y(db.toDouble())))
            drawText(text.measure(if (db > 0) "+$db" else "$db", style), topLeft = Offset(2.dp.toPx(), y(db.toDouble())))
        }
        drawPath(line(curves[0].third, ::y), Muted, style = Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 10f))))
        for ((curve, color) in curves.zip(listOf(LeftColor, RightColor))) {
            drawPath(line(curve.first, ::y), color.copy(alpha = 0.5f), style = Stroke(1.dp.toPx()))
            curve.second?.let { drawPath(line(it, ::y), color, style = Stroke(2.5.dp.toPx(), join = StrokeJoin.Round)) }
        }
    }
}

private fun DrawScope.line(values: List<Double>, y: (Double) -> Float) = Path().apply {
    values.forEachIndexed { i, db ->
        val x = size.width * i / (values.size - 1)
        if (i == 0) moveTo(x, y(db)) else lineTo(x, y(db))
    }
}

@Composable
private fun Setting(label: String, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = Ink)
        content()
    }
}

@Composable
private fun Hint(text: String, color: Color = Muted) = Text(text, color = color, style = MaterialTheme.typography.bodySmall)
