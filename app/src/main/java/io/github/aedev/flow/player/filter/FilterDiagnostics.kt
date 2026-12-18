package io.github.aedev.flow.player.filter

import android.content.Context
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * A short memory of what the picture filters did, printed at the top of the diagnostics report so a problem with
 * them can be read without guessing: the settings, the sizes involved, and the last things the pipeline did.
 */
object FilterDiagnostics {
    private const val MAX_EVENTS = 40
    private val events = ArrayDeque<String>()
    private val clock = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    fun record(message: String) {
        val line = "${synchronized(clock) { clock.format(Date()) }} $message"
        synchronized(events) {
            events.addLast(line)
            while (events.size > MAX_EVENTS) events.removeFirst()
        }
    }

    fun summary(context: Context): String {
        val store = VideoFilterStore.get(context)
        val s = store.state.value
        return buildString {
            appendLine(
                "enabled=${s.enabled} brightness=${s.brightness} contrast=${s.contrast} saturation=${s.saturation} " +
                    "hue=${s.hue} gamma=${s.gamma} sharpness=${s.sharpness} temperature=${s.temperature} tint=${s.tint} " +
                    "grade=${s.grade}@${s.gradeStrength} presets=${store.presets.value.size}",
            )
            val recent = synchronized(events) { events.toList() }
            if (recent.isEmpty()) appendLine("(no filter events this session)") else recent.forEach { appendLine(it) }
        }.trimEnd()
    }
}
