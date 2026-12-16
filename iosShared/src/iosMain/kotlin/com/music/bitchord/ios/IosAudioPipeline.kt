package com.music.bitchord.ios

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.music.bitchord.playback.EqualizerPreset
import com.music.bitchord.playback.Fidelity
import com.music.bitchord.playback.label
import com.music.bitchord.ui.player.OutputFormatUi
import com.music.bitchord.ui.player.PlayerDrawer
import dev.chrisbanes.haze.HazeState


/**
 * The Fidelity Score on iOS, on the desktop's rules. The engine plays through
 * AVAudioEngine's float mixer on a shared session: "Bit-Perfect" never shows,
 * and an untouched path reads "Original Quality · Handled by iOS".
 */
internal fun iosFidelity(route: IosOutputRoute?, state: IosPlayback.State): Fidelity.Assessment =
    Fidelity.assess(
        Fidelity.Inputs(
            builtIn = route?.builtIn == true,
            wireless = route?.wireless == true,
            spatial = route?.spatial == true,
            sourceBits = route?.sourceBits?.takeIf { it > 0 },
            sourceRateHz = route?.sourceRateHz?.takeIf { it > 0 },
            outputRateHz = route?.outputRateHz?.takeIf { it > 0 },
            outputBits = 32,
            outputIsFloat = true,
            sourceChannels = route?.sourceChannels?.takeIf { it > 0 },
            outputChannels = route?.outputChannels?.takeIf { it > 0 },
            equalizer = state.equalizer != EqualizerPreset.FLAT,
            blending = route?.fading == true,
            platformLabel = "iOS",
        ),
    )

/** "32-bit float · 48 kHz", the output drawer's pipeline subtitle. */
internal fun iosOutputFormat(route: IosOutputRoute?): OutputFormatUi =
    OutputFormatUi(summary = route?.outputRateHz?.takeIf { it > 0 }?.let { "32-bit float · ${khz(it)}" }.orEmpty())

private fun khz(hz: Int): String = Fidelity.rateText(hz)

/**
 * Every word the readout shows, in one place for when iOS gets its string catalogues
 * (the shared player's come from sharedUi's resources; this drawer is iOS's own).
 */
internal object PipelineStrings {
    const val TITLE = "Audio pipeline"
    const val FIDELITY = "Fidelity"
    const val SOURCE = "Source"
    const val FORMAT = "Format"
    const val SAMPLE_RATE = "Sample rate"
    const val BIT_DEPTH = "Bit depth"
    const val CHANNELS = "Channels"
    const val PROCESSING = "Processing"
    const val MIXER = "Mixer"
    const val MIXER_VALUE = "AVAudioEngine · 32-bit float"
    const val EQUALIZER = "Equalizer"
    const val CROSSFADE = "Crossfade"
    const val OFF = "Off"
    const val OUTPUT = "Output"
    const val DEVICE = "Device"
    const val BUFFER = "Buffer"
    const val SPATIAL = "Spatial Audio"
    const val ON = "On"
    const val MONO = "Mono"
    const val STEREO = "Stereo"
}

/** The signal chain, stage by stage, as the desktop's readout lays it out. */
@Composable
internal fun IosAudioPipelineDrawer(hazeState: HazeState, onDismiss: () -> Unit) {
    val route by IosPlayback.route.collectAsState()
    val state by IosPlayback.state.collectAsState()
    val fidelity = iosFidelity(route, state)
    PlayerDrawer(hazeState = hazeState, title = PipelineStrings.TITLE, onDismiss = onDismiss) {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Stage(PipelineStrings.FIDELITY) {
                Line(fidelity.grade, "${fidelity.score}/100")
                Note(fidelity.detail)
                fidelity.deductions.forEach { Line(it.label, "−${it.points}", reason = true) }
            }
            Stage(PipelineStrings.SOURCE) {
                Line(PipelineStrings.FORMAT, route?.sourceCodec)
                Line(PipelineStrings.SAMPLE_RATE, route?.sourceRateHz?.takeIf { it > 0 }?.let(::khz))
                Line(PipelineStrings.BIT_DEPTH, route?.sourceBits?.takeIf { it > 0 }?.let { "$it-bit" })
                Line(PipelineStrings.CHANNELS, channels(route?.sourceChannels))
            }
            Stage(PipelineStrings.PROCESSING) {
                Line(PipelineStrings.MIXER, PipelineStrings.MIXER_VALUE)
                Line(PipelineStrings.EQUALIZER, if (state.equalizer != EqualizerPreset.FLAT) state.equalizer.label else PipelineStrings.OFF)
                Line(PipelineStrings.CROSSFADE, if (state.crossfadeSeconds > 0) "${state.crossfadeSeconds} s" else PipelineStrings.OFF)
            }
            Stage(PipelineStrings.OUTPUT) {
                Line(PipelineStrings.DEVICE, route?.portName)
                if (route?.spatial == true) Line(PipelineStrings.SPATIAL, PipelineStrings.ON)
                Line(PipelineStrings.SAMPLE_RATE, route?.outputRateHz?.takeIf { it > 0 }?.let(::khz))
                Line(PipelineStrings.CHANNELS, channels(route?.outputChannels))
                Line(PipelineStrings.BUFFER, route?.ioBufferMs?.takeIf { it > 0 }?.let { "${(it * 10).toInt() / 10.0} ms" })
            }
        }
    }
}

@Composable
private fun Stage(title: String, content: @Composable () -> Unit) {
    Column {
        Text(title.uppercase(), color = Color.White.copy(alpha = 0.6f), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Column { content() }
    }
}

/** One measurement; nothing iOS cannot answer is listed. A [reason] wraps its label and keeps its points narrow. */
@Composable
private fun Line(label: String, value: String?, reason: Boolean = false) {
    if (value.isNullOrBlank()) return
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.Top) {
        Text(
            label,
            color = Color.White.copy(alpha = 0.6f),
            style = MaterialTheme.typography.bodySmall,
            maxLines = if (reason) 3 else 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(if (reason) 1f else 0.9f),
        )
        Spacer(Modifier.width(12.dp))
        Text(
            value,
            color = Color.White,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.End,
            maxLines = if (reason) 1 else 2,
            overflow = TextOverflow.Ellipsis,
            modifier = if (reason) Modifier else Modifier.weight(1.1f),
        )
    }
}

@Composable
private fun Note(text: String) {
    Text(text, color = Color.White.copy(alpha = 0.6f), style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp))
}

private fun channels(count: Int?): String? = when (count) {
    null, 0 -> null
    1 -> PipelineStrings.MONO
    2 -> PipelineStrings.STEREO
    else -> "$count ch"
}
