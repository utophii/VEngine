package com.utophii.config

import com.utophii.api.EffectOptions
import com.utophii.api.SurfacePlacement
import com.utophii.engine.FXEngine
import org.bukkit.Location
import org.bukkit.util.Vector
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.yaml.snakeyaml.Yaml
import java.io.File
import java.util.logging.Handler
import java.util.logging.LogRecord
import java.util.logging.Logger
import kotlin.math.abs
import kotlin.test.assertNotNull

class SurfacePlacementLoadingTest {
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
    private val center = Location(null, 10.25, 64.5, -2.75)

    @AfterEach fun cleanup() = FXEngine.shutdown()

    private fun source(name: String, contents: String): File = File(directory, "effects/$name.yml").apply {
        parentFile.mkdirs()
        writeText(contents.trimIndent())
    }

    @Test
    fun `the image rune recipe loads a real PNG and validates with surface placement`() {
        val recipe = File("src/test/resources/recipes/surface_rune.yml").readText()
        source("surface_rune", recipe)
        val image = File(directory, "shapes/sun.png")
        image.parentFile.mkdirs()
        File("src/test/resources/shapes/sun.png").copyTo(image)
        loader.loadAll()
        assertTrue(warnings.isEmpty(), warnings.toString())
        val reports = loader.validate()
        assertTrue(reports.all { it.valid && it.issues.isEmpty() }, reports.toString())
        val rune = assertNotNull(FXEngine.effect("surface_rune"))
        val points = rune.calculate(center, EffectOptions(), 0.0)
        assertTrue(points.size in 1..256)
        assertTrue(points.all { abs(it.y - center.y - 0.01) < 1e-9 })
        val runtime = EffectOptions(surfacePlacement = SurfacePlacement(Vector(0, 0, -4), 0.03))
        val wall = rune.calculate(center, runtime, 0.0)
        assertEquals(points.size, wall.size)
        assertTrue(wall.all { abs(it.z - center.z + 0.03) < 1e-9 })
    }

    @Test
    fun `file placement is inherited by layers and explicit layer and runtime placements take precedence`() {
        source("layers", """
            duration: 20
            surfacePlacement:
              normal: {x: 0, y: 10, z: 0}
            layers:
              - points: {samples: 1, output: {x: 0, y: 0, z: 0}}
              - points: {samples: 1, output: {x: 0, y: 0, z: 0}}
                surfacePlacement:
                  normal: {x: -1, y: 0, z: 0}
                  offset: 0.04
        """)
        loader.loadAll()
        assertTrue(warnings.isEmpty(), warnings.toString())
        val effect = assertNotNull(FXEngine.effect("layers"))
        val points = effect.calculate(center, EffectOptions(), 0.0)
        assertEquals(listOf(center.clone().add(0.0, 0.01, 0.0), center.clone().add(-0.04, 0.0, 0.0)), points)
        val runtime = EffectOptions(surfacePlacement = SurfacePlacement(Vector(0, 0, 1), 0.02))
        assertEquals(List(2) { center.clone().add(0.0, 0.0, 0.02) }, effect.calculate(center, runtime, 0.0))
        assertTrue(loader.validate().all { it.valid })
    }

    @Test
    fun `malformed placement is rejected with a file and field path`() {
        val invalid = listOf(
            "null", "true", "{}", "{normal: [0, 1, 0]}", "{normal: {x: 0, y: 1}}",
            "{normal: {x: 0, y: 0, z: 0}}", "{normal: {x: .nan, y: 1, z: 0}}",
            "{normal: {x: 0, y: .inf, z: 0}}", "{normal: {x: 0, y: 1, z: 0}, offset: -0.01}",
            "{normal: {x: 0, y: 1, z: 0}, offset: .nan}", "{normal: {x: 0, y: 1, z: 0}, offset: .inf}",
            "{normal: {x: 0, y: 1, z: 0}, offset: null}", "{normal: {x: 0, y: 1, z: 0}, offset: abc}",
            "{normal: {x: 0, y: 1, z: 0}, typo: 1}", "{normal: {x: 0, y: 1, z: 0, typo: 1}}",
        )
        invalid.forEachIndexed { index, placement ->
            warnings.clear()
            val file = source("bad_$index", """
                layers:
                  - points: {samples: 1, output: {x: 0, y: 0, z: 0}}
                    surfacePlacement: $placement
            """)
            assertNull(loader.load(file))
            assertTrue(warnings.any { "bad_$index.yml" in it && "layers[0].surfacePlacement" in it }, warnings.toString())
        }
        val invalidRoot = source("bad_root", """
            surfacePlacement: {normal: {x: 0, y: 0, z: 0}}
            layers:
              - points: {samples: 1, output: {x: 0, y: 0, z: 0}}
        """)
        assertNull(loader.load(invalidRoot))
        assertTrue(loader.validate().none { it.valid })
    }

    @Test
    fun `schema accepts placement on atoms and layers and rejects malformed blocks`() {
        fun problems(yaml: String) = EffectSchema.problems(Yaml().load<Any>(yaml))
        val geometry = "points: {samples: 1, output: {x: 0, y: 0, z: 0}}"
        val placement = "surfacePlacement: {normal: {x: 0, y: 1, z: 0}, offset: 0.01}"
        assertTrue(problems("$geometry\n$placement").isEmpty())
        assertTrue(problems("layers: [{$geometry, $placement}]").isEmpty())
        for (invalid in listOf("false", "{}", "{normal: {x: 0, y: 1}}", "{normal: [0, 1, 0]}",
            "{normal: {x: 0, y: 1, z: 0}, offset: -1}", "{normal: {x: 0, y: 1, z: 0}, typo: 1}")) {
            assertTrue(problems("$geometry\nsurfacePlacement: $invalid").isNotEmpty(), invalid)
        }
    }
}
