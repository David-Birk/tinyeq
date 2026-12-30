package com.tinyeq.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.tinyeq.AppUpdate
import com.tinyeq.Band
import com.tinyeq.BandType
import com.tinyeq.BuildConfig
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
import com.tinyeq.UpdatePhase
import com.tinyeq.coeffs
import com.tinyeq.isNewer
import com.tinyeq.suggestedPreamp
import java.time.LocalDate
import kotlin.math.exp
import kotlin.math.ln
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun EqScreen(vm: EqViewModel) {
    val connection by vm.connection.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val meters by vm.meters.collectAsStateWithLifecycle()
    val clipping by vm.clipping.collectAsStateWithLifecycle()
    val selected by vm.selected.collectAsStateWithLifecycle()
    val hosts by vm.hosts.collectAsStateWithLifecycle()
    val currentHost by vm.currentHost.collectAsStateWithLifecycle()
    val pendingImport by vm.pendingImport.collectAsStateWithLifecycle()
    val presets by vm.presets.collectAsStateWithLifecycle()
    val activePreset by vm.activePreset.collectAsStateWithLifecycle()
    val mode by vm.mode.collectAsStateWithLifecycle()
    val legacy by vm.legacy.collectAsStateWithLifecycle()
    val appUpdate by vm.appUpdate.collectAsStateWithLifecycle()
    val daemon by vm.daemon.collectAsStateWithLifecycle()
    var showUpdate by rememberSaveable { mutableStateOf(false) }
    val latest = appUpdate.latest
    val appOutdated = latest != null && isNewer(latest, BuildConfig.VERSION_NAME)
    // Verbunden, aber ohne Versionsangabe: Daemon von vor 0.3.0.
    val daemonOutdated = latest != null && connection is Connection.Connected && state != null &&
        daemon.let { it == null || isNewer(latest, it.version) }
    var showConnect by remember { mutableStateOf(false) }
    var showPresets by remember { mutableStateOf(false) }
    var showMeasure by rememberSaveable { mutableStateOf(false) }
    val measure by vm.measuring.state.collectAsStateWithLifecycle()
    val beforeMeasured by vm.beforeMeasured.collectAsStateWithLifecycle()
    var pinDismissed by remember(currentHost?.name) { mutableStateOf(false) }
    val needsPin = connection as? Connection.NeedsPin
    // Das zuletzt eingestellte Preset; weicht der Zustand davon ab, lässt es sich direkt aktualisieren.
    var lastPreset by rememberSaveable(currentHost?.name) { mutableStateOf<String?>(null) }
    LaunchedEffect(activePreset) { activePreset?.let { lastPreset = it } }
    val editedPreset = lastPreset.takeIf { activePreset == null && it in presets }
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        vm.messages.collect { snackbar.showSnackbar(it) }
    }

    val saveBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let(vm::writeBackup)
    }
    // Dateimanager kennen den Typ von .json oft nicht, geprüft wird der Inhalt.
    val openBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(vm::readBackup)
    }
    LaunchedEffect(Unit) {
        vm.backupReady.collect {
            saveBackup.launch("tinyeq-presets-${vm.currentHost.value?.name.orEmpty()}-${LocalDate.now()}.json")
        }
    }

    // Ohne Tastatur: Die gehört zum Preset-Blatt, die Seite dahinter soll stehen bleiben.
    val insets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    Box(Modifier.fillMaxSize().scene()) {
        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(insets).padding(horizontal = 12.dp)) {
            // Auf niedrigen Displays (Querformat, kleine Handys) scrollen statt die Kurve zu quetschen.
            val low = maxHeight < (if (legacy) 800.dp else 700.dp)
            Column(
                if (low) Modifier.verticalScroll(rememberScrollState()) else Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val curveSize = if (low) Modifier.height(240.dp) else Modifier.weight(1f)
                TopBar(
                    connection = connection,
                    hosts = hosts,
                    current = currentHost,
                    state = state,
                    legacy = legacy,
                    onLegacy = vm::toggleLegacy,
                    onHost = vm::connect,
                    onManageHosts = { showConnect = true },
                    onBypass = vm::toggleBypass,
                    onAutoRaise = vm::toggleAutoRaise,
                    onMeasure = if (measure.inputs.isEmpty()) null else ({ showMeasure = true }),
                    onReset = vm::reset,
                )

                if (appOutdated || daemonOutdated) {
                    GlassButton(
                        "Update auf $latest verfügbar",
                        { showUpdate = true },
                        Modifier.fillMaxWidth(),
                        active = true,
                    )
                }

                val s = state
                if (s == null || connection is Connection.NeedsPin || connection is Connection.Untrusted) {
                    Waiting(connection, curveSize, onPin = { pinDismissed = false }, onPairAgain = vm::pairAgain) { showConnect = true }
                } else {
                    val bands = s.bands(mode.shown)
                    val index = selected.coerceIn(0, bands.lastIndex)
                    if (legacy) {
                        PresetStrip(presets, activePreset, vm::loadPreset) { showPresets = true }
                        ChannelRow(mode, s.linked, vm::setMode, vm::copyChannel)
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PresetMenu(
                                presets = presets,
                                active = activePreset,
                                edited = editedPreset,
                                onLoad = vm::loadPreset,
                                onManage = { showPresets = true },
                                modifier = Modifier.weight(1f),
                            )
                            if (activePreset == null) GlassButton("Sichern", { showPresets = true }, Modifier.height(44.dp), active = true)
                            ChannelMenu(mode, s.linked, vm::setMode, vm::copyChannel)
                        }
                    }
                    GlassCard(curveSize, PaddingValues(10.dp)) {
                        if (mode == ChannelMode.BOTH && !s.linked) {
                            Text(
                                "L und R sind verschieden. Änderungen setzen das Band auf beiden gleich. Angezeigt: L.",
                                Modifier.padding(horizontal = 4.dp),
                                color = Muted,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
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
                        LevelMeter(meters, clipping)
                    }
                    if (legacy) BandChips(bands, index, vm::select)
                    BandPanel(
                        band = bands[index],
                        index = index,
                        onEdit = { vm.editBand(index, it) },
                        onCommit = { vm.commitBand(index, it) },
                        onFinished = vm::endDrag,
                    )
                    if (legacy) {
                        LegacyOutput(s, vm::setPreamp, vm::endPreamp, vm::autoGain, vm::toggleAntiClip, vm::toggleBypass)
                    } else {
                        OutputPanel(
                            state = s,
                            onPreamp = vm::setPreamp,
                            onPreampFinished = vm::endPreamp,
                            onAutoGain = vm::autoGain,
                            onAntiClip = vm::toggleAntiClip,
                        )
                    }
                    Spacer(Modifier.height(0.dp))
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).windowInsetsPadding(insets))
    }

    if (showConnect) {
        HostsDialog(
            hosts = hosts,
            unprotected = connection is Connection.Connected && state != null && daemon?.pin != true,
            onConnect = {
                vm.connect(it)
                showConnect = false
            },
            onRemove = vm::removeHost,
            onDismiss = { showConnect = false },
        )
    }

    if (needsPin != null && !pinDismissed) {
        PinDialog(currentHost?.name ?: needsPin.target, needsPin.error, vm::pair) { pinDismissed = true }
    }

    if (showUpdate && latest != null) {
        UpdateSheet(
            latest = latest,
            app = appUpdate,
            appOutdated = appOutdated,
            daemon = daemon,
            daemonOutdated = daemonOutdated,
            connected = connection is Connection.Connected,
            playing = (meters?.peakDb?.maxOrNull() ?: -120f) > -70f,
            onApp = vm::updateApp,
            onDaemon = vm::updateDaemon,
            onDismiss = { showUpdate = false },
        )
    }

    if (showMeasure && state != null) {
        MeasureSheet(
            state = measure,
            measuring = vm.measuring,
            applied = beforeMeasured != null,
            onApply = vm::applyMeasured,
            onUndo = vm::undoMeasured,
            onDismiss = {
                vm.measuring.stop()
                showMeasure = false
            },
        )
    }

    if (showPresets) {
        PresetSheet(
            presets = presets,
            active = activePreset,
            edited = editedPreset,
            onLoad = vm::loadPreset,
            onSave = vm::savePreset,
            onDelete = vm::deletePreset,
            onExport = {
                showPresets = false
                vm.exportPresets()
            },
            onImport = {
                showPresets = false
                openBackup.launch(arrayOf("*/*"))
            },
            onDismiss = { showPresets = false },
        )
    }

    pendingImport?.let { ImportDialog(it.keys, presets, vm::finishImport) }
}

/** [state] ist null, solange noch nichts vom Rechner da ist. */
@Composable
private fun TopBar(
    connection: Connection,
    hosts: List<TinyHost>,
    current: TinyHost?,
    state: EqState?,
    legacy: Boolean,
    onLegacy: () -> Unit,
    onHost: (TinyHost) -> Unit,
    onManageHosts: () -> Unit,
    onBypass: () -> Unit,
    onAutoRaise: () -> Unit,
    /** Null, solange am Rechner kein Interface mit Eingang hängt. */
    onMeasure: (() -> Unit)?,
    onReset: () -> Unit,
) {
    val (label, color) = when (connection) {
        is Connection.Connected -> (current?.name ?: connection.target) to Color(0xFF30D158)
        is Connection.Connecting -> "Verbinde mit ${current?.name ?: connection.target} …" to Color(0xFFFFD426)
        is Connection.NeedsPin -> "${current?.name ?: connection.target}: PIN nötig" to Color(0xFFFFD426)
        is Connection.Untrusted -> "${current?.name ?: connection.target}: nicht erkannt" to ClipColor
        Connection.Disconnected -> "Nicht verbunden" to Muted
    }
    Row(
        Modifier.fillMaxWidth().padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Titel und Verbindung zusammen öffnen die Liste der Rechner.
        var open by remember { mutableStateOf(false) }
        Box(Modifier.weight(1f)) {
            Column(
                Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(onClickLabel = "Rechner wählen", role = Role.DropdownList) { open = true }
                    .padding(horizontal = 6.dp, vertical = 4.dp),
            ) {
                Text("TinyEQ", color = Ink, fontSize = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(7.dp).background(color, CircleShape))
                    Text(
                        label,
                        color = Muted,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text("▾", color = Muted, style = MaterialTheme.typography.bodySmall)
                }
            }
            GlassMenu(open, { open = false }) { close ->
                for (host in hosts) {
                    ChoiceItem(host.name, selected = host == current) {
                        close()
                        onHost(host)
                    }
                }
                if (hosts.isNotEmpty()) HorizontalDivider(color = GridColor)
                ChoiceItem("Rechner hinzufügen & verwalten …") {
                    close()
                    onManageHosts()
                }
            }
        }
        if (state != null) {
            // Im Legacy-Design liegt Bypass wieder unten beim Preamp.
            if (!legacy) GlassButton("Bypass", onBypass, Modifier.semantics { selected = state.bypass }, active = state.bypass)
            DotsMenu("Mehr") { close ->
                ChoiceItem("Legacy-Design", selected = legacy) {
                    close()
                    onLegacy()
                }
                if (onMeasure != null) {
                    ChoiceItem("Einmessen …") {
                        close()
                        onMeasure()
                    }
                    HorizontalDivider(color = GridColor)
                }
                if (state.autoRaise != null) {
                    // Bleibt offen, damit man den neuen Stand sieht.
                    ChoiceItem(
                        if (state.antiClip) "Auto-Lauter" else "Auto-Lauter (braucht Anti-Clip)",
                        selected = state.autoRaise,
                        onClick = onAutoRaise,
                    )
                    HorizontalDivider(color = GridColor)
                }
                DropdownMenuItem(
                    text = { Text("Alles zurücksetzen", color = ClipColor) },
                    onClick = {
                        close()
                        onReset()
                    },
                )
            }
        }
    }
}

/** Zeigt das eingestellte Preset; ein blauer Punkt heißt: seitdem geändert. */
@Composable
private fun PresetMenu(
    presets: List<String>,
    active: String?,
    edited: String?,
    onLoad: (String) -> Unit,
    onManage: () -> Unit,
    modifier: Modifier = Modifier,
) {
    GlassDropdown(
        label = active ?: edited ?: "Preset wählen",
        description = "Preset" + if (edited != null) ", geändert" else "",
        dot = edited != null,
        fill = true,
        modifier = modifier,
    ) { close ->
        for (name in presets) {
            ChoiceItem(name, selected = name == active) {
                close()
                onLoad(name)
            }
        }
        if (presets.isNotEmpty()) HorizontalDivider(color = GridColor)
        ChoiceItem("Sichern & verwalten …") {
            close()
            onManage()
        }
    }
}

/**
 * Welcher Kanal bearbeitet wird. Bei „L + R“ gehen Änderungen an beide Kanäle;
 * sind die Kanäle verschieden, überschreibt eine Änderung dort das Band auf beiden Seiten.
 */
@Composable
private fun ChannelMenu(
    mode: ChannelMode,
    linked: Boolean,
    onMode: (ChannelMode) -> Unit,
    onCopy: (Channel) -> Unit,
) {
    GlassDropdown(label = mode.label, description = "Kanal") { close ->
        for (m in ChannelMode.entries) {
            ChoiceItem(m.label, selected = m == mode) {
                close()
                onMode(m)
            }
        }
        val from = mode.channel
        if (from != null && !linked) {
            HorizontalDivider(color = GridColor)
            ChoiceItem("${from.label} → ${from.other.label} kopieren") {
                close()
                onCopy(from)
            }
        }
    }
}

@Composable
internal fun ChoiceItem(text: String, selected: Boolean = false, onClick: () -> Unit) {
    DropdownMenuItem(
        text = {
            Text(
                text,
                color = if (selected) AccentLight else Ink,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        onClick = onClick,
        modifier = Modifier.semantics { this.selected = selected },
        trailingIcon = if (selected) ({ Text("✓", color = AccentLight) }) else null,
    )
}

/** Updates für App und Daemon, einzeln auszulösen. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UpdateSheet(
    latest: String,
    app: AppUpdate,
    appOutdated: Boolean,
    daemon: ServerEvent.Daemon?,
    daemonOutdated: Boolean,
    connected: Boolean,
    playing: Boolean,
    onApp: () -> Unit,
    onDaemon: () -> Unit,
    onDismiss: () -> Unit,
) {
    val busy = daemon?.update == UpdatePhase.RUNNING || daemon?.update == UpdatePhase.RESTARTING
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
            Text("Update auf $latest", color = Ink, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            UpdateCard(
                title = "Rechner",
                detail = when {
                    !connected -> "Nicht verbunden"
                    daemon == null -> "Version zu alt für Updates aus der App. Einmal von Hand aktualisieren."
                    daemonOutdated -> "Installiert: ${daemon.version}"
                    else -> "${daemon.version} ist aktuell"
                },
                error = daemon?.error,
                warning = if (daemon != null && daemonOutdated) {
                    (if (playing) "Es läuft gerade Musik. " else "") +
                        "Beim Neustart setzt der Ton kurz aus. Wiedergabe anhalten und Verstärker ausschalten."
                } else {
                    null
                },
                button = if (busy) "Läuft …" else "Installieren",
                enabled = connected && daemon != null && daemonOutdated && !busy,
                onClick = onDaemon,
            )
            UpdateCard(
                title = "App",
                detail = "Installiert: ${BuildConfig.VERSION_NAME}" + if (appOutdated) "" else ", aktuell",
                error = app.error,
                warning = null,
                button = app.progress?.let { "%.0f %%".format(it * 100) } ?: "Installieren",
                enabled = appOutdated && app.progress == null,
                onClick = onApp,
            )
        }
    }
}

@Composable
private fun UpdateCard(
    title: String,
    detail: String,
    error: String?,
    warning: String?,
    button: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    GlassCard {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, color = Ink, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(detail, color = Muted, style = MaterialTheme.typography.bodyMedium)
            }
            GlassButton(button, onClick, active = enabled, enabled = enabled)
        }
        for ((text, color) in listOf(warning to Color(0xFFFFD426), error to ClipColor)) {
            if (text != null) {
                Text(text, Modifier.padding(top = 8.dp), color = color, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/** Alle Presets: neu speichern, laden, ersetzen, löschen. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PresetSheet(
    presets: List<String>,
    active: String?,
    edited: String?,
    onLoad: (String) -> Unit,
    onSave: (String) -> Unit,
    onDelete: (String) -> Unit,
    onExport: () -> Unit,
    onImport: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    fun close() {
        scope.launch { sheet.hide() }.invokeOnCompletion { onDismiss() }
    }
    var name by rememberSaveable { mutableStateOf("") }
    /** Rückfrage in der Zeile: Name und ob gelöscht (sonst ersetzt) wird. */
    var confirm by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    val trimmed = name.trim()
    fun saveNew() {
        // Einen vorhandenen Namen nicht still überschreiben, sondern unten in der Zeile nachfragen.
        if (trimmed in presets) {
            confirm = trimmed to false
        } else if (trimmed.isNotEmpty()) {
            onSave(trimmed)
            close()
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheet,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = Ink,
    ) {
        Column(
            Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Presets", color = Ink, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            if (edited != null) {
                GlassButton(
                    "„$edited“ aktualisieren",
                    onClick = {
                        onSave(edited)
                        close()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    active = true,
                )
            }
            Row(
                Modifier.fillMaxWidth().glass(CircleShape).padding(start = 18.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicTextField(
                    value = name,
                    onValueChange = { if (it.length <= MAX_PRESET_NAME) name = it },
                    modifier = Modifier.weight(1f).semantics { contentDescription = "Name für neues Preset" },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = Ink),
                    cursorBrush = SolidColor(AccentLight),
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { saveNew() }),
                    decorationBox = { field ->
                        if (name.isEmpty()) {
                            Text("Als neues Preset …", color = Muted, style = MaterialTheme.typography.bodyLarge)
                        }
                        field()
                    },
                )
                GlassButton("Sichern", ::saveNew, active = trimmed.isNotEmpty(), enabled = trimmed.isNotEmpty())
            }
            if (presets.isNotEmpty()) {
                GlassCard(Modifier.weight(1f, fill = false), PaddingValues(vertical = 4.dp)) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        for (preset in presets) {
                            val asked = confirm?.takeIf { it.first == preset }
                            PresetRow(
                                name = preset,
                                active = preset == active,
                                deleting = asked?.second,
                                onLoad = {
                                    onLoad(preset)
                                    close()
                                },
                                onAsk = { delete -> confirm = preset to delete },
                                onCancel = { confirm = null },
                                onConfirm = {
                                    confirm = null
                                    if (asked?.second == true) {
                                        onDelete(preset)
                                    } else {
                                        onSave(preset)
                                        close()
                                    }
                                },
                            )
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GlassButton("Exportieren …", onExport, Modifier.weight(1f), enabled = presets.isNotEmpty())
                GlassButton("Importieren …", onImport, Modifier.weight(1f))
            }
            Text(
                "Die Presets liegen auf dem Rechner, nicht in der App. Exportieren sichert sie zusätzlich als Datei.",
                color = Muted,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

/** Einmalig je Rechner; danach meldet sich die App mit ihrem eigenen Schlüssel an. */
@Composable
private fun PinDialog(host: String, error: String?, onPair: (String) -> Unit, onDismiss: () -> Unit) {
    var pin by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("PIN für $host") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Nur einmal nötig. Gesetzt wird sie am Rechner mit „tinyeq pin“.", color = Muted)
                OutlinedTextField(
                    value = pin,
                    onValueChange = { text -> pin = text.filter { it in '0'..'9' }.take(12) },
                    label = { Text("PIN") },
                    singleLine = true,
                    isError = error != null,
                    supportingText = error?.let { { Text(it) } },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                )
            }
        },
        confirmButton = { TextButton(enabled = pin.length >= 6, onClick = { onPair(pin) }) { Text("Koppeln") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Später") } },
    )
}

/** Zeigt vor dem Einspielen, welche Presets dabei ersetzt werden. */
@Composable
private fun ImportDialog(names: Set<String>, existing: List<String>, onFinish: (Boolean) -> Unit) {
    val replaced = existing.filter { it in names }
    AlertDialog(
        onDismissRequest = { onFinish(false) },
        title = { Text("${names.size} Presets importieren?") },
        text = {
            Text(if (replaced.isEmpty()) names.joinToString() else "Wird ersetzt: " + replaced.joinToString())
        },
        confirmButton = { TextButton(onClick = { onFinish(true) }) { Text("Importieren") } },
        dismissButton = { TextButton(onClick = { onFinish(false) }) { Text("Abbrechen") } },
    )
}

/** [deleting]: null = normal, sonst Rückfrage zum Löschen (true) oder Ersetzen (false). */
@Composable
private fun PresetRow(
    name: String,
    active: Boolean,
    deleting: Boolean?,
    onLoad: () -> Unit,
    onAsk: (delete: Boolean) -> Unit,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = deleting == null, onClickLabel = "Laden", onClick = onLoad)
            .semantics { selected = active }
            .heightIn(min = 52.dp)
            .padding(start = 18.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            name,
            Modifier.weight(1f),
            color = if (active) AccentLight else Ink,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (deleting == null) {
            if (!active) TextButton(onClick = { onAsk(false) }) { Text("Ersetzen", color = Muted) }
            TextButton(onClick = { onAsk(true) }) { Text("Löschen", color = Muted) }
        } else {
            TextButton(onClick = onCancel) { Text("Abbrechen", color = Muted) }
            TextButton(onClick = onConfirm) {
                Text(if (deleting) "Wirklich löschen" else "Wirklich ersetzen", color = ClipColor)
            }
        }
    }
}

@Composable
private fun Waiting(
    connection: Connection,
    modifier: Modifier,
    onPin: () -> Unit,
    onPairAgain: () -> Unit,
    onConnect: () -> Unit,
) {
    Column(
        modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (connection is Connection.Connecting || connection is Connection.Connected) CircularProgressIndicator()
        Spacer(Modifier.height(16.dp))
        Text(
            when (connection) {
                Connection.Disconnected -> "Suche TinyEQ im WLAN …"
                is Connection.NeedsPin -> "Dieser Rechner ist mit einer PIN geschützt."
                is Connection.Untrusted ->
                    "Hier antwortet nicht der Rechner, mit dem du gekoppelt bist. Kopple nur neu, wenn du TinyEQ dort neu eingerichtet hast."
                else -> "Verbinde mit dem Rechner …"
            },
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        when (connection) {
            is Connection.NeedsPin -> GlassButton("PIN eingeben", onPin, active = true)
            is Connection.Untrusted -> GlassButton("Neu koppeln", onPairAgain, active = true)
            else -> GlassButton("Verbinden …", onConnect, active = true)
        }
    }
}

private const val METER_MIN_DB = -60f
private val METER_LABELS = listOf(-48, -36, -24, -12, 0)

@Composable
private fun LevelMeter(meters: ServerEvent.Meters?, clipping: Boolean) {
    Row(
        Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            for (ch in Channel.entries) {
                val db = meters?.peakDb?.getOrNull(ch.index) ?: -120f
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(ch.label, Modifier.width(10.dp), color = Muted, style = MeterStyle)
                    MeterBar(db, Modifier.weight(1f))
                    Text(
                        formatPeak(readablePeak(db)),
                        Modifier.width(METER_VALUE_WIDTH),
                        color = Ink,
                        textAlign = TextAlign.End,
                        style = MeterStyle,
                        maxLines = 1,
                    )
                }
            }
            MeterScale(Modifier.fillMaxWidth().padding(start = 18.dp, end = METER_VALUE_WIDTH + 8.dp).height(12.dp))
        }
        Text(
            "Clip",
            Modifier
                .background(if (clipping) ClipColor else Color(0x1FFFFFFF), CircleShape)
                .padding(horizontal = 8.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            color = if (clipping) Color.White else Muted,
        )
    }
}

private val METER_VALUE_WIDTH = 58.dp

// Gleich breite Ziffern, damit beim Messen nichts zappelt.
private val MeterStyle = TextStyle(fontSize = 11.sp, lineHeight = 15.sp, fontFeatureSettings = "tnum")

/** Lautester Wert der letzten halben Sekunde; 20 Werte pro Sekunde könnte niemand lesen. */
@Composable
private fun readablePeak(db: Float): Float {
    val latest by rememberUpdatedState(db)
    var shown by remember { mutableFloatStateOf(db) }
    LaunchedEffect(Unit) {
        while (true) {
            var peak = latest
            repeat(10) {
                delay(50)
                peak = maxOf(peak, latest)
            }
            shown = peak
        }
    }
    return shown
}

private fun formatPeak(db: Float) = if (db <= METER_MIN_DB) "−∞ dB" else "%.1f dB".format(db)

@Composable
private fun MeterScale(modifier: Modifier) {
    val measurer = rememberTextMeasurer()
    Canvas(modifier) {
        for (db in METER_LABELS) {
            val text = measurer.measure(db.toString(), TextStyle(color = LabelColor, fontSize = 9.sp, lineHeight = 11.sp))
            val x = size.width * (db - METER_MIN_DB) / -METER_MIN_DB - text.size.width / 2f
            drawText(text, topLeft = Offset(x, 0f))
        }
    }
}

@Composable
private fun MeterBar(db: Float, modifier: Modifier = Modifier) {
    val level by animateFloatAsState(((db - METER_MIN_DB) / -METER_MIN_DB).coerceIn(0f, 1f), tween(80), label = "level")
    val track = Color(0x24FFFFFF)
    Canvas(modifier.height(6.dp)) {
        val radius = CornerRadius(size.height / 2)
        drawRoundRect(track, cornerRadius = radius)
        drawRoundRect(
            // Feste Skala: Die Farbe gehört zum Pegel, nicht zur Balkenlänge.
            Brush.horizontalGradient(
                0f to Accent,
                0.7f to AccentLight,
                0.88f to Color(0xFFFFD426),
                1f to ClipColor,
                endX = size.width,
            ),
            size = Size(size.width * level, size.height),
            cornerRadius = radius,
        )
    }
}

@Composable
private fun BandPanel(
    band: Band,
    index: Int,
    onEdit: (Band) -> Unit,
    onCommit: (Band) -> Unit,
    onFinished: () -> Unit,
) {
    val color = bandColor(index)
    GlassCard(padding = PaddingValues(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            // Dieselbe Farbe wie der Punkt in der Kurve.
            Box(Modifier.size(12.dp).background(color, CircleShape))
            Text(
                "Band ${index + 1}",
                Modifier.weight(1f),
                color = Ink,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            GlassSwitch(band.enabled, { onCommit(band.copy(enabled = it)) }, "Band ${index + 1} an", color)
        }
        Segmented(
            BandType.entries,
            band.type,
            { onCommit(band.copy(type = it)) },
            Modifier.fillMaxWidth(),
            height = 50.dp,
            radius = 16.dp,
        ) { type, tint ->
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                FilterGlyph(type, if (type == band.type) color else tint)
                Text(type.label, color = tint, fontSize = 10.sp, lineHeight = 13.sp, letterSpacing = 0.sp, maxLines = 1)
            }
        }
        Spacer(Modifier.height(4.dp))
        ParamSlider(
            label = "Frequenz",
            value = formatFreq(band.freq),
            position = logPosition(band.freq, MIN_FREQ, MAX_FREQ),
            onPosition = { onEdit(band.copy(freq = logValue(it, MIN_FREQ, MAX_FREQ))) },
            onFinished = onFinished,
            color = color,
        )
        ParamSlider(
            label = "Gain",
            value = "%+.1f dB".format(band.gain),
            position = (band.gain + GAIN_RANGE) / (2 * GAIN_RANGE),
            onPosition = { onEdit(band.copy(gain = it * 2 * GAIN_RANGE - GAIN_RANGE)) },
            onFinished = onFinished,
            color = color,
            origin = 0.5f,
            enabled = band.type.hasGain,
        )
        ParamSlider(
            label = "Q",
            value = "%.2f".format(band.q),
            position = logPosition(band.q, MIN_Q, MAX_Q),
            onPosition = { onEdit(band.copy(q = logValue(it, MIN_Q, MAX_Q))) },
            onFinished = onFinished,
            color = color,
        )
    }
}

/** Kleine Kurve des Filtertyps, gerechnet mit denselben Formeln wie die große. */
@Composable
private fun FilterGlyph(type: BandType, color: Color) {
    val coeffs = remember(type) { Band(type, 640f, 12f, 0.9f, true).coeffs() }
    Canvas(Modifier.size(24.dp, 16.dp)) {
        val path = Path()
        for (i in 0..24) {
            val db = coeffs.magnitudeDb(logValue(i / 24f, MIN_FREQ, MAX_FREQ).toDouble()).toFloat()
            // Shelves und Peak heben an und liegen tiefer, die anderen fallen von oben ab.
            val top = if (type.hasGain) 12f else 3f
            val y = ((top - db) / 15f).coerceIn(0.05f, 0.95f) * size.height
            val x = size.width * i / 24
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, color, style = Stroke(1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
internal fun ParamSlider(
    label: String,
    value: String,
    position: Float,
    onPosition: (Float) -> Unit,
    onFinished: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = AccentLight,
    range: ClosedFloatingPointRange<Float> = 0f..1f,
    origin: Float = 0f,
    enabled: Boolean = true,
) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(68.dp), color = Muted, style = MaterialTheme.typography.bodyMedium)
        GlassSlider(
            value = position,
            onValueChange = onPosition,
            onFinished = onFinished,
            label = label,
            modifier = Modifier.weight(1f),
            range = range,
            origin = origin,
            color = color,
            enabled = enabled,
        )
        Text(
            value,
            Modifier.width(76.dp),
            color = Ink,
            textAlign = TextAlign.End,
            // Gleich breite Ziffern, damit beim Ziehen nichts zappelt.
            style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
        )
    }
}

@Composable
private fun OutputPanel(
    state: EqState,
    onPreamp: (Float) -> Unit,
    onPreampFinished: () -> Unit,
    onAutoGain: () -> Unit,
    onAntiClip: () -> Unit,
) {
    val suggested = remember(state.channels) { state.suggestedPreamp() }
    GlassCard(padding = PaddingValues(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            ParamSlider(
                label = "Preamp",
                value = "%+.1f dB".format(state.preamp),
                position = state.preamp,
                onPosition = onPreamp,
                onFinished = onPreampFinished,
                modifier = Modifier.weight(1f),
                range = -GAIN_RANGE..GAIN_RANGE,
                origin = 0.5f,
            )
            DotsMenu("Preamp-Optionen") { close ->
                ChoiceItem("Auto-Gain (%+.1f dB)".format(suggested)) {
                    close()
                    onAutoGain()
                }
                // Bleibt offen, damit man den neuen Stand sieht.
                ChoiceItem("Anti-Clip", selected = state.antiClip, onClick = onAntiClip)
            }
        }
    }
}

/** Bekannte Rechner verbinden oder vergessen, neue von Hand eintragen. */
@Composable
private fun HostsDialog(
    hosts: List<TinyHost>,
    unprotected: Boolean,
    onConnect: (TinyHost) -> Unit,
    onRemove: (TinyHost) -> Unit,
    onDismiss: () -> Unit,
) {
    var manual by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rechner") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for (host in hosts) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(
                            Modifier.weight(1f).clickable(onClickLabel = "Verbinden") { onConnect(host) }.padding(vertical = 8.dp),
                        ) {
                            Text(host.name, color = Ink, style = MaterialTheme.typography.bodyLarge)
                            if (host.host != host.name) {
                                Text(host.host, color = Muted, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        TextButton(onClick = { onRemove(host) }) { Text("Entfernen", color = Muted) }
                    }
                }
                if (unprotected) {
                    Text(
                        "Der verbundene Rechner hat keine PIN, jeder im WLAN kann ihn steuern. Setzen: dort „tinyeq pin“ ausführen.",
                        Modifier.padding(vertical = 8.dp),
                        color = Color(0xFFFFD426),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Text(
                    "Rechner im selben WLAN erscheinen von selbst.",
                    Modifier.padding(vertical = 8.dp),
                    color = Muted,
                    style = MaterialTheme.typography.bodySmall,
                )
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
                    onConnect(TinyHost(manual.trim(), host, port))
                },
            ) { Text("Verbinden") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Schließen") } },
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
