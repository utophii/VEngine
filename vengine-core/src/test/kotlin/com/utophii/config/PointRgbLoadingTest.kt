package com.utophii.config

import com.utophii.api.DisplayOptions
import com.utophii.api.EffectOptions
import com.utophii.api.ParametricConfig
import com.utophii.effects.AbstractParticleEffect
import com.utophii.effects.GradientColors
import com.utophii.effects.ParamRange
import com.utophii.effects.ParticleBuffer
import com.utophii.effects.PointRgb
import com.utophii.effects.ScriptedEffect
import com.utophii.effects.ScriptedLayer
import com.utophii.engine.FXEngine
import org.bukkit.Location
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

class PointRgbLoadingTest {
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

    @AfterEach fun cleanup() = FXEngine.shutdown()

    private fun source(name: String, contents: String): File = File(directory, "effects/$name.yml").apply {
        parentFile.mkdirs()
        writeText(contents.trimIndent())
    }

    private fun examples() {
        source("rgb_surface", """
            id: rgb_surface
            duration: 200
            particle: DUST
            surface:
              variables: [u, v]
              samples: [12, 12]
              angularSpeed: 0
              range:
                - {min: 0, max: 1}
                - {min: 0, max: 1}
              x: 'u'
              y: 'v'
              z: '(u + v) / 2'
              rgb:
                r: 'localX'
                g: 'localY'
                b: 'localZ'
            display:
              type: text
              text: '<bold>●</bold>'
              colorTarget: text
              background: '#00000000'
              particles: true
        """)
        source("gradient_labels", """
            id: gradient_labels
            duration: 200
            gradient: ['#FF0000', '#0000FF']
            curve:
              variables: [t]
              samples: 4
              angularSpeed: 0
              range: [{min: 0, max: 4}]
              x: 't'
              y: 0
              z: 0
              value: 't / 3'
            display:
              type: text
              text: ['<white>A</white>', '<yellow>B</yellow>']
              colorTarget: background
              background: '#80000000'
        """)
        source("rgb_bytes", """
            id: rgb_bytes
            duration: 100
            particle: DUST
            points:
              samples: 3
              output:
                x: 'index'
                y: 0
                z: 0
                rgb:
                  range: byte
                  r: '17 + index'
                  g: 34
                  b: 51
            display:
              type: pixel
              particles: true
        """)
    }

    // the layer options and the frame of a standalone atom
    private fun layer(id: String): Pair<AbstractParticleEffect, EffectOptions> {
        val scripted = FXEngine.effect(id) as ScriptedEffect
        val layers = ScriptedEffect::class.java.getDeclaredField("layers").apply { isAccessible = true }.get(scripted) as List<*>
        val options = (layers.single() as ScriptedLayer).options
        return FXEngine.primitiveEffect(id) as AbstractParticleEffect to options
    }

    private fun colors(effect: AbstractParticleEffect, opts: EffectOptions, time: Double = 0.0): Pair<ParticleBuffer, GradientColors> {
        val buffer = ParticleBuffer(center)
        effect.calculateInto(buffer, center, opts, time)
        val colors = GradientColors()
        colors.resolve(buffer, opts, time)
        return buffer to colors
    }

    @Test
    fun `the specification examples load, validate and color their points`() {
        examples()
        loader.loadAll()
        assertTrue(warnings.isEmpty(), warnings.toString())
        val reports = loader.validate()
        assertTrue(reports.all { it.valid && it.issues.isEmpty() }, reports.toString())

        val (surface, surfaceOptions) = layer("rgb_surface")
        assertEquals(DisplayOptions.ColorTarget.TEXT, surfaceOptions.display!!.colorTarget)
        assertEquals(0, surfaceOptions.display!!.textBackground!!.asARGB())
        val (_, surfaceColors) = colors(surface, surfaceOptions)
        assertEquals(0xFF40BF80.toInt(), surfaceColors.argb()[45])

        val (labels, labelOptions) = layer("gradient_labels")
        assertEquals(DisplayOptions.ColorTarget.BACKGROUND, labelOptions.display!!.colorTarget)
        val (labelBuffer, labelColors) = colors(labels, labelOptions)
        assertEquals(4, labelBuffer.list().size)
        assertEquals(0xFFFF0000.toInt(), labelColors.argb()[0])
        assertEquals(0xFF0000FF.toInt(), labelColors.argb()[3])

        val (bytes, byteOptions) = layer("rgb_bytes")
        val (_, byteColors) = colors(bytes, byteOptions)
        assertEquals(listOf(0xFF112233, 0xFF122233, 0xFF132233).map(Long::toInt), byteColors.argb().take(3))
    }

    @Test
    fun `one atom in two layers keeps its formulas and takes the display and target of each layer`() {
        source("tinted_atom", """
            points:
              samples: 2
              parameters: {shade: 0}
              output:
                x: 'index'
                y: 0
                z: 0
                rgb: {r: 'shade', g: 0, b: 'time / 100'}
        """)
        source("tinted_show", """
            layers:
              - effect: tinted_atom
                parameters: {shade: 1}
                display: {type: text, text: 'A', colorTarget: text}
              - effect: tinted_atom
                particle: DUST
                display: {type: text, text: 'B'}
              - points:
                  samples: 1
                  output: {x: 0, y: 0, z: 0, rgb: {r: 1, g: 1, b: 1}}
                display: {type: pixel}
        """)
        loader.loadAll()
        assertTrue(warnings.isEmpty(), warnings.toString())
        val atom = FXEngine.primitiveEffect("tinted_atom") as AbstractParticleEffect
        val show = FXEngine.effect("tinted_show") as ScriptedEffect
        assertEquals(3, show.layerCount)
        val red = EffectOptions(parameters = mapOf("shade" to 1.0))
        val dark = EffectOptions(parameters = mapOf("shade" to 0.0))
        for (time in listOf(0.0, 100.0)) {
            val blue = if (time == 0.0) 0 else 0xFF
            assertEquals(0xFF0000 or blue, colors(atom, red, time).first.colorAt(1))
            assertEquals(blue, colors(atom, dark, time).first.colorAt(1))
        }
    }

    @Test
    fun `load errors name the file, the layer and the full path`() {
        val cases = listOf(
            """
            curve: {x: 't', rgb: {r: 1, g: 0}}
            """ to listOf("curve.rgb.b is required"),
            """
            surface: {x: 'u', rgb: {r: 1, g: 0, b: 0, range: percent}}
            """ to listOf("surface.rgb.range must be unit or byte", "percent"),
            """
            curve: {x: 't', rgb: {r: 1, g: 'sin((', b: 0}}
            """ to listOf("curve.rgb.g has an invalid formula"),
            """
            curve: {x: 't', rgb: {r: 1, g: '', b: 0}}
            """ to listOf("curve.rgb.g must be a number or a nonempty formula"),
            """
            curve: {x: 't', rgb: {r: 1, g: 0, b: 0, a: 1}}
            """ to listOf("curve.rgb.a is not supported"),
            """
            curve: {x: 't', rgb: '#ff0000'}
            """ to listOf("curve.rgb must be a block"),
            """
            points: {samples: 2, rgb: {r: 1, g: 0, b: 0}, output: {x: index, y: 0, z: 0}}
            """ to listOf("points.rgb is not supported", "points.output.rgb"),
            """
            ode: {initial: {x: 1}, derivatives: {x: '-x'}, output: {x: x, y: 0, z: 0, rgb: {r: 1, g: 0, b: 0}}}
            """ to listOf("ode.output.rgb is not supported"),
            """
            layers:
              - curve: {x: 't'}
              - points:
                  samples: 2
                  output: {x: index, y: 0, z: 0, rgb: {r: 1, g: 'sin((', b: 0}}
            """ to listOf("layers[1].points.output.rgb.g", "invalid formula"),
            """
            curve: {x: 't'}
            display: {type: item, colorTarget: text}
            """ to listOf("display.colorTarget is only supported by display type text", "item"),
            """
            curve: {x: 't'}
            display: {type: text, colorTarget: glyphs}
            """ to listOf("display.colorTarget must be none, text or background", "glyphs"),
            """
            layers:
              - curve: {x: 't'}
                display: {type: text, text: 'A'}
              - curve: {x: 't'}
                display: {type: item, colorTarget: background}
            """ to listOf("layers[1].display.colorTarget is only supported"),
        )
        cases.forEachIndexed { index, (yaml, expected) ->
            warnings.clear()
            val file = source("broken_$index", yaml)
            loader.load(file)
            val message = warnings.joinToString(" | ")
            assertTrue(message.contains("broken_$index.yml"), message)
            expected.forEach { part -> assertTrue(message.contains(part), "case $index: expected '$part' in $message") }
        }
    }

    @Test
    fun `broken files are skipped while other files keep loading`() {
        examples()
        source("broken_rgb", "curve: {x: 't', rgb: {r: 1, g: 0}}")
        source("broken_target", """
            curve: {x: 't'}
            display: {type: item, colorTarget: text}
        """)
        loader.loadAll()
        assertNull(FXEngine.effect("broken_rgb"))
        assertNull(FXEngine.effect("broken_target"))
        assertNull(FXEngine.primitiveEffect("broken_target"))
        for (id in listOf("rgb_surface", "gradient_labels", "rgb_bytes")) assertNotNull(FXEngine.effect(id), id)
        val reports = loader.validate().associateBy { it.id }
        assertTrue(reports.getValue("broken_rgb").issues.isNotEmpty())
        assertTrue(!reports.getValue("broken_target").valid)
        assertTrue(reports.getValue("rgb_bytes").valid)
    }

    @Test
    fun `the schema accepts rgb blocks and color targets and rejects misplaced ones`() {
        fun problems(yaml: String) = EffectSchema.problems(Yaml().load<Any>(yaml.trimIndent()))
        for (yaml in listOf(
            "curve: {x: t, rgb: {r: 1, g: 'localY', b: 0}}",
            "surface: {x: u, rgb: {r: 1, g: 0, b: 0, range: byte}}",
            "points: {output: {x: index, y: 0, z: 0, rgb: {r: index, g: 0, b: 0}}}",
            "layers: [{points: {output: {x: 0, y: 0, z: 0, rgb: {r: 1, g: 1, b: 1, range: unit}}}, display: {type: text, colorTarget: background}}]",
            "curve: {x: t}\ndisplay: {type: TEXT, colorTarget: text}",
        )) {
            assertEquals(emptyList<String>(), problems(yaml), yaml)
        }
        for (yaml in listOf(
            "curve: {x: t, rgb: {r: 1, g: 0}}",
            "curve: {x: t, rgb: {r: 1, g: 0, b: 0, range: percent}}",
            "curve: {x: t, rgb: {r: 1, g: 0, b: 0, alpha: 1}}",
            "points: {rgb: {r: 1, g: 0, b: 0}, output: {x: index, y: 0, z: 0}}",
            "field: {f: x, output: {x: u, y: 0, z: v, rgb: {r: 1, g: 0, b: 0}}}",
            "curve: {x: t}\ndisplay: {type: item, colorTarget: text}",
            "curve: {x: t}\ndisplay: {colorTarget: text}",
            "curve: {x: t}\ndisplay: {type: text, colorTarget: glyphs}",
        )) {
            assertTrue(problems(yaml).isNotEmpty(), yaml)
        }
    }

    @Test
    fun `the DSL builds the same colors as YAML`() {
        val effect = ParametricConfig().apply {
            variables("u", "v")
            samples(12, 12)
            ranges(ParamRange(0.0, 1.0), ParamRange(0.0, 1.0))
            x("u"); y("v"); z("(u + v) / 2")
            angularSpeed(0.0)
            rgb("localX", "localY", "localZ")
        }.buildEffect("dsl_surface")
        val (_, colors) = colors(effect, EffectOptions())
        assertEquals(0xFF40BF80.toInt(), colors.argb()[45])
        val bytes = ParametricConfig().apply {
            samples(4)
            range(0.0, 4.0)
            x("t")
            rgb("17 + t", "34", "51", PointRgb.Range.BYTE)
        }.buildEffect()
        assertEquals(0x132233, colors(bytes, EffectOptions()).first.colorAt(2))
    }
}