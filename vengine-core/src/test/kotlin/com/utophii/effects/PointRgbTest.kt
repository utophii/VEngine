package com.utophii.effects

import com.utophii.api.DisplayOptions
import com.utophii.api.EffectOptions
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Color
import org.bukkit.Location
import org.bukkit.Particle
import org.bukkit.util.Vector
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// per-point RGB from the generators to the payloads and display colors handed to the renderers
class PointRgbTest {
    private val center = Location(null, 0.0, 0.0, 0.0)
    private val red = Color.fromRGB(255, 0, 0)
    private val blue = Color.fromRGB(0, 0, 255)
    private val dust = EffectOptions(particle = Particle.DUST)

    // what FrameRenderer.render hands to both display backends
    private class Rendered(
        val buffer: ParticleBuffer,
        val colors: GradientColors,
        val display: DisplayFrame?,
        private val colored: Boolean,
        private val opts: EffectOptions,
    ) {
        // without per-particle colors every particle gets the layer payload
        fun dust(index: Int): Particle.DustOptions =
            (if (colored) colors.dataAt(index) else AbstractParticleEffect.resolveParticleData(opts)) as Particle.DustOptions
    }

    private fun render(effect: AbstractParticleEffect, opts: EffectOptions, time: Double = 0.0, at: Location = center): Rendered {
        val buffer = ParticleBuffer(at)
        effect.calculateInto(buffer, at, opts, time)
        val colors = GradientColors()
        val colored = colors.resolve(buffer, opts, time)
        val hasColors = buffer.hasColors() || opts.gradient.isNotEmpty() || opts.colorOverLife.isNotEmpty()
        val argb = if (colored && hasColors) colors.argb() else null
        val sizes = if (opts.sizeOverLife.isNotEmpty()) colors.sizes() else null
        val display = opts.display?.let { display ->
            DisplayFrame(buffer.list(), opts, display, time, null, argb, sizes, buffer.orientations(), argb?.let { colors.sourced() })
        }
        return Rendered(buffer, colors, display, colored, opts)
    }

    // example A of the specification
    private fun surface() = ParametricEffect(
        "rgb_surface", listOf("u", "v"), listOf(12, 12), listOf(ParamRange(0.0, 1.0), ParamRange(0.0, 1.0)),
        "u", "v", "(u + v) / 2", emptyMap(), 0.0, rgb = PointRgb("localX", "localY", "localZ"),
    )

    // example C of the specification
    private fun bytes() = PointEffect(
        "rgb_bytes", "3", mapOf("x" to "index", "y" to "0", "z" to "0"),
        rgb = PointRgb("17 + index", "34", "51", PointRgb.Range.BYTE),
    )

    private fun rgb(color: Int) = color and 0xFFFFFF

    @Test
    fun `channels clamp to their range and round half up`() {
        val unit = PointRgb("0", "0", "0")
        assertEquals(listOf(0, 128, 255), listOf(-0.1, 0.5, 1.1).map(unit::channel))
        val byte = PointRgb("0", "0", "0", PointRgb.Range.BYTE)
        assertEquals(listOf(1, 128, 255), listOf(1.0, 127.5, 300.0).map(byte::channel))
        assertEquals(0x40BF80, unit.pack(0.25, 0.75, 0.5))
        assertEquals(ParticleBuffer.NO_COLOR, unit.pack(0.25, Double.NaN, 0.5))
    }

    @Test
    fun `example A colors the glyph and the dust of a point alike and keeps it under transforms`() {
        val text = DisplayOptions(type = DisplayOptions.Type.TEXT, text = listOf("<bold>●</bold>"),
            colorTarget = DisplayOptions.ColorTarget.TEXT, textBackground = Color.fromARGB(0), withParticles = true)
        val opts = dust.toBuilder().display(text).build()
        // u = 3 / 12 and v = 9 / 12 is sample 3 * 12 + 9
        val point = 45
        val frame = render(surface(), opts)
        assertEquals(144, frame.display!!.count)
        assertEquals(0.25, frame.buffer.location(point).x, 1e-12)
        assertEquals(0.75, frame.buffer.location(point).y, 1e-12)
        assertEquals(0.5, frame.buffer.location(point).z, 1e-12)
        assertEquals(Color.fromRGB(0x40BF80), frame.dust(point).color)
        assertTrue(frame.display.hasTint(point))
        assertEquals(0x40BF80, rgb(frame.display.tint(point)))

        val glyph = TextLines(text.text).content(text, point, true, frame.display.tint(point))
        val nodes = flatten(glyph)
        assertTrue(nodes.all { it.color() == TextColor.color(0x40BF80) }, glyph.toString())
        assertTrue(nodes.any { it.decoration(TextDecoration.BOLD) == TextDecoration.State.TRUE }, glyph.toString())
        assertEquals("●", MiniMessage.miniMessage().stripTags(MiniMessage.miniMessage().serialize(glyph)))

        // the whole layer is moved, scaled and turned, the point keeps its color
        val moved = render(surface(), opts.toBuilder().scale(3.0).rotationYaw(1.1).rotationPitch(0.4).build(), at = Location(null, 50.0, 70.0, -9.0))
        assertNotEquals(frame.buffer.location(point).x, moved.buffer.location(point).x)
        assertEquals(Color.fromRGB(0x40BF80), moved.dust(point).color)
        assertEquals(0x40BF80, rgb(moved.display!!.tint(point)))
    }

    @Test
    fun `example C reaches dust and pixels exactly with and without a size curve`() {
        val pixel = DisplayOptions(type = DisplayOptions.Type.PIXEL, withParticles = true)
        val expected = listOf(0x112233, 0x122233, 0x132233)
        for (opts in listOf(
            dust.toBuilder().display(pixel).build(),
            dust.toBuilder().display(pixel).sizeOverLife(listOf(1f, 0.5f)).dustSize(2f).build(),
        )) {
            val frame = render(bytes(), opts, time = 0.0)
            assertEquals(3, frame.display!!.count)
            assertEquals(expected, (0 until 3).map { frame.dust(it).color.asRGB() }, opts.toString())
            assertEquals(expected.map { it or (0xFF shl 24) }, (0 until 3).map(frame.display::color))
            assertEquals(opts.dustSize, frame.dust(0).size)
        }
        // halfway through a 100 tick play the dust is at half size, the colors stay exact
        val sized = render(bytes(), dust.toBuilder().sizeOverLife(listOf(1f, 0f)).duration(101).build(), time = 50.0)
        assertEquals(expected, (0 until 3).map { sized.dust(it).color.asRGB() })
        assertEquals(0.5f, sized.dust(0).size, 0.02f)
    }

    @Test
    fun `quantized own colors of images keep their palette`() {
        val buffer = ParticleBuffer(center)
        buffer.acquire(1)
        buffer.color(0, 0x112233)
        val colors = GradientColors()
        colors.resolve(buffer, dust)
        // 5 bits per channel: the cell of 0x11 is 0x10..0x17, its middle is 0x14
        assertEquals(Color.fromRGB(0x142434), (colors.dataAt(0) as Particle.DustOptions).color)
    }

    @Test
    fun `color sources win in the documented order and removing one restores the next`() {
        val curve = ParametricEffect("ladder", listOf("t"), listOf(4), listOf(ParamRange(0.0, 4.0)), "t", "0", "0", emptyMap(), 0.0,
            valueFormula = "t / 3", rgb = PointRgb("0", "1", "0"))
        val plain = ParametricEffect("ladder", listOf("t"), listOf(4), listOf(ParamRange(0.0, 4.0)), "t", "0", "0", emptyMap(), 0.0,
            valueFormula = "t / 3")
        val text = DisplayOptions(type = DisplayOptions.Type.TEXT, text = listOf("A"), colorTarget = DisplayOptions.ColorTarget.TEXT)
        val layer = dust.toBuilder().display(text).color(Color.fromRGB(0x123456)).build()
        val gradient = layer.toBuilder().gradient(listOf(red, blue)).build()
        val life = gradient.toBuilder().colorOverLife(listOf(Color.fromRGB(0xABCDEF))).build()

        fun winner(effect: AbstractParticleEffect, opts: EffectOptions, index: Int = 3): Pair<Int, Int> {
            val frame = render(effect, opts)
            assertTrue(frame.display!!.hasTint(index))
            return frame.dust(index).color.asRGB() to rgb(frame.display.tint(index))
        }
        assertEquals(0x123456 to 0x123456, winner(plain, layer))
        assertEquals(0x0000FF to 0x0000FF, winner(plain, gradient))
        assertEquals(0x00FF00 to 0x00FF00, winner(curve, gradient))
        assertEquals(0xABCDEF to 0xABCDEF, winner(curve, life))
        // and back down the table
        assertEquals(0x00FF00 to 0x00FF00, winner(curve, gradient))
        assertEquals(0xFF0000 to 0xFF0000, winner(plain, gradient, 0))
        assertEquals(0x123456 to 0x123456, winner(plain, layer))
        assertFalse(render(plain, EffectOptions(particle = Particle.DUST, display = text)).display!!.hasTint(0),
            "no source at all keeps the original text")
    }

    @Test
    fun `a time dependent color updates on cached points and concurrent layers keep their own values`() {
        val effect = PointEffect("blink", "4", mapOf("x" to "index * spacing", "y" to "0", "z" to "0"),
            mapOf("spacing" to 1.0), rgb = PointRgb("0", "spacing / 2", "time / 100"))
        val near = dust.toBuilder().parameter("spacing", 1.0).build()
        val far = dust.toBuilder().parameter("spacing", 2.0).build()
        for (time in listOf(0.0, 50.0, 100.0)) {
            for ((opts, spacing) in listOf(near to 1.0, far to 2.0)) {
                val frame = render(effect, opts, time)
                assertEquals(3 * spacing, frame.buffer.location(3).x, 1e-12)
                val blue = PointRgb("0", "0", "0").channel(time / 100)
                val green = PointRgb("0", "0", "0").channel(spacing / 2)
                assertEquals((green shl 8) or blue, frame.dust(3).color.asRGB(), "time $time spacing $spacing")
            }
        }
    }

    @Test
    fun `an invalid channel drops only that point to the next source for that frame`() {
        val layer = dust.toBuilder().color(Color.fromRGB(0x777777)).build()
        val nan = PointEffect("nan", "3", mapOf("x" to "index", "y" to "0", "z" to "0"),
            rgb = PointRgb("1", "if(index == 1 && time == 0, sqrt(-1), 0)", "0"))
        val divided = ParametricEffect("divided", listOf("t"), listOf(4), listOf(ParamRange(0.0, 4.0)), "t", "0", "0", emptyMap(), 0.0,
            rgb = PointRgb("1", "if(time == 0, 1 / (t - 1), 0)", "0"))
        for (effect in listOf(nan, divided)) {
            val broken = render(effect, layer, 0.0)
            assertEquals(0x777777, broken.dust(1).color.asRGB(), effect.name)
            assertFalse(broken.buffer.isExactColor(1))
            assertEquals(0xFF0000, broken.dust(0).color.asRGB(), effect.name)
            assertTrue(broken.buffer.isExactColor(0))
            assertTrue(broken.buffer.isExactColor(2))
            val restored = render(effect, layer, 1.0)
            assertEquals(0xFF0000, restored.dust(1).color.asRGB(), effect.name)
            assertEquals(0xFF0000, restored.dust(2).color.asRGB(), effect.name)
        }
    }

    @Test
    fun `a skipped coordinate leaves every other point its own color and index`() {
        val effect = PointEffect("holes", "4", mapOf("x" to "if(index == 1, sqrt(-1), index)", "y" to "0", "z" to "0"),
            rgb = PointRgb("index", "0", "0", PointRgb.Range.BYTE))
        val frame = render(effect, dust)
        assertEquals(3, frame.buffer.list().size)
        assertEquals(listOf(0.0, 2.0, 3.0), frame.buffer.list().map { it.x })
        assertEquals(listOf(0x000000, 0x020000, 0x030000), (0 until 3).map { frame.dust(it).color.asRGB() })
    }

    @Test
    fun `localX names win only inside the channels`() {
        val effect = PointEffect("shadow", "2", mapOf("x" to "localX + index", "y" to "0", "z" to "0"),
            mapOf("localX" to 10.0, "r" to 0.25), rgb = PointRgb("r", "localX / 20", "0"))
        val frame = render(effect, dust)
        assertEquals(listOf(10.0, 11.0), frame.buffer.list().map { it.x })
        // r is the parameter, localX is the point's x
        assertEquals(PointRgb("0", "0", "0").pack(0.25, 11.0 / 20, 0.0), frame.dust(1).color.asRGB())
        val curve = ParametricEffect("shadow", listOf("t"), listOf(4), listOf(ParamRange(0.0, 4.0)), "localX + t", "0", "0",
            mapOf("localX" to 10.0), 0.0, rgb = PointRgb("localX / 20", "0", "0"))
        val sampled = render(curve, dust)
        assertEquals(13.0, sampled.buffer.location(3).x, 1e-12)
        assertEquals(PointRgb("0", "0", "0").channel(13.0 / 20) shl 16, sampled.dust(3).color.asRGB())
    }

    @Test
    fun `a ribbon averages the endpoint colors and applies its opacity, the end particles stay exact`() {
        val effect = PointEffect("rope", "2", mapOf("x" to "index", "y" to "0", "z" to "0"), rgb = PointRgb("1 - index", "0", "index"))
        val ribbon = DisplayOptions(type = DisplayOptions.Type.RIBBON, opacity = listOf(0.5f), withParticles = true)
        val frame = render(effect, dust.toBuilder().display(ribbon).build())
        assertEquals(1, frame.display!!.count)
        assertEquals(0x807F007F.toInt(), frame.display.color(0))
        assertEquals(0xFF0000, frame.dust(0).color.asRGB())
        assertEquals(0x0000FF, frame.dust(1).color.asRGB())
    }

    @Test
    fun `example B tints the background with its alpha or the glyphs, strings keep their markup`() {
        val curve = ParametricEffect("gradient_labels", listOf("t"), listOf(4), listOf(ParamRange(0.0, 4.0)), "t", "0", "0", emptyMap(), 0.0,
            valueFormula = "t / 3")
        val lines = listOf("<white>A</white>", "<yellow>B</yellow>")
        val background = DisplayOptions(type = DisplayOptions.Type.TEXT, text = lines, colorTarget = DisplayOptions.ColorTarget.BACKGROUND,
            textBackground = Color.fromARGB(0x80000000.toInt()))
        val opts = EffectOptions(gradient = listOf(red, blue), display = background)
        val frame = render(curve, opts).display!!
        val text = TextLines(lines)
        assertEquals(4, frame.count)
        assertEquals(0x80FF0000.toInt(), TextLines.background(background, frame.tint(0)))
        assertEquals(0x800000FF.toInt(), TextLines.background(background, frame.tint(3)))
        for (index in 0 until 4) {
            assertTrue(frame.hasTint(index))
            assertEquals(0x80, TextLines.background(background, frame.tint(index)) ushr 24)
            // the glyphs keep their own MiniMessage colors
            assertEquals(text.line(index), text.content(background, index, true, frame.tint(index)))
        }
        assertEquals(listOf("A", "B", "A", "B"), (0 until 4).map { plain(text.line(it)) })

        val glyphs = background.copy(colorTarget = DisplayOptions.ColorTarget.TEXT)
        val tinted = render(curve, opts.toBuilder().display(glyphs).build()).display!!
        assertTrue(flatten(text.content(glyphs, 0, true, tinted.tint(0))).all { it.color() == TextColor.color(0xFF0000) })
        assertTrue(flatten(text.content(glyphs, 3, true, tinted.tint(3))).all { it.color() == TextColor.color(0x0000FF) })
        // without a configured background a tinted one is opaque, an explicit transparent one stays transparent
        assertEquals(0xFFFF0000.toInt(), TextLines.background(background.copy(textBackground = null), 0xFFFF0000.toInt()))
        assertEquals(0x00FF0000, TextLines.background(background.copy(textBackground = Color.fromARGB(0)), 0xFFFF0000.toInt()))
    }

    @Test
    fun `text without a color target and text with only a size curve keep their original look`() {
        val curve = ParametricEffect("legacy", listOf("t"), listOf(4), listOf(ParamRange(0.0, 4.0)), "t", "0", "0", emptyMap(), 0.0,
            rgb = PointRgb("1", "0", "0"))
        val colored = DisplayOptions(type = DisplayOptions.Type.TEXT, text = listOf("<red>A</red>", "<gradient:#00ff00:#0000ff>BC</gradient>"),
            withParticles = true)
        val legacy = render(curve, dust.toBuilder().gradient(listOf(red, blue)).display(colored).build()).display!!
        assertTrue((0 until 4).none(legacy::hasTint))
        val text = TextLines(colored.text)
        assertEquals(MiniMessage.miniMessage().deserialize(colored.text[1]), text.content(colored, 1, false, 0))

        val sized = render(curve, EffectOptions(sizeOverLife = listOf(1f, 0.5f),
            display = colored.copy(colorTarget = DisplayOptions.ColorTarget.BACKGROUND))).display!!
        // the curve's own RGB is the source here, a size curve alone is not
        assertTrue(sized.hasTint(0))
        val plainCurve = ParametricEffect("legacy", listOf("t"), listOf(4), listOf(ParamRange(0.0, 4.0)), "t", "0", "0", emptyMap(), 0.0)
        val untinted = render(plainCurve, EffectOptions(sizeOverLife = listOf(1f, 0.5f),
            display = colored.copy(colorTarget = DisplayOptions.ColorTarget.TEXT))).display!!
        assertTrue((0 until 4).none(untinted::hasTint))
    }

    @Test
    fun `glyph tint reaches every fragment, including explicit colors and gradients`() {
        val line = "<red>A</red><gradient:#00ff00:#0000ff>BCD</gradient><font:uniform><italic>E</italic></font>"
        val display = DisplayOptions(type = DisplayOptions.Type.TEXT, text = listOf(line), colorTarget = DisplayOptions.ColorTarget.TEXT)
        val tinted = TextLines(display.text).content(display, 0, true, 0xFF123456.toInt())
        assertTrue(flatten(tinted).all { it.color() == TextColor.color(0x123456) }, tinted.toString())
        assertEquals(plain(MiniMessage.miniMessage().deserialize(line)), plain(tinted))
        assertTrue(flatten(tinted).any { it.decoration(TextDecoration.ITALIC) == TextDecoration.State.TRUE && it.font() != null })
    }

    @Test
    fun `color targets other than none need a text display`() {
        DisplayOptions(type = DisplayOptions.Type.ITEM)
        val error = runCatching { DisplayOptions(type = DisplayOptions.Type.ITEM, colorTarget = DisplayOptions.ColorTarget.TEXT) }
        assertTrue(error.isFailure)
        assertEquals(Vector(0.5, 0.5, 0.5), DisplayOptions(type = DisplayOptions.Type.TEXT, colorTarget = DisplayOptions.ColorTarget.TEXT).size)
    }

    private fun flatten(component: Component): List<Component> = listOf(component) + component.children().flatMap(::flatten)

    private fun plain(component: Component): String = MiniMessage.miniMessage().stripTags(MiniMessage.miniMessage().serialize(component))
}