package com.utophii.effects

import com.utophii.api.DisplayOptions
import com.utophii.api.EffectOptions
import net.kyori.adventure.text.TextComponent
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Color
import org.bukkit.Location
import org.bukkit.entity.Display
import org.bukkit.util.Vector
import org.joml.Quaternionf
import org.joml.Vector3f
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.PI

class PathTextTest {
    private val text = DisplayOptions(
        type = DisplayOptions.Type.TEXT, text = listOf("iiWW"), layout = DisplayOptions.TextLayout.PATH,
        size = Vector(1, 1, 1),
    )

    private fun point(x: Double, y: Double = 0.0, z: Double = 0.0) = Location(null, x, y, z)

    private fun frame(
        points: List<Location> = listOf(point(0.0), point(1.0)),
        display: DisplayOptions = text,
        opts: EffectOptions = EffectOptions(),
        rotation: Quaternionf? = null,
        colors: IntArray? = null,
        sizes: FloatArray? = null,
        previous: TextLines? = null,
    ) = DisplayFrame(points, opts, display, 0.0, rotation, colors, sizes,
        sourced = colors?.let { BooleanArray(it.size) { true } }, previousLines = previous)

    @Test
    fun `iiWW uses two and six pixel advances and centers once regardless of sample density`() {
        val sparse = frame()
        val uneven = frame(listOf(point(0.0), point(0.04), point(0.04), point(0.5), point(0.97), point(1.0)))
        for (frame in listOf(sparse, uneven)) {
            assertEquals(4, frame.count)
            // 16 pixels at 0.025 blocks per pixel leave 0.3 blocks free on each side.
            for ((i, x) in listOf(0.325, 0.375, 0.475, 0.625).withIndex()) {
                assertEquals(x, frame.position(i).x, 1e-10)
                assertEquals("iiWW"[i].toString(), (frame.lines!!.line(i) as TextComponent).content())
                assertEquals(1f, frame.transform(i).scale.x)
                assertFalse(frame.hasTint(i))
                assertEquals(0, frame.color(i))
            }
        }
    }

    @Test
    fun `a short bent path scales the whole phrase including height and turns each model at its center`() {
        val display = text.copy(size = Vector(2, 3, 4), billboard = Display.Billboard.CENTER)
        val frame = frame(listOf(point(0.0), point(0.1), point(0.1), point(0.1, 0.1)), display)
        assertEquals(Display.Billboard.FIXED, display.resolvedBillboard)
        assertFalse(display.acceptsPointOrientation)
        assertEquals(0.0875, frame.position(2).x, 1e-10)
        assertEquals(0.0, frame.position(2).y, 1e-10)
        assertEquals(0.1, frame.position(3).x, 1e-10)
        assertEquals(0.0625, frame.position(3).y, 1e-10)
        for (i in 0 until frame.count) {
            val transform = frame.transform(i)
            assertEquals(Vector3f(0.5f, 0.75f, 1f), transform.scale)
            val xAxis = transform.leftRotation.transform(Vector3f(1f, 0f, 0f))
            assertEquals(if (i == 3) 1f else 0f, xAxis.y, 1e-6f)
            assertEquals(if (i == 3) 0f else 1f, xAxis.x, 1e-6f)
            val boxCenter = Vector3f(0.0125f, 0.125f, 0f).mul(transform.scale)
            transform.leftRotation.transform(boxCenter).add(transform.translation)
            assertEquals(0f, boxCenter.length(), 1e-6f)
        }
    }

    @Test
    fun `MiniMessage styles are inherited and spaces and bold change widths without extra models`() {
        val display = text.copy(text = listOf("<gold>i <bold><italic>W</italic>i</bold></gold>"))
        val frame = frame(display = display)
        val lines = requireNotNull(frame.lines)
        assertEquals(3, frame.count)
        assertEquals(16, lines.path!!.width)
        assertEquals(0.325, frame.position(0).x, 1e-10)
        assertEquals(0.5375, frame.position(1).x, 1e-10)
        assertEquals(0.6625, frame.position(2).x, 1e-10)
        assertEquals(NamedTextColor.GOLD, lines.line(1).color())
        assertEquals(TextDecoration.State.TRUE, lines.line(1).decoration(TextDecoration.BOLD))
        assertEquals(TextDecoration.State.TRUE, lines.line(1).decoration(TextDecoration.ITALIC))
        assertEquals(TextDecoration.State.NOT_SET, lines.line(2).decoration(TextDecoration.ITALIC))
        assertEquals(TextDecoration.State.TRUE, lines.line(2).decoration(TextDecoration.BOLD))
    }

    @Test
    fun `Unicode clusters stay intact and changing only scale or lifetime reuses the measured phrase`() {
        val display = text.copy(text = listOf("i\u0301🌟"))
        val original = frame(display = display)
        val lines = requireNotNull(original.lines)
        assertEquals(2, original.count)
        assertEquals("i\u0301", (lines.line(0) as TextComponent).content())
        assertEquals("🌟", (lines.line(1) as TextComponent).content())
        val larger = frame(display = display.copy(size = Vector(2, 2, 2)), opts = EffectOptions(scale = 2.0),
            sizes = floatArrayOf(0.5f, 0.5f), previous = lines)
        assertSame(lines, larger.lines)
        assertEquals(2f, larger.transform(1).scale.x)
        assertEquals(2 * (original.position(1).x - original.position(0).x),
            larger.position(1).x - larger.position(0).x, 1e-10)
        assertNotSame(lines, frame(previous = lines).lines)
    }

    @Test
    fun `a moving path reuses its glyphs while positions and lifetime scales change`() {
        val hidden = frame(sizes = floatArrayOf(0f, 0f))
        val moved = frame(listOf(point(0.0), point(0.0, 0.25), point(0.0, 1.0)),
            sizes = floatArrayOf(0f, 1f, 1f), previous = hidden.lines)
        assertSame(hidden.lines, moved.lines)
        assertEquals(4, hidden.count)
        for (i in 0 until moved.count) {
            assertEquals(0f, hidden.transform(i).scale.x)
            assertEquals(0.5, hidden.position(i).x)
            // The first quarter averages 0.5 and the rest stays at 1.
            assertEquals(0.875f, moved.transform(i).scale.x)
            assertEquals(0.0, moved.position(i).x)
            assertEquals(1f, moved.transform(i).leftRotation.transform(Vector3f(1f, 0f, 0f)).y, 1e-6f)
        }
        assertEquals(0.15 * 0.875, moved.position(3).y - moved.position(2).y, 1e-10)
    }

    @Test
    fun `colors are sampled at glyph centers even when there are more letters than samples`() {
        val display = text.copy(colorTarget = DisplayOptions.ColorTarget.TEXT, text = listOf("<bold>WWW</bold>"))
        val colors = intArrayOf(Color.RED.asARGB(), Color.BLUE.asARGB())
        val frame = frame(display = display, colors = colors)
        for (i in 0 until frame.count) {
            assertTrue(frame.hasTint(i))
            val glyph = frame.lines!!.content(display, i, true, frame.tint(i))
            assertEquals(TextDecoration.State.TRUE, glyph.decoration(TextDecoration.BOLD))
            assertEquals("W", (glyph as TextComponent).content())
            assertEquals(frame.tint(i) and 0xFFFFFF, glyph.color()!!.value())
        }
        assertEquals(0xFF800080.toInt(), frame.tint(1))
        assertTrue(Color.fromARGB(frame.tint(0)).red > Color.fromARGB(frame.tint(2)).red)
        val background = display.copy(colorTarget = DisplayOptions.ColorTarget.BACKGROUND, textBackground = Color.fromARGB(0x40112233))
        val plain = frame(display = background, opts = EffectOptions(color = Color.RED))
        assertTrue(plain.hasTint(2))
        assertEquals(0x40FF0000, TextLines.background(background, plain.tint(2)))
        assertFalse(frame(display = background).hasTint(2))
    }

    @Test
    fun `the world tangent and transformed normal define a fixed basis even on a followed path`() {
        val display = text.copy(text = listOf("A"), normal = Vector(0, 0, 1))
        val frame = frame(listOf(point(0.0), point(0.0, 0.0, 2.0)), display, EffectOptions(rotationPitch = PI / 2),
            rotation = Quaternionf().rotateZ((PI / 2).toFloat()))
        val rotation = frame.transform(0).leftRotation
        assertEquals(1f, rotation.transform(Vector3f(1f, 0f, 0f)).z, 1e-5f)
        assertEquals(1f, rotation.transform(Vector3f(0f, 0f, 1f)).x, 1e-5f)
        assertEquals(1.0, frame.position(0).z, 1e-10)
    }

    @Test
    fun `zero length and invalid spans are skipped and the cap counts visible glyphs`() {
        for (points in listOf(emptyList(), listOf(point(1.0)), listOf(point(1.0), point(1.0)), listOf(point(Double.NaN), point(2.0)))) {
            assertEquals(0, frame(points).count)
        }
        val frame = frame(listOf(point(Double.NaN), point(0.0), point(0.0, 0.0, 5.0), point(0.0, 0.0, 5.0)),
            text.copy(text = listOf(" i".repeat(300))))
        assertEquals(DisplayEntityPool.MAX_DISPLAYS, frame.count)
        assertEquals(1f, frame.transform(0).leftRotation.transform(Vector3f(1f, 0f, 0f)).z, 1e-5f)
        assertTrue(frame.position(frame.count - 1).z in 4.99..5.0)
    }

    @Test
    fun `point layout retains whole lines and path layout validates its inputs`() {
        val ordinary = DisplayOptions(type = DisplayOptions.Type.TEXT, text = listOf("iiWW"))
        val frame = frame(display = ordinary, previous = frame().lines)
        assertEquals(2, frame.count)
        assertEquals("iiWW", (frame.lines!!.line(1) as TextComponent).content())
        assertEquals(Display.Billboard.CENTER, ordinary.resolvedBillboard)
        assertFalse(DisplayEntityPool.sameLook(text, text.copy(layout = DisplayOptions.TextLayout.POINTS)))
        assertThrows(IllegalArgumentException::class.java) { text.copy(type = DisplayOptions.Type.ITEM) }
        assertThrows(IllegalArgumentException::class.java) { text.copy(normal = Vector()) }
        assertThrows(IllegalArgumentException::class.java) { text.copy(text = listOf("a", "b")) }
    }
}
