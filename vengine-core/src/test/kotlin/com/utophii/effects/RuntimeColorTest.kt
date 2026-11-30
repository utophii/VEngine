package com.utophii.effects

import com.utophii.api.EffectOptions
import org.bukkit.Color
import org.bukkit.Particle
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class RuntimeColorTest {
    private val layerOptions = EffectOptions.builder()
        .particle(Particle.DUST_COLOR_TRANSITION)
        .color(Color.fromRGB(0x1A14BF))
        .toColor(Color.fromRGB(0x9CEBFF))
        .build()
    private val layer = ScriptedLayer(effect = "sphere", startTick = 0, durationTicks = null, options = layerOptions)

    private fun payload(runtime: EffectOptions): Particle.DustTransition =
        AbstractParticleEffect.resolveParticleData(layer.resolveOptions(runtime, 0.0)) as Particle.DustTransition

    @Test
    fun `play colors replace both layer colors`() {
        val runtime = EffectOptions.builder().color(Color.BLACK).toColor(Color.WHITE).build()
        val dust = payload(runtime)
        assertEquals(Color.BLACK, dust.color)
        assertEquals(Color.WHITE, dust.toColor)
    }

    @Test
    fun `a play color alone keeps the layer end color`() {
        val dust = payload(EffectOptions.builder().color(Color.BLACK).build())
        assertEquals(Color.BLACK, dust.color)
        assertEquals(Color.fromRGB(0x9CEBFF), dust.toColor)
    }

    @Test
    fun `without play colors the layer colors are used`() {
        val dust = payload(EffectOptions())
        assertEquals(Color.fromRGB(0x1A14BF), dust.color)
        assertEquals(Color.fromRGB(0x9CEBFF), dust.toColor)
    }
}
