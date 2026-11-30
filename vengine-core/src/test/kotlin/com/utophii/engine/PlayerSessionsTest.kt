package com.utophii.engine

import org.bukkit.Server
import org.bukkit.entity.Player
import java.lang.reflect.Proxy
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlayerSessionsTest {
    private val sessions = HashMap<UUID, Player>()
    private val server = proxy(Server::class.java) { name, arguments ->
        if (name == "getPlayer" && arguments.singleOrNull() is UUID) sessions[arguments[0]] else null
    }

    private fun player(id: UUID, online: Boolean = true): Player = proxy(Player::class.java) { name, _ ->
        when (name) {
            "getUniqueId" -> id
            "isOnline" -> online
            "getServer" -> server
            else -> null
        }
    }

    @Test
    fun `the current session of an online player is live`() {
        val id = UUID.randomUUID()
        val current = player(id).also { sessions[id] = it }
        assertTrue(current.hasLiveSession())
    }

    @Test
    fun `a player object from before a reconnect is not live`() {
        val id = UUID.randomUUID()
        val old = player(id)
        sessions[id] = player(id)
        assertFalse(old.hasLiveSession())
    }

    @Test
    fun `an offline player is not live`() {
        val id = UUID.randomUUID()
        val gone = player(id, online = false).also { sessions[id] = it }
        assertFalse(gone.hasLiveSession())
        assertFalse(player(UUID.randomUUID()).hasLiveSession())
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
