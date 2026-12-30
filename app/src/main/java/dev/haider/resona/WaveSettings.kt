package dev.haider.resona

import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

data class WaveSettings(
    val fps: Int = 30,
    val sensitivity: Float = 1f,
    val glow: Float = .8f,
    val reach: Float = 1f,
    val speed: Float = 1f
) {
    fun save(prefs: SharedPreferences) {
        prefs.edit().putInt("wave.fps", fps).putFloat("wave.sensitivity", sensitivity)
            .putFloat("wave.glow", glow).putFloat("wave.reach", reach)
            .putFloat("wave.speed", speed).apply()
    }

    companion object {
        fun load(prefs: SharedPreferences) = WaveSettings(
            prefs.getInt("wave.fps", 30), prefs.getFloat("wave.sensitivity", 1f),
            prefs.getFloat("wave.glow", .8f), prefs.getFloat("wave.reach", 1f),
            prefs.getFloat("wave.speed", 1f)
        )
    }
}

@Composable
fun WaveDialog(initial: WaveSettings, dismiss: () -> Unit, save: (WaveSettings) -> Unit) {
    var draft by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Organic waves") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Frame rate", style = MaterialTheme.typography.labelLarge)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    for (fps in listOf(0, 15, 30, 60)) {
                        FilterChip(selected = draft.fps == fps, onClick = { draft = draft.copy(fps = fps) },
                            label = { Text(if (fps == 0) "Off" else "$fps") })
                    }
                }
                Text(when (draft.fps) {
                    0 -> "Keep a static glow."
                    15 -> "Lower power use."
                    60 -> "Smoother motion. Uses more power."
                    else -> "Balanced motion and power use."
                }, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(16.dp))
                if (draft.fps > 0) {
                    WaveSlider("Sensitivity", draft.sensitivity, .3f..2f) { draft = draft.copy(sensitivity = it) }
                    WaveSlider("Glow", draft.glow, 0f..1f) { draft = draft.copy(glow = it) }
                    WaveSlider("Reach", draft.reach, .25f..1f) { draft = draft.copy(reach = it) }
                    WaveSlider("Speed", draft.speed, .4f..2f) { draft = draft.copy(speed = it) }
                    Text("Motion pauses in Battery Saver and when system animations are disabled.",
                        style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = { draft = WaveSettings() }) { Text("Restore defaults") }
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } },
        confirmButton = { Button(onClick = { save(draft) }) { Text("Apply") } }
    )
}

@Composable
private fun WaveSlider(name: String, value: Float, range: ClosedFloatingPointRange<Float>, change: (Float) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(name)
        Text("${(value * 100).roundToInt()}%", color = MaterialTheme.colorScheme.primary)
    }
    Slider(value, change, valueRange = range)
}
