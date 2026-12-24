package com.mystipixel.royalskyblock.profile;

import com.mystipixel.royalskyblock.config.YamlFiles;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Loads the {@code gamemodes/<key>.yml} rulesets, one per {@link Gamemode}: display name, description,
 * icon, and the commands blocked on that mode (how Ironman disables trading).
 */
public final class GamemodeManager {

    /**
     * One gamemode's rules. {@code blockedFeatures} is null when the file has no {@code blocked-features}
     * list, as files written before it existed do: features then follow {@code blockedCommands}.
     * {@code pickupFromOthers} is false when players on the mode can't pick up what another profile dropped.
     */
    public record Ruleset(String displayName, String description, String icon, Set<String> blockedCommands,
                          @Nullable Set<String> blockedFeatures, boolean pickupFromOthers) {
    }

    // The command words that stand for a feature in a file with no blocked-features list.
    private static final Map<String, List<String>> FEATURE_COMMANDS = Map.of(
            "trade", List.of("trade"),
            "auctions", List.of("ah", "auction", "auctions", "auctionhouse", "royalauctions"),
            "bazaar", List.of("bazaar", "baz", "bz", "royalbazaar"));

    private final JavaPlugin plugin;
    private final Map<Gamemode, Ruleset> byMode = new ConcurrentHashMap<>();   // API callers read it off-thread

    private volatile boolean refusesForeignItems;

    public GamemodeManager(JavaPlugin plugin) {
        this.plugin = plugin;
        reload();
    }

    /**
     * Rereads every ruleset. A file that doesn't parse keeps the ruleset already loaded; at startup, with
     * none loaded, it falls back to the shipped file, so a typo never lifts a mode's blocked commands.
     */
    public void reload() {
        for (Gamemode mode : Gamemode.values()) {
            String path = "gamemodes/" + mode.key() + ".yml";
            File file = new File(plugin.getDataFolder(), path);
            if (!file.exists()) {
                plugin.saveResource(path, false);
            }
            FileConfiguration cfg;
            try {
                cfg = YamlFiles.load(file, path);
            } catch (YamlFiles.BadYamlException e) {
                Ruleset previous = byMode.get(mode);
                if (previous != null) {
                    plugin.getLogger().severe(e.getMessage() + ": keeping the " + mode.key()
                            + " rules already loaded until the file is fixed.");
                    continue;
                }
                cfg = shipped(path);
                plugin.getLogger().severe("!!! " + e.getMessage());
                plugin.getLogger().severe("!!! " + path + " is broken: using the SHIPPED " + mode.key()
                        + " rules instead (blocked commands: " + cfg.getStringList("blocked-commands")
                        + "). Fix the file and run /is reload.");
            }
            byMode.put(mode, parse(mode, cfg));
        }
        refusesForeignItems = byMode.values().stream().anyMatch(rules -> !rules.pickupFromOthers());
    }

    // the copy of a gamemode file inside the jar; empty if it isn't there
    private FileConfiguration shipped(String path) {
        InputStream in = plugin.getResource(path);
        if (in == null) {
            return new YamlConfiguration();
        }
        try (Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            return YamlFiles.load(reader, path);
        } catch (YamlFiles.BadYamlException | IOException e) {
            return new YamlConfiguration();
        }
    }

    static Ruleset parse(Gamemode mode, FileConfiguration cfg) {
        Set<String> blocked = new HashSet<>();
        for (String cmd : cfg.getStringList("blocked-commands")) {
            blocked.add(cmd.toLowerCase(Locale.ROOT));
        }
        Set<String> features = null;
        if (cfg.isSet("blocked-features")) {
            features = new HashSet<>();
            List<String> listed = cfg.isList("blocked-features") ? cfg.getStringList("blocked-features")
                    : List.of(cfg.getString("blocked-features", ""));   // one name without the list dash
            for (String feature : listed) {
                features.add(feature.strip().toLowerCase(Locale.ROOT));
            }
        }
        return new Ruleset(
                cfg.getString("display-name", mode.name()),
                cfg.getString("description", ""),
                cfg.getString("icon", "grass_block"),
                blocked,
                features,
                cfg.getBoolean("pickup-from-others", true));
    }

    public Ruleset ruleset(Gamemode mode) {
        return byMode.getOrDefault(mode, new Ruleset(mode.name(), "", "grass_block", Set.of(), null, true));
    }

    /** Whether any gamemode has {@code pickup-from-others: false}; dropped items are only marked then. */
    public boolean anyRefusesForeignItems() {
        return refusesForeignItems;
    }

    public String displayName(Gamemode mode) {
        return ruleset(mode).displayName();
    }

    /**
     * Whether {@code command} (the typed word, no slash) is blocked on {@code mode}. The word is also
     * checked without its namespace and resolved through the command map, so listing {@code ah} covers
     * {@code /royalauctions:ah} and every alias.
     */
    public boolean isBlocked(Gamemode mode, String command) {
        Set<String> blocked = ruleset(mode).blockedCommands();
        if (blocked.isEmpty()) {
            return false;
        }
        String word = command.toLowerCase(Locale.ROOT);
        int colon = word.indexOf(':');
        if (blocked.contains(word) || (colon >= 0 && blocked.contains(word.substring(colon + 1)))) {
            return true;
        }
        Command resolved = Bukkit.getCommandMap().getCommand(word);
        if (resolved == null) {
            return false;
        }
        if (blocked.contains(resolved.getName().toLowerCase(Locale.ROOT))) {
            return true;
        }
        for (String alias : resolved.getAliases()) {
            if (blocked.contains(alias.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether {@code feature} (for example {@code trade}, {@code auctions}, {@code bazaar.buy}) is blocked on
     * {@code mode}. Blocking a name blocks its dotted parts too. A file without a {@code blocked-features}
     * list blocks a feature when it blocks one of the feature's usual command words, so the rules an admin
     * wrote as commands keep their meaning.
     */
    public boolean isFeatureBlocked(Gamemode mode, String feature) {
        return featureBlocked(ruleset(mode), feature);
    }

    static boolean featureBlocked(Ruleset rules, String rawFeature) {
        String feature = rawFeature.strip().toLowerCase(Locale.ROOT);
        if (feature.isEmpty()) {
            return false;
        }
        Set<String> listed = rules.blockedFeatures();
        if (listed != null) {
            for (String name = feature; ; name = name.substring(0, name.lastIndexOf('.'))) {
                if (listed.contains(name)) {
                    return true;
                }
                if (name.indexOf('.') < 0) {
                    return false;
                }
            }
        }
        int dot = feature.indexOf('.');
        String root = dot < 0 ? feature : feature.substring(0, dot);
        for (String word : FEATURE_COMMANDS.getOrDefault(root, List.of(root))) {
            if (rules.blockedCommands().contains(word)) {
                return true;
            }
        }
        return false;
    }

    public List<Gamemode> modes() {
        return List.of(Gamemode.values());
    }
}
