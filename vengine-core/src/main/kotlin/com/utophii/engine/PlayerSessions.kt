package com.utophii.engine

import org.bukkit.entity.Player

// a Player object stands for one login. A reconnect gets a new object under the same UUID,
// so a receiver chosen before the reconnect no longer matches the player's current session
fun Player.hasLiveSession(): Boolean = isOnline && server.getPlayer(uniqueId) === this