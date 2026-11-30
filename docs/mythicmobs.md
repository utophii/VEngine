---
title: MythicMobs
section: Server owners
lede: "Play and stop VEngine effects from MythicMobs skills, and cast skills from triggers."
---

When [MythicMobs](https://mythiccraft.io/index.php?resources/mythicmobs.1/) is installed,
VEngine registers two skill mechanics. Nothing needs to be configured: the console prints
`MythicMobs found: vengine and vengine-stop mechanics are available.` on startup.

## Playing an effect

```yaml
SkeletonKingRoar:
  Skills:
  - vengine{effect=animated;scale=1.5;duration=80} @self
  - vengine{effect=basic;p.radius=3;p.points=240} @PlayersInRadius{r=10}
```

| Option | Alias | Default | Description |
|---|---|---|---|
| `effect` | `e` | required | Effect name from `/ve list` |
| `scale` | `s` | `1` | Size multiplier |
| `duration` | `d` | effect's own | Ticks. Formula atoms (single-shape effects) default to 60 |
| `follow` | `f` | `true` | Entity targets are followed when the effect has a [`follow:` block](following-entities.md). `false` plays it where the entity stood |
| `p.<name>` | - | - | Sets an effect parameter, e.g. `p.radius=3` |
| `color` | - | effect's own | Color of `DUST`, start color of `DUST_COLOR_TRANSITION`, `RRGGBB` or `#RRGGBB`. [Details](#colors-for-one-cast) |
| `toColor` | - | effect's own | End color of `DUST_COLOR_TRANSITION` particles, `RRGGBB` or `#RRGGBB` |
| `audience` | - | everyone in range | Players who receive the effect, [MythicMobs audience syntax](#who-sees-the-effect) |

The mechanic is also available as `vfx{...}`.

- It works with entity targeters (`@self`, `@target`, `@PlayersInRadius`) and location targeters
  (`@origin`, `@TargetLocation`, `@Ring`). An effect plays once per target.
- `effect`, `scale`, `duration` and `p.<name>` accept MythicMobs placeholders such as
  `<caster.level>` or `<skill.var.size>`. `scale`, `duration` and `p.<name>` also accept math,
  e.g. `scale=<caster.level>/10` or `p.radius=<caster.hp>/5`.
- Parameter names keep their case (`p.majorRadius=2` sets `majorRadius`).

### Colors for one cast

`color` and `toColor` replace the colors of the effect for this cast only. `color` is the color of
`DUST` and the start color of `DUST_COLOR_TRANSITION`, `toColor` is the color that
`DUST_COLOR_TRANSITION` fades to. Both take six hex digits with an optional `#` (`#00aBcD`,
`00ABCD`), and blanks around the value are ignored. Like `effect`, they accept MythicMobs
placeholders, so every player can have their own colors with one effect file:

```yaml
- vengine{effect=fairy_wings;color=<caster.var.user_color_uid>;toColor=<caster.var.user_color_uid2>} @self
```

- Argument names are not case sensitive in a skill line, so `Color=` works as well as `color=`.
- The values are read once per target when the effect starts. Changing the variable later affects
  the next cast, an effect that is already playing keeps its colors.
- Each one replaces the matching color of the effect and of all its layers, the same as writing
  `color:` or `toColor:` in its YAML. The other one still comes from the effect. `color` also
  reaches everything else that reads `color:`, such as `ENTITY_EFFECT` particles and display
  colors. `toColor` only changes `DUST_COLOR_TRANSITION`.
- Colors chosen per point win over `color`: a `points.output.rgb` formula, `gradient` and
  `colorOverLife`. A color animation track overrides the channels it animates. Remove them from
  the effect when the start color should come from the skill.
- Without the argument the effect's own color is used. An empty value, an unresolved placeholder
  or another format (`#ABC`, `#11223344`, `#12GG56`) also falls back to it and prints one console
  warning per argument and skill line until MythicMobs reloads.
- Inside the effect's YAML, keys are case sensitive. `Color:` is not `color:`, it is silently
  ignored, and dust without a color is drawn red. Write the fallback colors for `/ve play` and for
  casts without the arguments in lower case:

  ```yaml
  particle: DUST_COLOR_TRANSITION
  color: '#1a14BF'
  toColor: '#9CEBFF'
  ```

- PlaceholderAPI placeholders inside the effect's YAML are read for the target player, or for the
  caster when the target is not a player.

### Who sees the effect

`audience` chooses the players who receive the effect. The targeter at the end of the line still
decides where it plays. It takes the same values as the `audience` of the MythicMobs `particle`
mechanic:

```yaml
Pentagramma1:
  Skills:
  - vengine{effect=pentagramma1;audience=@PIR{r=30}} @origin
Pentagramma2:
  Skills:
  - vengine{effect=pentagramma2;audience=@PIR{r=30}} @origin
```

- An entity targeter after `@`, with its options and filters: `@PIR{r=30}`,
  `@PlayersInRadius{r=30}`, or a targeter from another plugin. `@PIR` measures from the caster, not
  from where the effect plays, and a player exactly at the radius is outside.
- A named audience: `target`, `caster` (`self`), `nearby`, `tracked`, `world` and others installed
  in MythicMobs. `target` selects the target player and nobody when the line targets a mob or a
  location.
- The players are chosen once per target when the effect starts. Layers, `emitters`, `then` and
  later frames keep that choice. The next cast chooses again.
- If nobody matches, nothing is played and the skill goes on. `vengine-stop` has nothing to stop.
- Being chosen only allows a player to receive the effect. The normal `view-distance`, LOD and
  budget still apply, so a chosen player far from the drawing gets nothing. A player who is not
  chosen gets nothing even with `budget: exempt` and `lod: false`.
- A chosen player who leaves the world or disconnects stops receiving it. After reconnecting they
  do not get it back until the next cast.
- Without `audience` the effect is shown as before.

An empty value, an unknown name, a location targeter such as `@origin`, or a targeter no plugin
provides makes the line fail with `INVALID_CONFIG` and show nothing. The console names the line,
the value and the reason once per skill line until MythicMobs reloads.

## Stopping effects

```yaml
- vengine-stop{effect=animated} @self
- vengine-stop @self
```

`vengine-stop` stops the effects that the `vengine` mechanic played on the target entity or that
the target cast. Without `effect` it stops all of them. Aliases: `venginestop`, `vfx-stop`.

A typical use is an aura for the lifetime of a phase:

```yaml
PhaseTwoStart:
  Skills:
  - vengine{effect=display;duration=6000} @self
PhaseTwoEnd:
  Skills:
  - vengine-stop{effect=display} @self
```

## Skills from triggers

[Triggers](triggers.md) can cast a MythicMobs skill when a game event happens, with or without a
VEngine effect, and can filter by MythicMobs mob type:

```yaml
king_fall:
  event: death
  effect: animated
  skill: KingDeathCurse
  filter:
    mythic: SkeletonKing        # the victim's mob type
```

- The entity of `at` casts the skill. For a fixed place (death victim, teleport `from`, a block)
  the attacker, killer or player casts it at that place instead.
- `@trigger` in the skill is the other side of the event: the attacker when the victim casts,
  and the victim when the attacker casts.
- `filter.mythic` matches the victim or player, `filter.mythic_attacker` the attacker or killer.

Without MythicMobs, triggers that use `skill` or `mythic` filters load with a warning and those
parts do nothing.
