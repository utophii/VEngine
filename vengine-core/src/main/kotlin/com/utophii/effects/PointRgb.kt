package com.utophii.effects

import com.utophii.engine.FXEngine
import java.util.concurrent.ConcurrentHashMap
import java.util.logging.Logger
import kotlin.math.floor

// the own color of every point of a curve, surface, canvas or points generator, one formula per channel.
// Inside the channels localX, localY and localZ are the point's local coordinates before any transform
data class PointRgb(
    val r: String,
    val g: String,
    val b: String,
    val range: Range = Range.UNIT,
) {
    // UNIT channels are 0..1, BYTE channels are 0..255
    enum class Range { UNIT, BYTE }

    val channels: List<String> get() = listOf(r, g, b)

    // the batch already holds the variables of this sample
    internal fun evaluate(frame: FormulaFrame, effect: String, index: Int): Int {
        var rgb = 0
        for (i in CHANNEL_NAMES.indices) {
            val value = try {
                frame.eval(CHANNEL_NAMES[i])
            } catch (error: ArithmeticException) {
                warnFailure(effect, i, index, "an arithmetic error (${error.message})")
                return ParticleBuffer.NO_COLOR
            }
            if (!value.isFinite()) {
                warnFailure(effect, i, index, if (value.isNaN()) "NaN" else "infinite")
                return ParticleBuffer.NO_COLOR
            }
            rgb = (rgb shl 8) or channel(value)
        }
        return rgb
    }

    // packs three channel values into 0xRRGGBB
    fun pack(red: Double, green: Double, blue: Double): Int {
        if (!red.isFinite() || !green.isFinite() || !blue.isFinite()) return ParticleBuffer.NO_COLOR
        return (channel(red) shl 16) or (channel(green) shl 8) or channel(blue)
    }

    // clamps to the scale, then rounds half up: 0.5 in UNIT is 128, 127.5 in BYTE is 128
    fun channel(value: Double): Int {
        val scaled = when (range) {
            Range.UNIT -> value.coerceIn(0.0, 1.0) * MAX_CHANNEL
            Range.BYTE -> value.coerceIn(0.0, MAX_CHANNEL)
        }
        return floor(scaled + HALF).toInt()
    }

    companion object {
        const val LOCAL_X = "localX"
        const val LOCAL_Y = "localY"
        const val LOCAL_Z = "localZ"
        val LOCAL_NAMES = setOf(LOCAL_X, LOCAL_Y, LOCAL_Z)
        val CHANNEL_NAMES = listOf("r", "g", "b")
        private const val MAX_CHANNEL = 255.0
        private const val HALF = 0.5

        // one warning per effect and channel until the next reload
        private val warned = ConcurrentHashMap.newKeySet<String>()

        internal fun warnFailure(effect: String, channel: Int, index: Int, reason: String) {
            val key = "$effect:$channel"
            if (!warned.add(key)) return
            val logger = runCatching { FXEngine.scheduler().plugin.logger }.getOrElse { Logger.getLogger("VEngine") }
            logger.warning(
                "Effect '$effect': rgb.${CHANNEL_NAMES[channel]} is $reason at point $index. " +
                    "Points with an invalid RGB use the next color source in that frame.",
            )
        }

        fun resetWarnings() {
            warned.clear()
        }
    }
}