package com.tinyeq.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.tinyeq.Band
import com.tinyeq.BandType
import com.tinyeq.Channel
import com.tinyeq.ChannelMode
import com.tinyeq.EqState
import com.tinyeq.GAIN_RANGE
import com.tinyeq.suggestedPreamp

// „Legacy-Design“: die Bedienung der ersten Version im heutigen Aussehen. Alles liegt offen statt in Menüs.

/** Tippen lädt, lange drücken öffnet das Blatt zum Ersetzen und Löschen. */
@Composable
internal fun PresetStrip(presets: List<String>, active: String?, onLoad: (String) -> Unit, onManage: () -> Unit) {
    PillRow {
        for (name in presets) Pill(name, name == active, onLongClick = onManage) { onLoad(name) }
        GlassButton("+ Speichern", onManage, Modifier.height(40.dp))
    }
}

/** Filtertypen als Textknöpfe zum Wischen. */
@Composable
internal fun TypeStrip(selected: BandType, color: Color, onSelect: (BandType) -> Unit) {
    PillRow { for (type in BandType.entries) Pill(type.label, type == selected, color) { onSelect(type) } }
}

@Composable
private fun PillRow(content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Pill(text: String, on: Boolean, color: Color = Accent, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
    Box(
        Modifier
            .height(40.dp)
            .clip(CircleShape)
            .glass(CircleShape, if (on) color else Color.Transparent)
            .combinedClickable(
                onLongClickLabel = onLongClick?.let { "Presets verwalten" },
                onLongClick = onLongClick,
                onClick = onClick,
            )
            .semantics { selected = on }
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        // Auf den hellen Bandfarben ist nur dunkle Schrift lesbar.
        val ink = if (on && color != Accent) SceneBase else Ink
        Text(text, color = ink, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

@Composable
internal fun ChannelRow(mode: ChannelMode, linked: Boolean, onMode: (ChannelMode) -> Unit, onCopy: (Channel) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Segmented(ChannelMode.entries, mode, onMode, Modifier.weight(1f), height = 40.dp, radius = 20.dp) { m, tint ->
            Text(m.label, color = tint, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
        val from = mode.channel
        if (from != null && !linked) {
            GlassButton("${from.label} → ${from.other.label}", { onCopy(from) }, Modifier.height(40.dp))
        }
    }
}

/** Ein nummerierter Knopf je Band, in der Farbe des Punkts auf der Kurve. */
@Composable
internal fun BandChips(bands: List<Band>, selected: Int, onSelect: (Int) -> Unit) {
    val scroll = rememberScrollState()
    val step = with(LocalDensity.current) { 42.dp.roundToPx() }
    // Auch ein auf der Kurve gewähltes Band ins Bild holen.
    LaunchedEffect(selected) { scroll.animateScrollTo((selected - 3).coerceAtLeast(0) * step) }
    Row(Modifier.fillMaxWidth().horizontalScroll(scroll), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        bands.forEachIndexed { i, band ->
            val color = bandColor(i).copy(alpha = if (band.enabled) 1f else 0.35f)
            val on = i == selected
            Box(
                Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(if (on) color else color.copy(alpha = 0.16f))
                    .border(1.dp, color.copy(alpha = color.alpha * 0.7f), CircleShape)
                    .clickable { onSelect(i) }
                    .semantics {
                        contentDescription = "Band ${i + 1}"
                        this.selected = on
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "${i + 1}",
                    color = if (on) SceneBase else color,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

@Composable
internal fun LegacyOutput(
    state: EqState,
    onPreamp: (Float) -> Unit,
    onPreampFinished: () -> Unit,
    onAutoGain: () -> Unit,
    onAntiClip: () -> Unit,
    onBypass: () -> Unit,
) {
    val suggested = remember(state.channels) { state.suggestedPreamp() }
    GlassCard(padding = PaddingValues(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 10.dp)) {
        ParamSlider(
            label = "Preamp",
            value = "%+.1f dB".format(state.preamp),
            position = state.preamp,
            onPosition = onPreamp,
            onFinished = onPreampFinished,
            range = -GAIN_RANGE..GAIN_RANGE,
            origin = 0.5f,
        )
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            GlassButton("Auto %+.1f".format(suggested), onAutoGain, Modifier.weight(1f).semantics { contentDescription = "Auto-Gain" })
            GlassButton("Anti-Clip", onAntiClip, Modifier.weight(1f).semantics { selected = state.antiClip }, active = state.antiClip)
            GlassButton("Bypass", onBypass, Modifier.weight(1f).semantics { selected = state.bypass }, active = state.bypass)
        }
    }
}
