package io.github.aedev.flow.ui.startup

import android.net.Uri
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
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

/** Remembers for the life of the process that the opening video already played, so rotating or returning never replays it. */
private object IntroVideoState {
    @Volatile
    var played = false
}

/**
 * The opening screen: res/raw/intro_video.mp4 plays once on pure black each time the app starts, without sound,
 * then the app shows. A tap or Back skips it. It does not play in picture-in-picture or right after a profile
 * switch, which has its own transition.
 */
@Composable
internal fun IntroVideoOverlay(enabled: Boolean) {
    val context = LocalContext.current
    var visible by remember {
        mutableStateOf(!IntroVideoState.played && !ActiveProfile.get(context.applicationContext).afterSwitch)
    }
    if (!visible || !enabled) return
    val finish = {
        IntroVideoState.played = true
        visible = false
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
                VideoView(viewContext).apply {
                    setBackgroundColor(android.graphics.Color.BLACK)
                    setVideoURI(Uri.parse("android.resource://${viewContext.packageName}/${R.raw.intro_video}"))
                    setOnPreparedListener { player ->
                        player.isLooping = false
                        player.setVolume(0f, 0f)
                        start()
                    }
                    setOnCompletionListener { finish() }
                    setOnErrorListener { _, _, _ ->
                        finish()
                        true
                    }
                }
            },
            onRelease = { it.stopPlayback() },
            modifier = Modifier.align(Alignment.Center).fillMaxWidth().aspectRatio(1f),
        )
    }
}
