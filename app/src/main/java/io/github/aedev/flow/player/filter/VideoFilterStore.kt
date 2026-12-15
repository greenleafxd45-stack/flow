package io.github.aedev.flow.player.filter

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Where the picture filters are kept. They describe the screen the viewer is watching on, not a profile, so they
 * are one set for the whole device. Read straight from SharedPreferences because the player needs them
 * the moment it is created, before any coroutine could load them.
 */
class VideoFilterStore private constructor(
    private val prefs: SharedPreferences,
) {
    private val _state = MutableStateFlow(read())
    val state: StateFlow<VideoFilterSettings> = _state.asStateFlow()

    fun update(change: (VideoFilterSettings) -> VideoFilterSettings) {
        val next = change(_state.value)
        if (next == _state.value) return
        _state.value = next
        prefs
            .edit()
            .putBoolean(ENABLED, next.enabled)
            .putFloat(BRIGHTNESS, next.brightness)
            .putFloat(CONTRAST, next.contrast)
            .putFloat(SATURATION, next.saturation)
            .putFloat(HUE, next.hue)
            .putFloat(GAMMA, next.gamma)
            .putFloat(SHARPNESS, next.sharpness)
            .putFloat(TEMPERATURE, next.temperature)
            .putFloat(TINT, next.tint)
            .putString(GRADE, next.grade.name)
            .putFloat(GRADE_STRENGTH, next.gradeStrength)
            .apply()
    }

    private fun read(): VideoFilterSettings =
        VideoFilterSettings(
            enabled = prefs.getBoolean(ENABLED, false),
            brightness = prefs.getFloat(BRIGHTNESS, 0f).coerceIn(-1f, 1f),
            contrast = prefs.getFloat(CONTRAST, 0f).coerceIn(-1f, 1f),
            saturation = prefs.getFloat(SATURATION, 0f).coerceIn(-1f, 1f),
            hue = prefs.getFloat(HUE, 0f).coerceIn(-180f, 180f),
            gamma = prefs.getFloat(GAMMA, 1f).coerceIn(0.5f, 2f),
            sharpness = prefs.getFloat(SHARPNESS, 0f).coerceIn(0f, 1f),
            temperature = prefs.getFloat(TEMPERATURE, 0f).coerceIn(-1f, 1f),
            tint = prefs.getFloat(TINT, 0f).coerceIn(-1f, 1f),
            grade = runCatching { VideoGrade.valueOf(prefs.getString(GRADE, null).orEmpty()) }.getOrDefault(VideoGrade.NONE),
            gradeStrength = prefs.getFloat(GRADE_STRENGTH, 1f).coerceIn(0f, 1f),
        )

    companion object {
        private const val FILE = "video_filters"
        private const val ENABLED = "enabled"
        private const val BRIGHTNESS = "brightness"
        private const val CONTRAST = "contrast"
        private const val SATURATION = "saturation"
        private const val HUE = "hue"
        private const val GAMMA = "gamma"
        private const val SHARPNESS = "sharpness"
        private const val TEMPERATURE = "temperature"
        private const val TINT = "tint"
        private const val GRADE = "grade"
        private const val GRADE_STRENGTH = "grade_strength"

        @Volatile
        private var instance: VideoFilterStore? = null

        fun get(context: Context): VideoFilterStore =
            instance ?: synchronized(this) {
                instance ?: VideoFilterStore(context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE))
                    .also { instance = it }
            }
    }
}
