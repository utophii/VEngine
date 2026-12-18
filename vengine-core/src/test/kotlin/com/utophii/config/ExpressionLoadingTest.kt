package com.utophii.config

import com.utophii.api.ColorInterpolation
import com.utophii.api.DisplayOptions
import com.utophii.api.EffectOptions
import com.utophii.api.ParametricConfig
import com.utophii.effects.DisplayFrame
import com.utophii.effects.ImplicitEffect
import com.utophii.effects.GradientColors
import com.utophii.effects.ParametricEffect
import com.utophii.effects.ParticleBuffer
import com.utophii.effects.ScriptedEffect
import com.utophii.effects.ScriptedLayer
import org.bukkit.Color
import com.utophii.engine.FXEngine
import com.utophii.engine.PlaceholderExpression
import com.utophii.math.ExpressionFunctions
import net.kyori.adventure.text.TextComponent
import org.bukkit.Location
import org.bukkit.util.Vector
import org.joml.Vector3f
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.yaml.snakeyaml.Yaml
import java.io.File
import java.util.logging.Handler
import java.util.logging.LogRecord
import java.util.logging.Logger
import kotlin.math.hypot
import kotlin.math.sqrt

class ExpressionLoadingTest {
    @TempDir
    lateinit var directory: File
    private val messages = mutableListOf<String>()
    private val logger = Logger.getAnonymousLogger().apply {
        useParentHandlers = false
        addHandler(object : Handler() {
            override fun publish(record: LogRecord) { messages += record.message }
            override fun flush() = Unit
            override fun close() = Unit
        })
    }
    private val center = Location(null, 0.0, 0.0, 0.0)

    @AfterEach
    fun cleanup() {
        FXEngine.clearScripted()
        FXEngine.clearParametricPrimitives()
    }

    private fun file(name: String, contents: String): File = File(directory, "effects/$name.yml").apply {
        parentFile.mkdirs()
        writeText(contents.trimIndent())
    }

    @Test
    fun `YAML age formulas support curves surfaces and local functions without requiring a value`() {
        for (block in listOf("curve", "surface")) {
            val source = file("age_$block", """
                functions:
                  'lifetime(u, tick)': '(tick - u * 40) / 40'
                $block:
                  variables: ${if (block == "curve") "[u]" else "[u, v]"}
                  samples: ${if (block == "curve") "4" else "[4, 4]"}
                  angularSpeed: 0
                  range: [{min: 0, max: 1}, {min: 0, max: 1}]
                  age: 'lifetime(u, time)'
            """)
            val effect = YamlEffectLoader(directory, logger).load(source) as ParametricEffect
            val buffer = ParticleBuffer(center)
            effect.calculateInto(buffer, center, EffectOptions(), 40.0)
            assertEquals(1.0, buffer.ageAt(0), 1e-9)
            assertEquals(0.25, buffer.ageAt(buffer.list().lastIndex), 1e-9)
            assertTrue(!buffer.hasValues())
        }
        val invalid = file("invalid_age", """
            curve:
              age: 'unknown_function(time)'
        """)
        assertNull(YamlEffectLoader(directory, logger).load(invalid))
        assertTrue(messages.any { "invalid_age.yml" in it && "formula" in it })
    }

    @Test
    fun `bundled age wave grows and fades at different times around the ring`() {
        val source = File("src/test/resources/recipes/age_wave.yml")
        file("age_wave", source.readText())
        val effect = YamlEffectLoader(directory, logger).loadAll().single() as ParametricEffect
        val layersField = ScriptedEffect::class.java.getDeclaredField("layers").apply { isAccessible = true }
        val layer = (layersField.get(FXEngine.effect(effect.name)) as List<*>).single() as ScriptedLayer
        val buffer = ParticleBuffer(center)
        val colors = GradientColors()

        effect.calculateInto(buffer, center, layer.options, 0.0)
        colors.resolve(buffer, layer.options, 0.0)
        assertTrue(buffer.list().indices.none(colors::visibleAt))

        effect.calculateInto(buffer, center, layer.options, 20.0)
        colors.resolve(buffer, layer.options, 20.0)
        assertTrue(colors.visibleAt(0))
        assertTrue(!colors.visibleAt(72), "this point has not been born yet")
        assertTrue(colors.argb()[0] != colors.argb()[72])

        effect.calculateInto(buffer, center, layer.options, 80.0)
        colors.resolve(buffer, layer.options, 80.0)
        assertTrue(buffer.list().indices.none(colors::visibleAt))
        assertTrue(messages.isEmpty(), messages.toString())
    }

    @Test
    fun `sword swing recipe loads its ribbon profiles and supports a scalar width on a layer`() {
        file("sword_swing", File("src/test/resources/recipes/sword_swing.yml").readText())
        file("thread", """
            layers:
              - effect: sword_swing
                display: {type: ribbon, width: 0.02, opacity: 0.4, normal: {x: 0, y: 0, z: 1}}
        """)
        YamlEffectLoader(directory, logger).loadAll()
        val layers = ScriptedEffect::class.java.getDeclaredField("layers").apply { isAccessible = true }
        fun display(name: String): DisplayOptions {
            val layer = (layers.get(FXEngine.effect(name)) as List<*>).single() as ScriptedLayer
            return requireNotNull(layer.options.display)
        }
        val swing = display("sword_swing")
        assertEquals(DisplayOptions.Type.RIBBON, swing.type)
        assertEquals(listOf(0f, 0.12f, 0.45f), swing.width)
        assertEquals(listOf(0f, 0.25f, 0.9f), swing.opacity)
        val thread = display("thread")
        assertEquals(listOf(0.02f), thread.width)
        assertEquals(listOf(0.4f), thread.opacity)
        assertEquals(1.0, thread.normal.z)
        assertTrue(messages.isEmpty(), messages.toString())
    }

    @Test
    fun `text path recipe places a single styled phrase on the arc and a layer can choose a different normal`() {
        file("text_path", File("src/test/resources/recipes/text_path.yml").readText())
        file("side", """
            layers:
              - effect: text_path
                display: {type: TEXT, layout: PATH, text: 'Wi', normal: {x: 0, y: 0, z: -1}}
        """)
        val loader = YamlEffectLoader(directory, logger)
        loader.loadAll()
        assertTrue(messages.isEmpty(), messages.toString())
        val reports = loader.validate()
        assertTrue(reports.size == 2 && reports.all { it.issues.isEmpty() }, reports.toString())
        val layers = ScriptedEffect::class.java.getDeclaredField("layers").apply { isAccessible = true }
        fun options(id: String) = ((layers.get(FXEngine.effect(id)) as List<*>).single() as ScriptedLayer).options
        val opts = options("text_path")
        val display = requireNotNull(opts.display)
        assertEquals(DisplayOptions.TextLayout.PATH, display.layout)
        assertEquals(Vector(0, 0, -1), options("side").display!!.normal)
        val curve = FXEngine.primitiveEffect("text_path") as ParametricEffect
        val points = curve.calculate(center, opts, 0.0)
        val frame = DisplayFrame(points, opts, display, 0.0, null, null, null)
        assertEquals(81, points.size)
        assertEquals(15, frame.count)
        val lines = requireNotNull(frame.lines)
        val letters = (0 until frame.count).joinToString("") { (lines.line(it) as TextComponent).content() }
        assertEquals("iiWWVEngineWWii", letters)
        assertEquals(0x7FE8FF, lines.line(0).color()!!.value())
        assertEquals(0xFDE68A, lines.line(14).color()!!.value())
        for (i in 0 until frame.count) {
            val position = frame.position(i)
            val tangent = frame.transform(i).leftRotation.transform(Vector3f(1f, 0f, 0f))
            assertEquals(2.5, hypot(position.x, position.y + 2.5), 0.0002)
            assertEquals(0.0, position.z)
            assertEquals(0.0, tangent.x * position.x + tangent.y * (position.y + 2.5), 0.026)
            assertTrue(tangent.x > 0f)
        }
    }

    @Test
    fun `path text errors identify the invalid display field at the root and on layers`() {
        val loader = YamlEffectLoader(directory, logger)
        val invalid = listOf(
            "curve: {}\ndisplay: {type: item, layout: path, text: 'W'}" to "display.layout",
            "curve: {}\ndisplay: {type: text, layout: unknown}" to "display.layout",
            "curve: {}\ndisplay: {type: text, layout: path}" to "display.text",
            "curve: {}\ndisplay: {type: text, layout: path, text: ' '}" to "display.text",
            "curve: {}\ndisplay: {type: text, layout: path, text: \"W\\ni\"}" to "display.text",
            "layers: [{curve: {}, display: {type: text, layout: path, text: [W, i]}}]" to "layers[0].display.text",
            "layers: [{curve: {}, display: {type: text, layout: path, text: W, normal: {x: 0, y: 0, z: 0}}}]" to "layers[0].display.normal",
        )
        invalid.forEachIndexed { index, (yaml, path) ->
            messages.clear()
            assertNull(loader.load(file("invalid_$index", yaml)), yaml)
            assertTrue(messages.any { path in it }, "$yaml $messages")
        }
        val reports = loader.validate()
        assertTrue(reports.size == invalid.size && reports.none { it.valid }, reports.toString())
    }

    @Test
    fun `lifetime options survive YAML atom wrapping and layer loading`() {
        file("atom", """
            id: appearance_atom
            particle: DUST
            gradientInterpolation: hsv
            colorOverLife: ["#ff0000", "#0000ff"]
            sizeOverLife: [1, 0.5, 0]
            curve:
              x: cos(t)
        """)
        file("layered", """
            id: appearance_layered
            layers:
              - effect: appearance_atom
                gradientInterpolation: HSV
                colorOverLife: ["#ff0000", "#0000ff"]
                sizeOverLife: [1, 0.5, 0]
        """)
        val loaded = YamlEffectLoader(directory, logger).loadAll()
        assertEquals(2, loaded.size)
        // Inspect the loaded layer options without requiring a running Bukkit scheduler.
        val layersField = ScriptedEffect::class.java.getDeclaredField("layers").apply { isAccessible = true }
        for (effect in loaded) {
            val layer = (layersField.get(FXEngine.effect(effect.name)) as List<*>).single() as ScriptedLayer
            assertEquals(ColorInterpolation.HSV, layer.options.gradientInterpolation)
            assertEquals(listOf(Color.RED, Color.BLUE), layer.options.colorOverLife)
            assertEquals(listOf(1f, 0.5f, 0f), layer.options.sizeOverLife)
        }
        assertTrue(messages.isEmpty(), messages.toString())
    }

    @Test
    fun `malformed lifetime options warn and keep safe defaults`() {
        file("invalid_appearance", """
            gradientInterpolation: unknown
            colorOverLife: ["#ff0000", invalid]
            sizeOverLife: [1, -1, 0]
            curve:
              x: cos(t)
        """)
        val loaded = YamlEffectLoader(directory, logger).loadAll()
        assertEquals(1, loaded.size)
        val layersField = ScriptedEffect::class.java.getDeclaredField("layers").apply { isAccessible = true }
        val layer = (layersField.get(FXEngine.effect(loaded.single().name)) as List<*>).single() as ScriptedLayer
        assertEquals(ColorInterpolation.RGB, layer.options.gradientInterpolation)
        assertTrue(layer.options.colorOverLife.isEmpty())
        assertTrue(layer.options.sizeOverLife.isEmpty())
        assertTrue(messages.any { "gradientInterpolation" in it })
        assertTrue(messages.any { "colorOverLife" in it })
        assertTrue(messages.any { "sizeOverLife" in it })
    }

    @Test
    fun `local functions survive bulk loading and stay local across atoms and layers`() {
        file("first", """
            id: local_first
            functions:
              'height(u, a)': 'a * u'
            curve:
              samples: 4
              angularSpeed: 0
              range: [{min: 0, max: 1}]
              x: 'if(t == 0, 0, 1 / t)'
              y: 'mix(0, height(time, A), clamp(t, 0, 1))'
              z: 'noise(t, 0, 0)'
              parameters: {A: 2}
        """)
        file("second", """
            id: local_second
            functions:
              'height(u, a)': 'a * u + 100'
            curve:
              samples: 1
              x: 'height(3, 2)'
        """)
        file("script", """
            id: local_script
            functions:
              'twice(v)': 'v * 2'
            duration: 'twice(5)'
            layers:
              - effect: local_first
                scale: 'twice(2)'
                parameters: {A: 'twice(3)'}
        """)
        val loader = YamlEffectLoader(directory, logger)
        assertEquals(3, loader.loadAll().size)
        val first = FXEngine.effect("local_first")!!
        assertEquals(1.5, first.calculate(center, EffectOptions(), 3.0)[1].y, 1e-9)
        val options = EffectOptions(parameters = mapOf("A" to 4.0))
        assertEquals(3.0, first.calculate(center, options, 3.0)[1].y, 1e-9)
        assertEquals(106.0, FXEngine.effect("local_second")!!.calculate(center, EffectOptions(), 0.0)[0].x, 1e-9)
        val script = FXEngine.effect("local_script")!!
        assertEquals(18.0, script.calculate(center, EffectOptions(), 3.0)[1].y, 1e-9)
        assertTrue(script.calculate(center, EffectOptions(), 11.0).isEmpty())
        assertTrue(messages.isEmpty(), messages.toString())
    }

    @Test
    fun `single file sdf functions retain time dependency`() {
        val source = file("sdf", """
            functions:
              'sphere(a, b, c, r)': 'sdSphere(a, b, c, r)'
              'offset(u)': 'u * 0.01'
            sdf:
              f: 'sphere(x - offset(time), y, z, 0.5)'
              value: 'clamp(y + 0.5, 0, 1)'
              bounds: 1
              points: 32
              angularSpeed: 0
        """)
        val effect = YamlEffectLoader(directory, logger).load(source) as ImplicitEffect
        for (time in listOf(0.0, 25.0)) {
            val positions = effect.calculate(center, EffectOptions(), time)
            assertTrue(positions.isNotEmpty())
            positions.forEach { p ->
                val x = p.x - time * 0.01
                assertEquals(0.5, sqrt(x * x + p.y * p.y + p.z * p.z), 1e-3)
            }
        }
    }

    @Test
    fun `bad functions skip the file and report the cause`() {
        val loader = YamlEffectLoader(directory, logger)
        val invalid = listOf(
            "functions: []" to "must map signatures",
            "functions: {'bad(x)': 'other(x)'}" to "Unknown function",
            "functions: {'bad(x)': 'bad(x)'}" to "Recursive functions",
            "functions: {'bad(x)': 'x + time'}" to "Unknown function parameter",
            "functions: {'bad(x)': 2}" to "must be strings",
            "functions: {'bad(x)': 'x', 'bad(x)': '2 * x'}" to "duplicate key",
            "functions: {'bad(x)': 'x'}\ncurve: {x: 'bad(1, 2)'}" to "expects 1 arguments",
        )
        invalid.forEachIndexed { index, (yaml, error) ->
            val source = file("invalid$index", if ("curve:" in yaml) yaml else "$yaml\ncurve: {x: '0'}")
            assertNull(loader.load(source))
            assertTrue(messages.last().contains(error), messages.last())
        }
        assertNotNull(loader.load(file("good", "curve: {x: 'mix(0, 2, 0.5)'}")))
    }

    @Test
    fun `DSL and placeholder expressions accept local functions`() {
        val effect = ParametricConfig().apply {
            function("wave(u, a)", "a * sin(u)")
            samples(1)
            x("wave(time, amplitude)")
            default("amplitude", 3.0)
        }.buildEffect("local_dsl")
        assertEquals(3.0, effect.calculate(center, EffectOptions(), Math.PI / 2)[0].x, 1e-9)
        val functions = ExpressionFunctions(mapOf("inverse(x)" to "if(x == 0, 0, 1 / x)"))
        val expression = PlaceholderExpression.compile("inverse(value)", functions)!!
        assertEquals(0.5, expression.evaluate(null, mapOf("value" to 2.0)))
        assertTrue(PlaceholderExpression.compile("inverse(%player_health%)", functions)!!.hasPlaceholders)
    }

    @Test
    fun `formula recipes still load`() {
        val resources = File("src/test/resources/recipes")
        val yaml = Yaml()
        val loader = YamlEffectLoader(directory, logger)
        val sources = resources.walkTopDown().filter { it.isFile && it.extension == "yml" }.filter { source ->
            val raw = source.inputStream().use { yaml.load<Map<String, Any?>>(it) }
            raw.keys.any { it in setOf("curve", "surface", "sdf") }
        }.toList()
        assertTrue(sources.isNotEmpty(), "Expected formula fixtures")
        sources.forEach { assertNotNull(loader.load(it), "${it.name}: $messages") }
    }

    @Test
    fun `standalone atom formulas preserve duration overrides`() {
        file("duration", """
            id: local_duration
            functions: {'twice(u)': 'u * 2'}
            duration: 5
            scale: 'twice(2)'
            parameters: {radius: 'twice(3)'}
            curve:
              samples: 4
              x: 'radius'
        """)
        YamlEffectLoader(directory, logger).loadAll()
        val effect = FXEngine.effect("local_duration")!!
        assertTrue(effect.calculate(center, EffectOptions(), 6.0).isEmpty())
        val extended = effect.calculate(center, EffectOptions(duration = 10), 6.0)
        assertEquals(4, extended.size)
        assertEquals(24.0, extended[0].x, 1e-9)
    }
}
