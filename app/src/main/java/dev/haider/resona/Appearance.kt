package dev.haider.resona

import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

data class AppearanceSettings(
    val style: String = ResonaPrefs().style,
    val light: Boolean = false,
    val oled: Boolean = false,
    val accent: Int = 0,
    val customAccent: Int = 0xFFCDB1FF.toInt(),
    val dynamicColor: Boolean = false,
    val artworkColor: Boolean = true,
    val motion: Float = 1f,
) {
    fun toPrefs() = ResonaPrefs(style, light, oled, accent, customAccent, dynamicColor, artworkColor, motion)
    fun save(prefs: SharedPreferences) {
        prefs.edit()
            .putString("ui.style", style)
            .putBoolean("ui.light", light)
            .putBoolean("ui.oled", oled)
            .putInt("ui.accent", accent)
            .putInt("ui.customAccent", customAccent)
            .putBoolean("ui.dynamic", dynamicColor)
            .putBoolean("ui.artworkColor", artworkColor)
            .putFloat("ui.motion", motion)
            .apply()
    }
    companion object {
        fun load(prefs: SharedPreferences) = AppearanceSettings(
            style = prefs.getString("ui.style", ResonaStyle.COOKIE.name) ?: ResonaStyle.COOKIE.name,
            light = prefs.getBoolean("ui.light", false),
            oled = prefs.getBoolean("ui.oled", false),
            accent = prefs.getInt("ui.accent", 0),
            customAccent = prefs.getInt("ui.customAccent", 0xFFCDB1FF.toInt()),
            dynamicColor = prefs.getBoolean("ui.dynamic", false),
            artworkColor = prefs.getBoolean("ui.artworkColor", true),
            motion = prefs.getFloat("ui.motion", 1f),
        )
    }
}

@Composable
fun AppearanceSheet(initial: AppearanceSettings, waves: WaveSettings, onDismiss: () -> Unit, onSave: (AppearanceSettings, WaveSettings) -> Unit) {
    var draft by remember { mutableStateOf(initial) }
    var wave by remember { mutableStateOf(waves) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Appearance") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                SectionTitle("Design style")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    ResonaStyle.entries.forEach { style ->
                        val selected = draft.style == style.name
                        FilterChip(selected = selected, onClick = { draft = draft.copy(style = style.name) },
                            label = { Text(style.label) }, shape = controlShape)
                    }
                }

                Panel {
                    SettingToggle("Light mode", "Use a light surface palette", draft.light) { draft = draft.copy(light = it) }
                    SettingToggle("OLED black", "Pure black backgrounds in dark mode", draft.oled, enabled = !draft.light) { draft = draft.copy(oled = it) }
                    SettingToggle("Material You", "Use Android dynamic colors when available", draft.dynamicColor) { draft = draft.copy(dynamicColor = it) }
                    SettingToggle("Artwork colors", "Tint the player with album artwork", draft.artworkColor) { draft = draft.copy(artworkColor = it) }
                }

                SectionTitle("Accent")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    accentPresets.forEachIndexed { i, color ->
                        val selected = draft.accent == i && !draft.dynamicColor
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(
                                Modifier.size(48.dp).clip(if (draft.style == ResonaStyle.COOKIE.name) CookieShape(9) else CircleShape)
                                    .background(color).then(if (selected) Modifier.border(2.dp, c.onSurface, CircleShape) else Modifier)
                                    .clickable { draft = draft.copy(accent = i) },
                                contentAlignment = Alignment.Center,
                            ) {
                                if (selected) Icon(Icons.Rounded.Check, null, tint = Color(0xFF241D27))
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(accentNames[i], style = MaterialTheme.typography.labelSmall, color = c.onSurfaceVariant)
                        }
                    }
                }

                SectionTitle("Motion")
                val motionLabel = when {
                    draft.motion <= 0.05f -> "Off"
                    draft.motion < 0.5f -> "Reduced"
                    draft.motion < 0.9f -> "Balanced"
                    else -> "Full"
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Animation intensity", style = MaterialTheme.typography.bodyLarge)
                    Text(motionLabel, color = c.primary, fontWeight = FontWeight.SemiBold)
                }
                Slider(value = draft.motion, onValueChange = { draft = draft.copy(motion = it) }, valueRange = 0f..1f)

                SectionTitle("Organic waves")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0, 15, 30, 60).forEach { fps ->
                        FilterChip(selected = wave.fps == fps, onClick = { wave = wave.copy(fps = fps) },
                            label = { Text(if (fps == 0) "Off" else "${fps}fps") }, shape = controlShape)
                    }
                }
                if (wave.fps > 0) {
                    WaveSliderRow("Sensitivity", wave.sensitivity, .3f..2f) { wave = wave.copy(sensitivity = it) }
                    WaveSliderRow("Glow", wave.glow, 0f..1f) { wave = wave.copy(glow = it) }
                    WaveSliderRow("Reach", wave.reach, .25f..1f) { wave = wave.copy(reach = it) }
                    WaveSliderRow("Speed", wave.speed, .4f..2f) { wave = wave.copy(speed = it) }
                }
                Text("Motion respects system animation settings and Battery Saver.", style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
            }
        },
        confirmButton = { Button(onClick = { onSave(draft, wave) }, shape = controlShape) { Text("Apply") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun SettingToggle(title: String, subtitle: String, value: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
        }
        Switch(checked = value, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun WaveSliderRow(name: String, value: Float, range: ClosedFloatingPointRange<Float>, change: (Float) -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(name, style = MaterialTheme.typography.bodyMedium)
            Text("${(value * 100).toInt()}%", color = c.primary, style = MaterialTheme.typography.labelMedium)
        }
        Slider(value = value, onValueChange = change, valueRange = range)
    }
}
