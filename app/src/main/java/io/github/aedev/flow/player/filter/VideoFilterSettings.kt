package io.github.aedev.flow.player.filter

/** A look applied on top of the video: a preset the colours are pushed toward, at the strength [VideoFilterSettings.gradeStrength]. */
enum class VideoGrade {
    NONE,
    CINEMATIC,
    WARM_FILM,
    COOL,
    VINTAGE,
    VIVID,
    NOIR,
    SEPIA,
    SUNSET,
}

/** A look the viewer saved under a name; applying it sets every slider and the grade at once. */
data class VideoFilterPreset(
    val name: String,
    val settings: VideoFilterSettings,
)

/**
 * Every picture adjustment the player can apply while a video plays. Ranges are what the sliders move over;
 * the neutral value of each leaves the video untouched.
 */
data class VideoFilterSettings(
    val enabled: Boolean = false,
    /** -1 to 1; 0 is neutral. */
    val brightness: Float = 0f,
    /** -1 to 1; 0 is neutral. */
    val contrast: Float = 0f,
    /** -1 (grey) to 1 (twice as strong); 0 is neutral. */
    val saturation: Float = 0f,
    /** -180 to 180 degrees around the colour wheel; 0 is neutral. */
    val hue: Float = 0f,
    /** 0.5 (darker midtones) to 2 (lighter midtones); 1 is neutral. */
    val gamma: Float = 1f,
    /** 0 to 1; 0 is neutral. */
    val sharpness: Float = 0f,
    /** -1 (cooler) to 1 (warmer); 0 is neutral. */
    val temperature: Float = 0f,
    /** -1 (greener) to 1 (more magenta); 0 is neutral. */
    val tint: Float = 0f,
    val grade: VideoGrade = VideoGrade.NONE,
    /** 0 to 1: how far the colours are moved toward [grade]. */
    val gradeStrength: Float = 1f,
) {
    /** True when no adjustment changes the picture, whatever [enabled] says. */
    val isNeutral: Boolean
        get() =
            brightness == 0f && contrast == 0f && saturation == 0f && hue == 0f && gamma == 1f &&
                sharpness == 0f && temperature == 0f && tint == 0f && grade == VideoGrade.NONE

    /** The same filters with every adjustment back at neutral; [enabled] stays as it is. */
    fun reset(): VideoFilterSettings = VideoFilterSettings(enabled = enabled)
}
