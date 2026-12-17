package io.github.aedev.flow.ui.components.videoplayer.settings

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.aedev.flow.R
import io.github.aedev.flow.player.filter.VideoFilterSettings
import io.github.aedev.flow.player.filter.VideoFilterStore
import io.github.aedev.flow.player.filter.VideoGrade
import io.github.aedev.flow.ui.components.shared.FlowRowGroup
import io.github.aedev.flow.ui.components.shared.FlowSectionHeader
import io.github.aedev.flow.ui.components.shared.FlowSwitchRow
import io.github.aedev.flow.ui.components.shared.flowRowGroupShape
import kotlin.math.roundToInt

/**
 * The picture filters of the player: brightness, contrast, saturation, hue, gamma, sharpness, temperature, tint
 * and a colour-grade look. Moving any slider turns the filters on; the switch compares with the original picture.
 */
@Composable
internal fun PlayerSettingsFiltersPage() {
    val context = LocalContext.current
    val store = remember(context) { VideoFilterStore.get(context) }
    val settings by store.state.collectAsStateWithLifecycle()
    val presets by store.presets.collectAsStateWithLifecycle()
    var naming by rememberSaveable { mutableStateOf(false) }
    fun change(edit: VideoFilterSettings.() -> VideoFilterSettings) = store.update { it.edit().copy(enabled = true) }

    Column {
        FlowRowGroup {
            FlowSwitchRow(
                title = stringResource(R.string.video_filters_enable),
                supportingText = stringResource(R.string.video_filters_hint),
                checked = settings.enabled,
                onCheckedChange = { on -> store.update { it.copy(enabled = on) } },
                shape = flowRowGroupShape(0, 1),
            )
        }

        FlowSectionHeader(stringResource(R.string.filter_section_presets))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = PagePadding),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AssistChip(
                onClick = { naming = true },
                label = { Text(stringResource(R.string.filter_preset_save)) },
                leadingIcon = { Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp)) },
            )
            presets.forEach { preset ->
                InputChip(
                    selected = settings.enabled && settings.copy(enabled = false) == preset.settings,
                    onClick = { store.update { preset.settings.copy(enabled = true) } },
                    label = { Text(preset.name) },
                    trailingIcon = {
                        Icon(
                            Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.filter_preset_delete, preset.name),
                            modifier = Modifier.size(18.dp).clickable { store.deletePreset(preset.name) },
                        )
                    },
                )
            }
        }

        FlowSectionHeader(stringResource(R.string.filter_section_picture))
        FilterSlider(stringResource(R.string.filter_brightness), percent(settings.brightness), settings.brightness, -1f..1f) {
            change { copy(brightness = it) }
        }
        FilterSlider(stringResource(R.string.filter_contrast), percent(settings.contrast), settings.contrast, -1f..1f) {
            change { copy(contrast = it) }
        }
        FilterSlider(stringResource(R.string.filter_gamma), "%.2f".format(settings.gamma), settings.gamma, 0.5f..2f) {
            change { copy(gamma = it) }
        }
        FilterSlider(stringResource(R.string.filter_sharpness), "${(settings.sharpness * 100).roundToInt()}%", settings.sharpness, 0f..1f) {
            change { copy(sharpness = it) }
        }

        FlowSectionHeader(stringResource(R.string.filter_section_color))
        FilterSlider(stringResource(R.string.filter_saturation), percent(settings.saturation), settings.saturation, -1f..1f) {
            change { copy(saturation = it) }
        }
        FilterSlider(stringResource(R.string.filter_hue), "%+d°".format(settings.hue.roundToInt()), settings.hue, -180f..180f) {
            change { copy(hue = it) }
        }
        FilterSlider(stringResource(R.string.filter_temperature), percent(settings.temperature), settings.temperature, -1f..1f) {
            change { copy(temperature = it) }
        }
        FilterSlider(stringResource(R.string.filter_tint), percent(settings.tint), settings.tint, -1f..1f) {
            change { copy(tint = it) }
        }

        FlowSectionHeader(stringResource(R.string.filter_section_grading))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = PagePadding),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            VideoGrade.entries.forEach { grade ->
                FilterChip(
                    selected = settings.grade == grade,
                    onClick = { change { copy(grade = grade) } },
                    label = { Text(stringResource(grade.label())) },
                )
            }
        }
        if (settings.grade != VideoGrade.NONE) {
            FilterSlider(
                label = stringResource(R.string.filter_grade_strength),
                display = "${(settings.gradeStrength * 100).roundToInt()}%",
                value = settings.gradeStrength,
                range = 0f..1f,
            ) { change { copy(gradeStrength = it) } }
        }

        TextButton(
            onClick = { store.update { it.reset() } },
            enabled = !settings.isNeutral,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        ) {
            Text(stringResource(R.string.filter_reset))
        }
    }

    if (naming) {
        SavePresetDialog(
            onSave = { name ->
                store.savePreset(name, settings)
                naming = false
            },
            onDismiss = { naming = false },
        )
    }
}

@Composable
private fun SavePresetDialog(
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.filter_preset_save)) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(PRESET_NAME_MAX) },
                label = { Text(stringResource(R.string.filter_preset_name)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = { TextButton(onClick = { onSave(name) }, enabled = name.isNotBlank()) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

private const val PRESET_NAME_MAX = 24

@Composable
private fun FilterSlider(
    label: String,
    display: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = PagePadding, vertical = 2.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text(display, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(value = value, onValueChange = onChange, valueRange = range)
    }
}

private fun percent(value: Float): String = "%+d".format((value * 100).roundToInt())

private fun VideoGrade.label(): Int =
    when (this) {
        VideoGrade.NONE -> R.string.filter_grade_none
        VideoGrade.CINEMATIC -> R.string.filter_grade_cinematic
        VideoGrade.WARM_FILM -> R.string.filter_grade_warm_film
        VideoGrade.COOL -> R.string.filter_grade_cool
        VideoGrade.VINTAGE -> R.string.filter_grade_vintage
        VideoGrade.VIVID -> R.string.filter_grade_vivid
        VideoGrade.NOIR -> R.string.filter_grade_noir
        VideoGrade.SEPIA -> R.string.filter_grade_sepia
        VideoGrade.SUNSET -> R.string.filter_grade_sunset
    }

private val PagePadding = 24.dp
