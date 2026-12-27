package com.mystipixel.royalskyblock.hooks

import com.mystipixel.royalskyblock.RoyalSkyblockPlugin
import com.willfp.eco.core.Eco
import org.bukkit.OfflinePlayer
import java.lang.reflect.Proxy
import java.util.UUID

/**
 * Points eco at the player's active profile, so no data is copied on a switch (unlike
 * [EcoProfileBridge], which copies every registered key twice per switch). Released eco lacks this
 * capability, so it is looked up at runtime: without it [install] returns false and the bridge keeps
 * copying. Consulted on every data access, so it must stay cheap.
 */
object EcoProfileResolver {

    private const val RESOLVER_CLASS = "com.willfp.eco.core.data.PlayerProfileResolver"

    // where each online player's data belonged as the plugin began to shut down; null while it runs
    @Volatile
    private var frozen: Map<UUID, UUID>? = null

    // where a player's data goes who is still connected but whom another server has already: nothing real
    private fun nowhere(player: UUID): UUID = UUID.nameUUIDFromBytes("rsb-elsewhere:$player".toByteArray())

    /**
     * From here on answer from the profiles players are on now. eco and its plugins may still save players after
     * this plugin has closed its storage, and that data must land on the same profile.
     */
    @JvmStatic
    fun freeze(plugin: RoyalSkyblockPlugin) {
        val profiles = plugin.profilesOrNull() ?: return
        frozen = plugin.server.onlinePlayers.mapNotNull { player ->
            val uuid = player.uniqueId
            if (profiles.handedOver(uuid)) uuid to nowhere(uuid)
            // not loadedActiveProfileId: that is null for someone about to change server
            else runCatching { profiles.getActiveProfileId(uuid) }.getOrNull()?.let { uuid to EcoProfileBridge.shadowUuid(uuid, it) }
        }.toMap()
    }

    /**
     * Install the resolver.
     *
     * @return false if this eco has no resolver support, in which case nothing was changed
     */
    @JvmStatic
    fun install(plugin: RoyalSkyblockPlugin): Boolean {
        val eco = Eco.get()
        val resolverClass = runCatching {
            Class.forName(RESOLVER_CLASS, false, eco.javaClass.classLoader)
        }.getOrNull() ?: return false

        val setter = runCatching {
            eco.javaClass.getMethod("setPlayerProfileResolver", resolverClass)
        }.getOrNull() ?: return false

        val resolver = Proxy.newProxyInstance(resolverClass.classLoader, arrayOf(resolverClass)) { proxy, method, args ->
            when (method.name) {
                "resolve" -> resolve(plugin, args[0] as OfflinePlayer)
                "equals" -> proxy === args[0]
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "RoyalSkyblock profile resolver"
                else -> throw UnsupportedOperationException(method.name)
            }
        }

        frozen = null
        return runCatching { setter.invoke(eco, resolver) }.isSuccess
    }

    // The UUID a player's data belongs to: their active profile's shadow, or their own when no profile
    // can be determined (startup, or never picked one).
    private fun resolve(plugin: RoyalSkyblockPlugin, player: OfflinePlayer): UUID {
        frozen?.let { last ->
            return last[player.uniqueId] ?: player.uniqueId
        }
        val profiles = plugin.profilesOrNull() ?: return player.uniqueId
        if (profiles.handedOver(player.uniqueId)) return nowhere(player.uniqueId)
        // offline players are not added to the online cache: see ProfileManager.peekActiveProfileId
        val active = (if (player.isOnline) profiles.getActiveProfileId(player.uniqueId)
            else profiles.peekActiveProfileId(player.uniqueId))
            ?: profiles.preparedProfileId(player.uniqueId) ?: return player.uniqueId
        return EcoProfileBridge.shadowUuid(player.uniqueId, active)
    }
}
