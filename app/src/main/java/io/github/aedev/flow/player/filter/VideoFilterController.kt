package io.github.aedev.flow.player.filter

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Keeps [player]'s picture effects in step with [VideoFilterStore] while a video plays.
 *
 * Rebuilding Media3's video pipeline takes a noticeable moment on a modest phone, so it is built as rarely as
 * possible. The effects read their numbers from [LiveFilterParams] on every frame, so moving a slider, switching the
 * filters off and on, and resizing the video all just change numbers. The effect list is only replaced when
 * sharpness is first switched on or off, when a different video needs a different working size, or when the video
 * is stretched to fill the screen.
 *
 * Once the pipeline exists it stays for the life of the player: switching the filters off makes every effect a
 * no-op instead of removing it. A video larger than the screen can show is shrunk to the screen's size before the
 * colour and sharpening passes, which keeps their cost down. Media3 only draws effects when its pipeline was set
 * up before playback started, so the first time the filters are turned on for a player the current stream is
 * reloaded once ([reloadForPipeline]). If the pipeline ever fails, the filters are switched off rather than letting
 * playback break again and again. Must be created and released on the player's thread.
 *
 * @param displayShortSide the shorter side of the screen in pixels: no video is ever shown taller than this.
 */
@OptIn(UnstableApi::class)
internal class VideoFilterController(
    private val player: ExoPlayer,
    private val store: VideoFilterStore,
    private val scope: CoroutineScope,
    private val displayShortSide: Int,
    private val reloadForPipeline: () -> Unit,
) {
    private val params = LiveFilterParams()
    private val pipeline = VideoFilterPipeline(params)
    private var pipelineReady = false
    private var applied: List<Effect>? = null
    private var surfaceWidth = 0
    private var surfaceHeight = 0
    private var pendingWidth = 0
    private var pendingHeight = 0
    private var fill = false
    private var sizeSettle: Job? = null
    private var pausedRefresh: Job? = null
    private val job: Job

    private val listener =
        object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                refresh()
            }

            override fun onPlayerError(error: PlaybackException) {
                var cause: Throwable? = error
                while (cause != null) {
                    if (cause is VideoFrameProcessingException) {
                        Log.w(TAG, "Picture filters failed, turning them off", error)
                        FilterDiagnostics.record("pipeline error, filters turned off: ${error.errorCodeName} ${cause.message.orEmpty()}")
                        store.update { it.copy(enabled = false) }
                        return
                    }
                    cause = cause.cause
                }
            }
        }

    /** Writes the skipped frames into the diagnostics report, which is how a stutter shows up there. */
    private val analytics =
        object : AnalyticsListener {
            override fun onDroppedVideoFrames(
                eventTime: AnalyticsListener.EventTime,
                droppedFrames: Int,
                elapsedMs: Long,
            ) {
                if (droppedFrames >= MIN_REPORTED_DROPS) {
                    FilterDiagnostics.record(
                        "dropped $droppedFrames frames in ${elapsedMs}ms (filters ${if (store.state.value.enabled) "on" else "off"}, " +
                            "surface ${surfaceWidth}x$surfaceHeight)",
                    )
                }
            }
        }

    init {
        val initial = store.state.value
        params.settings = effective(initial)
        if (initial.enabled) {
            val effects = desiredEffects(initial)
            player.setVideoEffects(effects)
            pipelineReady = true
            applied = effects
        }
        player.addListener(listener)
        player.addAnalyticsListener(analytics)
        job =
            scope.launch {
                store.state.collect { settings -> onSettings(settings) }
            }
    }

    /**
     * The size of the surface the video is drawn on, in pixels. It is applied once it has stayed the same for a moment,
     * so the many sizes of a fullscreen animation don't each cause work.
     */
    fun onOutputSize(
        width: Int,
        height: Int,
    ) {
        if (width <= 0 || height <= 0 || (width == pendingWidth && height == pendingHeight)) return
        pendingWidth = width
        pendingHeight = height
        sizeSettle?.cancel()
        sizeSettle =
            scope.launch {
                delay(SIZE_SETTLE_MS)
                if (pendingWidth == surfaceWidth && pendingHeight == surfaceHeight) return@launch
                surfaceWidth = pendingWidth
                surfaceHeight = pendingHeight
                refresh()
            }
    }

    /** Whether the picture is stretched to fill the screen (Flow's fill mode), which needs the surface's exact size. */
    fun onFillMode(fillScreen: Boolean) {
        if (fillScreen == fill) return
        fill = fillScreen
        refresh()
    }

    private fun refresh() = onSettings(store.state.value)

    /** What the effects should show: the settings, or nothing at all while the filters are off. */
    private fun effective(settings: VideoFilterSettings): VideoFilterSettings = if (settings.enabled) settings else VideoFilterSettings()

    private fun onSettings(settings: VideoFilterSettings) {
        params.settings = effective(settings)
        if (!settings.enabled && !pipelineReady) return
        val wanted = desiredEffects(settings)
        try {
            if (wanted != applied) {
                Log.w(TAG, "Effects: ${wanted.size} (process height ${processHeight()}, fill $fill, surface ${surfaceWidth}x$surfaceHeight)")
                FilterDiagnostics.record(
                    "effects=${wanted.size} processHeight=${processHeight()} fill=$fill surface=${surfaceWidth}x$surfaceHeight playing=${player.isPlaying}",
                )
                player.setVideoEffects(wanted)
                applied = wanted
                if (!pipelineReady) {
                    pipelineReady = true
                    reloadForPipeline()
                    return
                }
            }
            refreshPausedFrame()
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not apply video filters", e)
        }
    }

    /**
     * Playing, the next frame carries a change. Paused, no frame is coming, and Media3's own redraw command needs a
     * cache ExoPlayer doesn't turn on (it throws), so the frame on screen is decoded again by seeking to where it
     * already is. A change made during the short wait is picked up by the same seek.
     */
    private fun refreshPausedFrame() {
        if (player.isPlaying || player.playbackState != Player.STATE_READY) return
        if (pausedRefresh?.isActive == true) return
        pausedRefresh =
            scope.launch {
                delay(PAUSED_REFRESH_MS)
                if (!player.isPlaying && player.playbackState == Player.STATE_READY) {
                    FilterDiagnostics.record("paused refresh: seek to ${player.currentPosition}")
                    player.seekTo(player.currentPosition)
                }
            }
    }

    /** The structure only follows whether sharpness was ever raised, never the on/off switch, so toggling rebuilds nothing. */
    private fun desiredEffects(settings: VideoFilterSettings): List<Effect> =
        pipeline.effects(
            withSharpen = settings.sharpness > 0f,
            processHeight = processHeight(),
            surfaceWidth = if (fill) surfaceWidth else 0,
            surfaceHeight = if (fill) surfaceHeight else 0,
        )

    /**
     * The height to shrink frames to before the filters run, or 0 to leave them alone. It is the screen's short side,
     * the tallest a video can ever be shown, and only for a video clearly taller than that. It depends on the video
     * and the screen alone, not on the surface, so going fullscreen doesn't change it.
     */
    private fun processHeight(): Int {
        val format = player.videoFormat ?: return 0
        val rotated = format.rotationDegrees == 90 || format.rotationDegrees == 270
        val videoHeight = if (rotated) format.width else format.height
        val limit = (displayShortSide / 2) * 2
        return if (limit >= MIN_PROCESS_HEIGHT && videoHeight > limit * SHRINK_THRESHOLD) limit else 0
    }

    fun release() {
        job.cancel()
        pausedRefresh?.cancel()
        sizeSettle?.cancel()
        player.removeListener(listener)
        player.removeAnalyticsListener(analytics)
    }

    private companion object {
        const val TAG = "VideoFilterController"
        const val PAUSED_REFRESH_MS = 150L
        const val SIZE_SETTLE_MS = 100L
        const val MIN_PROCESS_HEIGHT = 240
        const val SHRINK_THRESHOLD = 1.25
        const val MIN_REPORTED_DROPS = 3
    }
}
