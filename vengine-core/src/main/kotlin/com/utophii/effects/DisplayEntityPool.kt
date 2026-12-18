package com.utophii.effects

import com.utophii.api.DisplayOptions
import com.utophii.api.EffectOptions
import com.utophii.engine.EffectScheduler
import com.utophii.engine.hasLiveSession
import net.kyori.adventure.text.Component
import org.bukkit.Color
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.entity.BlockDisplay
import org.bukkit.entity.Display
import org.bukkit.entity.ItemDisplay
import org.bukkit.entity.TextDisplay
import org.bukkit.inventory.ItemStack
import org.bukkit.util.Transformation
import org.joml.Quaternionf
import org.joml.Vector3f

// keeps one display entity per effect point for a single running effect.
// Entities are spawned lazily, moved with client-side interpolation every frame.
class DisplayEntityPool(private val scheduler: EffectScheduler) {
    private val entities = ArrayList<Display>()
    private val lastTransforms = ArrayList<Transformation?>()
    private var lastPositions = DoubleArray(0)
    private var look: DisplayOptions? = null

    // ARGB pixel color last applied to each entity
    private var lastColors = IntArray(0)

    // point color last applied to each TEXT model with a color target, and whether it had one
    private var lastTints = IntArray(0)
    private var lastTinted = BooleanArray(0)
    private var lines: TextLines? = null
    private val scratch = Location(null, 0.0, 0.0, 0.0)

    // matches the entity set to positions
    // frameRotation turns every model with a followed entity (see [com.utophii.engine.FollowAnchor.frameRotation])
    // colors, when given, holds one ARGB color per position for PIXEL models
    fun sync(
        positions: List<Location>,
        opts: EffectOptions,
        display: DisplayOptions,
        time: Double,
        frameRotation: Quaternionf? = null,
        colors: IntArray? = null,
        sizes: FloatArray? = null,
        orientations: FloatArray? = null,
        sourced: BooleanArray? = null,
    ) {
        val previous = look
        if (previous != null && previous.type != display.type) {
            clear()
        }
        val lookChanged = look?.let { !sameLook(it, display) } ?: false
        look = display
        val frame = DisplayFrame(positions, opts, display, time, frameRotation, colors, sizes, orientations, sourced, lines)
        lines = frame.lines
        val target = frame.count
        shrinkTo(target)
        ensurePositionCapacity(target)
        if (lookChanged) {
            entities.forEachIndexed { index, entity -> applyLook(entity, display, index) }
        }
        val tints = display.type == DisplayOptions.Type.TEXT && display.colorTarget != DisplayOptions.ColorTarget.NONE

        val interpolation = display.interpolationTicks.coerceIn(0, DisplayOptions.MAX_INTERPOLATION_TICKS)
        for (index in 0 until target) {
            val position = frame.position(index)
            val transform = frame.transform(index)
            val color = frame.color(index)
            val tinted = frame.hasTint(index)
            val tint = if (tinted) frame.tint(index) else 0
            if (index >= entities.size) {
                spawn(position, display, transform, index, opts, color, tinted, tint) ?: return
                continue
            }
            val entity = entities[index]
            if (!entity.isValid) {
                // killed externally
                entity.remove()
                respawn(index, position, display, transform, opts, color, tinted, tint)
                continue
            }
            moveIfChanged(entity, index, position)
            if (display.usesPixelBackground && (lookChanged || lastColors[index] != color)) {
                (entity as? TextDisplay)?.backgroundColor = Color.fromARGB(color)
                lastColors[index] = color
            }
            // only the color of the parsed component or the background changes, the line is not parsed again
            if (tints && (lookChanged || lastTinted[index] != tinted || tinted && lastTints[index] != tint)) {
                (entity as? TextDisplay)?.let { text -> applyTint(text, display, index, tinted, tint) }
            }
            if (transform != lastTransforms[index]) {
                entity.interpolationDuration = interpolation
                entity.interpolationDelay = 0
                entity.transformation = transform
                lastTransforms[index] = transform
            }
        }
    }

    // removes every spawned entity
    fun clear() {
        entities.forEach { entity -> if (entity.isValid) entity.remove() }
        entities.clear()
        lastTransforms.clear()
        look = null
    }

    private fun spawn(
        position: Location,
        display: DisplayOptions,
        transform: Transformation,
        index: Int,
        opts: EffectOptions,
        color: Int,
        tinted: Boolean,
        tint: Int,
    ): Display? {
        val entity = create(position, display, transform, index, opts, color, tinted, tint) ?: return null
        entities.add(entity)
        lastTransforms.add(transform)
        rememberPosition(index, position)
        lastColors[index] = color
        return entity
    }

    private fun respawn(
        index: Int,
        position: Location,
        display: DisplayOptions,
        transform: Transformation,
        opts: EffectOptions,
        color: Int,
        tinted: Boolean,
        tint: Int,
    ) {
        val entity = create(position, display, transform, index, opts, color, tinted, tint) ?: return
        entities[index] = entity
        lastTransforms[index] = transform
        rememberPosition(index, position)
        lastColors[index] = color
    }

    private fun create(
        position: Location,
        display: DisplayOptions,
        transform: Transformation,
        index: Int,
        opts: EffectOptions,
        color: Int,
        tinted: Boolean,
        tint: Int,
    ): Display? {
        val world = position.world ?: return null
        val type = when (display.type) {
            DisplayOptions.Type.ITEM -> ItemDisplay::class.java
            DisplayOptions.Type.BLOCK -> BlockDisplay::class.java
            DisplayOptions.Type.TEXT, DisplayOptions.Type.PIXEL, DisplayOptions.Type.RIBBON -> TextDisplay::class.java
        }
        // everything is configured inside the spawn consumer
        return world.spawn(zeroRotation(position), type) { entity ->
            entity.isPersistent = false
            entity.teleportDuration = display.interpolationTicks.coerceIn(0, DisplayOptions.MAX_INTERPOLATION_TICKS)
            entity.transformation = transform
            applyLook(entity, display, index)
            if (entity is TextDisplay && display.usesPixelBackground) {
                entity.backgroundColor = Color.fromARGB(color)
            }
            // the first metadata a viewer receives already holds the current point color
            if (entity is TextDisplay) applyTint(entity, display, index, tinted, tint)
            if (opts.receivers.isNotEmpty()) {
                entity.isVisibleByDefault = false
                opts.receivers.forEach { player -> if (player.hasLiveSession()) player.showEntity(scheduler.plugin, entity) }
            }
        }
    }

    // applies the static appearance
    private fun applyLook(entity: Display, display: DisplayOptions, index: Int) {
        entity.billboard = display.resolvedBillboard
        entity.viewRange = display.viewRange ?: (scheduler.viewDistance / VANILLA_VIEW_RANGE_BLOCKS).toFloat()
        entity.shadowRadius = display.shadowRadius
        entity.shadowStrength = display.shadowStrength
        entity.brightness = if (display.blockLight != null || display.skyLight != null) {
            Display.Brightness(
                (display.blockLight ?: MAX_LIGHT).coerceIn(0, MAX_LIGHT),
                (display.skyLight ?: MAX_LIGHT).coerceIn(0, MAX_LIGHT),
            )
        } else {
            null
        }
        entity.isGlowing = display.glowColor != null
        entity.glowColorOverride = display.glowColor

        when (entity) {
            is ItemDisplay -> entity.setItemStack(ItemStack(itemMaterial(display.material)))
            is BlockDisplay -> entity.block = blockMaterial(display.material).createBlockData()
            is TextDisplay -> if (display.usesPixelBackground) {
                entity.text(Component.text(PIXEL_TEXT))
                entity.isDefaultBackground = false
            } else {
                entity.text(checkNotNull(lines).line(index))
                entity.isShadowed = display.textShadow
                entity.isSeeThrough = display.seeThrough
                entity.isDefaultBackground = display.textBackground == null
                entity.backgroundColor = display.textBackground
            }
        }
    }

    // recolors the glyphs or the background of an existing TEXT model
    private fun applyTint(entity: TextDisplay, display: DisplayOptions, index: Int, tinted: Boolean, tint: Int) {
        if (display.type != DisplayOptions.Type.TEXT || display.colorTarget == DisplayOptions.ColorTarget.NONE) return
        lastTinted[index] = tinted
        lastTints[index] = tint
        if (TextLines.tintsText(display)) {
            entity.text(checkNotNull(lines).content(display, index, tinted, tint))
        } else if (tinted) {
            entity.isDefaultBackground = false
            entity.backgroundColor = Color.fromARGB(TextLines.background(display, tint))
        } else {
            entity.isDefaultBackground = display.textBackground == null
            entity.backgroundColor = display.textBackground
        }
    }

    private fun moveIfChanged(entity: Display, index: Int, position: Location) {
        val base = index * 3
        val moved = lastPositions[base] != position.x || lastPositions[base + 1] != position.y || lastPositions[base + 2] != position.z
        if (moved) {
            entity.teleport(zeroRotation(position))
            rememberPosition(index, position)
        }
    }

    private fun rememberPosition(index: Int, position: Location) {
        val base = index * 3
        lastPositions[base] = position.x
        lastPositions[base + 1] = position.y
        lastPositions[base + 2] = position.z
    }

    // entity yaw/pitch would rotate FIXED models
    private fun zeroRotation(position: Location): Location {
        scratch.world = position.world
        scratch.x = position.x
        scratch.y = position.y
        scratch.z = position.z
        scratch.yaw = 0f
        scratch.pitch = 0f
        return scratch
    }

    private fun shrinkTo(size: Int) {
        while (entities.size > size) {
            val last = entities.removeAt(entities.lastIndex)
            lastTransforms.removeAt(lastTransforms.lastIndex)
            if (last.isValid) last.remove()
        }
    }

    private fun ensurePositionCapacity(size: Int) {
        if (lastPositions.size < size * 3) {
            lastPositions = lastPositions.copyOf(size * 3)
        }
        if (lastColors.size < size) {
            lastColors = lastColors.copyOf(size)
        }
        if (lastTints.size < size) {
            lastTints = lastTints.copyOf(size)
            lastTinted = lastTinted.copyOf(size)
        }
    }

    private fun itemMaterial(material: Material): Material = if (material.isItem) material else Material.AMETHYST_SHARD

    private fun blockMaterial(material: Material): Material = if (material.isBlock) material else Material.AMETHYST_BLOCK

    companion object {
        // hard cap per effect/layer
        const val MAX_DISPLAYS = 256
        private const val VANILLA_VIEW_RANGE_BLOCKS = 64.0
        private const val MAX_LIGHT = 15
        private const val HALF = 0.5f
        private const val PIXEL_SCALE_X = 8f
        private const val PIXEL_SCALE_Y = 4f
        private const val PIXEL_CENTER_X = -0.1f
        private const val PIXEL_CENTER_Y = -0.5f

        // a pixel is a text display whose only glyph is a space, so only its background shows
        const val PIXEL_TEXT = " "

        // model transform for point index, shared by the server-side and the packet-based pools.
        // The rotation is frameRotation * pointRotation * display rotation, the rightmost acting first.
        // pointRotation is the geometry and per-point orientation of a fixed model, null keeps the legacy transform
        fun modelTransformation(
            display: DisplayOptions,
            opts: EffectOptions,
            index: Int,
            time: Double,
            frameRotation: Quaternionf? = null,
            sizeMultiplier: Float = 1f,
            pointRotation: Quaternionf? = null,
        ): Transformation {
            // angleTime = t + i * phase: offsets each piece along the spin so the set does not rotate in lockstep
            val angleTime = time + index * display.phase
            val rotation = Quaternionf().rotateXYZ(
                (display.rotation.x + display.spin.x * angleTime).toFloat(),
                (display.rotation.y + display.spin.y * angleTime).toFloat(),
                (display.rotation.z + display.spin.z * angleTime).toFloat(),
            )
            pointRotation?.let { point -> rotation.premul(point) }
            frameRotation?.let { frame -> rotation.premul(frame) }
            val size = Vector3f(
                (display.size.x * opts.scale * sizeMultiplier).toFloat(),
                (display.size.y * opts.scale * sizeMultiplier).toFloat(),
                (display.size.z * opts.scale * sizeMultiplier).toFloat(),
            )
            return when (display.type) {
                // block models span 0..1 from their corner; T = R(S * -0.5) rotates and scales them around their center
                DisplayOptions.Type.BLOCK -> Transformation(rotation.transform(Vector3f(size).mul(-HALF)), rotation, size, Quaternionf())
                // the background of a single space is 1/8 x 1/4 block; S = (8, 4) * edge makes an edge-sized square
                // whose center T = R(-0.1, -0.5) * edge moves onto the entity position
                DisplayOptions.Type.PIXEL -> pixelTransformation(size.x, size.y, rotation)
                DisplayOptions.Type.RIBBON -> error("A ribbon transform requires two endpoints")
                DisplayOptions.Type.TEXT -> {
                    val offset = Vector3f()
                    if (display.layout == DisplayOptions.TextLayout.PATH) {
                        // the single-line text box is centered half a pixel right and five pixels up from the entity
                        offset.set(-HALF, -PathText.LINE_HEIGHT * HALF, 0f).mul(PathText.BLOCKS_PER_PIXEL.toFloat()).mul(size)
                        rotation.transform(offset)
                    }
                    Transformation(offset, rotation, size, Quaternionf())
                }
                else -> Transformation(Vector3f(), rotation, size, Quaternionf())
            }
        }

        internal fun pixelTransformation(length: Float, width: Float, rotation: Quaternionf): Transformation {
            val scale = Vector3f(length * PIXEL_SCALE_X, width * PIXEL_SCALE_Y, 1f)
            val center = Vector3f(length * PIXEL_CENTER_X, width * PIXEL_CENTER_Y, 0f)
            return Transformation(rotation.transform(center), rotation, scale, Quaternionf())
        }

        // the static appearance
        internal fun sameLook(a: DisplayOptions, b: DisplayOptions): Boolean =
            a === b || a.type == b.type && a.layout == b.layout && a.copy(size = b.size, rotation = b.rotation, spin = b.spin, phase = b.phase,
                withParticles = b.withParticles, width = b.width, opacity = b.opacity, normal = b.normal) == b
    }
}
