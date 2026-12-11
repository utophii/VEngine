package com.utophii.effects

import com.utophii.api.ColorInterpolation
import com.utophii.api.CompositeEffectHandle
import com.utophii.api.EffectHandle
import com.utophii.api.EffectOptions
import com.utophii.api.FollowDefaults
import com.utophii.api.ParticleEffect
import com.utophii.engine.FXEngine
import com.utophii.engine.FollowAnchor
import com.utophii.engine.PlaceholderExpression
import com.utophii.math.EasingType
import org.bukkit.Color
import org.bukkit.Location
import org.bukkit.entity.Player
import org.bukkit.util.Vector

// YAML-driven composite effect assembled from primitive particle effects
// a scripted effect is composed from layers. Each layer references a primitive effect, has its own timing window, static options, and animated numeric tracks
class ScriptedEffect(
    override val name: String,
    val defaultDurationTicks: Long,
    private val layers: List<ScriptedLayer>,
    override val followDefaults: FollowDefaults? = null,
    private val emitters: List<EffectEmitter> = emptyList(),
    // duration: written as a placeholder formula
    private val durationFormula: PlaceholderExpression? = null,
) : ParticleEffect {

    val layerCount: Int get() = layers.size

    val hasDurationFormula: Boolean get() = durationFormula != null

    // registry names this effect spawns through emitters: and then:
    val emittedEffects: List<String>
        get() = emitters.map(EffectEmitter::effect)

    // plays every active layer with async calculation and sync rendering
    // each layer uses its own particle/material options, which is why this class owns rendering instead of delegating to [AbstractParticleEffect]
    override fun play(center: Location, opts: EffectOptions): EffectHandle {
        val stableCenter = center.clone()
        // placeholders are read once here
        val subject = subjectOf(opts)
        val totalDuration = totalDuration(opts, subject)
        val childHandles = mutableListOf<EffectHandle>()
        val compositeId = "$name#${FXEngine.nextScriptedId()}"
        // one anchor for all layers so every layer sees the same pose
        val anchor = opts.follow?.let { follow -> FollowAnchor(follow.withDefaults(followDefaults), stableCenter) }
        val keepAlive = anchor?.let {
            {
                anchor.isAlive().also { alive -> if (!alive) FXEngine.stop(compositeId) }
            }
        }

        layers.map { it.bind(subject) }.forEach { bound ->
            val primitive = (bound.inlineEffect ?: FXEngine.primitiveEffect(bound.effect)) ?: return@forEach
            val layer = withPlayParameters(bound, primitive, opts, subject)
            val startTick = layer.startTick.coerceAtLeast(MIN_START_TICKS)
            if (startTick >= totalDuration) {
                return@forEach
            }

            val remainingDuration = (totalDuration - startTick).coerceAtLeast(MIN_DURATION_TICKS)
            val layerDuration = layer.durationTicks?.coerceAtLeast(MIN_DURATION_TICKS) ?: remainingDuration
            val clampedDuration = layerDuration.coerceAtMost(remainingDuration)
            val renderer = FrameRenderer(stableCenter)
            // frames of one layer are calculated one at a time
            var lastSize = 0

            val baseOptions = layer.mergedBase(opts)
            val flock = FlockingChain.from(baseOptions, primitive)
            val geometry = flock?.geometryOptions ?: baseOptions
            val handle = FXEngine.scheduler().scheduleFrames(
                effectName = "${name}_${layer.effect}",
                initialDelayTicks = startTick,
                durationTicks = clampedDuration,
                calculate = { time ->
                    val resolvedOptions = layer.resolveBaseOptions(geometry, time)
                    val buffer = ParticleBufferPool.obtain(stableCenter, lastSize)
                    try {
                        // primitives write directly into the pooled buffer; fall back to a copy for non-primitive effects
                        val cast = primitive as? AbstractParticleEffect
                        if (cast?.calculateOnRender == true) {
                            buffer.acquire(0)
                        } else if (cast != null) {
                            cast.calculateInto(buffer, stableCenter, resolvedOptions, time)
                        } else {
                            val fallback = primitive.calculate(stableCenter, resolvedOptions, time)
                            buffer.acquire(fallback.size)
                            fallback.forEachIndexed { index, location ->
                                val target = buffer.location(index)
                                target.x = location.x
                                target.y = location.y
                                target.z = location.z
                            }
                        }
                        if (cast?.calculateOnRender != true) flock?.apply(buffer.list(), stableCenter, time)
                        lastSize = buffer.list().size
                        LayerFrame(resolvedOptions, buffer)
                    } catch (t: Throwable) {
                        ParticleBufferPool.release(buffer)
                        throw t
                    }
                },
                render = { time, frame ->
                    val cast = primitive as? AbstractParticleEffect
                    if (cast?.calculateOnRender == true) {
                        cast.calculateForRender(frame.positions, stableCenter, frame.options, time, anchor)
                        lastSize = frame.positions.list().size
                    } else {
                        anchor?.apply(frame.positions.list())
                    }
                    renderer.render(frame.positions, frame.options, time, anchor, clampedDuration)
                },
                release = { frame -> ParticleBufferPool.release(frame.positions) },
                onStop = renderer::dispose,
                keepAlive = keepAlive,
            )
            childHandles.add(handle)
        }

        // with emitters the runner decides when the whole group is over, since spawned effects may outlive the layers
        val runner = emitters.takeIf(List<EffectEmitter>::isNotEmpty)?.let { list ->
            EmitterRunner(compositeId, list, totalDuration, stableCenter, opts.follow?.withDefaults(followDefaults), opts)
                .also(childHandles::add)
        }

        val composite = CompositeEffectHandle(compositeId, name, childHandles)
        // track the composite only: layer tasks are internal and must not inflate placeholder counts
        val ttl = if (runner != null) EffectOptions.INFINITE_DURATION else totalDuration
        FXEngine.scheduler().registerComposite(composite, ttl, stableCenter, anchor)
        runner?.start()
        return composite
    }

    // calculates all active layer positions for the supplied frame time
    // this method merges all active layer positions into a single list, but per-layer rendering options such as particle type are only preserved in [play]
    override fun calculate(center: Location, opts: EffectOptions, time: Double): List<Location> {
        val subject = subjectOf(opts)
        val totalDuration = totalDuration(opts, subject)
        return layers.asSequence()
            .filter { layer -> layer.isActiveAt(time, totalDuration) }
            .map { layer -> layer.bind(subject) }
            .flatMap { layer ->
                val primitive = (layer.inlineEffect ?: FXEngine.primitiveEffect(layer.effect)) ?: return@flatMap emptySequence<Location>()
                val localTime = time - layer.startTick
                val base = layer.mergedBase(opts)
                val flock = FlockingChain.from(base, primitive)
                if (flock == null) {
                    primitive.calculate(center, layer.resolveBaseOptions(base, localTime), localTime).asSequence()
                } else {
                    var points = emptyList<Location>()
                    flock.preview(localTime) { tick ->
                        val options = layer.resolveBaseOptions(flock.geometryOptions, tick)
                        points = primitive.calculate(center, options, tick).map(Location::clone)
                        flock.apply(points, center, tick)
                    }
                    points.asSequence()
                }
            }
            .toList()
    }

    private fun totalDuration(runtime: EffectOptions, subject: Player?): Long {
        return if (runtime.duration != EffectOptions.DEFAULT_DURATION_TICKS) {
            runtime.duration.coerceAtLeast(MIN_DURATION_TICKS)
        } else {
            (durationFormula?.evaluate(subject)?.toLong() ?: defaultDurationTicks).coerceAtLeast(MIN_DURATION_TICKS)
        }
    }

    // values the primitive fixes once per play, such as a random seed, join the layer's own parameters
    private fun withPlayParameters(layer: ScriptedLayer, primitive: ParticleEffect, runtime: EffectOptions, subject: Player?): ScriptedLayer {
        val extra = (primitive as? AbstractParticleEffect)?.playParameters(layer.options.parameters + runtime.parameters, subject).orEmpty()
        if (extra.isEmpty()) {
            return layer
        }
        return layer.copy(options = layer.options.toBuilder().parameters(layer.options.parameters + extra).build())
    }

    // a followed player stands in for an explicit subject
    private fun subjectOf(opts: EffectOptions): Player? = opts.subject ?: opts.follow?.entity as? Player

    private data class LayerFrame(
        val options: EffectOptions,
        val positions: ParticleBuffer,
    )

    companion object {
        private const val MIN_START_TICKS = 0L
        private const val MIN_DURATION_TICKS = 1L
    }
}

// one runtime layer inside a [ScriptedEffect]
data class ScriptedLayer(
    val effect: String,
    val startTick: Long,
    val durationTicks: Long?,
    val options: EffectOptions,
    val animation: NumericAnimation = NumericAnimation.EMPTY,
    // values written as placeholder formulas
    val scaleFormula: PlaceholderExpression? = null,
    val parameterFormulas: Map<String, PlaceholderExpression> = emptyMap(),
    val inlineEffect: ParticleEffect? = null,
) {

    // this layer with its placeholder formulas evaluated for one play
    fun bind(subject: Player?): ScriptedLayer {
        if (scaleFormula == null && parameterFormulas.isEmpty()) {
            return this
        }
        val builder = options.toBuilder()
        scaleFormula?.evaluate(subject)?.takeIf { it > 0.0 }?.let(builder::scale)
        if (parameterFormulas.isNotEmpty()) {
            builder.parameters(options.parameters + parameterFormulas.mapValues { (_, formula) -> formula.evaluate(subject) })
        }
        return copy(options = builder.build(), scaleFormula = null, parameterFormulas = emptyMap())
    }

    // resolves the final layer options for one frame
    fun resolveOptions(runtime: EffectOptions, time: Double): EffectOptions {
        val base = mergedBase(runtime)
        return resolveBaseOptions(base, time)
    }

    // resolves the final layer options for one frame using pre-merged base options
    fun resolveBaseOptions(base: EffectOptions, time: Double): EffectOptions {
        if (animation.tracks.isEmpty()) return base
        val animated = animation.apply(base, time)
        return animated.toBuilder()
            .duration(base.duration)
            .build()
    }

    // layer options merged with runtime options once at play scheduling
    fun mergedBase(runtime: EffectOptions): EffectOptions {
        val mergedParameters = options.parameters + runtime.parameters
        val builder = options.toBuilder()

        // scale = layerScale * runtimeScale
        builder.scale(options.scale * runtime.scale)
        builder.rotationYaw(options.rotationYaw + runtime.rotationYaw)
        builder.rotationPitch(options.rotationPitch + runtime.rotationPitch)
        builder.rotationRoll(options.rotationRoll + runtime.rotationRoll)

        (runtime.tiltAxis ?: options.tiltAxis)?.let(builder::tiltAxis)
        val tiltAngle = if (runtime.tiltAxis != null) runtime.tiltAngle else options.tiltAngle + runtime.tiltAngle
        builder.tiltAngle(tiltAngle)

        if (runtime.receivers.isNotEmpty()) builder.receivers(runtime.receivers)
        if (runtime.modifiers.isNotEmpty()) builder.modifiers(options.modifiers + runtime.modifiers)
        builder.parameters(mergedParameters)

        runtime.color?.let(builder::color)
        runtime.toColor?.let(builder::toColor)
        if (runtime.gradient.isNotEmpty()) builder.gradient(runtime.gradient)
        if (runtime.gradientInterpolation != ColorInterpolation.RGB) {
            builder.gradientInterpolation(runtime.gradientInterpolation)
        }
        if (runtime.colorOverLife.isNotEmpty()) builder.colorOverLife(runtime.colorOverLife)
        if (runtime.sizeOverLife.isNotEmpty()) builder.sizeOverLife(runtime.sizeOverLife)
        runtime.material?.let(builder::material)
        runtime.display?.let(builder::display)
        runtime.surfacePlacement?.let(builder::surfacePlacement)
        if (runtime.budgetExempt) builder.budgetExempt(true)
        if (!runtime.lod) builder.lod(false)

        if (runtime.count != EffectOptions.DEFAULT_PARTICLE_COUNT) builder.count(runtime.count)
        if (runtime.speed != EffectOptions.DEFAULT_PARTICLE_SPEED) builder.speed(runtime.speed)
        if (runtime.dustSize != EffectOptions.DEFAULT_DUST_SIZE) builder.dustSize(runtime.dustSize)
        if (runtime.particle != DEFAULT_PARTICLE) builder.particle(runtime.particle)

        return builder
            .duration(durationTicks ?: runtime.duration)
            .build()
    }

    // checks whether the layer should contribute at the supplied absolute effect time
    fun isActiveAt(time: Double, parentDuration: Long): Boolean {
        if (time < startTick) {
            return false
        }
        // remaining = parentDuration - startTick: limits the layer to the remaining time budget of the parent effect
        val remaining = (parentDuration - startTick).coerceAtLeast(0L)
        val effectiveDuration = (durationTicks ?: remaining).coerceAtMost(remaining)
        return (time - startTick) < effectiveDuration
    }

    companion object {
        private val DEFAULT_PARTICLE = EffectOptions().particle
    }
}

// numeric keyframe animation resolved with linear interpolation
data class NumericAnimation(
    val tracks: List<NumericTrack>,
) {
    val hasParameterTracks: Boolean = tracks.any { track -> track.target.startsWith(PARAMETER_TARGET_PREFIX, ignoreCase = true) }

    fun apply(options: EffectOptions, time: Double): EffectOptions {
        if (tracks.isEmpty()) {
            return options
        }

        val builder = options.toBuilder()
        val parameters = if (hasParameterTracks) options.parameters.toMutableMap() else null
        val colorChannels = mutableMapOf(
            COLOR_RED_TARGET to (options.color?.red?.toDouble() ?: 255.0),
            COLOR_GREEN_TARGET to (options.color?.green?.toDouble() ?: 255.0),
            COLOR_BLUE_TARGET to (options.color?.blue?.toDouble() ?: 255.0),
        )
        var colorTouched = options.color != null
        var display = options.display

        tracks.forEach { track ->
            val value = track.valueAt(time)
            when {
                track.target.equals(SCALE_TARGET, ignoreCase = true) -> builder.scale(value)
                track.target.equals(ROTATION_YAW_TARGET, ignoreCase = true) -> builder.rotationYaw(value)
                track.target.equals(ROTATION_PITCH_TARGET, ignoreCase = true) -> builder.rotationPitch(value)
                track.target.equals(ROTATION_ROLL_TARGET, ignoreCase = true) -> builder.rotationRoll(value)
                track.target.equals(TILT_ANGLE_TARGET, ignoreCase = true) -> builder.tiltAngle(value)
                track.target.startsWith(PARAMETER_TARGET_PREFIX, ignoreCase = true) -> {
                    val key = track.target.substring(PARAMETER_TARGET_PREFIX.length)
                    if (key.isNotBlank() && parameters != null) {
                        parameters[key] = value
                    }
                }
                // display tracks only apply when the layer renders display entities
                track.target.equals(DISPLAY_SIZE_TARGET, ignoreCase = true) -> {
                    display = display?.copy(size = Vector(value, value, value))
                }
                track.target.equals(DISPLAY_ROTATION_X_TARGET, ignoreCase = true) -> {
                    display = display?.let { it.copy(rotation = it.rotation.clone().setX(value)) }
                }
                track.target.equals(DISPLAY_ROTATION_Y_TARGET, ignoreCase = true) -> {
                    display = display?.let { it.copy(rotation = it.rotation.clone().setY(value)) }
                }
                track.target.equals(DISPLAY_ROTATION_Z_TARGET, ignoreCase = true) -> {
                    display = display?.let { it.copy(rotation = it.rotation.clone().setZ(value)) }
                }
                track.target.equals(COLOR_RED_TARGET, ignoreCase = true) -> {
                    colorChannels[COLOR_RED_TARGET] = value
                    colorTouched = true
                }
                track.target.equals(COLOR_GREEN_TARGET, ignoreCase = true) -> {
                    colorChannels[COLOR_GREEN_TARGET] = value
                    colorTouched = true
                }
                track.target.equals(COLOR_BLUE_TARGET, ignoreCase = true) -> {
                    colorChannels[COLOR_BLUE_TARGET] = value
                    colorTouched = true
                }
            }
        }

        if (parameters != null) builder.parameters(parameters)
        builder.display(display)
        if (colorTouched) {
            builder.color(
                Color.fromRGB(
                    colorChannels[COLOR_RED_TARGET]!!.toInt().coerceIn(MIN_COLOR_CHANNEL, MAX_COLOR_CHANNEL),
                    colorChannels[COLOR_GREEN_TARGET]!!.toInt().coerceIn(MIN_COLOR_CHANNEL, MAX_COLOR_CHANNEL),
                    colorChannels[COLOR_BLUE_TARGET]!!.toInt().coerceIn(MIN_COLOR_CHANNEL, MAX_COLOR_CHANNEL),
                )
            )
        }
        return builder.build()
    }

    companion object {
        val EMPTY = NumericAnimation(emptyList())

        private const val SCALE_TARGET = "scale"
        private const val ROTATION_YAW_TARGET = "rotationYaw"
        private const val ROTATION_PITCH_TARGET = "rotationPitch"
        private const val ROTATION_ROLL_TARGET = "rotationRoll"
        private const val TILT_ANGLE_TARGET = "tiltAngle"
        private const val PARAMETER_TARGET_PREFIX = "parameters."
        private const val COLOR_RED_TARGET = "color.r"
        private const val COLOR_GREEN_TARGET = "color.g"
        private const val COLOR_BLUE_TARGET = "color.b"
        private const val DISPLAY_SIZE_TARGET = "display.size"
        private const val DISPLAY_ROTATION_X_TARGET = "display.rotation.x"
        private const val DISPLAY_ROTATION_Y_TARGET = "display.rotation.y"
        private const val DISPLAY_ROTATION_Z_TARGET = "display.rotation.z"
        private const val MIN_COLOR_CHANNEL = 0
        private const val MAX_COLOR_CHANNEL = 255
    }
}

// one animated numeric track with keyframes and configurable easing curve
data class NumericTrack(
    val target: String,
    val keyframes: List<NumericKeyframe>,
    val loop: Boolean = false,
    val easing: EasingType = EasingType.LINEAR,
) {
    private val sortedKeyframes = keyframes.sortedBy(NumericKeyframe::tick)

    // resolves the track value at the supplied tick using the configured easing curve
    fun valueAt(time: Double): Double {
        if (sortedKeyframes.isEmpty()) {
            return 0.0
        }
        if (sortedKeyframes.size == 1) {
            return sortedKeyframes.first().value
        }

        val lastTick = sortedKeyframes.last().tick
        val resolvedTime = when {
            loop && lastTick > 0.0 -> ((time % lastTick) + lastTick) % lastTick
            else -> time.coerceIn(sortedKeyframes.first().tick, lastTick)
        }

        val upperIndex = sortedKeyframes.indexOfFirst { frame -> frame.tick >= resolvedTime }
        if (upperIndex <= 0) {
            return sortedKeyframes.first().value
        }
        val lower = sortedKeyframes[upperIndex - 1]
        val upper = sortedKeyframes[upperIndex]
        if (upper.tick == lower.tick) {
            return upper.value
        }

        // linearAlpha = (time - lowerTick) / (upperTick - lowerTick): normalized progress inside the segment
        val linearAlpha = (resolvedTime - lower.tick) / (upper.tick - lower.tick)

        // effectiveEasing = keyframeEasing ?: trackEasing: per-keyframe easing overrides track default
        val effectiveEasing = lower.easing ?: easing

        // easedAlpha = easing.apply(linearAlpha): applies the non-linear easing function
        val easedAlpha = effectiveEasing.apply(linearAlpha)

        // value = lower + (upper - lower) * easedAlpha: interpolates the scalar value
        return lower.value + (upper.value - lower.value) * easedAlpha
    }
}

// one scalar keyframe inside a [NumericTrack] with optional local easing
data class NumericKeyframe(
    val tick: Double,
    val value: Double,
    val easing: EasingType? = null,
)
