package com.tinyeq.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.tinyeq.Band
import com.tinyeq.BandType
import com.tinyeq.Channel
import com.tinyeq.ChannelMode
import com.tinyeq.Connection
import com.tinyeq.DEFAULT_PORT
import com.tinyeq.EqState
import com.tinyeq.EqViewModel
import com.tinyeq.GAIN_RANGE
import com.tinyeq.MAX_FREQ
import com.tinyeq.MAX_PRESET_NAME
import com.tinyeq.MAX_Q
import com.tinyeq.MIN_FREQ
import com.tinyeq.MIN_Q
import com.tinyeq.ServerEvent
import com.tinyeq.TinyHost
import com.tinyeq.suggestedPreamp
import kotlin.math.exp
import kotlin.math.ln

@Composable
fun EqScreen(vm: EqViewModel = viewModel()) {
    val connection by vm.connection.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val meters by vm.meters.collectAsStateWithLifecycle()
    val clipping by vm.clipping.collectAsStateWithLifecycle()
    val selected by vm.selected.collectAsStateWithLifecycle()
    val discovered by vm.discovered.collectAsStateWithLifecycle()
    val presets by vm.presets.collectAsStateWithLifecycle()
    val activePreset by vm.activePreset.collectAsStateWithLifecycle()
    val mode by vm.mode.collectAsStateWithLifecycle()
    var showConnect by remember { mutableStateOf(false) }
    var showSavePreset by remember { mutableStateOf(false) }
    var presetToDelete by remember { mutableStateOf<String?>(null) }
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        vm.messages.collect { snackbar.showSnackbar(it) }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { insets ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(insets)
                .padding(horizontal = 12.dp),
        ) {
            TopBar(connection, hasState = state != null, onConnect = { showConnect = true }, onReset = vm::reset)

            val s = state
            if (s == null) {
                Waiting(connection, Modifier.weight(1f)) { showConnect = true }
            } else {
                val bands = s.bands(mode.shown)
                val index = selected.coerceIn(0, bands.lastIndex)
                PresetStrip(
                    presets = presets,
                    active = activePreset,
                    onLoad = vm::loadPreset,
                    onOverwrite = vm::savePreset,
                    onDelete = { presetToDelete = it },
                    onSaveNew = { showSavePreset = true },
                )
                ChannelRow(
                    mode = mode,
                    linked = s.linked,
                    onMode = vm::setMode,
                    onCopy = vm::copyChannel,
                )
                EqCurve(
                    bands = bands,
                    bypass = s.bypass,
                    // Bei getrennten Kanälen den anderen zum Vergleich mitzeichnen.
                    otherBands = if (s.linked) null else s.bands(mode.shown.other),
                    selected = index,
                    onSelect = vm::select,
                    onDragStart = vm::startDrag,
                    onDrag = vm::dragBand,
                    onQ = vm::setQ,
                    onDragEnd = vm::endDrag,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
                LevelMeter(meters, clipping, s.antiClip, vm::toggleAntiClip)
                BandChips(bands, index, vm::select)
                BandPanel(
                    index = index,
                    band = bands[index],
                    onEdit = { vm.editBand(index, it) },
                    onCommit = { vm.commitBand(index, it) },
                    onFinished = vm::endDrag,
                )
                PreampRow(
                    state = s,
                    onPreamp = vm::setPreamp,
                    onPreampFinished = vm::endPreamp,
                    onAutoGain = vm::autoGain,
                    onBypass = vm::toggleBypass,
                )
            }
        }
    }

    if (showConnect) {
        ConnectDialog(
            found = discovered,
            onConnect = { host, port ->
                vm.connect(host, port)
                showConnect = false
            },
            onDismiss = { showConnect = false },
        )
    }

    if (showSavePreset) {
        SavePresetDialog(
            existing = presets,
            onSave = {
                vm.savePreset(it)
                showSavePreset = false
            },
            onDismiss = { showSavePreset = false },
        )
    }

    presetToDelete?.let { name ->
        AlertDialog(
            onDismissRequest = { presetToDelete = null },
            title = { Text("Preset löschen?") },
            text = { Text("„$name“ wird auf dem Tiny gelöscht.") },
            confirmButton = {
                TextButton(onClick = {
                    vm.deletePreset(name)
                    presetToDelete = null
                }) { Text("Löschen") }
            },
            dismissButton = { TextButton(onClick = { presetToDelete = null }) { Text("Abbrechen") } },
        )
    }
}

@Composable
private fun TopBar(connection: Connection, hasState: Boolean, onConnect: () -> Unit, onReset: () -> Unit) {
    val (label, color) = when (connection) {
        is Connection.Connected -> connection.target to Color(0xFF66BB6A)
        is Connection.Connecting -> "Verbinde …" to Color(0xFFFFCA28)
        Connection.Disconnected -> "Nicht verbunden" to Color(0xFF6B757E)
    }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("TinyEQ", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Spacer(Modifier.weight(1f))
        AssistChip(
            onClick = onConnect,
            label = { Text(label, maxLines = 1) },
            leadingIcon = { Box(Modifier.size(8.dp).background(color, CircleShape)) },
        )
        TextButton(onClick = onReset, enabled = hasState) { Text("Reset") }
    }
}

/** Tippen lädt, lange drücken öffnet Überschreiben/Löschen. */
@Composable
private fun PresetStrip(
    presets: List<String>,
    active: String?,
    onLoad: (String) -> Unit,
    onOverwrite: (String) -> Unit,
    onDelete: (String) -> Unit,
    onSaveNew: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (name in presets) {
            PresetChip(
                name = name,
                active = name == active,
                onLoad = { onLoad(name) },
                onOverwrite = { onOverwrite(name) },
                onDelete = { onDelete(name) },
            )
        }
        AssistChip(onClick = onSaveNew, label = { Text("+ Speichern") })
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PresetChip(
    name: String,
    active: Boolean,
    onLoad: () -> Unit,
    onOverwrite: () -> Unit,
    onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val primary = MaterialTheme.colorScheme.primary
    val shape = RoundedCornerShape(8.dp)
    Box {
        Box(
            Modifier
                .height(32.dp)
                .background(if (active) primary else Color.Transparent, shape)
                .border(1.dp, if (active) primary else MaterialTheme.colorScheme.onSurfaceVariant, shape)
                .combinedClickable(onClick = onLoad, onLongClick = { menu = true })
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                name,
                color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
            )
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(
                text = { Text("Mit aktuellen Werten überschreiben") },
                onClick = {
                    menu = false
                    onOverwrite()
                },
            )
            DropdownMenuItem(
                text = { Text("Löschen") },
                onClick = {
                    menu = false
                    onDelete()
                },
            )
        }
    }
}

@Composable
private fun SavePresetDialog(existing: List<String>, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    val trimmed = name.trim()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Preset speichern") },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { if (it.length <= MAX_PRESET_NAME) name = it },
                    label = { Text("Name") },
                    singleLine = true,
                )
                if (trimmed in existing) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Überschreibt das vorhandene Preset „$trimmed“.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(enabled = trimmed.isNotEmpty(), onClick = { onSave(trimmed) }) { Text("Speichern") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}

@Composable
private fun Waiting(connection: Connection, modifier: Modifier, onConnect: () -> Unit) {
    Column(
        modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (connection !is Connection.Disconnected) CircularProgressIndicator()
        Spacer(Modifier.height(16.dp))
        Text(
            if (connection is Connection.Disconnected) "Suche TinyEQ im WLAN …" else "Verbinde mit dem Tiny …",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))
        Button(onClick = onConnect) { Text("Verbinden …") }
    }
}

@Composable
private fun LevelMeter(
    meters: ServerEvent.Meters?,
    clipping: Boolean,
    antiClip: Boolean,
    onAntiClip: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            for (ch in 0..1) MeterBar(meters?.peakDb?.getOrNull(ch) ?: -120f)
        }
        Spacer(Modifier.width(10.dp))
        Box(
            Modifier
                .size(10.dp)
                .background(if (clipping) ClipColor else ClipColor.copy(alpha = 0.15f), CircleShape),
        )
        Spacer(Modifier.width(4.dp))
        Text("CLIP", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(10.dp))
        FilterChip(selected = antiClip, onClick = onAntiClip, label = { Text("Anti-Clip") })
    }
}

@Composable
private fun MeterBar(db: Float) {
    val level by animateFloatAsState(((db + 60f) / 60f).coerceIn(0f, 1f), tween(80), label = "level")
    val track = MaterialTheme.colorScheme.surfaceVariant
    Canvas(Modifier.fillMaxWidth().height(5.dp)) {
        val radius = CornerRadius(size.height / 2)
        drawRoundRect(track, cornerRadius = radius)
        drawRoundRect(
            Brush.horizontalGradient(
                0f to Color(0xFF66BB6A),
                0.75f to Color(0xFFFFCA28),
                1f to ClipColor,
            ),
            size = Size(size.width * level, size.height),
            cornerRadius = radius,
        )
    }
}

/**
 * Auswahl, welcher Kanal bearbeitet wird. Bei „L + R“ gehen Änderungen an beide Kanäle;
 * sind die Kanäle verschieden, überschreibt eine Änderung dort das Band auf beiden Seiten.
 */
@Composable
private fun ChannelRow(
    mode: ChannelMode,
    linked: Boolean,
    onMode: (ChannelMode) -> Unit,
    onCopy: (Channel) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (m in ChannelMode.entries) {
                FilterChip(
                    selected = mode == m,
                    onClick = { onMode(m) },
                    label = { Text(m.label) },
                )
            }
            val channel = mode.channel
            if (channel != null) {
                TextButton(onClick = { onCopy(channel) }, enabled = !linked) {
                    Text("${channel.label} → ${channel.other.label} kopieren")
                }
            }
        }
        if (mode == ChannelMode.BOTH && !linked) {
            Text(
                "L und R sind verschieden – Änderungen hier setzen das Band auf beiden Kanälen gleich. Angezeigt: L.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 4.dp),
            )
        }
    }
}

@Composable
private fun BandChips(bands: List<Band>, selected: Int, onSelect: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        bands.forEachIndexed { i, band ->
            val color = bandColor(i).copy(alpha = if (band.enabled) 1f else 0.35f)
            Box(
                Modifier
                    .size(32.dp)
                    .background(if (i == selected) color else color.copy(alpha = 0.18f), CircleShape)
                    .border(1.dp, color, CircleShape)
                    .clickable { onSelect(i) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "${i + 1}",
                    color = if (i == selected) Color.Black else color,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

@Composable
private fun BandPanel(
    index: Int,
    band: Band,
    onEdit: (Band) -> Unit,
    onCommit: (Band) -> Unit,
    onFinished: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Band ${index + 1}",
                color = bandColor(index),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.weight(1f))
            Text("An", style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.width(8.dp))
            Switch(checked = band.enabled, onCheckedChange = { onCommit(band.copy(enabled = it)) })
        }
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (type in BandType.entries) {
                FilterChip(
                    selected = band.type == type,
                    onClick = { onCommit(band.copy(type = type)) },
                    label = { Text(type.label) },
                )
            }
        }
        ParamSlider(
            label = "Frequenz",
            value = formatFreq(band.freq),
            position = logPosition(band.freq, MIN_FREQ, MAX_FREQ),
            onPosition = { onEdit(band.copy(freq = logValue(it, MIN_FREQ, MAX_FREQ))) },
            onFinished = onFinished,
        )
        ParamSlider(
            label = "Gain",
            value = "%+.1f dB".format(band.gain),
            position = (band.gain + GAIN_RANGE) / (2 * GAIN_RANGE),
            onPosition = { onEdit(band.copy(gain = it * 2 * GAIN_RANGE - GAIN_RANGE)) },
            onFinished = onFinished,
            enabled = band.type.hasGain,
        )
        ParamSlider(
            label = "Q",
            value = "%.2f".format(band.q),
            position = logPosition(band.q, MIN_Q, MAX_Q),
            onPosition = { onEdit(band.copy(q = logValue(it, MIN_Q, MAX_Q))) },
            onFinished = onFinished,
        )
    }
}

@Composable
private fun ParamSlider(
    label: String,
    value: String,
    position: Float,
    onPosition: (Float) -> Unit,
    onFinished: () -> Unit,
    enabled: Boolean = true,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(72.dp), style = MaterialTheme.typography.bodyMedium)
        Slider(
            value = position,
            onValueChange = onPosition,
            onValueChangeFinished = onFinished,
            enabled = enabled,
            modifier = Modifier.weight(1f),
        )
        Text(
            value,
            Modifier.width(80.dp),
            textAlign = TextAlign.End,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun PreampRow(
    state: EqState,
    onPreamp: (Float) -> Unit,
    onPreampFinished: () -> Unit,
    onAutoGain: () -> Unit,
    onBypass: () -> Unit,
) {
    val suggested = remember(state.channels) { state.suggestedPreamp() }
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Preamp", Modifier.width(72.dp), style = MaterialTheme.typography.bodyMedium)
            Slider(
                value = state.preamp,
                onValueChange = onPreamp,
                onValueChangeFinished = onPreampFinished,
                valueRange = -GAIN_RANGE..GAIN_RANGE,
                modifier = Modifier.weight(1f),
            )
            Text(
                "%+.1f dB".format(state.preamp),
                Modifier.width(80.dp),
                textAlign = TextAlign.End,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onAutoGain, modifier = Modifier.weight(1f)) {
                Text("Auto-Gain %+.1f dB".format(suggested))
            }
            if (state.bypass) {
                Button(onClick = onBypass, modifier = Modifier.weight(1f)) { Text("Bypass an") }
            } else {
                OutlinedButton(onClick = onBypass, modifier = Modifier.weight(1f)) { Text("Bypass") }
            }
        }
    }
}

@Composable
private fun ConnectDialog(found: List<TinyHost>, onConnect: (String, Int) -> Unit, onDismiss: () -> Unit) {
    var manual by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Mit TinyEQ verbinden") },
        text = {
            Column {
                if (found.isEmpty()) {
                    Text("Suche im WLAN …", color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    for (host in found) {
                        TextButton(onClick = { onConnect(host.host, host.port) }) {
                            Text("${host.name}  (${host.host})")
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = manual,
                    onValueChange = { manual = it },
                    label = { Text("IP oder Hostname[:Port]") },
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = manual.isNotBlank(),
                onClick = {
                    val (host, port) = parseHost(manual)
                    onConnect(host, port)
                },
            ) { Text("Verbinden") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}

private fun parseHost(input: String): Pair<String, Int> {
    val text = input.trim()
    val colon = text.lastIndexOf(':')
    // Genau ein Doppelpunkt: host:port. Mehrere: IPv6-Adresse ohne Port.
    return if (colon > 0 && text.indexOf(':') == colon) {
        text.substring(0, colon) to (text.substring(colon + 1).toIntOrNull() ?: DEFAULT_PORT)
    } else {
        text to DEFAULT_PORT
    }
}

private fun formatFreq(freq: Float) =
    if (freq >= 1000f) "%.2f kHz".format(freq / 1000f) else "%.0f Hz".format(freq)

private fun logPosition(value: Float, min: Float, max: Float) = ln(value / min) / ln(max / min)

private fun logValue(position: Float, min: Float, max: Float) = min * exp(position * ln(max / min))
