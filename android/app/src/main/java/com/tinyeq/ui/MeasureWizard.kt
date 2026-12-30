package com.tinyeq.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.tinyeq.Channel
import com.tinyeq.MIC_ECM8000
import com.tinyeq.MIC_NONE
import com.tinyeq.MeasureState
import com.tinyeq.Measuring
import com.tinyeq.MicLevel
import com.tinyeq.SERIAL_MICS
import com.tinyeq.activeCoeffs
import com.tinyeq.corrected
import com.tinyeq.measureFreqs
import com.tinyeq.micLevel
import com.tinyeq.responseDb
import com.tinyeq.targetCurve
import kotlin.math.ln

private val LeftColor = AccentLight
private val RightColor = Color(0xFFFF9F45)
private val Warning = Color(0xFFFFD426)
private val Good = Color(0xFF30D158)

/** So lange dauert ein Sweep samt Stille davor und danach. */
private const val SWEEP_MS = 8000

/** Ab dieser Version kann der Daemon Rauschen zum Einpegeln spielen. */
internal const val LEVELING_SINCE = "0.5.0"

private enum class Step(val title: String) { MIC("Mikrofon"), LEVEL("Einpegeln"), SWEEP("Messen"), CURVE("Kurve") }

/** Einmessen Schritt für Schritt: Mikrofon wählen, einpegeln, Sweeps, erzeugte Kurve übernehmen. */
@Composable
internal fun MeasureWizard(
    state: MeasureState,
    measuring: Measuring,
    canLevel: Boolean,
    applied: Boolean,
    onApply: () -> Unit,
    onUndo: () -> Unit,
    onClose: () -> Unit,
) {
    var step by rememberSaveable { mutableStateOf(Step.MIC) }
    fun quiet() {
        measuring.stopTone()
        measuring.stop()
    }
    fun go(to: Step?) {
        quiet()
        measuring.clearError()
        if (to == null) onClose() else step = to
    }
    val previous = Step.entries.getOrNull(step.ordinal - 1)
    BackHandler { go(previous) }
    // Nie weiterrauschen, wenn niemand mehr auf die App schaut.
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { quiet() }
    val view = LocalView.current
    DisposableEffect(view) {
        // Beim Drehen am Interface tippt man lange nichts an.
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    Column(Modifier.fillMaxSize().padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Header(step) { go(null) }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (step) {
                Step.MIC -> MicStep(state, measuring)
                Step.LEVEL -> LevelStep(state, measuring, canLevel)
                Step.SWEEP -> SweepStep(state, measuring)
                Step.CURVE -> CurveStep(state, measuring::setRange, applied, onApply, onUndo)
            }
            state.error?.let { Text(it, Modifier.padding(horizontal = 6.dp), color = ClipColor) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GlassButton(if (previous == null) "Abbrechen" else "Zurück", { go(previous) }, Modifier.weight(1f))
            val ready = when (step) {
                Step.MIC -> state.input != null
                Step.LEVEL -> true
                Step.SWEEP -> state.running == null && state.results.size == Channel.entries.size
                // Sonst wirkt „Fertig“ wie übernommen.
                Step.CURVE -> applied
            }
            GlassButton(
                if (step == Step.CURVE) "Fertig" else "Weiter",
                { go(Step.entries.getOrNull(step.ordinal + 1)) },
                Modifier.weight(1f),
                active = ready,
                enabled = ready,
            )
        }
    }
}

@Composable
private fun Header(step: Step, onClose: () -> Unit) {
    Row(Modifier.padding(start = 6.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Einmessen", color = Muted, style = MaterialTheme.typography.labelLarge)
            Text(step.title, Modifier.semantics { heading() }, color = Ink, fontSize = 28.sp, fontWeight = FontWeight.Bold)
        }
        GlassButton("Schließen", onClose)
    }
    Row(
        Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "Schritt ${step.ordinal + 1} von ${Step.entries.size}" },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for (s in Step.entries) {
            Box(Modifier.weight(1f).height(4.dp).background(if (s <= step) Accent else GridColor, CircleShape))
        }
    }
}

@Composable
private fun MicStep(state: MeasureState, measuring: Measuring) {
    val links = LocalUriHandler.current
    // Dateimanager kennen den Typ von .cal nicht, geprüft wird der Inhalt.
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(measuring::importMic) }
    GlassCard {
        Title("Aufbau")
        Hint("1. Mikrofon ans Interface am Rechner anschließen, Phantomspeisung (48 V) einschalten.")
        Hint("2. Am Hörplatz auf Ohrhöhe aufstellen, möglichst auf einem Stativ.")
        Hint("3. „TinyEQ“ muss auf die Lautsprecher spielen, die du einmessen willst.")
    }
    GlassCard {
        Title("Eingang")
        if (state.inputs.isEmpty()) {
            Hint("Kein Interface gefunden. Schließe es per USB am Rechner an, dann erscheint es hier.", Warning)
        }
        for (input in state.inputs) {
            val chosen = input.name == state.input
            GlassButton(
                input.label,
                { measuring.chooseInput(input.name) },
                Modifier.fillMaxWidth().padding(top = 8.dp).semantics { selected = chosen },
                active = chosen,
            )
        }
    }
    GlassCard {
        Title("Kalibrierung")
        Setting("Mikrofon") {
            GlassDropdown(state.micName, "Mikrofon") { close ->
                for (mic in listOf(MIC_ECM8000) + state.imported + MIC_NONE) {
                    ChoiceItem(mic, selected = mic == state.micName) {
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
        when (state.micName) {
            MIC_ECM8000 -> Hint("Allgemeine Kurve von Behringer. Einzelne ECM8000 weichen vor allem über 5 kHz ab; im Bass ist sie verlässlich.")
            MIC_NONE -> Hint("Für UMIK und EMM-6 gibt es beim Hersteller (↗) die Datei zur Seriennummer: laden, dann importieren.")
            else -> TextButton({ measuring.removeMic(state.micName) }) { Text("„${state.micName}“ entfernen", color = Muted) }
        }
    }
}

@Composable
private fun LevelStep(state: MeasureState, measuring: Measuring, canLevel: Boolean) {
    if (!canLevel) {
        GlassCard {
            Hint("Zum Einpegeln braucht der Rechner TinyEQ $LEVELING_SINCE oder neuer. Messen geht trotzdem: leise anfangen.", Warning)
            LevelSlider(state, measuring)
        }
        return
    }
    val tone = state.tone
    var side by rememberSaveable { mutableStateOf(Channel.LEFT) }
    GlassCard {
        Title("Testrauschen")
        Hint("Leise anfangen und langsam lauter stellen, bis der Pegel am Mikrofon passt. Die Musik pausiert so lange.")
        Spacer(Modifier.height(10.dp))
        Segmented(Channel.entries, side, {
            side = it
            if (tone != null) measuring.startTone(it)
        }, Modifier.fillMaxWidth()) { ch, color ->
            Text(ch.side, color = color, style = MaterialTheme.typography.labelLarge)
        }
        LevelSlider(state, measuring)
        Spacer(Modifier.height(6.dp))
        GlassButton(
            if (tone == null) "Rauschen starten" else "Rauschen stoppen",
            { if (tone == null) measuring.startTone(side) else measuring.stopTone() },
            Modifier.fillMaxWidth(),
            active = tone == null,
            enabled = state.input != null,
        )
    }
    GlassCard {
        val mic = state.mic
        val noise = state.noise
        Row {
            Text("Mikrofon", Modifier.weight(1f), color = Ink, fontWeight = FontWeight.SemiBold)
            Text(mic?.let { "%.0f dB".format(it) } ?: "–", color = Ink)
        }
        Spacer(Modifier.height(10.dp))
        MeterBar(mic ?: -120f, Modifier.fillMaxWidth())
        Spacer(Modifier.height(10.dp))
        if (mic != null && noise != null) {
            val level = micLevel(mic, noise)
            Text(level.text, color = if (level == MicLevel.GOOD) Good else Warning)
            Hint("Raum ohne Rauschen: ${"%.0f dB".format(noise)}")
        } else {
            Hint(if (tone == null) "Rauschen starten, um den Pegel zu sehen." else "Der Raum wird abgehört, bitte kurz leise sein …")
        }
    }
}

@Composable
private fun LevelSlider(state: MeasureState, measuring: Measuring) {
    Setting("Ton ${state.level.toInt()} dB") {
        GlassSlider(state.level, measuring::setLevel, {}, "Lautstärke des Messtons", Modifier.weight(2f), range = -60f..-10f)
    }
}

@Composable
private fun SweepStep(state: MeasureState, measuring: Measuring) {
    val running = state.running
    // Das Rauschen klingt nach dem Schritt davor noch kurz aus.
    val idle = state.input != null && state.tone == null
    GlassCard {
        if (running != null) {
            Text("Sweep ${running.side.lowercase()} läuft, bitte leise sein …", color = Ink)
            Spacer(Modifier.height(10.dp))
            val progress = remember(running) { Animatable(0f) }
            LaunchedEffect(running) { progress.animateTo(1f, tween(SWEEP_MS, easing = LinearEasing)) }
            LinearProgressIndicator({ progress.value }, Modifier.fillMaxWidth())
            Spacer(Modifier.height(12.dp))
            GlassButton("Abbrechen", measuring::stop, Modifier.fillMaxWidth())
        } else {
            Title("Sweep mit ${state.level.toInt()} dB")
            Hint("Ein Ton von 20 Hz bis 20 kHz, etwa 8 Sekunden pro Seite.")
            Spacer(Modifier.height(10.dp))
            GlassButton("Beide Seiten", { measuring.start() }, Modifier.fillMaxWidth(), active = state.results.size < 2, enabled = idle)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (ch in Channel.entries) {
                    GlassButton("Nur ${ch.side.lowercase()}", { measuring.start(ch) }, Modifier.weight(1f), enabled = idle)
                }
            }
        }
    }
    if (state.sweeps.isEmpty()) return
    GlassCard {
        Title("Gemessen")
        MeasuredChart(state)
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            for (ch in Channel.entries) {
                Text("${ch.side}: ${state.sweeps.count { it.channel == ch }}", color = ch.color, style = MaterialTheme.typography.bodySmall)
            }
            Text("dick: Mittel aller Sweeps", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.height(8.dp))
        Hint("Tipp: Das Mikrofon ein Stück versetzen und noch einmal messen. Das Mittel gilt dann für den ganzen Hörplatz statt für einen Punkt.")
        if (running == null) {
            Row {
                TextButton(measuring::dropLastSweep) { Text("Letzten verwerfen", color = Muted) }
                TextButton(measuring::dropSweeps) { Text("Alle verwerfen", color = Muted) }
            }
        }
    }
}

@Composable
private fun CurveStep(state: MeasureState, onRange: (Float) -> Unit, applied: Boolean, onApply: () -> Unit, onUndo: () -> Unit) {
    if (state.results.size < Channel.entries.size) {
        Hint("Es fehlt noch ein Sweep auf jeder Seite.", Warning)
        return
    }
    Segmented(listOf(300f, 20_000f), state.upTo, onRange, Modifier.fillMaxWidth()) { option, color ->
        Text(if (option == 300f) "Nur Bass (bis 300 Hz)" else "Alles", color = color, style = MaterialTheme.typography.labelLarge)
    }
    if (state.upTo > 300f) Hint("Oberhalb von 300 Hz zählt der genaue Platz des Mikrofons stark. Im Zweifel nur den Bass korrigieren.")
    GlassCard {
        Title("Vorher und nachher")
        ResultChart(state)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for (ch in Channel.entries) Text(ch.side, color = ch.color, style = MaterialTheme.typography.bodySmall)
            Text("dünn: gemessen, dick: berechnet mit EQ, gestrichelt: Ziel", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
    GlassCard {
        Title("Erzeugte EQ-Kurve")
        val suggestion = state.suggestion
        if (suggestion == null) {
            Hint("Wird berechnet …")
        } else {
            val curves = remember(suggestion) {
                Channel.entries.map { ch ->
                    val coeffs = suggestion[ch.index].activeCoeffs()
                    Curve(measureFreqs(240).map(coeffs::responseDb), ch.color, 2.5.dp)
                }
            }
            FrequencyChart(curves, -15..10, "Erzeugte EQ-Kurve")
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                for (ch in Channel.entries) {
                    val used = suggestion[ch.index].count { it.enabled && it.gain != 0f }
                    Text("${ch.side}: $used Bänder", color = ch.color, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
    if (applied) {
        Hint("Übernommen, der Preamp ist angepasst. Zum Behalten als Preset sichern.", Good)
        GlassButton("Zurück zu vorher", onUndo, Modifier.fillMaxWidth())
    }
    GlassButton("Kurve übernehmen", onApply, Modifier.fillMaxWidth(), active = !applied, enabled = state.suggestion != null)
    if (!applied) Hint("Ersetzt alle Bänder auf beiden Seiten. Presets bleiben, und du kannst es hier zurücknehmen.")
}

/** Jeder Sweep dünn, je Seite das Mittel dick; alles auf die Mitte der ersten Seite bezogen. */
@Composable
private fun MeasuredChart(state: MeasureState) {
    val curves = remember(state.sweeps, state.calibration) {
        val means = state.results.mapValues { (_, db) -> db.corrected(state.calibration) }
        val middle = targetCurve(means.values.first()).atOneKilohertz()
        val single = state.sweeps.map { sweep ->
            Curve(sweep.db.corrected(state.calibration).map { it - middle }, sweep.channel.color.copy(alpha = 0.4f), 1.dp)
        }
        single + means.map { (ch, db) -> Curve(db.map { it - middle }, ch.color, 2.5.dp) }
    }
    FrequencyChart(curves, -30..20, "Gemessener Frequenzgang")
}

/** Beide Seiten vor und nach der Korrektur, jeweils auf ihre eigene Ziellautstärke bezogen. */
@Composable
private fun ResultChart(state: MeasureState) {
    val curves = remember(state.sweeps, state.calibration, state.suggestion) {
        Channel.entries.flatMap { ch ->
            val measured = state.results.getValue(ch).corrected(state.calibration)
            val target = targetCurve(measured)
            val middle = target.atOneKilohertz()
            val coeffs = state.suggestion?.get(ch.index)?.activeCoeffs()
            val freqs = measureFreqs(measured.size)
            listOfNotNull(
                Curve(target.map { it - middle }, Muted, 1.5.dp, dashed = true).takeIf { ch == Channel.LEFT },
                Curve(measured.map { it - middle }, ch.color.copy(alpha = 0.5f), 1.dp),
                coeffs?.let { c -> Curve(measured.mapIndexed { i, db -> db - middle + c.responseDb(freqs[i]) }, ch.color, 2.5.dp) },
            )
        }
    }
    FrequencyChart(curves, -30..20, "Gemessener Frequenzgang und Ergebnis mit EQ")
}

private fun List<Double>.atOneKilohertz() = this[size * 56 / 100]

private val Channel.side get() = if (this == Channel.LEFT) "Links" else "Rechts"
private val Channel.color get() = if (this == Channel.LEFT) LeftColor else RightColor

private class Curve(val db: List<Double>, val color: Color, val width: Dp, val dashed: Boolean = false)

/** Kurven über 20 Hz bis 20 kHz; [range] ist der gezeigte Bereich in dB. */
@Composable
private fun FrequencyChart(curves: List<Curve>, range: IntRange, description: String) {
    val text = rememberTextMeasurer()
    Canvas(Modifier.fillMaxWidth().height(220.dp).semantics { contentDescription = description }) {
        val style = TextStyle(color = LabelColor, fontSize = 10.sp)
        val span = (range.last - range.first).toDouble()
        fun y(db: Double) = (size.height * (range.last - db.coerceIn(range.first.toDouble(), range.last.toDouble())) / span).toFloat()
        for (f in listOf(50, 100, 200, 500, 1000, 2000, 5000, 10_000)) {
            val x = size.width * (ln(f / 20f) / ln(1000f))
            drawLine(GridColor, Offset(x, 0f), Offset(x, size.height))
            val label = text.measure(if (f >= 1000) "${f / 1000}k" else "$f", style)
            drawText(label, topLeft = Offset(x + 3.dp.toPx(), size.height - label.size.height))
        }
        for (db in range.filter { it % (if (span > 30) 10 else 5) == 0 && it != range.first && it != range.last }) {
            drawLine(GridColor, Offset(0f, y(db.toDouble())), Offset(size.width, y(db.toDouble())))
            drawText(text.measure(if (db > 0) "+$db" else "$db", style), topLeft = Offset(2.dp.toPx(), y(db.toDouble())))
        }
        for (curve in curves) {
            val dash = if (curve.dashed) PathEffect.dashPathEffect(floatArrayOf(12f, 10f)) else null
            drawPath(line(curve.db, ::y), curve.color, style = Stroke(curve.width.toPx(), join = StrokeJoin.Round, pathEffect = dash))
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
private fun Title(text: String) = Text(text, color = Ink, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

@Composable
private fun Hint(text: String, color: Color = Muted) = Text(text, color = color, style = MaterialTheme.typography.bodySmall)
