package com.utophii.mythic

import com.utophii.engine.hasLiveSession
import io.lumine.mythic.api.adapters.AbstractEntity
import io.lumine.mythic.api.config.MythicLineConfig
import io.lumine.mythic.api.skills.SkillMetadata
import io.lumine.mythic.bukkit.BukkitAdapter
import io.lumine.mythic.core.skills.SkillAudience
import io.lumine.mythic.core.skills.SkillExecutor
import io.lumine.mythic.core.skills.SkillTargeter
import io.lumine.mythic.core.skills.audience.CustomAudience
import io.lumine.mythic.core.skills.audience.TargetAudience
import io.lumine.mythic.core.skills.targeters.CustomTargeter
import io.lumine.mythic.core.skills.targeters.IEntitySelector
import io.lumine.mythic.core.skills.targeters.ILocationSelector
import io.lumine.mythic.core.skills.targeters.TriggerTargeter
import org.bukkit.World
import org.bukkit.entity.Player

// audience= of a vengine line: the players MythicMobs chooses to receive one play, picked once per target when it starts.
// The parsed audience belongs to the mechanic, the chosen players to a single play
internal class MythicAudience(
    val value: String,
    private val audience: SkillAudience?,
    // an unknown @name stays a placeholder until an addon claims it a tick after loading, so it is checked on every cast
    private val customTargeter: CustomTargeter? = null,
    // set when the value cannot select players at all, the line then never shows anything
    val loadError: String? = null,
) {
    // audiences that read the target player, MythicMobs 5.13.0 dereferences a missing target in them
    private val needsTarget = audience is TargetAudience || audience is CustomAudience

    sealed interface Selection {
        data class Players(val players: List<Player>) : Selection
        data class Invalid(val reason: String) : Selection
    }

    // target is null for a location target, world is the world the effect plays in
    fun select(data: SkillMetadata?, target: AbstractEntity?, world: World): Selection {
        loadError?.let { return Selection.Invalid(it) }
        val audience = audience ?: return Selection.Invalid("MythicMobs did not create an audience for it")
        customTargeter?.let(::unresolvedReason)?.let { return Selection.Invalid(it) }
        if (needsTarget && target == null) {
            return Selection.Players(emptyList())
        }
        val chosen = try {
            audience.get(data, target).orEmpty()
        } catch (e: RuntimeException) {
            // a failed selection must never fall back to showing the effect to everyone
            return Selection.Invalid("MythicMobs failed to select the players: $e")
        }
        return Selection.Players(liveReceivers(chosen.mapNotNull(BukkitAdapter::adapt), world))
    }

    private fun unresolvedReason(targeter: CustomTargeter): String? {
        val inner = targeter.targeter.orElse(null)
        return when {
            // the exact placeholder class, a resolved custom targeter is wrapped in another class
            inner == null || inner.javaClass == TriggerTargeter::class.java ->
                "targeter is not resolved: no plugin provides it, or MythicMobs has not loaded it yet"
            inner is ILocationSelector -> LOCATION_TARGETER
            inner !is IEntitySelector -> "${inner.javaClass.simpleName} does not select entities"
            else -> null
        }
    }

    companion object {
        const val KEY = "audience"
        private const val LOCATION_TARGETER = "location targeters select places, not players"

        // null when the line has no audience, the old public show then applies unchanged
        fun parse(config: MythicLineConfig, executor: SkillExecutor): MythicAudience? {
            val value = audienceValue(config) ?: return null
            if (value.isEmpty()) {
                return MythicAudience(value, null, loadError = "the value is empty")
            }
            return if (value.startsWith(TARGETER_PREFIX)) {
                parseTargeter(value, config, executor)
            } else {
                parseNamed(value, config, executor)
            }
        }

        // the type is checked before MythicMobs builds the audience: its TargeterAudience logs its own error
        // for a location targeter and throws on the first selection
        private fun parseTargeter(value: String, config: MythicLineConfig, executor: SkillExecutor): MythicAudience {
            val targeter: SkillTargeter? = try {
                executor.getTargeter(value)
            } catch (e: RuntimeException) {
                return MythicAudience(value, null, loadError = "MythicMobs could not parse the targeter: $e")
            }
            return when (targeter) {
                is CustomTargeter -> create(value, config, targeter)
                is IEntitySelector -> create(value, config, null)
                is ILocationSelector -> MythicAudience(value, null, loadError = LOCATION_TARGETER)
                null -> MythicAudience(value, null, loadError = "MythicMobs did not recognize the targeter")
                else -> MythicAudience(value, null, loadError = "${targeter.javaClass.simpleName} does not select entities")
            }
        }

        // MythicMobs turns an unknown name into a fallback audience instead of failing
        private fun parseNamed(value: String, config: MythicLineConfig, executor: SkillExecutor): MythicAudience {
            val name = audienceName(value)
            if (!isInstalledAudience(name, executor.audiences.keys)) {
                return MythicAudience(value, null, loadError = "no audience named '$name' is installed in MythicMobs")
            }
            return create(value, config, null)
        }

        private fun create(value: String, config: MythicLineConfig, customTargeter: CustomTargeter?): MythicAudience =
            try {
                MythicAudience(value, config.getAudience(KEY, null), customTargeter)
            } catch (e: RuntimeException) {
                MythicAudience(value, null, loadError = "MythicMobs could not create the audience: $e")
            }

        private const val TARGETER_PREFIX = "@"
    }
}

// the trimmed audience value as written, "" for an explicitly empty value, null without the key
internal fun audienceValue(config: MythicLineConfig): String? = config.getString(MythicAudience.KEY)?.trim()

// "nearby{...}" names the nearby audience
internal fun audienceName(value: String): String = value.substringBefore('{').trim()

// the MythicMobs registry keeps names and aliases in upper case
internal fun isInstalledAudience(name: String, registry: Set<String>): Boolean =
    name.isNotEmpty() && name.uppercase() in registry

// players that still have the session they were chosen in and play in the effect's world, each once
internal fun liveReceivers(players: Iterable<Player>, world: World): List<Player> =
    players.filter { it.hasLiveSession() && it.world == world }.distinctBy(Player::getUniqueId)