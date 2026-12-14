package io.github.aedev.flow.ui.screens.home

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.aedev.flow.R
import io.github.aedev.flow.data.model.Video
import io.github.aedev.flow.data.recommendation.pulse.PulseEngine
import io.github.aedev.flow.data.recommendation.pulse.PulseFeed
import io.github.aedev.flow.data.recommendation.pulse.PulseReason

/**
 * Home in Pulse's order while Pulse is on, otherwise null. Cards already shown keep their place; videos that
 * arrive later are ranked and added below, so the feed never reshuffles under the viewer.
 */
@Composable
internal fun rememberPulseFeed(videos: List<Video>): PulseFeed? {
    val context = LocalContext.current
    val engine = remember(context) { PulseEngine.get(context) }
    val enabled by engine.enabled.collectAsStateWithLifecycle(initialValue = false)
    var feed by remember { mutableStateOf(PulseFeed()) }
    LaunchedEffect(enabled, videos) {
        feed = if (enabled) engine.extend(feed, videos) else PulseFeed()
    }
    if (!enabled) return null
    return feed.takeIf { it.videos.isNotEmpty() || videos.isEmpty() }
}

/** The line under a Pulse card: Pulse, and what it saw in the viewer's habits. */
@Composable
internal fun PulseReason.label(): String =
    stringResource(
        when (this) {
            PulseReason.INTEREST -> R.string.pulse_reason_interest
            PulseReason.CHANNEL -> R.string.pulse_reason_channel
            PulseReason.REDISCOVER -> R.string.pulse_reason_rediscover
            PulseReason.SMALL_CREATOR -> R.string.pulse_reason_small
            PulseReason.EXPLORE -> R.string.pulse_reason_explore
        },
    )

/** The colour a Pulse card sits on, so it reads apart from the rest of Home. Theme containers only. */
@Composable
internal fun PulseReason.container(): Color =
    when (this) {
        PulseReason.INTEREST, PulseReason.SMALL_CREATOR -> MaterialTheme.colorScheme.primaryContainer
        PulseReason.CHANNEL -> MaterialTheme.colorScheme.secondaryContainer
        PulseReason.REDISCOVER, PulseReason.EXPLORE -> MaterialTheme.colorScheme.tertiaryContainer
    }
