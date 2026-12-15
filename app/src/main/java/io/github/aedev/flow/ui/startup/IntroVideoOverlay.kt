package io.github.aedev.flow.ui.startup

import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.util.Log
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import io.github.aedev.flow.R
import io.github.aedev.flow.data.profile.ActiveProfile
import kotlinx.coroutines.delay

private const val TAG = "IntroVideo"

/** The opening video is about 3 s long; whatever happens, the app is never held longer than this. */
private const val INTRO_MAX_MS = 4_500L

/** Remembers for the life of the process that the opening video already played, so rotating or returning never replays it. */
private object IntroVideoState {
    @Volatile
    var played = false
}

/**
 * The opening screen: res/raw/intro_video.mp4 plays once on pure black each time the app starts, without sound,
 * then the app shows. A tap or Back skips it, and it gives up by itself after [INTRO_MAX_MS] if the video
 * can't play. It does not play in picture-in-picture or right after a profile switch, which has its own transition.
 *
 * The video is drawn on a TextureView, which composes like any other view; a SurfaceView sits behind the
 * window and the black backdrop would hide it.
 */
@Composable
internal fun IntroVideoOverlay(enabled: Boolean) {
    val context = LocalContext.current
    var visible by remember {
        mutableStateOf(!IntroVideoState.played && !ActiveProfile.get(context.applicationContext).afterSwitch)
    }
    val holder = remember { arrayOfNulls<MediaPlayer>(1) }
    val finish = {
        IntroVideoState.played = true
        visible = false
    }
    DisposableEffect(Unit) {
        onDispose {
            holder[0]?.release()
            holder[0] = null
        }
    }
    if (visible && enabled) {
        LaunchedEffect(Unit) {
            delay(INTRO_MAX_MS)
            finish()
        }
        BackHandler(onBack = finish)
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    // The opening screen is black by design, whatever the theme is.
                    .background(Color.Black)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = finish),
        ) {
            AndroidView(
                factory = { viewContext ->
                    TextureView(viewContext).apply {
                        surfaceTextureListener =
                            object : TextureView.SurfaceTextureListener {
                                override fun onSurfaceTextureAvailable(
                                    surfaceTexture: SurfaceTexture,
                                    width: Int,
                                    height: Int,
                                ) {
                                    holder[0]?.release()
                                    holder[0] =
                                        try {
                                            MediaPlayer().apply {
                                                viewContext.resources.openRawResourceFd(R.raw.intro_video).use { file ->
                                                    setDataSource(file.fileDescriptor, file.startOffset, file.length)
                                                }
                                                setSurface(Surface(surfaceTexture))
                                                isLooping = false
                                                setVolume(0f, 0f)
                                                setOnPreparedListener { it.start() }
                                                setOnCompletionListener { finish() }
                                                setOnErrorListener { _, what, extra ->
                                                    Log.w(TAG, "Intro video failed ($what/$extra)")
                                                    finish()
                                                    true
                                                }
                                                prepareAsync()
                                            }
                                        } catch (e: Exception) {
                                            Log.w(TAG, "Intro video could not start", e)
                                            finish()
                                            null
                                        }
                                }

                                override fun onSurfaceTextureSizeChanged(
                                    surfaceTexture: SurfaceTexture,
                                    width: Int,
                                    height: Int,
                                ) = Unit

                                override fun onSurfaceTextureDestroyed(surfaceTexture: SurfaceTexture): Boolean {
                                    holder[0]?.release()
                                    holder[0] = null
                                    return true
                                }

                                override fun onSurfaceTextureUpdated(surfaceTexture: SurfaceTexture) = Unit
                            }
                    }
                },
                modifier = Modifier.align(Alignment.Center).fillMaxWidth().aspectRatio(1f),
            )
        }
    }
}
