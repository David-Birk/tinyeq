package com.tinyeq.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.tinyeq.DEFAULT_PORT
import com.tinyeq.TinyHost
import kotlinx.coroutines.delay

private const val PROBE_INTERVAL_MS = 5000L

/** Startbildschirm: alle Rechner mit Status, Tippen verbindet. */
@Composable
internal fun Landing(
    hosts: List<TinyHost>,
    autoConnect: Boolean,
    onAutoConnect: (Boolean) -> Unit,
    onConnect: (TinyHost) -> Unit,
    onRemove: (TinyHost) -> Unit,
    reachable: suspend (TinyHost) -> Boolean,
    updateButton: @Composable () -> Unit,
) {
    val (paired, others) = hosts.partition { it.key != null }
    Column(
        Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.padding(start = 6.dp, top = 20.dp, bottom = 6.dp)) {
            Text("TinyEQ", color = Ink, fontSize = 34.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp)
            Text("Womit verbinden?", color = Muted, style = MaterialTheme.typography.bodyLarge)
        }
        updateButton()

        if (paired.isNotEmpty()) {
            Section("Gekoppelt")
            for (host in paired) key(host.name) { HostCard(host, reachable, onConnect, onRemove) }
        }
        Section(if (paired.isEmpty()) "Rechner" else "Weitere Rechner")
        for (host in others) key(host.name) { HostCard(host, reachable, onConnect, onRemove) }
        Text(
            "Rechner im selben WLAN erscheinen hier von selbst, wenn dort Avahi eingerichtet ist.",
            Modifier.padding(horizontal = 6.dp),
            color = Muted,
            style = MaterialTheme.typography.bodySmall,
        )
        AddHost(onConnect)

        GlassCard(padding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Automatisch verbinden", color = Ink, style = MaterialTheme.typography.bodyLarge)
                    Text("Beim Start gleich zum letzten Rechner", color = Muted, style = MaterialTheme.typography.bodySmall)
                }
                GlassSwitch(autoConnect, onAutoConnect, "Automatisch verbinden")
            }
        }
    }
}

@Composable
private fun Section(title: String) {
    Text(
        title,
        Modifier.padding(start = 6.dp, top = 8.dp).semantics { heading() },
        color = Muted,
        style = MaterialTheme.typography.titleSmall,
    )
}

@Composable
private fun HostCard(
    host: TinyHost,
    reachable: suspend (TinyHost) -> Boolean,
    onConnect: (TinyHost) -> Unit,
    onRemove: (TinyHost) -> Unit,
) {
    val lifecycle = LocalLifecycleOwner.current
    // Null, bis die erste Antwort da ist. Nur solange die Übersicht wirklich zu sehen ist.
    val online by produceState<Boolean?>(null, host.host, host.port, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                value = reachable(host)
                delay(PROBE_INTERVAL_MS)
            }
        }
    }
    val (status, color) = when (online) {
        true -> "Online" to Color(0xFF30D158)
        false -> "Nicht erreichbar" to Muted
        null -> "Suche …" to Color(0xFFFFD426)
    }
    GlassCard(padding = PaddingValues(end = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(22.dp))
                    .clickable(onClickLabel = "Verbinden", role = Role.Button) { onConnect(host) }
                    .padding(start = 16.dp, end = 8.dp, top = 16.dp, bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(10.dp).background(color, CircleShape))
                Column {
                    Text(
                        host.name,
                        color = Ink,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val address = host.host.takeIf { !host.name.startsWith(it) }
                    Text(
                        listOfNotNull(status, address).joinToString(" · "),
                        color = Muted,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            DotsMenu("Optionen für ${host.name}") { close ->
                DropdownMenuItem(
                    text = { Text(if (host.key != null) "Kopplung entfernen" else "Entfernen", color = ClipColor) },
                    onClick = {
                        close()
                        onRemove(host)
                    },
                )
            }
        }
    }
}

@Composable
private fun AddHost(onConnect: (TinyHost) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    var address by rememberSaveable { mutableStateOf("") }
    if (!open) {
        GlassButton("+ Rechner hinzufügen", { open = true }, Modifier.fillMaxWidth().height(48.dp))
        return
    }
    fun connect() {
        if (address.isBlank()) return
        val (host, port) = parseHost(address)
        onConnect(TinyHost(address.trim(), host, port))
    }
    GlassCard {
        OutlinedTextField(
            value = address,
            onValueChange = { address = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("IP oder Hostname[:Port]") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { connect() }),
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GlassButton("Abbrechen", { open = false }, Modifier.weight(1f))
            GlassButton("Verbinden", ::connect, Modifier.weight(1f), active = address.isNotBlank(), enabled = address.isNotBlank())
        }
    }
}

internal fun parseHost(input: String): Pair<String, Int> {
    val text = input.trim()
    val colon = text.lastIndexOf(':')
    // Genau ein Doppelpunkt: host:port. Mehrere: IPv6-Adresse ohne Port.
    return if (colon > 0 && text.indexOf(':') == colon) {
        text.substring(0, colon) to (text.substring(colon + 1).toIntOrNull() ?: DEFAULT_PORT)
    } else {
        text to DEFAULT_PORT
    }
}
