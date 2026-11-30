package com.utophii.mythic

import io.lumine.mythic.api.adapters.AbstractEntity
import io.lumine.mythic.api.adapters.AbstractPlayer
import io.lumine.mythic.api.config.MythicLineConfig
import io.lumine.mythic.api.skills.SkillMetadata
import io.lumine.mythic.core.config.MythicLineConfigImpl
import io.lumine.mythic.core.skills.SkillAudience
import io.lumine.mythic.core.skills.audience.TargetAudience
import org.bukkit.Server
import org.bukkit.World
import org.bukkit.entity.Player
import java.lang.reflect.Proxy
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MythicAudienceTest {
    private fun value(line: String) = audienceValue(MythicLineConfigImpl(line))

    @Test
    fun `a missing key and an explicitly empty value are told apart`() {
        assertNull(value("vengine{effect=pentagramma1}"))
        assertEquals("", value("vengine{effect=pentagramma1;audience=}"))
        assertEquals("", value("vengine{effect=pentagramma1;audience= ;scale=2}"))
    }

    @Test
    fun `the full nested expression reaches MythicMobs`() {
        assertEquals("@PIR{r=30}", value("vengine{effect=pentagramma1;audience=@PIR{r=30}}"))
        assertEquals(
            "@PlayersInRadius{r=30;ignore=samefaction}",
            value("vfx{audience=@PlayersInRadius{r=30;ignore=samefaction};effect=pentagramma2}"),
        )
        assertEquals("target", value("vengine{effect=pentagramma1;AUDIENCE=target}"))
    }

    @Test
    fun `simple names are checked against the upper case registry`() {
        val registry = setOf("TARGET", "CASTER", "SELF", "NEARBY", "NEARBYPLAYERS", "WORLD")
        assertEquals("nearby", audienceName("nearby{r=5}"))
        assertTrue(isInstalledAudience("target", registry))
        assertTrue(isInstalledAudience("NearbyPlayers", registry))
        assertFalse(isInstalledAudience("targett", registry))
        assertFalse(isInstalledAudience("", registry))
    }

    @Test
    fun `MythicMobs 5_13_0 dereferences a missing target in the target audience`() {
        // the reason select never calls it for a location target
        assertFailsWith<NullPointerException> { TargetAudience(MythicLineConfigImpl("target")).get(null, null) }
    }

    @Test
    fun `the target audience selects nobody for a location target without asking MythicMobs`() {
        val audience = MythicAudience("target", TargetAudience(MythicLineConfigImpl("target")))
        val selection = audience.select(null, null, world)
        assertEquals(MythicAudience.Selection.Players(emptyList()), selection)
    }

    @Test
    fun `the target audience selects nobody when the target is a mob`() {
        val mob = proxy(AbstractEntity::class.java) { name, _ -> if (name == "isPlayer") false else null }
        val audience = MythicAudience("target", TargetAudience(MythicLineConfigImpl("target")))
        assertEquals(MythicAudience.Selection.Players(emptyList()), audience.select(null, mob, world))
    }

    @Test
    fun `a valid audience that matches nobody gives an empty selection`() {
        val audience = MythicAudience("@PIR{r=30}", fixed { emptyList() })
        assertEquals(MythicAudience.Selection.Players(emptyList()), audience.select(null, null, world))
    }

    @Test
    fun `a failing selection and a load error are invalid, never a public show`() {
        val failing = MythicAudience("@PIR{r=30}", fixed { throw IllegalArgumentException("broken filter") })
        assertIs<MythicAudience.Selection.Invalid>(failing.select(null, null, world))

        val location = MythicAudience("@origin", null, loadError = "location targeters select places, not players")
        val invalid = assertIs<MythicAudience.Selection.Invalid>(location.select(null, null, world))
        assertEquals("location targeters select places, not players", invalid.reason)
    }

    @Test
    fun `receivers keep live sessions in the effect world once each`() {
        val other = proxy(World::class.java) { _, _ -> null }
        val live = player(world)
        val sameAgain = live
        val otherWorld = player(other)
        val offline = player(world, online = false)
        val beforeReconnect = player(world)
        sessions[beforeReconnect.uniqueId] = player(world, id = beforeReconnect.uniqueId)

        val receivers = liveReceivers(listOf(live, sameAgain, otherWorld, offline, beforeReconnect), world)
        assertEquals(listOf(live), receivers)
    }

    private val world = proxy(World::class.java) { _, _ -> null }
    private val sessions = HashMap<UUID, Player>()
    private val server = proxy(Server::class.java) { name, arguments ->
        if (name == "getPlayer" && arguments.singleOrNull() is UUID) sessions[arguments[0]] else null
    }

    private fun player(world: World, online: Boolean = true, id: UUID = UUID.randomUUID()): Player {
        val player = proxy(Player::class.java) { name, _ ->
            when (name) {
                "getUniqueId" -> id
                "isOnline" -> online
                "getServer" -> server
                "getWorld" -> world
                else -> null
            }
        }
        sessions.putIfAbsent(id, player)
        return player
    }

    private fun fixed(players: () -> Collection<AbstractPlayer>): SkillAudience =
        object : SkillAudience(null as MythicLineConfig?) {
            override fun get(data: SkillMetadata?, target: AbstractEntity?): Collection<AbstractPlayer> = players()
        }

    private fun <T> proxy(type: Class<T>, call: (String, Array<out Any?>) -> Any?): T =
        type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { instance, method, arguments ->
            when (method.name) {
                "hashCode" -> System.identityHashCode(instance)
                "equals" -> instance === arguments?.get(0)
                "toString" -> "Test${type.simpleName}"
                else -> call(method.name, arguments ?: emptyArray())
            }
        })
}
