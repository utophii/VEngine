---
title: Writing your own effects
section: Server owners
lede: "Formula atoms, layered shows, modifiers and keyframe animation, all in YAML."
---

Store each effect as a `.yml` file under `plugins/VEngine/effects/`. For a shareable pack,
give it its own folder. The folder name becomes its namespace. Run `/ve reload` after installing or editing a pack.
Check broken files with `/ve validate` or read the warning in the server console.

| File under `effects/` | Command |
|---|---|
| `3d_heart.yml` | `/ve play 3d_heart` |
| `test/3d_heart.yml` | `/ve play test:3d_heart` |
| `winter/3d_heart.yml` | `/ve play winter:3d_heart` |
| `test/ui/3d_heart.yml` | `/ve play test:ui/3d_heart` |

An optional `id:` replaces the filename in the effect name. For example, `id: pulse` in
`test/ui/3d_heart.yml` gives `test:ui/pulse`. Inside a pack, references in layers, emitters
and `then:` start at the pack folder. In the `test` pack, `effect: ui/pulse` selects
`test:ui/pulse`. To use another pack, write its full ID, such as `effect: winter:3d_heart`.
Use `effect: ':basic'` to reference the global effect `basic` from a pack.

There are two kinds of effect files:

1. **Atom** - geometry described by a formula, procedural generator, L-system or imported shape
2. **Scripted effect** - a show composed of `layers:`, each layer playing an atom with its own
   timing, particle and modifiers

## Formula atoms

A curve samples one variable (`t`), a surface samples two (`theta`, `phi`). Each sample becomes
one particle per frame.

```yaml
id: my_ring
curve:
  variables: [t]
  samples: 96                       # particles per frame
  range: [{min: 0, max: 6.2831853}] # 0 to tau (full circle)
  x: "R * cos(t)"
  y: "0"
  z: "R * sin(t)"
  parameters:                       # your own constants, usable in x/y/z and overridable at play time
    R: 2.0
  angularSpeed: 0.05                # how fast the shape internally animates, per tick
particle: FLAME                     # Bukkit particle name
duration: 120                       # ticks (20 = 1 second); default 60
```

Quick reference:

| Key | Default | Notes |
|---|---|---|
| `variables` | `[t]` (curve) / `[theta, phi]` (surface) | sampling variable names |
| `samples` | `64` (curve) / `40,20` (surface) | per-frame particle count, scalar or list |
| `range` | `0..tau` | list of `{min, max}` per variable |
| `x`, `y`, `z` | `0` | formulas, may use `t`/`theta`/`phi`, your `parameters`, math functions, and the magic `time` variable (current tick of the effect) |
| `parameters` | - | named constants, also overridable via `/ve play` or the DSL |
| `particle`, `duration` | `FLAME`, `60` | file-level defaults |

Multiplication is always explicit: write `R * cos(t)`, not `R cos(t)`. Full function list and
surface examples: [Parametric Effects](parametric-effects.md).

Formulas also support `noise`, `clamp`, `mix`, lazy `if`, comparisons and local functions.
Declare functions once per file, for example `functions: { 'wave(u, a)': 'a * sin(u)' }`,
then call `wave(t, 0.5)` in a formula. See [formula helpers and local functions](parametric-effects.md#local-functions).

Other kinds of atoms: implicit surfaces and L-system plants ([SDF surfaces and
L-systems](sdf-and-lsystems.md)), and pictures, text, OBJ models and SVG outlines ([Imported
shapes](imported-shapes.md)). Points, differential equations, iterated maps and settling on
nodal fields use [procedural generators](procedural-generators.md).

Use a [procedural canvas](procedural-generators.md#procedural-canvas) for an 8×8 grid of pixels
with color and opacity formulas that depend on `u`, `v` and `time`.

Every geometry block also works directly inside a layer. Inline atoms belong to that layer and
are not added to `/ve list`. A layer accepts either a geometry block or `effect: <registered-atom>`.
Local `functions:` at the file root are available to every inline layer.

## Scripted effects

A scripted effect layers atoms into a show:

```yaml
id: my_show
duration: 200
layers:
  - curve:
      samples: 96
      x: 'cos(turns * t)'
      y: 't / tau * 3'
      z: 'sin(turns * t)'
      parameters: {turns: 3}
    start: 0                  # first tick this layer appears (default 0)
    duration: 160             # how long this layer runs (default: rest of the show)
    particle: END_ROD
    color: {r: 120, g: 80, b: 255}   # or "#7850FF"; used by DUST-type particles
    count: 1
    scale: 1.2
    rotationYaw: 0.0
    rotationPitch: 1.5708     # radians: tilts the whole layer
    rotationRoll: 0.0
    parameters:
      turns: 5
    modifiers: []             # see below
    animation: {}             # see below
    display: {}               # optional: models instead of particles, see below
```

Colors accept `{r, g, b}` maps or hex strings (`"#FF8800"`, `FF8800`).

Add a top-level [`follow:` block](following-entities.md) and the effect sticks to the player or
mob that plays it.

### Layer timing

`start` and `duration` place a layer on the show's timeline in ticks. Instead of counting ticks,
a layer can start after another one ends: give that layer an `id` and refer to it with `after`.

```yaml
duration: 200
layers:
  - id: charge
    curve: {samples: 64, x: 'cos(t)', y: '0', z: 'sin(t)'}
    duration: 60
  - id: burst
    curve: {samples: 64, x: '2*cos(t)', y: '0', z: '2*sin(t)'}
    after: charge             # starts at tick 60
    duration: 40
  - curve: {samples: 64, x: 'cos(t)', y: 't/tau*3', z: 'sin(t)'}
    after: burst
    delay: 10                 # starts 10 ticks after burst ends, at tick 110
```

A layer without its own `duration` runs to the end of the show, so `after:` such a layer starts
when the show ends and never appears. Unknown ids and `after:` cycles are reported in the console
and those layers are skipped. With duplicate ids, `after:` refers to the first layer.

### Gradients

`gradient` gives every particle of a layer its own color, sampled from a list of stops:

```yaml
particle: DUST
dustSize: 0.6
gradient: ["#3a0ca3", "#f72585", "#ffbe0b"]
```

Where a particle falls on the gradient depends on the atom: fractals color by depth or position
along the boundary, L-systems from root to tips, SDF surfaces by their `value` formula or height,
and Chladni figures by vibration. Atoms that assign nothing color their particles in drawing order,
first stop to last. Gradients work with `DUST`, `DUST_COLOR_TRANSITION` and `ENTITY_EFFECT`
particles, as well as `pixel` and `ribbon` displays. Image shapes use the picture's colors unless they set
`colors: gradient`.

Set `gradientInterpolation: hsv` to interpolate hue along the shortest arc of the color wheel.
For example, red to blue passes through magenta. The default is `rgb`, preserving existing effects.
When one stop is gray or black, HSV borrows the other stop's hue.

### Color and size over life

`colorOverLife` changes color with age. `sizeOverLife` changes size using multipliers of the
base `dustSize` or display model size. Both lists have evenly spaced stops from birth (`0`)
to the end of life (`1`). They can be used independently:

```yaml
id: fading_ring
duration: 60
particle: DUST
dustSize: 1.2
gradientInterpolation: hsv
colorOverLife: ["#ff2200", "#ffcc00", "#220000"]
sizeOverLife: [0.3, 1.0, 0.0]
curve:
  samples: 64
  angularSpeed: 0
  x: 'cos(t)'
  y: '0'
  z: 'sin(t)'
```

By default, all points use the layer's elapsed time divided by its actual duration minus one tick.
The first rendered tick uses the first stop and the last tick uses the final stop. Delayed layers
start their own age at zero. Layers cut short by their parent use the shortened duration.
A one-tick or infinite layer stays at age zero. Custom effects can assign individual ages through
`ParticleBuffer.age(index, normalizedAge)`. Unassigned points still use the layer's age.
YAML curves and surfaces can assign ages with an [`age` formula](parametric-effects.md#individual-point-age).
The bundled `basic.yml` demonstrates staggered birth and fading around a ring.

`colorOverLife` overrides both `gradient` and image/point colors and uses the same
`gradientInterpolation` setting. It supports `DUST`, `DUST_COLOR_TRANSITION`, `ENTITY_EFFECT`
and both `pixel` and `ribbon` displays. For dust transitions, `toColor` remains the client-side target color.

Size stops must be finite, nonnegative numbers. `1` means the base size and `0` hides the point:
dust particles stop being emitted and display models shrink to zero. Size changes support both
dust types and all display types. Other particle types ignore them. Positive dust sizes are limited
to `0.01…4`. Colors and size curves are sampled at 64 age steps, with payloads reused across frames.

These settings control each newly emitted frame. Previously spawned Minecraft particles keep
their client-side animation and lifetime. This does not edit or remove particles already in flight.

### Which color a point gets

Every point takes the first color source it has:

| Priority | Source | Notes |
|---|---|---|
| 1 | `colorOverLife` | By the age of the point or layer |
| 2 | The point's own RGB | [`rgb` formulas](parametric-effects.md#per-point-rgb) of `curve`, `surface`, `canvas` and `points`, or image colors |
| 3 | `gradient` | Positioned by `value`, or by drawing order without one. `gradientInterpolation` applies |
| 4 | `color` | Including the current value of `color.r/g/b` tracks |
| 5 | The renderer's own look | For example the MiniMessage colors and background of a `text` display |

`rgb`, `gradient` and `value` can be combined: a point whose RGB formula fails in a frame falls
back to the gradient. `age` and `sizeOverLife` work the same way whatever the color source is.
Formula RGB reaches dust particles with 8 bits per channel. Image colors are rounded to 5 bits per
channel so their payloads can be reused. `text` displays use the point color only when
[`colorTarget`](display-entities.md#coloring-text-from-the-point-color) is set.

### Display entities

Add a `display:` block to a layer and it places an item, block or text model at every point
instead of a particle:

```yaml
display:
  type: item                  # item | block | text
  material: AMETHYST_CLUSTER
  size: 0.7
  spin: {x: 0, y: 0.12, z: 0} # radians per tick
  glow: "#B26BFF"
```

All keys, animation targets and limits: [Display entities](display-entities.md).

### Particle budget

The server thins particles out with distance and under lag (see `particle-budget` in
[Configuration](commands-and-permissions.md#configuration)). Two keys opt an effect out, either at the
top of the file (every layer) or on one layer:

```yaml
budget: exempt   # ignore the particle limits and auto-quality (boss telegraphs, cutscenes)
lod: false       # full density at any distance up to view-distance
```

Use `exempt` sparingly: exempt particles are sent even when a player or the server is over budget.

### Modifiers

Post-processing applied to every particle of a layer, each frame:

```yaml
modifiers:
  - type: turbulence
    strength: 0.15            # default 0.12
    frequency: 0.35
    octaves: 4
  - type: rotation            # spins the shape around an axis
    axis: {x: 0, y: 1, z: 0}
    angularVelocity: 0.08     # radians per tick
  - type: vortex              # swirling pull with a soft core
    coreRadius: 1.2
    strength: 0.4
  - type: motion              # moves the whole layer along waypoints
    mode: hold                # hold | loop | ping_pong
    easing: ease_in_out_sine  # default easing for legs without their own
    path:
      - {x: 10, y: 2, z: 0, ticks: 60}
      - {x: 20, y: 0, z: 0, ticks: 40, easing: ease_out_cubic}
```

Waypoint offsets are relative to the effect's spawn point: at tick 0 the layer is exactly where
it was played. To give several layers the same path, write it once and reuse it with a YAML
anchor (`&name` / `*name`) - see `animated.yml` for a working example.

#### Flocking

Use `flocking` to turn the points of a layer into a 3D boid flock. This example starts
32 particles on a ring. Nearby boids steer apart, match velocities and move toward
their neighbours' centre. The three weights can be adjusted independently.

```yaml
id: firefly_flock
duration: 120
layers:
  - points:
      samples: 32
      output: {x: '2*cos(index*2*pi/count)', y: '0', z: '2*sin(index*2*pi/count)'}
    modifiers:
      - type: flocking
        radius: 1.5       # neighbourhood radius in blocks
        separation: 0.04
        alignment: 0.12
        cohesion: 0.015
        maxSpeed: 0.15    # maximum flock displacement in blocks per tick
        seed: 0           # sets the initial headings
```

Each layer and play has its own flock. A boid follows the point at the same index
as the source geometry animates, adding its simulated displacement each tick.
Each boid samples up to 32 candidates per nearby grid cell. If the server skips frames,
playback advances at most four simulation ticks per rendered frame.
Modifiers run in list order. In Kotlin the same settings are available through
`modifiers { flocking(radius = 1.5, seed = 0) }`.
A standalone `calculate` call reconstructs the flock from tick zero, so preview
cost grows with the requested time.

### Keyframe animation

Number tracks animate layer values over time:

```yaml
animation:
  easing: ease_in_out_sine    # track-level default
  tracks:
    - target: rotationRoll
      loop: true              # repeat after the last keyframe
      keyframes:
        - {tick: 0,   value: 0}
        - {tick: 100, value: 3.1416}
    - target: scale
      keyframes:
        - {tick: 0,  value: 0.5}
        - {tick: 20, value: 1.5, easing: ease_out_bounce}
```

Track targets: `scale`, `rotationYaw`, `rotationPitch`, `rotationRoll`, `tiltAngle`,
`parameters.<name>` (your formula parameter), `color.r`, `color.g`, `color.b`, and - on layers with
a `display:` block - `display.size`, `display.rotation.x`, `display.rotation.y`, `display.rotation.z`.

### Spawning other effects

A scripted effect can start other effects on its timeline. `emitters:` fire while the show runs,
`then:` fires after its layers end:

```yaml
id: firework
duration: 40
layers:
  - curve: {samples: 64, x: 'cos(t)', y: 't/tau*3', z: 'sin(t)'}
    duration: 40
emitters:
  - effect: basic
    start: 10                 # first emission at tick 10
    every: 5                  # then every 5 ticks...
    count: 4                  # ...4 times in total
    offset: {x: 0, y: 3, z: 0}
    scale: 0.5
    duration: 20
then:
  - effect: animated
    delay: 5                  # 5 ticks after the layers end
```

| Key | Default | Description |
|---|---|---|
| `effect` | required | Any registered effect, scripted ones included |
| `start` (`emitters`) / `delay` (`then`) | `0` | Tick of the first emission, from the start or from the end of the layers |
| `every` | - | Repeat period in ticks. Without it the emitter fires once, `count` alone repeats every tick |
| `count` | unlimited | Number of emissions. Without it, repeating emitters fire until the layers end |
| `offset` | `0, 0, 0` | Position relative to the effect, scaled with it |
| `scale` | `1` | Multiplies the parent's scale |
| `duration` | effect's own | Ticks the spawned effect plays, using its configured duration when omitted |

A shorthand `emitters: basic` (or a list of names) fires each effect once at tick 0.

- The parent counts as running until everything it spawned has finished, and `/ve stop` on the
  parent stops its children as well. Spawned effects are not listed separately in `/ve list`.
- Children inherit the parent's receivers and placeholder player. When the parent
  [follows an entity](following-entities.md), the children follow it too.
- Effects that spawn themselves, directly or through other effects, are rejected at load time.
- `max-emitted-effects` in `config.yml` caps how many spawned effects play at once on the server,
  and emissions beyond it are skipped.

### Placeholders in values

With [PlaceholderAPI](placeholders.md) installed, a few values can be formulas that contain
placeholders. They are evaluated once, when the effect starts:

```yaml
duration: "40 + %player_level% * 2"     # top-level duration of a scripted effect
layers:
  - curve:
      samples: 64
      x: 'cos(turns*t)'
      y: 't/tau*3'
      z: 'sin(turns*t)'
    scale: "0.5 + %player_level% / 50"
    parameters:
      turns: "2 + %statistic_deaths% % 5"
```

The keys are the top-level `duration` of a scripted effect, a layer's `scale` and a layer's
`parameters.<name>`. Placeholders are read for the player who played the effect: the sender of
`/ve play`, the followed player, the actor of a [trigger](triggers.md) or the target of a
[MythicMobs](mythicmobs.md) mechanic. Server-wide placeholders such as `%server_online%` work
without a player. Values that are not numbers count as `0`, with one warning in the console.
`%` between numbers is still the modulo operator.

### Orientation cheat sheet

Angles are in radians. Common values: `30` deg = 0.524, `45` deg = 0.785, `90` deg = 1.5708,
`180` deg = 3.1416, `270` deg = 4.7124. Rotation order: roll, then pitch, then yaw -
the layer tilts in its own frame first, then turns around the world's vertical axis.

## A complete example

`animated.yml` (bundled) is the reference build: a sphere head and a helix trail share a
three-leg flight path through a YAML anchor, while a rosette gate ping-pongs at the spawn point.
Each layer includes its own geometry, so the file works on its own. For display entities, read `display.yml` next.

## Editor validation

VEngine includes a [JSON Schema for effect files](schemas/effect.schema.json). Editors with
YAML schema support can suggest field names and highlight unknown keys, incorrect types and
incompatible geometry blocks while you write.

On startup the plugin writes its current schema to
`plugins/VEngine/schemas/effect.schema.json`. Add this first line to an effect in the adjacent
`effects/` directory, bundled examples already include it:

```yaml
# yaml-language-server: $schema=../schemas/effect.schema.json
```

For files edited outside the plugin directory, download the schema and adjust the relative path,
or use the published schema:

```yaml
# yaml-language-server: $schema=https://utophii.github.io/VEngine/schemas/effect.schema.json
```

The bundled schema matches the installed plugin version. The published schema follows the docs
and may describe a newer version. The schema file in the plugin directory is replaced on startup.

Run `/ve validate` before reloading, or `/ve validate <effect>` to see diagnostics for one effect.
The command also checks formulas, shape files and effect references that an editor cannot check.
Use `/ve info <effect>` to inspect the currently loaded definition.

## Troubleshooting

| Symptom | Meaning |
|---|---|
| `Skipping effect '<file>': no valid layers were found` | Every layer failed to parse, look for the layer warnings just above |
| `Skipping layer for unknown primitive effect '<name>'` | Layer references an effect name that does not exist (typo, or the atom file failed to load) |
| `Skipping effect '<file>': invalid formula '…': …` | Formula syntax error, unknown function, wrong argument count or unbalanced parenthesis. The warning includes the cause |
| `Skipping effect '<file>': In function '…': …` | Invalid local function body, an undeclared argument or recursive calls |
| Nothing visible, no warnings | `duration` too short (YAML default is 60 ticks, `/ve play` lets you override), particle typo, or you are beyond `view-distance` in `config.yml` |
| `Unknown display type '<name>'` | `display.type` must be `item`, `block` or `text`, the layer falls back to particles |
| Display layer shows fewer models than points | A layer is capped at 256 display entities |
| Effect plays but does not move | Motion legs need `ticks > 0`, and the layer must live long enough to reach the waypoint |
