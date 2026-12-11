---
title: For developers
section: Developers
lede: "Play effects from your plugin through the DSL, or register new ones through the SPI."
---

VEngine can be driven from other plugins in two ways: play registered effects through the DSL,
or register entirely new effects through the SPI.

## Artifacts

| Artifact | Compile against it when | Install on the server? |
|---|---|---|
| `VEngine-<version>.jar` | - (it is the plugin itself) | yes |
| `vengine-api-<version>.jar` | implementing `EffectProvider` / passing VEngine types | no |
| `vengine-core-<version>.jar` | calling the DSL or `FXEngine` | no |

Use `compileOnly` in Gradle. After the first Maven Central release, connect the API with:

```kotlin
repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
}

dependencies {
    compileOnly("io.github.utophii:vengine-api:0.1.3")
    compileOnly("io.papermc.paper:paper-api:1.21.6-R0.1-SNAPSHOT")
}
```

Paper API is supplied by the server and must be declared separately for compilation.
Use Maven scope `provided` for both dependencies in a Maven project.
The VEngine plugin supplies the API at runtime, so do not shade it into your plugin.
Declare `depend: [VEngine]` in your Bukkit `plugin.yml` when your plugin requires VEngine.

Before the first Central release, or when working on local changes, run
`./gradlew :vengine-api:publishToMavenLocal` in this repository and add `mavenLocal()` to
your consuming project's repositories. This publishes only `vengine-api`.
The `vengine-core` module is still consumed as a jar with
`compileOnly(files("libs/vengine-core-<version>.jar"))`, alongside the API dependency.
Calling the DSL or `FXEngine.registerProvider` requires this core jar as well.

Maintainers can follow [Publishing the API](publishing.md) to release it to Maven Central.

## Playing effects (DSL)

```kotlin
import com.utophii.api.playEffect

player.location.playEffect("basic") {
    radius(0.8)
    duration(200L)                                   // ticks
    orientation(pitch = Math.PI / 2)                 // lay it flat
    modifiers { vortex(strength = 0.4) }
    moveTo(targetLocation, ticks = 100L)             // glide to exact coordinates
}?.also { handle ->
    // handle.cancel() stops it early
}
```

Also available: `location.playParametric { ... }` for one-off formula effects defined in code,
and `display(DisplayOptions(...))` inside any config block to render item/block/text display
entities instead of particles.
The full option-by-option reference lives in
[Developer guide](developer-guide.md).

### Surface impacts

Trace blocks on the server thread and play a [surface rune](imported-shapes.md#runes-on-surfaces)
directly from the result:

```kotlin
import com.utophii.api.EffectHandle
import com.utophii.api.playEffect
import org.bukkit.FluidCollisionMode
import org.bukkit.entity.Player

fun placeRune(player: Player): EffectHandle? {
    val eye = player.eyeLocation
    val hit = player.world.rayTraceBlocks(eye, eye.direction, 24.0, FluidCollisionMode.NEVER, true)
        ?: return null
    return hit.playEffect("rune", offset = 0.01) {
        duration(100L)
    }
}
```

The helper uses the exact hit position and outward block-face normal. It returns `null` without
spawning when the hit lacks a block or usable face, or the effect name is unknown. The hit stays
fixed in the world, so this helper clears an explicit `follow` option. Bukkit only guarantees a
position in every [RayTraceResult](https://jd.papermc.io/paper/1.21.6/org/bukkit/util/RayTraceResult.html),
so entity hits need a normal supplied by the caller.

For an existing impact `Location`, use `impact.playEffect("rune") { surfacePlacement(normal, 0.01) }`.
The builder equivalent is `.surfacePlacement(SurfacePlacement(normal, 0.01))`, with
`import com.utophii.api.SurfacePlacement`. `FXEngine.play("rune", hit, options, offset = 0.01)`
is available without the DSL. A runtime placement replaces the YAML placement, including its offset.
Child effects from `emitters` keep their own placement settings.

## Registering effects from your plugin (SPI)

```kotlin
import com.utophii.api.EffectProvider
import com.utophii.engine.FXEngine

override fun onEnable() {
    FXEngine.registerProvider(EffectProvider {
        listOf(MyEffect())   // any ParticleEffect
    })
}
```

Provider effects become first-class citizens: they show up in `/ve list`, work with the DSL,
and can be used as layer bases in scripted YAML effects.

## Notes

- Works on Paper and Spigot, 1.21.6 - 26.x. VEngine uses only the stable Bukkit API surface -
  no NMS, so your integration does not care about server versions either.
- Frame math runs async, `spawnParticle` is the only synchronous step. Your `ParticleEffect.play`
  implementation is called from scheduler threads - keep it allocation-light and avoid touching
  the world.
