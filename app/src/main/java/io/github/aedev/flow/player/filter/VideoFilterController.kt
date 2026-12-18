package io.github.aedev.flow.player.filter

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Keeps [player]'s picture effects in step with [VideoFilterStore] while a video plays.
 *
 * The effects themselves read their numbers from [LiveFilterParams] on every frame, so moving a slider only
 * updates those numbers: no pipeline rebuild, no flicker. While the video is paused no frame is coming, so
 * Media3 is told to redraw the current one, and the change shows at once.
 *
 * To keep the work small on phones with modest GPUs, a video larger than the screen can show is shrunk to the
 * size it will be drawn at before the colour and sharpening passes ([onOutputSize] tells it the size). The
 * effect list is only replaced when the filters are switched on or off, when sharpness crosses zero, or when that
 * target size changes, such as going fullscreen.
 *
 * Media3 only draws effects when its video pipeline was set up before playback started, so the first time the
 * filters are turned on for a player the current stream is reloaded once ([reloadForPipeline]) to build it. If the
 * pipeline ever fails, the filters are switched off rather than letting playback break again and again.
 * Must be created and released on the player's thread.
 */
@OptIn(UnstableApi::class)
internal class VideoFilterController(
    private val player: ExoPlayer,
    private val store: VideoFilterStore,
    private val scope: CoroutineScope,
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
    private var sizeSettle: Job? = null
    private val job: Job
    private var pausedRefresh: Job? = null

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

    init {
        val initial = store.state.value
        params.settings = initial
        if (initial.enabled) {
            val effects = desiredEffects(initial)
            player.setVideoEffects(effects)
            pipelineReady = true
            applied = effects
        }
        player.addListener(listener)
        job =
            scope.launch {
                store.state.collect { settings -> onSettings(settings) }
            }
    }

    /**
     * The size of the surface the video is drawn on, in pixels. It is applied once it has stayed the same for a moment,
     * so the many sizes of a fullscreen animation don't each rebuild the effects.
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

    private fun refresh() = onSettings(store.state.value)

    private fun onSettings(settings: VideoFilterSettings) {
        params.settings = settings
        if (!settings.enabled && !pipelineReady) return
        val wanted = if (settings.enabled) desiredEffects(settings) else emptyList()
        try {
            if (wanted != applied) {
                Log.w(TAG, "Effects: ${wanted.size} (process height ${processHeight()}, surface ${surfaceWidth}x$surfaceHeight)")
                FilterDiagnostics.record("effects=${wanted.size} processHeight=${processHeight()} surface=${surfaceWidth}x$surfaceHeight playing=${player.isPlaying}")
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

    private fun desiredEffects(settings: VideoFilterSettings): List<Effect> =
        pipeline.effects(settings.sharpness > 0f, processHeight(), surfaceWidth, surfaceHeight)

    /**
     * The height to shrink frames to before the filters run, or 0 to leave them alone. It is the height the video
     * will have once fitted into the surface, and only when that is clearly smaller than the video itself.
     */
    private fun processHeight(): Int {
        val format = player.videoFormat ?: return 0
        val rotated = format.rotationDegrees == 90 || format.rotationDegrees == 270
        val videoWidth = if (rotated) format.height else format.width
        val videoHeight = if (rotated) format.width else format.height
        if (videoWidth <= 0 || videoHeight <= 0 || surfaceWidth <= 0 || surfaceHeight <= 0) return 0
        val fit = min(surfaceWidth.toDouble() / videoWidth, surfaceHeight.toDouble() / videoHeight)
        val target = ((videoHeight * fit).roundToInt() / 2) * 2
        return if (target >= MIN_PROCESS_HEIGHT && target * SHRINK_THRESHOLD < videoHeight) target else 0
    }

    fun release() {
        job.cancel()
        pausedRefresh?.cancel()
        sizeSettle?.cancel()
        player.removeListener(listener)
    }

    private companion object {
        const val TAG = "VideoFilterController"
        const val PAUSED_REFRESH_MS = 150L
        const val SIZE_SETTLE_MS = 100L
        const val MIN_PROCESS_HEIGHT = 240
        const val SHRINK_THRESHOLD = 1.25
    }
}
