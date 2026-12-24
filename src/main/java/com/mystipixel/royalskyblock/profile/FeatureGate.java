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
        String before = registered.putIfAbsent(type, name);
        if (before != null) {
            if (!before.equals(name)) {
                plugin.getLogger().warning(type.getName() + " is already gated as '" + before + "', so '" + name
                        + "' is ignored. Give the event a getFeature() to name the feature per event.");
            }
            return before.equals(name);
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
            Player actor = (Player) shape.player().invoke(event);
            String feature = registeredFeature;
            if (shape.feature() != null && shape.feature().invoke(event) instanceof String own && !own.isBlank()) {
                feature = own;
            }
            if (actor != null) {
                Verdict own = verdict(actor, feature);
                if (own.blocked()) {
                    ((Cancellable) event).setCancelled(true);
                    if (own.mode() == null) {
                        plugin.messages().send(actor, "profile.feature-loading");
                    } else {
                        plugin.messages().send(actor, "profile.blocked-feature", "gamemode", own.mode().key());
                    }
                    return;
                }
            }
            Player other = null;
            if (shape.other() != null) {
                Object value = shape.other().invoke(event);
                other = value instanceof Player online ? online
                        : value instanceof UUID id ? Bukkit.getPlayer(id) : null;
            }
            Verdict theirs = other == null ? ALLOWED : verdict(other, feature);
            if (theirs.blocked()) {
                ((Cancellable) event).setCancelled(true);
                if (actor != null && theirs.mode() == null) {
                    plugin.messages().send(actor, "profile.feature-loading");
                } else if (actor != null) {
                    plugin.messages().send(actor, "profile.blocked-feature-other",
                            "player", other.getName(), "gamemode", theirs.mode().key());
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            // an unreadable event is refused: letting it through would lift the rule without anyone noticing
            ((Cancellable) event).setCancelled(true);
            plugin.getLogger().log(Level.SEVERE, "Could not read " + event.getEventName()
                    + " for the gamemode feature check, so it was cancelled", e);
        }
    }

    /**
     * Whether the player's active profile blocks {@code feature}; also true while it is still loading, when
     * the answer isn't known yet. Sends nothing.
     */
    public boolean blocked(Player player, String feature) {
        return verdict(player, feature).blocked();
    }

    // mode is null when blocked only because the profile isn't loaded yet
    private record Verdict(boolean blocked, @Nullable Gamemode mode) {
    }

    private static final Verdict ALLOWED = new Verdict(false, null);

    private Verdict verdict(Player player, String feature) {
        ProfileManager profiles = plugin.profilesOrNull();
        if (feature == null || profiles == null || player.hasPermission("royalskyblock.gamemode.bypass")) {
            return ALLOWED;
        }
        Profile profile = profiles.cachedProfile(profiles.loadedActiveProfileId(player.getUniqueId()));
        if (profile == null) {
            return new Verdict(true, null);
        }
        return plugin.gamemodes().isFeatureBlocked(profile.gamemode(), feature)
                ? new Verdict(true, profile.gamemode()) : ALLOWED;
    }
}
