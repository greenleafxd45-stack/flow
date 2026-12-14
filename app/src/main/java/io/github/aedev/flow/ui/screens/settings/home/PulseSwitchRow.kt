package io.github.aedev.flow.ui.screens.settings.home

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.aedev.flow.R
import io.github.aedev.flow.data.recommendation.pulse.PulseEngine
import io.github.aedev.flow.ui.components.shared.FlowSwitchRow
import kotlinx.coroutines.launch

/** Turns Pulse, the second recommendation algorithm, on or off for this profile. */
@Composable
internal fun PulseSwitchRow(shape: Shape) {
    val context = LocalContext.current
    val engine = remember(context) { PulseEngine.get(context) }
    val enabled by engine.enabled.collectAsStateWithLifecycle(initialValue = false)
    val scope = rememberCoroutineScope()
    FlowSwitchRow(
        title = stringResource(R.string.pulse_title),
        supportingText = stringResource(R.string.pulse_summary),
        checked = enabled,
        onCheckedChange = { scope.launch { engine.setEnabled(it) } },
        leadingIcon = Icons.Outlined.AutoAwesome,
        shape = shape,
    )
}
