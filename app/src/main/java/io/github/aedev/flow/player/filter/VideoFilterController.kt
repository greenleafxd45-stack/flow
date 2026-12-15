package io.github.aedev.flow.player.filter

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Keeps [player]'s picture effects in step with [VideoFilterStore] while a video plays.
 *
 * Media3 only draws effects when its video pipeline was set up before playback started, so the first time the
 * filters are turned on for a player the current stream is reloaded once ([reloadForPipeline]) to build it. After
 * that, sliders change the picture live. Turning the filters off leaves the pipeline in place with no effects.
 * Must be created and released on the player's thread.
 */
@OptIn(UnstableApi::class)
@kotlin.OptIn(FlowPreview::class)
internal class VideoFilterController(
    private val player: ExoPlayer,
    private val store: VideoFilterStore,
    scope: CoroutineScope,
    private val reloadForPipeline: () -> Unit,
) {
    private var pipelineReady = false
    private var applied: List<Effect>? = null
    private val job: Job

    init {
        val initial = store.state.value
        if (initial.enabled) {
            val effects = VideoFilterEffects.build(initial)
            player.setVideoEffects(effects)
            pipelineReady = true
            applied = effects
        }
        job =
            scope.launch {
                store.state.debounce(DEBOUNCE_MS).collect { settings ->
                    val effects = withContext(Dispatchers.Default) { VideoFilterEffects.build(settings) }
                    apply(settings.enabled, effects)
                }
            }
    }

    private fun apply(
        enabled: Boolean,
        effects: List<Effect>,
    ) {
        if (!enabled && !pipelineReady) return
        if (pipelineReady && effects.isEmpty() && applied?.isEmpty() == true) return
        try {
            player.setVideoEffects(effects)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not apply video filters", e)
            return
        }
        applied = effects
        if (!pipelineReady) {
            pipelineReady = true
            reloadForPipeline()
        }
    }

    fun release() {
        job.cancel()
    }

    private companion object {
        const val TAG = "VideoFilterController"
        const val DEBOUNCE_MS = 60L
    }
}
