---
title: Procedural generators
section: Server owners
lede: "Pixel canvases, points, differential equations, iterated maps and nodal fields defined in configuration."
---

The engine supplies algorithms. Your YAML supplies the equations and parameters. A file can
contain one `canvas`, `points`, `ode`, `iteration` or `field` block, or put those blocks directly inside
its `layers`. Named atoms from other files still work through `effect: <name>`.

Start with the three installed examples: `basic.yml` for formulas and particle lifetime,
`animated.yml` for layers and motion, and `display.yml` for item, block and text displays.
The [recipe archive](built-in-primitives.md) contains optional configurations reproducing
the former built-in effects.

## Procedural canvas

A `canvas` draws an 8×8 grid of pixels. Save this example as
`plugins/VEngine/effects/noise_canvas.yml` and run `/ve reload`. Face north (−Z) and use
`/ve play noise_canvas ~ ~1 ~-3` to place it three blocks in front of you.

```yaml
id: noise_canvas
duration: 200
scale: 2
gradient: ["#141035", "#6435D4", "#12CBCA", "#FFF4B0"]
canvas:
  value: '0.5 + 0.5 * noise(3 * u, 3 * v, time * 0.04)'
  alpha: 'clamp(2 * value - 0.5, 0, 1)'
display:
  brightness: 15
```

Each cell samples [noise](parametric-effects.md#noise-limits-blending-and-conditions) once per tick.
The first two inputs locate the cell, and the third advances the pattern. The formula maps noise
from `−1…1` to `0…1` for the [gradient](writing-effects.md#gradients). The same `value` controls
opacity. Values up to 0.25 are transparent, 0.5 gives half opacity and 0.75 or higher is opaque.

To set the red, green and blue channels directly, use `rgb`. This layer fades in over 20 ticks
while its blue channel pulses.

```yaml
duration: 120
layers:
  - canvas:
      rgb:
        r: u
        g: v
        b: '0.5 + 0.5 * sin(time * 0.1)'
      alpha: 'time / 20'
```

The top left cell has `(u, v) = (0, 0)`. Moving right adds `1/7` to `u`, moving down adds
`1/7` to `v`, and the bottom right cell has `(1, 1)`. The engine evaluates cells one row at a
time, starting at the top. Formulas can use `time` in layer ticks, layer parameters and
[local functions](parametric-effects.md#local-functions).

| Canvas field | Default | Meaning |
|---|---|---|
| `value` | Cell index divided by 63 | Position on the layer gradient, clamped to 0…1. Both `alpha` and `rgb` can read this result as `value`. |
| `rgb` | Layer color sources | [Per-point RGB](parametric-effects.md#per-point-rgb) with `r`, `g`, `b` and optional `range`. It takes priority over `gradient`. `colorOverLife` takes priority over both. |
| `alpha` | `1` | Multiplies the resolved pixel opacity. Values clamp to 0…1 even with `rgb.range: byte`. |
| `parameters` | Empty | Numeric defaults that a layer or API call can override. |

The grid occupies one block in the local XY plane, centered on the effect origin. The default
[display](display-entities.md) uses `type: pixel`, `billboard: fixed` and `size: 0.125`, including
when a layer references a canvas by name. Use `scale` to resize the whole grid. A smaller
`display.size` leaves gaps between cells. Layer rotations and
[`surfacePlacement`](imported-shapes.md#runes-on-surfaces) turn the pixels together.

All 64 display models keep their positions in the grid, even when fully transparent.
With `display.particles: true`, fully transparent cells skip their particles. Intermediate
opacity applies to the pixels only. If a formula divides by zero or returns a nonfinite number,
that cell uses drawing order for a failed `value`, becomes transparent for a failed `alpha`,
or falls back to the [next color source](writing-effects.md#which-color-a-point-gets) for a failed
`rgb` channel. The next frame evaluates the cell again.

## Shared settings

The following settings apply to `points`, `ode`, `iteration` and `field`.

| Setting | Meaning |
|---|---|
| `parameters` | Numeric defaults inside the generator block, overridden by layer or API parameters |
| `samples` | Formula for the sample count, truncated to an integer and limited to 1 through 4096 |
| `output.x`, `output.y`, `output.z` | Local coordinates, before the normal scale, rotation and modifiers |
| `output.value` | Optional scalar for the particle gradient |
| `output.age` | Optional normalized particle age, clamped to 0 through 1 |
| `output.spin` | Optional local Y rotation before the normal layer orientation, in radians |
| `output.yaw` | Optional additional rotation around the vertical axis, in radians |
| `output.rgb` | `points` only. Own color of every point, see [colors at points](#colors-at-points) |

`time` is the current effect or layer tick, `duration` is its runtime duration, `index` is the
zero-based sample number and `count` is the resolved sample count. `index` and `count` are
available while generating points, not while calculating the sample count. Nonfinite output
coordinates are skipped. Nonfinite ODE or iteration states stop that trajectory or discard
that point. Formula compilation happens when the file loads.

Keep `functions:` at the file root. All inline layers share those function definitions. Existing
formula syntax, lazy `if`, comparisons, noise and parameter animation remain available.
Unchanged local geometry is cached across frames and plays. Changing parameters or formulas
that depend on `time` invalidates it. A uniform `output.spin` or `output.yaw` can animate cached
geometry without recalculating its points. Field projection has its own cache, while settling
and jitter continue to update. These caches each retain only the most recent result.
Continuously changing nonlinear formulas still cost more CPU than specialized handwritten code.

The coordinate outputs are evaluated independently, so `output.y` cannot refer to `output.x`.

## Points

`points` evaluates output formulas once for each index. Unlike a sampled surface, it does not
impose a rectangular parameter grid. `samples` defaults to 128 and `output` is required.

```yaml
points:
  samples: amount
  parameters: {amount: 96, radius: 2}
  output:
    x: 'radius * cos(index / count * tau)'
    y: '0'
    z: 'radius * sin(index / count * tau)'
    value: 'index / count'
```

The Fibonacci sphere recipe also uses the index, with height `1 - 2*index/(count-1)` and
angle `PI*(3-sqrt(5))*index`. No sphere-specific class is needed.

### Orienting display models at points

`output` also accepts `normalX`/`normalY`/`normalZ` or `rotX`/`rotY`/`rotZ`. With
`billboard: fixed` they turn each display model on its own, following the rules of
[parametric orientation](parametric-effects.md#orienting-display-models). The formulas see `index`,
`count`, `duration`, `time`, parameters and local functions.

```yaml
id: rotating_marks
duration: 200
points:
  samples: 5
  output:
    x: 'index - 2'
    y: 0
    z: 0
    rotZ: 'index * pi / 4 + time * 0.05'
display:
  type: text
  text: 'F'
  billboard: fixed
```

The five letters start at 0°, 45°, 90°, 135° and 180° and turn one radian every 20 ticks without
moving. The `yaw` and `spin` outputs turn the oriented models together with the coordinates they
move. A point skipped for a non-finite coordinate takes its orientation with it. Automatic
`alignToNormal` needs a surface and is not available here. The other generators do not accept
orientation outputs.

### Colors at points

`output.rgb` works like the [`rgb` block of curves and surfaces](parametric-effects.md#per-point-rgb).
`localX`, `localY` and `localZ` are the point's `output.x`, `output.y` and `output.z` before
`output.spin`, `output.yaw` and the layer transform. The channels also see `index`, `count`,
`duration`, `time`, parameters and local functions.

```yaml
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
```

The points are `#112233`, `#122233` and `#132233`, both as dust and as pixels. Cached geometry
stays cached when only the colors change: with `time` only in `rgb`, every frame gets new colors
without recalculating the points. A point skipped for a non-finite coordinate takes its color
with it, the others keep theirs. `rgb` directly under `points`, or in `ode`, `iteration` and
`field` outputs, is a load error.

## Differential equations

`ode` integrates named state variables. `initial` and `derivatives` must have identical keys,
with 1 through 16 variables. Every derivative sees the same state at an integration stage.
Use ordinary identifier names, excluding the shared context variables.

```yaml
ode:
  method: rk4
  step: 0.05
  samples: 128
  includeInitial: true
  initial: {x: 1, v: 0}
  derivatives: {x: v, v: '-x'}
  output: {x: x, y: v, z: '0'}
```

| Setting | Default | Meaning |
|---|---|---|
| `method` | `rk4` | `euler` or fourth-order `rk4` |
| `step` | `0.01` | Positive integration step, independent of Minecraft ticks |
| `samples` | `256` | Total trajectory samples |
| `includeInitial` | `false` | Include the initial state as the first sample, otherwise emit after the first step |
| `reveal` | `1` | Visible fraction of the trajectory, clamped to 0 through 1 and rounded up to samples |
| `output` | `{x: x, y: y, z: z}` | Converts state variables into visible coordinates |

`integrationTime` starts at zero and advances by `step`. It is distinct from the effect tick
`time`, including during intermediate RK4 evaluations. Initial formulas can read parameters,
`time` and `duration`. Use `reveal: '(time + 1) / duration'` to draw the path progressively.

For physics, use six state variables `x`, `y`, `z`, `vx`, `vy`, `vz`, with position derivatives
equal to velocity and velocity derivatives equal to acceleration. Gravity, drag and curl noise
can be combined in those formulas. Former attractor recipes select `euler` to preserve their
original numerical behavior.

### Block collisions

Add `collision` inside `ode` to make the physical trajectory react to Minecraft blocks.
It works in standalone atoms and inline layers, with either `rk4` or `euler` integration.

```yaml
ode:
  method: rk4
  step: 0.05
  samples: 160
  includeInitial: true
  reveal: '(time + 1) / duration'
  initial: {x: 0, y: 1, z: 0, vx: 2, vy: 3, vz: 0}
  derivatives: {x: vx, y: vy, z: vz, vx: 0, vy: -9.81, vz: 0}
  collision:
    response: bounce
    restitution: 0.7
    substeps: 4
    maxBounces: 8
```

| Setting | Default | Meaning |
|---|---|---|
| `response` | `none` | `none`, `terminate`, `stop` or `bounce` |
| `restitution` | `1` | Fraction of the normal speed retained after a bounce, from 0 through 1. Tangential velocity is preserved |
| `substeps` | `1` | Collision segments per integration step, integer from 1 through 64 |
| `maxBounces` | `8` | Maximum contacts handled during one full integration step, integer from 1 through 64. Reaching the limit stops the trajectory at the last contact |

`terminate` ends the path at the first hit and includes the contact point. `stop` keeps the
remaining samples at that point with zero velocity. `bounce` reflects velocity at the contact
and integrates the remaining time in the step, including further collisions. These responses
affect the generated path, the effect still runs for its configured duration.

Each movement segment uses Paper's [block ray trace](https://jd.papermc.io/paper/1.21.6/org/bukkit/World.html#rayTraceBlocks(org.bukkit.Location,org.bukkit.util.Vector,double,org.bukkit.FluidCollisionMode,boolean))
with precise block collision shapes. Fluids and passable blocks are ignored. Particles are
treated as points, display size does not enlarge the collision shape. The first segment is
checked even when `includeInitial` is false. Curved motion is approximated by straight
segments, increase `substeps` or reduce `step` for strongly curved paths.

Collisions require state variables `x`, `y`, `z`, `vx`, `vy`, `vz`, position derivatives
`{x: vx, y: vy, z: vz}` and output coordinates `{x: x, y: y, z: z}`. Additional state variables
and `output.value` / `output.age` are supported. Output `yaw` and `spin` may depend on parameters,
`time` and `duration`, but cannot vary with the sample or integrated state.

Scale, rotation, tilt, motion and rotation modifiers, and the current follow pose are applied
before tracing. Color modifiers are also supported. Other position modifiers, including
turbulence and vortex, are rejected when collisions are enabled. Express those forces through
the velocity derivatives instead, as in the RK4 recipe.

World-dependent trajectories are recalculated on the server thread immediately before rendering
and are not cached across frames or plays. Changes to blocks are picked up on the next frame.
Keep `samples` and `substeps` moderate. This is a recomputed trajectory rather than a persistent
particle simulation. Direct API calls to `calculate` or `calculateInto` with a world must run on
the server thread when collisions are enabled. Worldless calculations remain available for previews.
Omitting `collision`, or using `response: none`, preserves the usual cached asynchronous calculation.

## Iterated maps

`iteration` starts a separate state for each point and repeatedly applies a branch map.
`initial` and every branch must declare the same 1 through 16 state variables. Branch updates
are simultaneous. Initial formulas can depend on `index` and `copy`.

| Setting | Default | Meaning |
|---|---|---|
| `branches` | required | 1 through 64 maps from variable names to next-state formulas |
| `iterations` | `24` | Formula, limited to 1 through 128, or 64 for bit selection |
| `samples` | `512` | Number of points |
| `selection` | `hash` | `hash`, `bits` or `stratified` |
| `reverse` | `false` | Apply the chosen branch address from last digit to first |
| `copies` | `1` | Number of copies, limited to the point count |
| `output` | `{x: x, y: y, z: z}` | Converts the final state into coordinates |

`hash` chooses repeatable branches from each point's index. `bits` requires exactly two branches
and uses successive bits of the same 64-bit hash, suitable for inverse complex iteration.
`stratified` spreads the first address digits evenly across cells and hashes finer digits,
suitable for self-similar shapes. `reverse: true` composes those transforms from fine to coarse.

Branch formulas also see `branch` and `iteration`, both zero-based. `copy` is `index % copies`.
`address` is a normalized branch address for gradient coloring. With reverse composition it
reads the address coarse to fine. Otherwise it reads the last 16 choices, newest first.
The point index determines branch choices, so repeated calculations do not flicker.

Affine maps produce triangles, tetrahedra and carpets. Nonlinear maps can implement the real
and imaginary parts of inverse complex functions. Output formulas can place copies on different
planes or faces without introducing shape-specific engine code.

## Nodal fields

`field` starts points in a square or disk, projects them onto `f(u, v) = 0`, then animates their
movement from the starting positions to the projected positions. Coordinates `u` and `v` span
the unit domain. The default output places them in the horizontal XZ plane.

| Setting | Default | Meaning |
|---|---|---|
| `f` | required | Scalar field formula over `u`, `v`, parameters and `time` |
| `domain` | `square` | `square` spans -1 through 1 on both axes, `disk` has radius 1 |
| `samples` | `256` | Number of grains |
| `peak` | `1` | Positive normalization magnitude for the field strength |
| `settle` | `60` | Ticks to reach the projected positions, at least 1 |
| `period` | `0` | Positive values restart the settling at that interval |
| `jitter` | `0` | Deterministic shaking proportional to local field strength |
| `output` | `{x: u, y: '0', z: v, value: strength}` | Coordinates and gradient |

`strength` is `abs(f)` at the starting position divided by `peak`. Projection keeps the settled
target in the selected domain. Jitter may move particles slightly beyond the domain boundary.
This preserves the former plate behavior while allowing arbitrary nodal fields.

## Additional math functions

| Function | Meaning |
|---|---|
| `atan2(y, x)` | Signed polar angle |
| `besselJ(n, x)` | First-kind Bessel function, integer order truncated and limited to -12 through 12 |
| `besselMode(n, m, r)` | Cached normalized radial Bessel profile, matching the former circular plate modes |
| `curlX(x,y,z,t,frequency,octaves,epsilon)` | X component of the existing curl-noise field |
| `curlY(...)`, `curlZ(...)` | Other components with the same seven arguments |

`besselMode` rounds and limits order to 0 through 12 and band to 0 through 8, with band at least
1 for order zero. Radius is clamped to 0 through 1. Profiles have 1024 samples and use linear
interpolation. Curl octave counts are truncated and limited to 0 through 16, frequency and
epsilon use the engine's positive minimum values. Consecutive curl component calls reuse the
same vector when their arguments match.

A parameter named `mix` can appear as a variable. `mix(...)` remains a function call.
