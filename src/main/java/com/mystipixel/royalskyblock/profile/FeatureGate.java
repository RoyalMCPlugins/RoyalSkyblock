package com.mystipixel.royalskyblock.profile;

import com.mystipixel.royalskyblock.RoyalSkyblockPlugin;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/**
 * Enforces a gamemode's {@code blocked-features} (how Ironman is kept out of trading, the auction house and
 * the bazaar). Other plugins fire their own cancellable event wherever a feature starts and register its
 * class here once; this cancels it when the acting player's active profile, or the other party's, blocks
 * the feature. Registration goes through {@code RoyalSkyblockApi.gate}.
 */
public final class FeatureGate {

    // How to read one registered event class.
    record Shape(Method player, @Nullable Method other, @Nullable Method feature) {
    }

    private final RoyalSkyblockPlugin plugin;
    private final Listener owner = new Listener() {
    };
    private final Map<Class<?>, String> registered = new ConcurrentHashMap<>();

    public FeatureGate(RoyalSkyblockPlugin plugin) {
        this.plugin = plugin;
    }

    /**
     * Start gating {@code type} as {@code feature}. False, with a console line saying why, when the class
     * does not fit: it must be cancellable and have a public {@code getPlayer()} returning a player.
     */
    public boolean register(Class<? extends Event> type, String feature) {
        if (type == null || feature == null || feature.isBlank()) {
            return false;
        }
        String name = feature.strip().toLowerCase(Locale.ROOT);
        Shape shape = shapeOf(type);
        if (shape == null) {
            plugin.getLogger().warning("Cannot gate " + type.getName() + " as '" + name + "': it must implement"
                    + " Cancellable and have a public getPlayer() that returns a Player.");
            return false;
        }
        if (registered.putIfAbsent(type, name) != null) {
            return true;
        }
        try {
            Bukkit.getPluginManager().registerEvent(type, owner, EventPriority.LOW, (listener, event) -> {
                if (type.isInstance(event)) {
                    handle(event, shape, name);
                }
            }, plugin, true);
        } catch (RuntimeException e) {
            registered.remove(type);
            plugin.getLogger().warning("Cannot gate " + type.getName() + " as '" + name + "': " + e.getMessage());
            return false;
        }
        return true;
    }

    static @Nullable Shape shapeOf(Class<?> type) {
        if (!Cancellable.class.isAssignableFrom(type) || !Modifier.isPublic(type.getModifiers())) {
            return null;
        }
        Method player = getter(type, "getPlayer");
        if (player == null || !Player.class.isAssignableFrom(player.getReturnType())) {
            return null;
        }
        Method other = getter(type, "getOtherPlayer");
        if (other == null || !Player.class.isAssignableFrom(other.getReturnType())) {
            other = getter(type, "getOtherPlayerId");
            if (other != null && other.getReturnType() != UUID.class) {
                other = null;
            }
        }
        Method feature = getter(type, "getFeature");
        if (feature != null && feature.getReturnType() != String.class) {
            feature = null;
        }
        return new Shape(player, other, feature);
    }

    private static @Nullable Method getter(Class<?> type, String name) {
        try {
            Method method = type.getMethod(name);
            return Modifier.isStatic(method.getModifiers()) ? null : method;
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    private void handle(Event event, Shape shape, String registeredFeature) {
        try {
            if (!(shape.player().invoke(event) instanceof Player actor)) {
                return;
            }
            String feature = registeredFeature;
            if (shape.feature() != null && shape.feature().invoke(event) instanceof String own && !own.isBlank()) {
                feature = own;
            }
            Gamemode blocking = blockingMode(actor, feature);
            if (blocking != null) {
                ((Cancellable) event).setCancelled(true);
                plugin.messages().send(actor, "profile.blocked-feature", "gamemode", blocking.key());
                return;
            }
            Player other = null;
            if (shape.other() != null) {
                Object value = shape.other().invoke(event);
                other = value instanceof Player online ? online
                        : value instanceof UUID id ? Bukkit.getPlayer(id) : null;
            }
            Gamemode theirs = other == null ? null : blockingMode(other, feature);
            if (theirs != null) {
                ((Cancellable) event).setCancelled(true);
                plugin.messages().send(actor, "profile.blocked-feature-other",
                        "player", other.getName(), "gamemode", theirs.key());
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            // an unreadable event is refused: letting it through would lift the rule without anyone noticing
            ((Cancellable) event).setCancelled(true);
            plugin.getLogger().log(Level.SEVERE, "Could not read " + event.getEventName()
                    + " for the gamemode feature check, so it was cancelled", e);
        }
    }

    /** Whether the player's loaded active profile blocks {@code feature}. Sends nothing. */
    public boolean blocked(Player player, String feature) {
        return blockingMode(player, feature) != null;
    }

    // the gamemode that blocks it, or null when it is allowed
    private @Nullable Gamemode blockingMode(Player player, String feature) {
        if (feature == null || player.hasPermission("royalskyblock.gamemode.bypass")) {
            return null;
        }
        ProfileManager profiles = plugin.profilesOrNull();
        if (profiles == null) {
            return null;
        }
        Profile profile = profiles.cachedProfile(profiles.loadedActiveProfileId(player.getUniqueId()));
        if (profile == null || !plugin.gamemodes().isFeatureBlocked(profile.gamemode(), feature)) {
            return null;
        }
        return profile.gamemode();
    }
}
