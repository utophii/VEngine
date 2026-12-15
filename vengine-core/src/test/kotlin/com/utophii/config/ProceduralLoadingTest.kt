package com.utophii.config

import com.utophii.api.DisplayOptions
import com.utophii.api.EffectOptions
import com.utophii.effects.CanvasEffect
import com.utophii.effects.DisplayFrame
import com.utophii.effects.GradientColors
import com.utophii.effects.ParticleBuffer
import com.utophii.effects.PointEffect
import com.utophii.effects.OdeEffect
import com.utophii.effects.OdeCollision
import com.utophii.effects.ScriptedEffect
import com.utophii.effects.ScriptedLayer
import com.utophii.engine.FXEngine
import com.utophii.math.MathUtils
import org.bukkit.Location
import org.bukkit.entity.Display
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.logging.Handler
import java.util.logging.LogRecord
import java.util.logging.Logger
import kotlin.math.roundToInt

class ProceduralLoadingTest {
    @TempDir lateinit var directory: File
    private val warnings = mutableListOf<String>()
    private val logger = Logger.getAnonymousLogger().apply {
        useParentHandlers = false
        addHandler(object : Handler() {
            override fun publish(record: LogRecord) { warnings += record.message }
            override fun flush() = Unit
            override fun close() = Unit
        })
    }
    private val loader get() = YamlEffectLoader(directory, logger)
    private val center = Location(null, 0.0, 0.0, 0.0)

    @AfterEach fun cleanup() {
        FXEngine.clearScripted()
        FXEngine.clearParametricPrimitives()
    }

    private fun source(name: String, contents: String): File = File(directory, "effects/$name.yml").apply {
        parentFile.mkdirs()
        writeText(contents.trimIndent())
    }

    @Test
    fun `each of the three bundled examples loads and calculates without other files`() {
        val files = File("../vengine-plugin/src/main/resources/effects").listFiles()!!.filter { it.extension == "yml" }
        assertEquals(setOf("basic", "animated", "display"), files.map { it.nameWithoutExtension }.toSet())
        for (file in files) {
            val loaded = loader.load(file)
            assertNotNull(loaded, file.name)
            for (time in listOf(0.0, 20.0, 70.0)) {
                val points = loaded!!.calculate(center, EffectOptions(), time)
                assertTrue(points.isNotEmpty(), "${file.name} at $time")
                assertTrue(points.all { it.x.isFinite() && it.y.isFinite() && it.z.isFinite() })
            }
        }
        assertTrue(warnings.isEmpty(), warnings.toString())
    }

    @Test
    fun `inline geometry is private and reload does not replace objects owned by older scripts`() {
        val file = source("local", """
            functions: {'twice(v)': '2*v'}
            layers:
              - points:
                  samples: 1
                  output: {x: 'twice(3)', y: '0', z: '0'}
        """)
        val before = loader.loadAll().single() as ScriptedEffect
        assertNull(FXEngine.primitiveEffect("local"))
        assertEquals(6.0, before.calculate(center, EffectOptions(), 0.0).single().x)
        file.writeText(file.readText().replace("twice(3)", "twice(5)"))
        val after = loader.loadAll().single()
        assertEquals(10.0, after.calculate(center, EffectOptions(), 0.0).single().x)
        assertEquals(6.0, before.calculate(center, EffectOptions(), 0.0).single().x)
    }

    @Test
    fun `named procedural atoms still resolve before scripts and disappear on reload`() {
        source("z_atom", "id: custom\npoints: {samples: 1, output: {x: '7', y: '0', z: '0'}}")
        source("a_script", "layers: [{effect: custom}]")
        assertEquals(2, loader.loadAll().size)
        assertEquals(7.0, FXEngine.effect("a_script")!!.calculate(center, EffectOptions(), 0.0).single().x)
        assertTrue(FXEngine.primitiveEffect("custom") is PointEffect)
        File(directory, "effects/z_atom.yml").delete()
        loader.loadAll()
        assertNull(FXEngine.effect("custom"))
    }

    @Test
    fun `provider-created generators survive reload and reappear after removing a YAML override`() {
        val name = "provider_${System.nanoTime()}"
        val provided = PointEffect(name, "1", mapOf("x" to "9", "y" to "0", "z" to "0"))
        FXEngine.registerEffect(provided)
        val file = source(name, "points: {samples: 1, output: {x: '3', y: '0', z: '0'}}")
        loader.loadAll()
        assertEquals(3.0, FXEngine.effect(name)!!.calculate(center, EffectOptions(), 0.0).single().x)
        file.delete()
        loader.loadAll()
        assertSame(provided, FXEngine.effect(name))
    }

    @Test
    fun `invalid generator settings and ambiguous layer sources produce warnings`() {
        val invalid = listOf(
            "points: {samples: 3}",
            "points: {output: {x: 'bad(x)', y: '0', z: '0'}}",
            "ode: {initial: {x: 0}, derivatives: {y: 1}}",
            "ode: {initial: {x: 0}, derivatives: {x: 1}, method: magic}",
            "iteration: {initial: {x: 0}, branches: []}",
            "field: {f: 'u', domain: triangle}",
            "points: {output: {x: '0', y: '0', z: '0'}}\ncurve: {x: '1'}",
            "layers: [{effect: unknown, curve: {x: '1'}}]",
        )
        invalid.forEachIndexed { i, contents -> assertNull(loader.load(source("invalid_$i", contents)), contents) }
        assertTrue(warnings.size >= invalid.size)
    }

    @Test
    fun `flocking loads on a layer and later modifiers see its simulated positions`() {
        fun frame(name: String, tail: String = "") = loader.load(source(name, """
            layers:
              - points:
                  samples: 12
                  output: {x: index, y: '0', z: '0'}
                modifiers:
                  - {type: flocking, radius: 2, seed: 7}
        """.trimIndent() + tail))!!.calculate(center, EffectOptions(), 4.0)
        val flock = frame("flock")
        val shifted = frame("shifted", "\n      - {type: motion, path: [{x: 3, ticks: 1}]}")
        assertEquals(12, flock.size)
        assertTrue(flock.any { it.y != 0.0 })
        flock.indices.forEach { i ->
            assertEquals(flock[i].x + 3, shifted[i].x, 1e-10)
            assertEquals(flock[i].z, shifted[i].z, 1e-10)
        }
        assertTrue(loader.validate().all { it.issues.isEmpty() })
    }

    @Test
    fun `physical collision settings load in named atoms and inline layers`() {
        val ode = """
            ode:
              initial: {x: 0, y: 1, z: 0, vx: 2, vy: 0, vz: 0}
              derivatives: {x: vx, y: vy, z: vz, vx: 0, vy: -1, vz: 0}
              samples: 2
              collision: {response: bounce, restitution: 0.6, substeps: 4, maxBounces: 3}
        """.trimIndent()
        val atom = loader.load(source("bouncing", ode)) as OdeEffect
        assertEquals(OdeCollision(OdeCollision.Response.BOUNCE, 0.6, 4, 3), atom.collision)
        assertTrue(atom.calculateOnRender)
        val inline = "layers:\n  - " + ode.replace("\n", "\n    ")
        val script = loader.load(source("inline_bouncing", inline)) as ScriptedEffect
        assertEquals(atom.calculate(center, EffectOptions(), 0.0), script.calculate(center, EffectOptions(), 0.0))
        assertTrue(warnings.isEmpty(), warnings.toString())
    }

    @Test
    fun `invalid collision policies limits and physical state are rejected`() {
        val base = """
            ode:
              initial: {x: 0, y: 1, z: 0, vx: 2, vy: 0, vz: 0}
              derivatives: {x: vx, y: vy, z: vz, vx: 0, vy: -1, vz: 0}
        """.trimIndent()
        val invalid = listOf(
            "true", "{response: explode}", "{response: bounce, restitution: -1}",
            "{restitution: 1.1}", "{restitution: .nan}", "{substeps: 0}", "{substeps: 65}",
            "{substeps: 1.5}", "{maxBounces: 0}", "{maxBounces: 65}", "{unknown: 1}",
        )
        invalid.forEachIndexed { i, settings ->
            assertNull(loader.load(source("bad_collision_$i", "$base\n  collision: $settings")), settings)
        }
        assertNull(loader.load(source("missing_velocity", """
            ode:
              initial: {x: 0, y: 0, z: 0}
              derivatives: {x: 1, y: 0, z: 0}
              collision: {response: stop}
        """)))
        assertNull(loader.load(source("projected", "$base\n  collision: {response: bounce}\n  output: {x: 'x * 2', y: y, z: z}")))
        assertNull(loader.load(source("nonphysical", base.replace("x: vx", "x: 'vx + 1'") + "\n  collision: {response: stop}")))
        assertTrue(warnings.size >= invalid.size + 3)
    }

    @Test
    fun `noise canvas uses the same sample for gradient and opacity in standalone and layered effects`() {
        source("noise_canvas", File("src/test/resources/recipes/noise_canvas.yml").readText())
        source("canvas_show", """
            functions: {'fade(t)': 't / 10'}
            layers:
              - effect: noise_canvas
                gradient: ['#000000', '#FFFFFF']
              - canvas:
                  parameters: {blue: 0.5}
                  rgb: {r: u, g: v, b: blue}
                  alpha: 'fade(time)'
                display: {type: pixel, size: 0.1, billboard: center}
        """)
        loader.loadAll()
        assertTrue(warnings.isEmpty(), warnings.toString())
        val reports = loader.validate()
        assertTrue(reports.size == 2 && reports.all { it.issues.isEmpty() }, reports.toString())
        fun layers(id: String): List<ScriptedLayer> {
            val field = ScriptedEffect::class.java.getDeclaredField("layers").apply { isAccessible = true }
            return (field.get(FXEngine.effect(id)) as List<*>).map { it as ScriptedLayer }
        }
        val opts = layers("noise_canvas").single().options
        val (reference, inline) = layers("canvas_show")
        for (options in listOf(opts, reference.options)) {
            val display = requireNotNull(options.display)
            assertEquals(DisplayOptions.Type.PIXEL, display.type)
            assertEquals(Display.Billboard.FIXED, display.resolvedBillboard)
            assertEquals(0.125, display.size.x)
            assertEquals(0.125, display.size.y)
            assertFalse(display.withParticles)
        }
        val display = requireNotNull(opts.display)
        assertEquals(15, display.blockLight)
        assertEquals(2.0, opts.scale)
        val canvas = FXEngine.primitiveEffect(reference.effect) as CanvasEffect
        val buffer = ParticleBuffer(center)
        val colors = GradientColors()
        for (time in listOf(0.0, 25.0)) {
            canvas.calculateInto(buffer, center, opts, time)
            assertTrue(colors.resolve(buffer, opts, time))
            val frame = DisplayFrame(buffer.list(), opts, display, time, null, colors.displayColors(), null, buffer.orientations())
            assertEquals(64, frame.count)
            for (index in 0 until frame.count) {
                val u = (index % 8) / 7.0
                val v = (index / 8) / 7.0
                val value = 0.5 + 0.5 * MathUtils.valueNoise(3 * u, 3 * v, time * 0.04)
                assertEquals(value, buffer.valueAt(index), 1e-12)
                val step = (value * 63).roundToInt() / 63.0
                val rgb = GradientColors.sample(opts.gradient, step).asRGB()
                val alpha = ((2 * value - 0.5).coerceIn(0.0, 1.0) * 255).roundToInt()
                assertEquals((alpha shl 24) or rgb, frame.color(index), "cell $index at $time")
            }
        }
        assertEquals(Display.Billboard.CENTER, inline.options.display!!.resolvedBillboard)
        assertEquals(0.1, inline.options.display!!.size.x)
        (inline.inlineEffect as CanvasEffect).calculateInto(buffer, center, inline.options, 5.0)
        colors.resolve(buffer, inline.options)
        assertEquals(0x80FFFF80.toInt(), colors.displayColors()!![63])
    }

    @Test
    fun `invalid canvas blocks and formulas are rejected with their paths`() {
        val invalid = listOf(
            "canvas: 8" to "canvas",
            "canvas: {width: 9}" to "canvas.width",
            "canvas: {parameters: {bad: true}}" to "canvas.parameters",
            "canvas: {rgb: {r: u, b: v}}" to "canvas.rgb.g",
            "canvas: {value: 'noise(u, v)'}" to "canvas.value",
            "canvas: {alpha: true}" to "canvas.alpha",
            "layers: [{canvas: {alpha: 'sin(('}}]" to "layers[0].canvas.alpha",
            "canvas: {}\nsurface: {}" to "one geometry block",
            "layers: [{canvas: {}, effect: another}]" to "either 'effect' or inline geometry",
        )
        invalid.forEachIndexed { index, (yaml, expected) ->
            warnings.clear()
            assertNull(loader.load(source("invalid_$index", yaml)), yaml)
            assertTrue(warnings.any { it.contains(expected) }, "$yaml $warnings")
        }
        val reports = loader.validate()
        assertEquals(invalid.size, reports.size)
        assertTrue(reports.none { it.valid }, reports.toString())
    }

    @Test
    fun `all archived recipes load together with their optional shape assets`() {
        File("src/test/resources/recipes").listFiles()!!.forEach { source(it.nameWithoutExtension, it.readText()) }
        File("src/test/resources/shapes").copyRecursively(File(directory, "shapes"), overwrite = true)
        val loaded = loader.loadAll()
        assertEquals(49, loaded.size, warnings.toString())
        assertTrue(warnings.isEmpty(), warnings.toString())
        loaded.forEach { effect ->
            assertTrue(effect.calculate(center, EffectOptions(), 20.0).isNotEmpty(), effect.name)
        }
    }
}
