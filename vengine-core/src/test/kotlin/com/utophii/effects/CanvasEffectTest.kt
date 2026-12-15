package com.utophii.effects

import com.utophii.api.DisplayOptions
import com.utophii.api.EffectOptions
import com.utophii.api.SurfacePlacement
import org.bukkit.Color
import org.bukkit.Location
import org.bukkit.entity.Display
import org.bukkit.util.Vector
import org.joml.Vector3f
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.roundToInt

class CanvasEffectTest {
    private val center = Location(null, 2.0, 3.0, 4.0)
    private val buffer = ParticleBuffer(center)
    private val colors = GradientColors()
    private val pixel = DisplayOptions(type = DisplayOptions.Type.PIXEL, billboard = Display.Billboard.FIXED,
        size = Vector(0.125, 0.125, 0.125))

    private fun render(effect: CanvasEffect, opts: EffectOptions, time: Double = 0.0): DisplayFrame {
        effect.calculateInto(buffer, center, opts, time)
        colors.resolve(buffer, opts, time)
        return DisplayFrame(buffer.list(), opts, opts.display!!, time, null, colors.displayColors(), null, buffer.orientations())
    }

    @Test
    fun `cells cover one centered block and sample both UV endpoints in row order`() {
        val effect = CanvasEffect("grid", PointRgb("u", "v", "time / 10"), alpha = "u + v - 0.5")
        val opts = EffectOptions(display = pixel, parameters = mapOf("u" to 5.0, "time" to 42.0, "points" to 500.0))
        val frame = render(effect, opts, 5.0)
        assertEquals(64, frame.count)
        for (index in 0 until 64) {
            val row = index / 8
            val column = index % 8
            val point = frame.position(index)
            assertEquals(center.x + (column - 3.5) / 8, point.x)
            assertEquals(center.y + (3.5 - row) / 8, point.y)
            assertEquals(center.z, point.z)
            assertTrue(buffer.isExactColor(index))
            val color = Color.fromARGB(frame.color(index))
            assertEquals((column * 255.0 / 7).roundToInt(), color.red)
            assertEquals((row * 255.0 / 7).roundToInt(), color.green)
            assertEquals(128, color.blue)
            assertEquals((((row + column) / 7.0 - 0.5).coerceIn(0.0, 1.0) * 255).roundToInt(), color.alpha)
        }
        assertFalse(colors.visibleAt(0))
        assertTrue(colors.visibleAt(63))
        assertEquals(0xFFFFFF00.toInt(), render(effect, opts).color(63))
    }

    @Test
    fun `pixel faces rotate with the grid and colors stay attached to local coordinates`() {
        val effect = CanvasEffect("turned", PointRgb("localX + 0.5", "localY + 0.5", "localZ"))
        for (placement in listOf(null, SurfacePlacement(Vector(0, 1, 0)))) {
            val opts = EffectOptions(display = pixel, rotationYaw = 0.7, rotationRoll = PI / 3, scale = 2.0,
                surfacePlacement = placement)
            val frame = render(effect, opts)
            assertEquals(0xFF10EF00.toInt(), frame.color(0))
            val right = frame.position(1).toVector().subtract(frame.position(0).toVector())
            val up = frame.position(0).toVector().subtract(frame.position(8).toVector())
            val rotation = frame.transform(0).leftRotation
            val x = rotation.transform(Vector3f(0.25f, 0f, 0f))
            val y = rotation.transform(Vector3f(0f, 0.25f, 0f))
            assertTrue(right.distance(Vector(x.x, x.y, x.z)) < 1e-6)
            assertTrue(up.distance(Vector(y.x, y.y, y.z)) < 1e-6)
        }
    }

    @Test
    fun `alpha multiplies the resolved background or layer color even without RGB or a gradient`() {
        val opts = EffectOptions(display = pixel.copy(textBackground = Color.fromARGB(0x80112233.toInt())))
        val effect = CanvasEffect("mask", alpha = "time / 10")
        assertEquals(0x00112233, render(effect, opts).color(0))
        assertEquals(0x40112233, render(effect, opts, 5.0).color(0))
        assertEquals(0x80FF0000.toInt(), render(effect, opts.copy(color = Color.RED), 5.0).color(0))
        assertEquals(0x80112233.toInt(), render(CanvasEffect("plain"), opts).color(0))
        assertFalse(buffer.hasAlpha())
    }

    @Test
    fun `failed cells use the next color source and keep their slot until recovery`() {
        val effect = CanvasEffect("fallback", PointRgb("17", "34", "51 / (u + time)", PointRgb.Range.BYTE),
            value = "if(v == 1, sqrt(-1), u)", alpha = "if(v == 0, 1 / time, 0.5)")
        val opts = EffectOptions(display = pixel, gradient = listOf(Color.RED, Color.BLUE))
        val frame = render(effect, opts)
        assertEquals(64, frame.count)
        assertEquals(0x00FF0000, frame.color(0))
        assertEquals(0x80FF0000.toInt(), frame.color(8))
        assertEquals(0x80112233.toInt(), frame.color(15))
        assertEquals(56 / 63.0, buffer.valueAt(56))
        assertEquals(0xFF112233.toInt(), render(effect, opts, 1.0).color(0))
        val overLife = opts.copy(colorOverLife = listOf(Color.WHITE))
        assertEquals(0x80FFFFFF.toInt(), render(effect, overLife, 1.0).color(8))
    }
}
