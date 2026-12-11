package com.utophii.effects

import com.utophii.api.DisplayOptions
import com.utophii.api.EffectConfig
import com.utophii.api.EffectOptions
import com.utophii.api.SurfacePlacement
import com.utophii.api.playEffect
import com.utophii.engine.FXEngine
import com.utophii.shapes.ImageShape
import com.utophii.shapes.ShapeVariants
import org.bukkit.Location
import org.bukkit.block.BlockFace
import org.bukkit.entity.Display
import org.bukkit.util.RayTraceResult
import org.bukkit.util.Vector
import org.joml.Quaternionf
import org.joml.Vector3f
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.awt.image.BufferedImage
import kotlin.math.abs

class SurfacePlacementTest {
    private val center = Location(null, 12.5, 65.25, -7.125)
    private val pixel = DisplayOptions(type = DisplayOptions.Type.PIXEL, billboard = Display.Billboard.FIXED)
    private val image = BufferedImage(3, 3, BufferedImage.TYPE_INT_ARGB).apply {
        setRGB(0, 0, 0xFFFF0000.toInt())
        setRGB(2, 0, 0xFF00FF00.toInt())
        setRGB(0, 2, 0xFF0000FF.toInt())
    }
    private val cloud = ImageShape.pixels(image, ImageShape.Filter(0.5, null, 0.1), 256).fitted(2.0, false)
    private val rune = ShapeEffect("rune", ShapeVariants.fixed(cloud), 0.0, 0.0, true)
    private val faces = listOf(BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST, BlockFace.UP, BlockFace.DOWN)

    private fun display(buffer: ParticleBuffer, opts: EffectOptions, follow: Quaternionf? = null): DisplayFrame =
        DisplayFrame(buffer.list(), opts, opts.display!!, 0.0, follow, null, null, buffer.orientations())

    private fun vector(value: Vector3f) = Vector(value.x.toDouble(), value.y.toDouble(), value.z.toDouble())

    private fun assertVector(expected: Vector, actual: Vector, tolerance: Double = 1e-6) {
        assertTrue(expected.distance(actual) < tolerance, "expected $expected, got $actual")
    }

    @Test
    fun `image points and fixed pixels lie just outside all faces and oblique surfaces without mirroring`() {
        val normals = faces.map(BlockFace::getDirection) + listOf(Vector(1, 2, -3), Vector(0.0001, -1.0, 0.0))
        val buffer = ParticleBuffer(center)
        val source = rune.calculate(center, EffectOptions(), 0.0)
        val originalDistance = source[0].toVector().distance(source[1].toVector())
        val colors = cloud.colors!!
        for (normal in normals) for (scale in listOf(0.2, 1.0, 8.0)) {
            val opts = EffectOptions(display = pixel, scale = scale, rotationRoll = 0.37,
                surfacePlacement = SurfacePlacement(normal, 0.025))
            rune.calculateInto(buffer, center, opts, 0.0)
            val frame = display(buffer, opts)
            val unit = normal.clone().normalize()
            assertEquals(3, frame.count)
            for (i in 0 until frame.count) {
                val delta = frame.position(i).toVector().subtract(center.toVector())
                assertEquals(0.025, delta.dot(unit), 1e-9)
                assertEquals(colors[i], buffer.colorAt(i))
                val transform = frame.transform(i)
                assertVector(unit, vector(transform.leftRotation.transform(Vector3f(0f, 0f, 1f))))
                // Pixel centering must stay in the same plane too.
                assertEquals(0.0, vector(transform.translation).dot(unit), 1e-6)
            }
            val red = colors.indexOf(0xFF0000)
            val green = colors.indexOf(0x00FF00)
            val blue = colors.indexOf(0x0000FF)
            val right = frame.position(green).toVector().subtract(frame.position(red).toVector())
            val up = frame.position(red).toVector().subtract(frame.position(blue).toVector())
            assertVector(unit, right.crossProduct(up).normalize())
            assertEquals(originalDistance * scale, frame.position(0).toVector().distance(frame.position(1).toVector()), 1e-9)
        }
    }

    @Test
    fun `normal normalization and defensive copies keep a placement stable across frames`() {
        val normal = Vector(0, 10, 0)
        val opts = EffectConfig().apply { surfacePlacement(normal, 0.04) }.build().toBuilder().build()
        val placement = opts.surfacePlacement!!
        normal.zero()
        placement.normal.zero()
        assertVector(Vector(0, 1, 0), placement.normal)
        for (time in listOf(0.0, 1.0, 1000.0)) {
            val points = rune.calculate(center, opts, time)
            assertTrue(points.all { abs(it.y - center.y - 0.04) < 1e-9 })
        }
        // Very small finite normals can still be normalized without squaring underflow.
        assertVector(Vector(0, 0, 1), SurfacePlacement(Vector(0.0, 0.0, 1e-250)).normal)
    }

    @Test
    fun `invalid normals and offsets fail before any frame is created`() {
        for (normal in listOf(Vector(), Vector(Double.NaN, 0.0, 1.0), Vector(1.0, Double.POSITIVE_INFINITY, 0.0))) {
            assertThrows<IllegalArgumentException> { SurfacePlacement(normal) }
        }
        for (offset in listOf(-0.001, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertThrows<IllegalArgumentException> { SurfacePlacement(Vector(0, 1, 0), offset) }
        }
    }

    @Test
    fun `real Bukkit ray trace results supply face normals and incomplete hits do not spawn`() {
        val position = center.toVector()
        for (face in faces) {
            val hit = RayTraceResult(position, face)
            val placement = SurfacePlacement.fromHit(hit)!!
            assertVector(face.direction, placement.normal)
            assertEquals(0.01, placement.offset)
            assertVector(position, hit.hitPosition)
            // A face alone has no world. Playback needs a block from a world ray trace.
            assertNull(FXEngine.play("rune", hit))
        }
        assertNull(SurfacePlacement.fromHit(RayTraceResult(position)))
        assertNull(SurfacePlacement.fromHit(RayTraceResult(position, BlockFace.SELF)))
        assertNull(RayTraceResult(position).playEffect("rune"))
    }

    @Test
    fun `pooled transforms drop placement and model orientation when reused for ordinary geometry`() {
        val buffer = ParticleBuffer(center)
        val first = EffectOptions(display = pixel, surfacePlacement = SurfacePlacement(Vector(0, 1, 0), 0.2))
        rune.calculateInto(buffer, center, first, 0.0)
        val second = first.copy(surfacePlacement = SurfacePlacement(Vector(-1, 0, 0), 0.06))
        rune.calculateInto(buffer, center, second, 0.0)
        assertTrue(buffer.list().all { abs(it.x - center.x + 0.06) < 1e-9 })
        val plain = first.copy(surfacePlacement = null)
        rune.calculateInto(buffer, center, plain, 0.0)
        assertNull(buffer.orientations())
        assertEquals(rune.calculate(center, plain, 0.0), buffer.list())
        assertTrue(buffer.list().all { it.z == center.z })
    }

    @Test
    fun `surface rotation composes with point normals geometry and follow exactly once`() {
        val effect = PointEffect("triangle", "3", mapOf(
            "x" to "if(index == 1, 1, 0)", "y" to "if(index == 2, 1, 0)", "z" to "0",
            "normalX" to "0", "normalY" to "0", "normalZ" to "1", "yaw" to "0.2", "spin" to "0.3",
        ))
        val opts = EffectOptions(display = pixel, rotationYaw = 0.7, rotationPitch = 0.4, rotationRoll = 0.5,
            tiltAxis = Vector(1, 2, 3), tiltAngle = 0.2, surfacePlacement = SurfacePlacement(Vector(-2, 1, 3)))
        val buffer = ParticleBuffer(center)
        effect.calculateInto(buffer, center, opts, 0.0)
        val a = buffer.location(0).toVector()
        val right = buffer.location(1).toVector().subtract(a)
        val up = buffer.location(2).toVector().subtract(a)
        val normal = right.crossProduct(up).normalize()
        val frame = display(buffer, opts)
        assertVector(normal, vector(frame.transform(0).leftRotation.transform(Vector3f(0f, 0f, 1f))))
        val follow = Quaternionf().rotateX(0.6f).rotateY(-0.8f)
        val followed = display(buffer, opts, follow)
        val expected = follow.transform(Vector3f(normal.x.toFloat(), normal.y.toFloat(), normal.z.toFloat()))
        assertVector(vector(expected), vector(followed.transform(0).leftRotation.transform(Vector3f(0f, 0f, 1f))))
    }

    @Test
    fun `point spin rotates fixed surface models even without explicit orientation formulas`() {
        val effect = PointEffect("triangle", "3", mapOf(
            "x" to "if(index == 1, 1, 0)", "y" to "if(index == 2, 1, 0)", "z" to "0", "spin" to "0.7",
        ))
        val opts = EffectOptions(display = pixel, surfacePlacement = SurfacePlacement(Vector(0, -1, 0)))
        val buffer = ParticleBuffer(center)
        effect.calculateInto(buffer, center, opts, 0.0)
        val a = buffer.location(0).toVector()
        val right = buffer.location(1).toVector().subtract(a)
        val up = buffer.location(2).toVector().subtract(a)
        val normal = right.crossProduct(up).normalize()
        assertVector(normal, vector(display(buffer, opts).transform(0).leftRotation.transform(Vector3f(0f, 0f, 1f))))
    }

    @Test
    fun `collision calculation preserves the surface orientation of fixed models`() {
        val opts = EffectOptions(display = pixel, surfacePlacement = SurfacePlacement(Vector(0, 1, 0)))
        for (response in listOf(OdeCollision.Response.NONE, OdeCollision.Response.STOP)) {
            val effect = OdeEffect("trajectory",
                initial = mapOf("x" to "0", "y" to "0", "z" to "0", "vx" to "1", "vy" to "0", "vz" to "0"),
                derivatives = mapOf("x" to "vx", "y" to "vy", "z" to "vz", "vx" to "0", "vy" to "0", "vz" to "0"),
                samples = "3", collision = OdeCollision(response))
            val buffer = ParticleBuffer(center)
            effect.calculateInto(buffer, center, opts, 0.0)
            val frame = display(buffer, opts)
            assertEquals(3, frame.count)
            for (i in 0 until frame.count) {
                assertEquals(center.y + 0.01, frame.position(i).y, 1e-9)
                assertVector(Vector(0, 1, 0), vector(frame.transform(i).leftRotation.transform(Vector3f(0f, 0f, 1f))))
            }
        }
    }

    @Test
    fun `parametric surface normals compose with placement and viewer facing displays stay billboards`() {
        val effect = ParametricEffect("plane", listOf("u", "v"), listOf(3, 3),
            listOf(ParamRange(-1.0, 1.0), ParamRange(-1.0, 1.0)), "u", "v", "0", emptyMap(), 0.0,
            orientation = DisplayOrientation.AlignToNormal())
        val opts = EffectOptions(display = pixel, surfacePlacement = SurfacePlacement(Vector(1, 0, 0)))
        val buffer = ParticleBuffer(center)
        effect.calculateInto(buffer, center, opts, 0.0)
        val frame = display(buffer, opts)
        for (i in 0 until frame.count) {
            assertEquals(center.x + 0.01, frame.position(i).x, 1e-9)
            assertVector(Vector(1, 0, 0), vector(frame.transform(i).leftRotation.transform(Vector3f(0f, 0f, 1f))))
        }
        rune.calculateInto(buffer, center, opts.copy(display = pixel.copy(billboard = Display.Billboard.CENTER)), 0.0)
        assertNull(buffer.orientations())
    }

    @Test
    fun `animated layer options retain placement and runtime placement overrides the layer`() {
        val layer = ScriptedLayer("rune", 0, null,
            EffectOptions(surfacePlacement = SurfacePlacement(Vector(0, 1, 0), 0.02)),
            NumericAnimation(listOf(NumericTrack("rotationRoll", listOf(NumericKeyframe(0.0, 0.0), NumericKeyframe(10.0, 1.0))))))
        val runtime = EffectOptions(surfacePlacement = SurfacePlacement(Vector(0, 0, -1), 0.03))
        val opts = layer.resolveOptions(runtime, 5.0)
        assertEquals(0.5, opts.rotationRoll)
        val points = rune.calculate(center, opts, 5.0)
        assertTrue(points.all { abs(it.z - center.z + 0.03) < 1e-9 })
    }
}
