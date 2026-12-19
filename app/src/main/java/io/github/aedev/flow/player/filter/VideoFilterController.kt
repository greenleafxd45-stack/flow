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
import kotlin.math.roundToInt

/**
 * Keeps [player]'s picture effects in step with [VideoFilterStore] while a video plays.
 *
 * Without filters a video is drawn at its own size and Android scales it to the screen, which is what makes fit, fill
 * and zoom work and costs nothing when the screen changes shape. Filtered video takes the same road: the effects
 * draw at one fixed working size, the size of the video (shrunk to the screen's size if the video is bigger), and
 * the surface is told to keep exactly that size ([onWorkingSize]), so the system scales it to the screen just the
 * same. Going fullscreen or changing the fit mode then changes nothing inside the pipeline, so nothing stalls.
 *
 * Rebuilding Media3's video pipeline takes a noticeable moment on a modest phone, so it is built as rarely as
 * possible. The effects read their numbers from [LiveFilterParams] on every frame, so moving a slider or switching
 * the filters off and on just changes numbers. The effect list is only replaced when sharpness is first switched on
 * or off, or when a different video needs a different working size.
 *
 * Once the pipeline exists it stays for the life of the player: switching the filters off makes every effect a
 * no-op instead of removing it. Media3 only draws effects when its pipeline was set up before playback started, so
 * the first time the filters are turned on for a player the current stream is reloaded once ([reloadForPipeline]).
 * If the pipeline ever fails, the filters are switched off rather than letting playback break again and again.
 * Must be created and released on the player's thread.
 *
 * @param displayShortSide the shorter side of the screen in pixels: no video is ever shown taller than this.
 * @param onWorkingSize told the working size in pixels, or 0 x 0 while the filters have no pipeline.
 */
@OptIn(UnstableApi::class)
internal class VideoFilterController(
    private val player: ExoPlayer,
    private val store: VideoFilterStore,
    private val scope: CoroutineScope,
    private val displayShortSide: Int,
    private val onWorkingSize: (width: Int, height: Int) -> Unit,
    private val reloadForPipeline: () -> Unit,
) {
    private val params = LiveFilterParams()
    private val pipeline = VideoFilterPipeline(params)
    private var pipelineReady = false
    private var applied: List<Effect>? = null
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
                        "dropped $droppedFrames frames in ${elapsedMs}ms (filters ${if (store.state.value.enabled) "on" else "off"})",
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
            publishWorkingSize()
        }
        player.addListener(listener)
        player.addAnalyticsListener(analytics)
        job =
            scope.launch {
                store.state.collect { settings -> onSettings(settings) }
            }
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
                FilterDiagnostics.record(
                    "effects=${wanted.size} processHeight=${processHeight()} playing=${player.isPlaying} " +
                        "working=${workingSize()?.let { "${it.first}x${it.second}" } ?: "none"}",
                )
                player.setVideoEffects(wanted)
                applied = wanted
                if (!pipelineReady) {
                    pipelineReady = true
                    publishWorkingSize()
                    reloadForPipeline()
                    return
                }
            }
            publishWorkingSize()
            refreshPausedFrame()
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not apply video filters", e)
        }
    }

    private var publishedWidth = 0
    private var publishedHeight = 0

    private fun publishWorkingSize() {
        val size = if (pipelineReady) workingSize() else null
        val width = size?.first ?: 0
        val height = size?.second ?: 0
        if (width == publishedWidth && height == publishedHeight) return
        publishedWidth = width
        publishedHeight = height
        FilterDiagnostics.record("working size ${width}x$height")
        onWorkingSize(width, height)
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
    private fun desiredEffects(settings: VideoFilterSettings): List<Effect> = pipeline.effects(settings.sharpness > 0f, processHeight())

    /** The playing video's size, turned upright, or null before it is known. */
    private fun videoSize(): Pair<Int, Int>? {
        val format = player.videoFormat ?: return null
        val rotated = format.rotationDegrees == 90 || format.rotationDegrees == 270
        val width = if (rotated) format.height else format.width
        val height = if (rotated) format.width else format.height
        return if (width > 0 && height > 0) width to height else null
    }

    /**
     * The height to shrink frames to before the filters run, or 0 to leave them alone: the screen's short side, the
     * tallest a video can ever be shown, and only for a video clearly taller than that. It depends on the video and
     * the screen alone, so going fullscreen doesn't change it.
     */
    private fun processHeight(): Int {
        val (_, videoHeight) = videoSize() ?: return 0
        val limit = (displayShortSide / 2) * 2
        return if (limit >= MIN_PROCESS_HEIGHT && videoHeight > limit * SHRINK_THRESHOLD) limit else 0
    }

    /** The size the effects draw at, with the video's shape kept: the video's own, or shrunk to [processHeight]. */
    private fun workingSize(): Pair<Int, Int>? {
        val (videoWidth, videoHeight) = videoSize() ?: return null
        val height = processHeight()
        if (height == 0) return even(videoWidth) to even(videoHeight)
        val width = (videoWidth.toDouble() * height / videoHeight).roundToInt()
        return even(width) to even(height)
    }

    private fun even(value: Int): Int = maxOf(2, (value / 2) * 2)

    fun release() {
        job.cancel()
        pausedRefresh?.cancel()
        player.removeListener(listener)
        player.removeAnalyticsListener(analytics)
        onWorkingSize(0, 0)
    }

    private companion object {
        const val TAG = "VideoFilterController"
        const val PAUSED_REFRESH_MS = 150L
        const val MIN_PROCESS_HEIGHT = 240
        const val SHRINK_THRESHOLD = 1.25
        const val MIN_REPORTED_DROPS = 3
    }
}
