package io.github.aedev.flow.player.filter

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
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

    private val _presets = MutableStateFlow(readPresets())

    /** The looks the viewer saved, oldest first. */
    val presets: StateFlow<List<VideoFilterPreset>> = _presets.asStateFlow()

    /** Saves [settings] as [name]; a preset with the same name is replaced. Blank names are ignored. */
    fun savePreset(
        name: String,
        settings: VideoFilterSettings,
    ) {
        val clean = name.trim().take(MAX_NAME)
        if (clean.isEmpty()) return
        val saved = VideoFilterPreset(clean, settings.copy(enabled = false))
        writePresets((_presets.value.filterNot { it.name.equals(clean, ignoreCase = true) } + saved).takeLast(MAX_PRESETS))
    }

    fun deletePreset(name: String) {
        writePresets(_presets.value.filterNot { it.name == name })
    }

    private fun writePresets(list: List<VideoFilterPreset>) {
        _presets.value = list
        val array = JSONArray()
        list.forEach { preset ->
            val s = preset.settings
            array.put(
                JSONObject()
                    .put("name", preset.name)
                    .put(BRIGHTNESS, s.brightness.toDouble())
                    .put(CONTRAST, s.contrast.toDouble())
                    .put(SATURATION, s.saturation.toDouble())
                    .put(HUE, s.hue.toDouble())
                    .put(GAMMA, s.gamma.toDouble())
                    .put(SHARPNESS, s.sharpness.toDouble())
                    .put(TEMPERATURE, s.temperature.toDouble())
                    .put(TINT, s.tint.toDouble())
                    .put(GRADE, s.grade.name)
                    .put(GRADE_STRENGTH, s.gradeStrength.toDouble()),
            )
        }
        prefs.edit().putString(PRESETS, array.toString()).apply()
    }

    private fun readPresets(): List<VideoFilterPreset> =
        try {
            val array = JSONArray(prefs.getString(PRESETS, null) ?: "[]")
            (0 until array.length()).mapNotNull { index ->
                val o = array.optJSONObject(index) ?: return@mapNotNull null
                val name = o.optString("name").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                VideoFilterPreset(
                    name,
                    VideoFilterSettings(
                        brightness = o.optDouble(BRIGHTNESS, 0.0).toFloat().coerceIn(-1f, 1f),
                        contrast = o.optDouble(CONTRAST, 0.0).toFloat().coerceIn(-1f, 1f),
                        saturation = o.optDouble(SATURATION, 0.0).toFloat().coerceIn(-1f, 1f),
                        hue = o.optDouble(HUE, 0.0).toFloat().coerceIn(-180f, 180f),
                        gamma = o.optDouble(GAMMA, 1.0).toFloat().coerceIn(0.5f, 2f),
                        sharpness = o.optDouble(SHARPNESS, 0.0).toFloat().coerceIn(0f, 1f),
                        temperature = o.optDouble(TEMPERATURE, 0.0).toFloat().coerceIn(-1f, 1f),
                        tint = o.optDouble(TINT, 0.0).toFloat().coerceIn(-1f, 1f),
                        grade = runCatching { VideoGrade.valueOf(o.optString(GRADE)) }.getOrDefault(VideoGrade.NONE),
                        gradeStrength = o.optDouble(GRADE_STRENGTH, 1.0).toFloat().coerceIn(0f, 1f),
                    ),
                )
            }
        } catch (e: JSONException) {
            emptyList()
        }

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
        private const val PRESETS = "presets"
        private const val MAX_PRESETS = 30
        private const val MAX_NAME = 24

        @Volatile
        private var instance: VideoFilterStore? = null

        fun get(context: Context): VideoFilterStore =
            instance ?: synchronized(this) {
                instance ?: VideoFilterStore(context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE))
                    .also { instance = it }
            }
    }
}
