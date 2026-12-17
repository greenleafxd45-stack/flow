package io.github.aedev.flow.player.filter

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.VideoFrameProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Keeps [player]'s picture effects in step with [VideoFilterStore] while a video plays.
 *
 * The effects themselves read their numbers from [LiveFilterParams] on every frame, so moving a slider only
 * updates those numbers: no pipeline rebuild, no flicker. While the video is paused no frame is coming, so
 * Media3 is told to redraw the current one, and the change shows at once. The effect list itself is only
 * replaced when the filters are switched on or off or when sharpness crosses zero.
 *
 * Media3 only draws effects when its video pipeline was set up before playback started, so the first time the
 * filters are turned on for a player the current stream is reloaded once ([reloadForPipeline]) to build it.
 * Must be created and released on the player's thread.
 */
@OptIn(UnstableApi::class)
internal class VideoFilterController(
    private val player: ExoPlayer,
    private val store: VideoFilterStore,
    scope: CoroutineScope,
    private val reloadForPipeline: () -> Unit,
) {
    private val params = LiveFilterParams()
    private val pipeline = VideoFilterPipeline(params)
    private var pipelineReady = false
    private var applied: List<Effect>? = null
    private val job: Job

    init {
        val initial = store.state.value
        params.settings = initial
        if (initial.enabled) {
            val effects = pipeline.effects(initial.sharpness > 0f)
            player.setVideoEffects(effects)
            pipelineReady = true
            applied = effects
        }
        job =
            scope.launch {
                store.state.collect { settings -> onSettings(settings) }
            }
    }

    private fun onSettings(settings: VideoFilterSettings) {
        params.settings = settings
        val wanted: List<Effect> = if (settings.enabled) pipeline.effects(settings.sharpness > 0f) else emptyList()
        if (!settings.enabled && !pipelineReady) return
        try {
            if (wanted != applied) {
                player.setVideoEffects(wanted)
                applied = wanted
                if (!pipelineReady) {
                    pipelineReady = true
                    reloadForPipeline()
                    return
                }
            }
            // Playing, the next frame carries the change; paused, nothing would, so redraw the one on screen.
            if (!player.isPlaying) player.setVideoEffects(VideoFrameProcessor.REDRAW)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not apply video filters", e)
        }
    }

    fun release() {
        job.cancel()
    }

    private companion object {
        const val TAG = "VideoFilterController"
    }
}
