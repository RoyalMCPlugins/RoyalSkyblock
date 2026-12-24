package com.mystipixel.royalskyblock.api;

import com.mystipixel.royalskyblock.hooks.IslandMobProvider;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Registry where extensions announce mob and progression backends, placeholders and {@code /is}
 * subcommands, and where RoyalSkyblock looks them up.
 *
 * <p>Register from an extension's {@code onEnable}, which eco runs before the host's
 * {@code handleEnable}. The host's services don't exist yet at that point, so registering must
 * only hand over an object; anything needing {@code islands()}, {@code worlds()} or
 * {@code storage()} belongs in the extension's {@code onAfterLoad}.
 *
 * <p>Ids are matched case-insensitively against config values ({@code island-mobs.provider}).
 * Registering an id twice replaces the first, so a server owner's extension can override a
 * built-in one.
 */
public final class Integrations {

    private final Map<String, IslandMobProvider> mobProviders = new LinkedHashMap<>();
    private final Map<String, ProgressionProvider> progression = new LinkedHashMap<>();
    // read off the main thread by scoreboard plugins
    private final Map<String, Function<OfflinePlayer, String>> placeholders = new ConcurrentHashMap<>();
    private final Map<String, ExtensionSubcommand> subcommands = new LinkedHashMap<>();

    /**
     * An {@code /is} subcommand an extension added.
     *
     * @param description its text in {@code /is help}, asked each time so a reload can change it
     * @param handler     gets the player and the arguments after the subcommand's own name
     */
    public record ExtensionSubcommand(String name, Supplier<String> description,
                                      BiConsumer<Player, String[]> handler) {
    }

    private static String key(String id) {
        return id == null ? "" : id.trim().toLowerCase(Locale.ROOT);
    }

    /** Register a mob backend. Keyed on the provider's own {@link IslandMobProvider#id()}. */
    public void registerMobProvider(IslandMobProvider provider) {
        mobProviders.put(key(provider.id()), provider);
    }

    /** The mob backend with this id, or null if nothing registered one. */
    public @Nullable IslandMobProvider mobProvider(String id) {
        return mobProviders.get(key(id));
    }

    /** Every registered mob backend id, in registration order. */
    public Collection<String> mobProviderIds() {
        return List.copyOf(mobProviders.keySet());
    }

    /** Register a skills/stats backend. Keyed on the provider's own {@link ProgressionProvider#id()}. */
    public void registerProgressionProvider(ProgressionProvider provider) {
        progression.put(key(provider.id()), provider);
    }

    /** The progression backend with this id, or null if nothing registered one. */
    public @Nullable ProgressionProvider progressionProvider(String id) {
        return progression.get(key(id));
    }

    /**
     * The first registered progression backend that reports itself usable, or null if there is none.
     * For callers that want whatever skills plugin the server runs rather than a named one.
     */
    public @Nullable ProgressionProvider anyProgressionProvider() {
        for (ProgressionProvider provider : progression.values()) {
            if (provider.available()) {
                return provider;
            }
        }
        return null;
    }

    /** Every registered progression backend id, in registration order. */
    public Collection<String> progressionProviderIds() {
        return List.copyOf(progression.keySet());
    }

    /**
     * Add the placeholder {@code %royalskyblock_<id>%}, for PlaceholderAPI and eco configs. An id RoyalSkyblock
     * already uses keeps its own meaning. The resolver may be asked off the main thread and many times a second,
     * so answer from memory; null reads as empty. One registered after {@code onEnable} is not known to eco.
     */
    public void registerPlaceholder(String id, Function<OfflinePlayer, String> resolver) {
        placeholders.put(key(id), resolver);
    }

    /** The resolver an extension registered for this placeholder id, or null if there is none. */
    public @Nullable Function<OfflinePlayer, String> placeholder(String id) {
        return placeholders.get(key(id));
    }

    /** Every placeholder id extensions registered. */
    public Collection<String> placeholderIds() {
        return List.copyOf(placeholders.keySet());
    }

    /**
     * Add {@code /is <name>}, for players with {@code royalskyblock.use}, listed in tab completion and
     * {@code /is help}. A name RoyalSkyblock already uses is refused with a warning. Must be called from
     * {@code onEnable}: the command is built right after it.
     */
    public void registerSubcommand(String name, Supplier<String> description, BiConsumer<Player, String[]> handler) {
        subcommands.put(key(name), new ExtensionSubcommand(key(name), description, handler));
    }

    /** Every subcommand extensions registered, in registration order. */
    public Collection<ExtensionSubcommand> subcommands() {
        return List.copyOf(subcommands.values());
    }
}
