package com.utophii.mythic

import com.utophii.api.EffectOptions
import com.utophii.api.FollowOptions
import com.utophii.api.ParticleEffect
import com.utophii.effects.ScriptedEffect
import com.utophii.engine.FXEngine
import io.lumine.mythic.api.adapters.AbstractEntity
import io.lumine.mythic.api.adapters.AbstractLocation
import io.lumine.mythic.api.config.MythicLineConfig
import io.lumine.mythic.api.skills.ITargetedEntitySkill
import io.lumine.mythic.api.skills.ITargetedLocationSkill
import io.lumine.mythic.api.skills.SkillMetadata
import io.lumine.mythic.api.skills.SkillResult
import io.lumine.mythic.api.skills.placeholders.PlaceholderDouble
import io.lumine.mythic.api.skills.placeholders.PlaceholderString
import io.lumine.mythic.bukkit.BukkitAdapter
import io.lumine.mythic.core.skills.SkillExecutor
import io.lumine.mythic.core.skills.SkillMechanic
import io.lumine.mythic.core.skills.placeholders.PlaceholderContext
import org.bukkit.Color
import org.bukkit.Location
import org.bukkit.entity.Player
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.logging.Logger

// - vengine{effect=basic;scale=2;duration=60;p.radius=3} @target
// plays a VEngine effect at every target of the line. Entity targets are followed when the effect has a
// follow: block, follow=false keeps it where the entity stood.
// color=#1a14BF;toColor=9CEBFF override the effect's colors for this play only
// audience=@PIR{r=30} limits who receives each play, the players are chosen once per target when it starts
class VEnginePlayMechanic(
    executor: SkillExecutor,
    file: File?,
    line: String,
    config: MythicLineConfig,
    private val tracker: MythicEffectTracker,
    private val logger: Logger,
) : SkillMechanic(executor, file, line, config), ITargetedEntitySkill, ITargetedLocationSkill {
    private val effect: PlaceholderString = config.getPlaceholderString(arrayOf("effect", "e"), "")
    private val scale: PlaceholderDouble? = config.getString(arrayOf("scale", "s"))?.let(PlaceholderDouble::of)
    private val duration: PlaceholderDouble? = config.getString(arrayOf("duration", "d"))?.let(PlaceholderDouble::of)
    private val follow: Boolean = config.getBoolean(arrayOf("follow", "f"), true)
    private val parameters: Map<String, PlaceholderDouble> = parseParameters(config)
    // null when the line has no color or toColor, an empty value is still a written argument
    private val color: PlaceholderString? = config.getPlaceholderString(arrayOf(COLOR_KEY), null)
    private val toColor: PlaceholderString? = config.getPlaceholderString(arrayOf(TO_COLOR_KEY), null)
    // a passive skill repeats the same bad value every tick, so each argument warns once until MythicMobs reloads it
    private val colorWarned = AtomicBoolean(false)
    private val toColorWarned = AtomicBoolean(false)
    // null without audience=, every player in range then sees the effect as before
    private val audience: MythicAudience? = MythicAudience.parse(config, executor)
    private val audienceWarned = AtomicBoolean(false)

    init {
        // effects touch entities and the Bukkit scheduler
        setAsyncSafe(false)
        // a value that can never select players is reported right after the skills load
        audience?.loadError?.let(::warnAudience)
    }

    override fun castAtEntity(data: SkillMetadata, target: AbstractEntity): SkillResult {
        val entity = BukkitAdapter.adapt(target) ?: return SkillResult.INVALID_TARGET
        if (!entity.isValid) {
            return SkillResult.INVALID_TARGET
        }
        val context = placeholderContext(data, target, target.location)
        val effect = resolve(effect.get(context)) ?: return SkillResult.INVALID_CONFIG
        val receivers = when (val selection = audience?.select(data, target, entity.world)) {
            null -> null
            is MythicAudience.Selection.Invalid -> return invalidAudience(selection)
            // nobody to show it to: no play, no tracking, no layers or emitters
            is MythicAudience.Selection.Players -> selection.players.ifEmpty { return SkillResult.SUCCESS }
        }
        val builder = options(effect, data, entity as? Player, context)
        receivers?.let(builder::receivers)
        // like /ve play: an effect with a follow: block sticks to the entity it was played on
        val handle = if (follow && effect.followDefaults != null) {
            effect.play(entity.location, builder.follow(FollowOptions(entity)).build())
        } else {
            effect.play(entity.location, builder.build())
        }
        tracker.track(handle, listOfNotNull(data.caster.entity?.uniqueId, entity.uniqueId).distinct())
        return SkillResult.SUCCESS
    }

    override fun castAtLocation(data: SkillMetadata, target: AbstractLocation): SkillResult {
        val location: Location = BukkitAdapter.adapt(target)
        val world = location.world ?: return SkillResult.INVALID_TARGET
        val context = placeholderContext(data, null, target)
        val effect = resolve(effect.get(context)) ?: return SkillResult.INVALID_CONFIG
        // no target entity: audiences that need a target player select nobody
        val receivers = when (val selection = audience?.select(data, null, world)) {
            null -> null
            is MythicAudience.Selection.Invalid -> return invalidAudience(selection)
            is MythicAudience.Selection.Players -> selection.players.ifEmpty { return SkillResult.SUCCESS }
        }
        val builder = options(effect, data, null, context)
        receivers?.let(builder::receivers)
        val handle = effect.play(location, builder.build())
        data.caster.entity?.uniqueId?.let { tracker.track(handle, listOf(it)) }
        return SkillResult.SUCCESS
    }

    private fun invalidAudience(selection: MythicAudience.Selection.Invalid): SkillResult {
        warnAudience(selection.reason)
        return SkillResult.INVALID_CONFIG
    }

    // a passive skill repeats the same bad line every tick, one message per line until MythicMobs reloads it
    private fun warnAudience(reason: String) {
        if (audienceWarned.compareAndSet(false, true)) {
            logger.warning("audience '${audience?.value}' cannot select players: $reason. Nothing is shown. Line: ${config.line}")
        }
    }

    private fun resolve(name: String?): ParticleEffect? =
        name?.trim()?.takeIf(String::isNotEmpty)?.let(FXEngine::effect)

    private fun options(
        effect: ParticleEffect,
        data: SkillMetadata,
        targetPlayer: Player?,
        context: PlaceholderContext,
    ): EffectOptions.Builder {
        val value = { placeholder: PlaceholderDouble -> placeholder.get(context) }
        // PlaceholderAPI values inside the effect are read for the target player
        val subject = targetPlayer ?: data.caster.entity?.bukkitEntity as? Player
        val builder = EffectOptions.builder().subject(subject)
        scale?.let(value)?.takeIf { it > 0.0 }?.let(builder::scale)
        // formula atoms last a single tick by default
        val ticks = duration?.let(value)?.toLong() ?: DEFAULT_ATOM_DURATION_TICKS.takeIf { effect !is ScriptedEffect }
        ticks?.let { builder.duration(it.coerceAtLeast(1L)) }
        if (parameters.isNotEmpty()) {
            builder.parameters(parameters.mapValues { (_, placeholder) -> value(placeholder) })
        }
        // read for this target only, the colors belong to this play and never to the mechanic or the effect
        color?.let { readColor(it, context, effect, COLOR_KEY, "start color", colorWarned)?.let(builder::color) }
        toColor?.let { readColor(it, context, effect, TO_COLOR_KEY, "end color", toColorWarned)?.let(builder::toColor) }
        return builder
    }

    // null and one warning per line when the value is not a hex color, the effect's own color is then used
    private fun readColor(
        placeholder: PlaceholderString,
        context: PlaceholderContext,
        effect: ParticleEffect,
        key: String,
        role: String,
        warned: AtomicBoolean,
    ): Color? {
        val raw = placeholder.get(context).orEmpty()
        val color = parseHexColor(raw)
        if (color == null && warned.compareAndSet(false, true)) {
            logger.warning(
                "Effect '${effect.name}': $key '$raw' is not a hex color (expected RRGGBB or #RRGGBB), " +
                    "using the effect's own $role. Line: ${config.line}",
            )
        }
        return color
    }

    private companion object {
        const val PARAMETER_PREFIX = "p."
        const val DEFAULT_ATOM_DURATION_TICKS = 60L
        const val COLOR_KEY = "color"
        const val TO_COLOR_KEY = "toColor"

        // MythicMobs lowercases keys, the raw line still has the case effect parameters are written in
        val PARAMETER_KEY = Regex("""[{;]\s*p\.([A-Za-z0-9_]+)\s*=""")

        fun parseParameters(config: MythicLineConfig): Map<String, PlaceholderDouble> {
            val originalNames = PARAMETER_KEY.findAll(config.line).associate { match ->
                val name = match.groupValues[1]
                name.lowercase() to name
            }
            return config.entrySet()
                .filter { (key, _) -> key.startsWith(PARAMETER_PREFIX) && key.length > PARAMETER_PREFIX.length }
                .associate { (key, raw) ->
                    val name = key.removePrefix(PARAMETER_PREFIX)
                    (originalNames[name] ?: name) to PlaceholderDouble.of(raw)
                }
        }
    }
}

// what MythicMobs placeholders like <target.name> or <caster.level> are read against
internal fun placeholderContext(data: SkillMetadata, entity: AbstractEntity?, location: AbstractLocation): PlaceholderContext =
    PlaceholderContext.builder().meta(data).caster(data.caster).entity(entity).location(location).build()

private val HEX_COLOR = Regex("#?([0-9A-Fa-f]{6})")

// "#RRGGBB" or "RRGGBB" with surrounding blanks, anything else (empty, unresolved placeholders, short forms) is null
internal fun parseHexColor(raw: String): Color? =
    HEX_COLOR.matchEntire(raw.trim())?.groupValues?.get(1)?.toInt(HEX_RADIX)?.let(Color::fromRGB)

private const val HEX_RADIX = 16
