package com.utophii.effects

import com.utophii.api.DisplayOptions
import com.utophii.api.EffectOptions
import com.utophii.math.MathUtils
import com.utophii.math.Orientation
import org.bukkit.Color
import org.bukkit.Location
import org.bukkit.util.Transformation
import org.joml.Matrix3f
import org.joml.Quaternionf
import org.joml.Vector3f
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

// both display backends consume the same positions, centered transforms and ARGB colors
internal class DisplayFrame(
    private val points: List<Location>,
    private val opts: EffectOptions,
    private val display: DisplayOptions,
    private val time: Double,
    private val frameRotation: Quaternionf?,
    private val colors: IntArray?,
    private val sizes: FloatArray?,
    // x y z w model rotation per point from the geometry, NaN x marks a point without one
    orientations: FloatArray? = null,
    // per point, true when colors holds a color from colorOverLife, an own RGB or the gradient
    private val sourced: BooleanArray? = null,
    previousLines: TextLines? = null,
) {
    val lines = if (display.type == DisplayOptions.Type.TEXT) TextLines.of(previousLines, display) else null
    private val orientations = orientations?.takeIf { display.acceptsPointOrientation }
    private val baseColor = if (display.usesPixelBackground) display.pixelColor(opts) else 0
    private val tinted = display.type == DisplayOptions.Type.TEXT && display.colorTarget != DisplayOptions.ColorTarget.NONE
    private val layerColor = opts.color?.asARGB()
    var maxModelRadius = 0.0
        private set
    private val models = if (display.usesPath) pathModels(lines?.path) else null
    val count = models?.size ?: points.size.coerceAtMost(DisplayEntityPool.MAX_DISPLAYS)

    fun position(index: Int): Location = models?.get(index)?.position ?: points[index]

    // true when a TEXT model with a color target has a color at index: colorOverLife, own RGB, gradient or layer color
    fun hasTint(index: Int): Boolean = models?.get(index)?.tinted ?: pointTinted(index)

    // ARGB of the point color, valid when hasTint is true
    fun tint(index: Int): Int = models?.get(index)?.color ?: pointTint(index)

    private fun pointTinted(index: Int): Boolean = tinted && (pointSourced(index) || layerColor != null)
    private fun pointTint(index: Int): Int = if (pointSourced(index)) colors!![index] else layerColor ?: 0
    private fun pointSourced(index: Int): Boolean =
        colors != null && sourced != null && index < sourced.size && sourced[index]

    fun color(index: Int): Int = models?.get(index)?.color ?: colors?.get(index) ?: baseColor
    fun transform(index: Int): Transformation = models?.get(index)?.transform
        ?: DisplayEntityPool.modelTransformation(display, opts, index, time, frameRotation, sizes?.get(index) ?: 1f,
            pointRotation(index))

    private fun pointRotation(index: Int): Quaternionf? {
        val data = orientations ?: return null
        val base = index * ParticleBuffer.QUATERNION
        if (base + ParticleBuffer.QUATERNION > data.size || data[base].isNaN()) return null
        return Quaternionf(data[base], data[base + 1], data[base + 2], data[base + 3])
    }

    private class PathModel(val position: Location, val transform: Transformation, val color: Int, val tinted: Boolean = false)

    private fun pathModels(text: PathText?): List<PathModel> {
        if (points.size < 2 || text?.glyphs?.isEmpty() == true) return emptyList()
        val lengths = DoubleArray(points.lastIndex)
        var total = 0.0
        var weightedSize = 0.0
        for (i in lengths.indices) {
            val a = points[i]
            val b = points[i + 1]
            val dx = b.x - a.x
            val dy = b.y - a.y
            val dz = b.z - a.z
            val length = sqrt(dx * dx + dy * dy + dz * dz)
            if (length.isFinite() && length > 0.0 && a.world === b.world) {
                lengths[i] = length
                total += length
                if (text != null && sizes != null) weightedSize += length * 0.5 * (sizes[i] + sizes[i + 1])
            }
        }
        if (total == 0.0 || !total.isFinite()) return emptyList()

        val normal = pathNormal()
        if (text != null) {
            // a phrase has one scale even when samples have different ages
            val lifeSize = if (sizes == null) 1.0 else weightedSize / total
            return pathGlyphs(text, lengths, total, normal, lifeSize)
        }
        val result = ArrayList<PathModel>(minOf(lengths.size, DisplayEntityPool.MAX_DISPLAYS))
        var distance = 0.0
        for (i in lengths.indices) {
            val length = lengths[i]
            if (length == 0.0) continue
            val t = (distance + length * 0.5) / total
            result.add(ribbonSegment(i, length, t, normal))
            distance += length
            if (result.size == DisplayEntityPool.MAX_DISPLAYS) break
        }
        return result
    }

    private fun pathGlyphs(text: PathText, lengths: DoubleArray, total: Double, normal: Vector3f, lifeSize: Double): List<PathModel> {
        val pixel = abs(display.size.x * opts.scale) * PathText.BLOCKS_PER_PIXEL
        if (!pixel.isFinite() || !lifeSize.isFinite()) return emptyList()
        val naturalWidth = text.width * pixel
        val scale = if (naturalWidth * lifeSize > total) total / naturalWidth else lifeSize
        val step = pixel * scale
        val margin = (total - text.width * step) * 0.5
        var i = 0
        var start = 0.0
        // glyph centers are ordered, so the entire phrase needs just one walk along the segments
        return text.glyphs.mapIndexed { index, glyph ->
            val distance = margin + glyph.center * step
            while (lengths[i] == 0.0 || start + lengths[i] < distance) {
                start += lengths[i++]
            }
            val t = ((distance - start) / lengths[i]).coerceIn(0.0, 1.0)
            val a = points[i]
            val b = points[i + 1]
            val position = Location(a.world, a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t, a.z + (b.z - a.z) * t)
            val rotation = pathRotation(i, lengths[i], normal)
            val transform = DisplayEntityPool.modelTransformation(display, opts, index, time,
                sizeMultiplier = scale.toFloat(), pointRotation = rotation)
            val width = (glyph.advance + 1) * step
            val height = PathText.LINE_HEIGHT * PathText.BLOCKS_PER_PIXEL * transform.scale.y
            maxModelRadius = maxOf(maxModelRadius, sqrt(width * width + height * height) * 0.5)
            val nearest = if (t < 0.5) i else i + 1
            val hasTint = pointTinted(nearest)
            val color = if (hasTint) glyphTint(i, t, nearest) else 0
            PathModel(position, transform, color, hasTint)
        }
    }

    private fun glyphTint(i: Int, t: Double, nearest: Int): Int {
        if (!pointTinted(i) || !pointTinted(i + 1)) return pointTint(nearest)
        val a = pointTint(i)
        val b = pointTint(i + 1)
        if (a == b) return a
        return GradientColors.interpolate(Color.fromARGB(a), Color.fromARGB(b), t, opts.gradientInterpolation).asARGB()
    }

    private fun pathNormal(): Vector3f {
        val local = display.normal.clone().normalize()
        val oriented = MathUtils.transform(local, ORIGIN, 1.0, opts.rotationYaw, opts.tiltAxis, opts.tiltAngle,
            opts.rotationPitch, opts.rotationRoll)
        val normal = Vector3f(oriented.x.toFloat(), oriented.y.toFloat(), oriented.z.toFloat())
        opts.surfacePlacement?.normal?.let { surfaceNormal ->
            val rotation = Quaternionf()
            Orientation.facing(surfaceNormal.x, surfaceNormal.y, surfaceNormal.z, rotation)
            rotation.transform(normal)
        }
        frameRotation?.transform(normal)
        return normal
    }

    private fun ribbonSegment(i: Int, length: Double, t: Double, normal: Vector3f): PathModel {
        val a = points[i]
        val b = points[i + 1]
        val rotation = pathRotation(i, length, normal)
        val lifeSize = sizes?.let { (it[i] + it[i + 1]) * 0.5f } ?: 1f
        val width = GradientColors.sampleSize(display.width, t) * lifeSize * abs(display.size.y * opts.scale)
        val transform = DisplayEntityPool.pixelTransformation(length.toFloat(), width.toFloat(), rotation)
        maxModelRadius = maxOf(maxModelRadius, sqrt(length * length + width * width) * 0.5)
        val midpoint = Location(a.world, (a.x + b.x) * 0.5, (a.y + b.y) * 0.5, (a.z + b.z) * 0.5)
        val color = colors?.let { averageColor(it[i], it[i + 1]) } ?: baseColor
        val alpha = ((color ushr 24) * GradientColors.sampleSize(display.opacity, t)).roundToInt()
        return PathModel(midpoint, transform, (alpha shl 24) or (color and 0xFFFFFF))
    }

    private fun pathRotation(i: Int, length: Double, normal: Vector3f): Quaternionf {
        val a = points[i]
        val b = points[i + 1]
        val tangent = Vector3f(((b.x - a.x) / length).toFloat(), ((b.y - a.y) / length).toFloat(),
            ((b.z - a.z) / length).toFloat())
        val across = normal.cross(tangent, Vector3f())
        if (across.lengthSquared() < 1e-8f) {
            // a tangent parallel to the preferred normal needs a different reference axis
            if (abs(tangent.x) < 0.9f) across.set(1f, 0f, 0f) else across.set(0f, 1f, 0f)
            across.cross(tangent)
        }
        across.normalize()
        val facing = tangent.cross(across, Vector3f())
        val basis = Matrix3f().setColumn(0, tangent).setColumn(1, across).setColumn(2, facing)
        return Quaternionf().setFromNormalized(basis)
    }

    // per-channel floor of the average, without carries between ARGB channels
    private fun averageColor(a: Int, b: Int): Int = (a and b) + (((a xor b) ushr 1) and 0x7F7F7F7F)

    private companion object {
        val ORIGIN = Location(null, 0.0, 0.0, 0.0)
    }
}
