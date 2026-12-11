package com.utophii.engine

import com.utophii.api.EffectOptions
import com.utophii.api.EffectHandle
import com.utophii.api.EffectProvider
import com.utophii.api.FollowOptions
import com.utophii.api.ParticleEffect
import com.utophii.api.SurfacePlacement
import org.bukkit.Location
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.util.RayTraceResult
import java.util.concurrent.atomic.AtomicInteger

// Central VEngine effect registry and scheduling facade
object FXEngine {
    private val primitiveEffects = linkedMapOf<String, ParticleEffect>()
    private val configuredEffects = linkedMapOf<String, ParticleEffect>()
    private val scriptedEffects = linkedMapOf<String, ParticleEffect>()
    private val providers = mutableListOf<EffectProvider>()
    private var scheduler: EffectScheduler? = null
    private val scriptedIdCounter = AtomicInteger(1)

    // upper bound on effects spawned by emitters that may play at once, across all parents
    @Volatile
    var maxEmittedEffects: Int = DEFAULT_MAX_EMITTED_EFFECTS
        set(value) { field = value.coerceAtLeast(0) }

    const val DEFAULT_MAX_EMITTED_EFFECTS = 256

    // initializes scheduling
    fun initialize(plugin: JavaPlugin) {
        scheduler = EffectScheduler(plugin)
    }

    fun nextScriptedId(): Int = scriptedIdCounter.getAndIncrement()

    // registers or replaces a primitive effect used as an engine building block
    fun registerPrimitive(effect: ParticleEffect) {
        primitiveEffects[effect.name.lowercase()] = effect
    }

    // tracks YAML ownership separately
    internal fun registerConfigured(effect: ParticleEffect) {
        configuredEffects[effect.name.lowercase()] = effect
    }

    // registers a custom effect from an external plugin; equivalent to registerPrimitive but named for the SPI
    fun registerEffect(effect: ParticleEffect) = registerPrimitive(effect)

    // registers an EffectProvider: every effect it contributes is made available to the registry and the DSL
    fun registerProvider(provider: EffectProvider) {
        providers.add(provider)
        provider.provide().forEach(::registerPrimitive)
    }

    // registers or replaces a scripted effect loaded from configuration
    fun registerScripted(effect: ParticleEffect) {
        scriptedEffects[effect.name.lowercase()] = effect
    }

    // removes one scripted effect
    fun unregisterScripted(name: String) {
        scriptedEffects.remove(name.lowercase())
    }

    // clears all dynamically loaded scripted effects
    fun clearScripted() {
        scriptedEffects.clear()
    }

    // removes the primitives that were refreshed from YAML, keeping external provider effects intact
    fun clearParametricPrimitives() {
        configuredEffects.clear()
    }

    // returns a primitive effect by registry name
    fun primitiveEffect(name: String): ParticleEffect? = configuredEffects[name.lowercase()] ?: primitiveEffects[name.lowercase()]

    // validation resolves disk files independently of the currently loaded YAML registry
    internal fun externalPrimitives(): Map<String, ParticleEffect> = primitiveEffects.toMap()

    // returns any effect by registry name; scripted effects override primitive names
    fun effect(name: String): ParticleEffect? {
        val key = name.lowercase()
        return scriptedEffects[key] ?: primitiveEffect(key)
    }

    // returns a sorted snapshot of all registered effect names
    fun effectNames(): List<String> = (primitiveEffects.keys + configuredEffects.keys + scriptedEffects.keys).distinct().sorted()

    // plays a registered effect and returns its EffectHandle
    fun play(name: String, center: Location, options: EffectOptions = EffectOptions()): EffectHandle? {
        return effect(name)?.play(center, options)
    }

    // a block ray trace supplies both the exact impact location and its outward normal.
    // Missing blocks or faces return null without scheduling an effect
    fun play(name: String, hit: RayTraceResult, options: EffectOptions = EffectOptions(),
             offset: Double = options.surfacePlacement?.offset ?: SurfacePlacement.DEFAULT_OFFSET): EffectHandle? {
        val block = hit.hitBlock ?: return null
        val placement = SurfacePlacement.fromHit(hit, offset) ?: return null
        val center = hit.hitPosition.toLocation(block.world)
        return play(name, center, options.toBuilder().surfacePlacement(placement).follow(null).build())
    }

    // plays a registered effect bound to an entity: the effect moves with it every frame
    fun play(name: String, follow: FollowOptions, options: EffectOptions = EffectOptions()): EffectHandle? {
        return effect(name)?.play(follow.entity.location, options.toBuilder().follow(follow).build())
    }

    // stops an active running effect by ID
    fun stop(id: String): Boolean = scheduler?.stop(id) ?: false

    // stops all running effects
    fun stopAll(): Int = scheduler?.stopAll() ?: 0

    // returns all active running effect handles
    fun activeHandles(): List<EffectHandle> = scheduler?.activeHandles() ?: emptyList()

    // spawned effects that placeholders should count: one entry per play(), not per internal layer
    fun runningEffects(): List<EffectScheduler.RunningEffect> = scheduler?.runningEffects() ?: emptyList()

    // configured particle view distance, or the default when the engine is not initialized
    fun viewDistance(): Double = scheduler?.viewDistance ?: EffectScheduler.DEFAULT_VIEW_DISTANCE_BLOCKS

    // keep fraction the lag-driven auto-quality currently applies, 1.0 = full quality
    fun particleQuality(): Double = scheduler?.budget?.quality?.keep ?: 1.0

    // particles sent to players during the last tick
    fun particlesLastTick(): Int = scheduler?.budget?.sentLastTick ?: 0

    // returns the active scheduler or fails if the plugin was not initialized
    fun scheduler(): EffectScheduler = requireNotNull(scheduler) { "FXEngine is not initialized" }

    // cancels all active effect tasks and clears runtime state
    fun shutdown() {
        scheduler?.cancelAll()
        scheduler = null
        clearScripted()
        primitiveEffects.clear()
        configuredEffects.clear()
        providers.clear()
    }
}