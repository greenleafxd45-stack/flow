package io.github.aedev.flow.player.filter

import android.content.Context
import android.graphics.Bitmap
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.ColorLut
import androidx.media3.effect.ConvolutionFunction1D
import androidx.media3.effect.GlShaderProgram
import androidx.media3.effect.RgbMatrix
import androidx.media3.effect.SeparableConvolution
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * The filter values the effects read on every frame. Changing [settings] changes the picture on the next frame
 * without touching the video pipeline, which is what keeps dragging a slider smooth.
 */
internal class LiveFilterParams {
    @Volatile
    var settings: VideoFilterSettings = VideoFilterSettings()
}

/**
 * The three effects Media3 draws over each frame, created once and kept for the life of the player:
 *  1. a colour matrix for hue, saturation, temperature, tint, contrast and brightness,
 *  2. a lookup table for gamma and the colour-grade look,
 *  3. a sharpening convolution, only in the list while sharpness is above zero.
 * Each one reads [LiveFilterParams] per frame, so the list only changes when sharpness is switched on or off.
 */
@OptIn(UnstableApi::class)
internal class VideoFilterPipeline(
    params: LiveFilterParams,
) {
    private val color = ColorAdjustment(params)
    private val lut = LiveColorLut(params)
    private val sharpen = Sharpen(params)

    fun effects(withSharpen: Boolean): List<Effect> = if (withSharpen) listOf(color, lut, sharpen) else listOf(color, lut)
}

/** Hue, saturation, temperature, tint, contrast and brightness as a single 4x4 colour matrix, read per frame. */
@OptIn(UnstableApi::class)
internal class ColorAdjustment(
    private val params: LiveFilterParams,
) : RgbMatrix {
    private var builtFor: VideoFilterSettings? = null
    private var matrix = FloatArray(16)

    override fun getMatrix(
        presentationTimeUs: Long,
        useHdr: Boolean,
    ): FloatArray {
        val s = params.settings
        if (s != builtFor) {
            matrix = compose(s.brightness, s.contrast, s.saturation, s.hue, s.temperature, s.tint)
            builtFor = s
        }
        return matrix
    }

    private companion object {
        const val LUMA_R = 0.2126
        const val LUMA_G = 0.7152
        const val LUMA_B = 0.0722

        fun compose(
            brightness: Float,
            contrast: Float,
            saturation: Float,
            hue: Float,
            temperature: Float,
            tint: Float,
        ): FloatArray {
            var a = identity()
            fun then(next: Array<DoubleArray>) {
                a = multiply(next, a)
            }
            if (hue != 0f) then(hueRotation(Math.toRadians(hue.toDouble())))
            if (saturation != 0f) then(saturationMatrix(1.0 + saturation))
            if (temperature != 0f || tint != 0f) {
                then(
                    diagonal(
                        1.0 + 0.25 * temperature + 0.08 * tint,
                        1.0 - 0.20 * tint,
                        1.0 - 0.25 * temperature + 0.08 * tint,
                    ),
                )
            }
            // Contrast pivots on mid grey: out = factor * in + 0.5 * (1 - factor).
            val factor = (1.0 + contrast) / (1.0001 - contrast)
            then(diagonal(factor, factor, factor))
            val offset = 0.5 * (1.0 - factor) + 0.5 * brightness
            // Column-major 4x4, applied to (r, g, b, 1); alpha passes through.
            val out = FloatArray(16)
            for (row in 0..2) {
                for (col in 0..2) out[col * 4 + row] = a[row][col].toFloat()
                out[12 + row] = offset.toFloat()
            }
            out[15] = 1f
            return out
        }

        fun identity(): Array<DoubleArray> = diagonal(1.0, 1.0, 1.0)

        fun diagonal(
            r: Double,
            g: Double,
            b: Double,
        ): Array<DoubleArray> =
            arrayOf(
                doubleArrayOf(r, 0.0, 0.0),
                doubleArrayOf(0.0, g, 0.0),
                doubleArrayOf(0.0, 0.0, b),
            )

        fun multiply(
            left: Array<DoubleArray>,
            right: Array<DoubleArray>,
        ): Array<DoubleArray> =
            Array(3) { row -> DoubleArray(3) { col -> (0..2).sumOf { k -> left[row][k] * right[k][col] } } }

        fun saturationMatrix(s: Double): Array<DoubleArray> =
            arrayOf(
                doubleArrayOf((1 - s) * LUMA_R + s, (1 - s) * LUMA_G, (1 - s) * LUMA_B),
                doubleArrayOf((1 - s) * LUMA_R, (1 - s) * LUMA_G + s, (1 - s) * LUMA_B),
                doubleArrayOf((1 - s) * LUMA_R, (1 - s) * LUMA_G, (1 - s) * LUMA_B + s),
            )

        /** The luminance-keeping hue rotation of the SVG/CSS filter spec. */
        fun hueRotation(radians: Double): Array<DoubleArray> {
            val c = cos(radians)
            val s = sin(radians)
            return arrayOf(
                doubleArrayOf(0.213 + c * 0.787 - s * 0.213, 0.715 - c * 0.715 - s * 0.715, 0.072 - c * 0.072 + s * 0.928),
                doubleArrayOf(0.213 - c * 0.213 + s * 0.143, 0.715 + c * 0.285 + s * 0.140, 0.072 - c * 0.072 - s * 0.283),
                doubleArrayOf(0.213 - c * 0.213 - s * 0.787, 0.715 - c * 0.715 + s * 0.715, 0.072 + c * 0.928 + s * 0.072),
            )
        }
    }
}

private const val LUT_SIZE = 25

private data class LutKey(
    val gamma: Float,
    val grade: VideoGrade,
    val strength: Float,
)

/**
 * A colour lookup table for gamma and the grade look whose texture is rebuilt on the GL thread the moment the
 * settings change, so moving the gamma slider or picking a look needs no pipeline rebuild. HDR video, which
 * Media3 can't run a lookup table on, passes through unchanged.
 */
@OptIn(UnstableApi::class)
private class LiveColorLut(
    private val params: LiveFilterParams,
) : ColorLut {
    private var textureId = NO_TEXTURE
    private var builtFor: LutKey? = null

    override fun getLutTextureId(presentationTimeUs: Long): Int {
        refresh()
        return textureId
    }

    override fun getLength(presentationTimeUs: Long): Int = LUT_SIZE

    override fun release() {
        if (textureId != NO_TEXTURE) GlUtil.deleteTexture(textureId)
        textureId = NO_TEXTURE
        builtFor = null
    }

    override fun toGlShaderProgram(
        context: Context,
        useHdr: Boolean,
    ): GlShaderProgram =
        if (useHdr) PassThrough.toGlShaderProgram(context, true) else super<ColorLut>.toGlShaderProgram(context, false)

    private fun refresh() {
        val s = params.settings
        val key = LutKey(s.gamma, s.grade, s.gradeStrength)
        if (key == builtFor && textureId != NO_TEXTURE) return
        val bitmap = buildBitmap(key)
        val fresh = GlUtil.createTexture(bitmap)
        bitmap.recycle()
        if (textureId != NO_TEXTURE) GlUtil.deleteTexture(textureId)
        textureId = fresh
        builtFor = key
    }

    private fun buildBitmap(key: LutKey): Bitmap {
        val last = (LUT_SIZE - 1).toDouble()
        val inverse = 1.0 / key.gamma
        val curve = DoubleArray(LUT_SIZE) { (it / last).pow(inverse) }
        val colors = IntArray(LUT_SIZE * LUT_SIZE * LUT_SIZE)
        val graded = DoubleArray(3)
        for (r in 0 until LUT_SIZE) {
            for (g in 0 until LUT_SIZE) {
                for (b in 0 until LUT_SIZE) {
                    val cr = curve[r]
                    val cg = curve[g]
                    val cb = curve[b]
                    gradeColor(key.grade, cr, cg, cb, graded)
                    val or = cr + (graded[0] - cr) * key.strength
                    val og = cg + (graded[1] - cg) * key.strength
                    val ob = cb + (graded[2] - cb) * key.strength
                    colors[b + LUT_SIZE * (g + LUT_SIZE * r)] = (0xFF shl 24) or (to8(or) shl 16) or (to8(og) shl 8) or to8(ob)
                }
            }
        }
        return Bitmap.createBitmap(colors, LUT_SIZE, LUT_SIZE * LUT_SIZE, Bitmap.Config.ARGB_8888)
    }

    private object PassThrough : RgbMatrix {
        private val identity = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)

        override fun getMatrix(
            presentationTimeUs: Long,
            useHdr: Boolean,
        ): FloatArray = identity
    }

    private companion object {
        const val NO_TEXTURE = -1
    }
}

private fun to8(value: Double): Int = (value.coerceIn(0.0, 1.0) * 255.0 + 0.5).toInt()

private fun curve(
    x: Double,
    contrast: Double,
): Double = (x - 0.5) * contrast + 0.5

/** Writes the colour the look [grade] gives to (r, g, b) into [out]; every value is nominally 0 to 1. */
private fun gradeColor(
    grade: VideoGrade,
    r: Double,
    g: Double,
    b: Double,
    out: DoubleArray,
) {
    val luma = 0.2126 * r + 0.7152 * g + 0.0722 * b
    val shadows = (1.0 - luma) * (1.0 - luma)
    val highlights = luma * luma
    var or = r
    var og = g
    var ob = b
    fun saturate(s: Double) {
        val l = 0.2126 * or + 0.7152 * og + 0.0722 * ob
        or = l + (or - l) * s
        og = l + (og - l) * s
        ob = l + (ob - l) * s
    }
    when (grade) {
        VideoGrade.NONE -> Unit
        VideoGrade.CINEMATIC -> {
            // Teal in the shadows, orange in the highlights, a little more contrast.
            or += -0.05 * shadows + 0.07 * highlights
            og += 0.01 * shadows + 0.02 * highlights
            ob += 0.07 * shadows - 0.06 * highlights
            or = curve(or, 1.08)
            og = curve(og, 1.08)
            ob = curve(ob, 1.08)
        }
        VideoGrade.WARM_FILM -> {
            or = or * 1.07 * 0.96 + 0.03
            og = og * 1.01 * 0.96 + 0.03
            ob = ob * 0.90 * 0.96 + 0.03
        }
        VideoGrade.COOL -> {
            or *= 0.92
            og *= 0.99
            ob *= 1.08
        }
        VideoGrade.VINTAGE -> {
            saturate(0.75)
            or = or * 1.05 * 0.88 + 0.07
            og = og * 0.88 + 0.07
            ob = ob * 0.90 * 0.88 + 0.07
        }
        VideoGrade.VIVID -> {
            saturate(1.4)
            or = curve(or, 1.1)
            og = curve(og, 1.1)
            ob = curve(ob, 1.1)
        }
        VideoGrade.NOIR -> {
            val grey = curve(luma, 1.3)
            or = grey
            og = grey
            ob = grey
        }
        VideoGrade.SEPIA -> {
            or = 0.393 * r + 0.769 * g + 0.189 * b
            og = 0.349 * r + 0.686 * g + 0.168 * b
            ob = 0.272 * r + 0.534 * g + 0.131 * b
        }
        VideoGrade.SUNSET -> {
            or += 0.08 * highlights + 0.03
            og -= 0.02
            ob += 0.06 * shadows - 0.04 * highlights
            saturate(1.15)
        }
    }
    out[0] = or
    out[1] = og
    out[2] = ob
}

/** A sharpening filter: a 3-tap kernel [-a, 1 + 2a, -a] run along both axes, read per frame. It sums to 1, so brightness is kept. */
@OptIn(UnstableApi::class)
private class Sharpen(
    private val params: LiveFilterParams,
) : SeparableConvolution() {
    override fun getConvolution(presentationTimeUs: Long): ConvolutionFunction1D =
        Kernel(params.settings.sharpness.coerceIn(0f, 1f) * MAX_SIDE_WEIGHT)

    private data class Kernel(
        private val side: Float,
    ) : ConvolutionFunction1D {
        override fun domainStart(): Float = -1.5f

        override fun domainEnd(): Float = 1.5f

        override fun value(samplePosition: Float): Float {
            val distance = abs(samplePosition)
            return when {
                distance < 0.5f -> 1f + 2f * side
                distance < 1.5f -> -side
                else -> 0f
            }
        }
    }

    private companion object {
        const val MAX_SIDE_WEIGHT = 0.35f
    }
}
