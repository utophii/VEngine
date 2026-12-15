package com.utophii.effects

import com.utophii.api.DisplayOptions
import com.utophii.api.EffectHandle
import com.utophii.api.EffectOptions
import com.utophii.api.FollowDefaults
import com.utophii.engine.FXEngine
import com.utophii.math.ExpressionFunctions
import org.bukkit.Location
import org.bukkit.entity.Display
import org.bukkit.util.Vector
import java.util.concurrent.ConcurrentHashMap
import java.util.logging.Logger

// a one-block square in local XY. Each cell keeps the same display slot even at zero opacity
class CanvasEffect(
    name: String,
    private val rgb: PointRgb? = null,
    value: String? = null,
    alpha: String? = null,
    parameters: Map<String, Double> = emptyMap(),
    functions: ExpressionFunctions = ExpressionFunctions.EMPTY,
    override val followDefaults: FollowDefaults? = null,
) : AbstractParticleEffect(name), ConfiguredPrimitive {
    private val defaults = parameters.toMap()
    private val program = FormulaProgram(buildMap {
        if (value != null) put("value", value)
        if (alpha != null) put("alpha", alpha)
        if (rgb != null) putAll(PointRgb.CHANNEL_NAMES.zip(rgb.channels))
    }, functions)
    private val warned = ConcurrentHashMap.newKeySet<String>()

    override fun play(center: Location, opts: EffectOptions): EffectHandle =
        super.play(center, if (opts.display == null) opts.copy(display = defaultDisplay()) else opts)

    override fun calculateGeometry(buffer: ParticleBuffer, center: Location, opts: EffectOptions, time: Double) {
        val variables = defaults + opts.parameters + mapOf("time" to time, "duration" to opts.duration.toDouble())
        val frame = program.frame(variables, CELL_VARIABLES)
        frame[PointRgb.LOCAL_Z] = 0.0
        val hasValue = frame.has("value")
        val hasAlpha = frame.has("alpha")
        val orient = opts.surfacePlacement == null && opts.display.acceptsPointOrientation
        buffer.acquire(CELLS)
        for (row in 0 until SIDE) {
            val y = 0.5 - (row + 0.5) * CELL_SIZE
            frame["v"] = row.toDouble() / (SIDE - 1)
            frame[PointRgb.LOCAL_Y] = y
            for (column in 0 until SIDE) {
                val index = row * SIDE + column
                val x = (column + 0.5) * CELL_SIZE - 0.5
                frame["u"] = column.toDouble() / (SIDE - 1)
                frame[PointRgb.LOCAL_X] = x
                writeParticle(buffer, index, x, y, 0.0, center, opts, time)
                // writeParticle already orients surface-placed models
                if (orient) buffer.orientation(index, buffer.transform.rotation)

                // make one noise sample usable for both the gradient and the opacity mask
                val order = index.toDouble() / (CELLS - 1)
                frame["value"] = order
                if (hasValue) {
                    val value = sample(frame, "value", index, order)
                    buffer.value(index, value)
                    frame["value"] = value
                }
                if (hasAlpha) buffer.alpha(index, sample(frame, "alpha", index, 0.0))
                if (rgb != null) {
                    val color = rgb.evaluate(frame, name, index)
                    if (color != ParticleBuffer.NO_COLOR) buffer.color(index, color, exact = true)
                }
            }
        }
    }

    private fun sample(frame: FormulaFrame, field: String, index: Int, fallback: Double): Double {
        val value = try {
            frame.eval(field)
        } catch (_: ArithmeticException) {
            Double.NaN
        }
        if (value.isFinite()) return value.coerceIn(0.0, 1.0)
        if (warned.add(field)) {
            val logger = runCatching { FXEngine.scheduler().plugin.logger }.getOrElse { Logger.getLogger("VEngine") }
            logger.warning("Effect '$name' has an invalid canvas.$field at cell $index. Using $fallback for this cell.")
        }
        return fallback
    }

    companion object {
        const val SIDE = 8
        const val CELL_SIZE = 1.0 / SIDE
        private const val CELLS = SIDE * SIDE
        private val CELL_VARIABLES = setOf("u", "v", "value") + PointRgb.LOCAL_NAMES

        internal fun defaultDisplay() = DisplayOptions(
            type = DisplayOptions.Type.PIXEL,
            billboard = Display.Billboard.FIXED,
            size = Vector(CELL_SIZE, CELL_SIZE, CELL_SIZE),
        )
    }
}