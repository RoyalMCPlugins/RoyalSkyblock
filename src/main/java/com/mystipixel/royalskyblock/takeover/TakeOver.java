package com.mystipixel.royalskyblock.takeover;

import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * What a player's first profile took over from the eco data they had before this plugin. Stored once everything has
 * reached the profile, and kept afterwards.
 *
 * @param profile the id their first profile gets
 * @param server  the server that did it, the only one that can reach the values it keeps locally
 * @param moved   the values, by key
 * @param plugins the plugins (key namespaces) that were there; what others had is still under the player's own id
 *                {@link EcoMoves#COPIED} among them: see there
 * @param done    whether the player's own values have been emptied too
 */
public record TakeOver(UUID player, UUID profile, String server, Map<String, Moved> moved, Set<String> plugins,
                       boolean done) {

    /**
     * @param text  the value as {@link ValueText} gives it
     * @param local whether eco keeps it on one server only
     * @param left  whether the player's own value had changed by then, so it was left there: a larger number still
     *              has {@code text} in it
     */
    public record Moved(String text, boolean local, boolean left) {

        public Moved(String text, boolean local) {
            this(text, local, false);
        }
    }

    public TakeOver withPlugins(Set<String> more) {
        Set<String> all = new TreeSet<>(plugins);
        all.addAll(more);
        return new TakeOver(player, profile, server, moved, all, done);
    }

    // once nothing of these is under the player's own id any more
    TakeOver without(Set<String> left) {
        Map<String, Moved> values = new LinkedHashMap<>(moved);
        values.replaceAll((key, value) -> left.contains(key) ? new Moved(value.text(), value.local()) : value);
        return new TakeOver(player, profile, server, values, plugins, done);
    }

    /** {@link #moved} as one text column. */
    public String movedText() {
        return moved.entrySet().stream()
                .map(e -> e.getKey() + (e.getValue().local() ? " L" : " S")
                        + (e.getValue().left() ? "+ " : " ") + Base64.getEncoder()
                        .encodeToString(e.getValue().text().getBytes(StandardCharsets.UTF_8)))
                .collect(Collectors.joining("\n"));
    }

    /** {@link #plugins} as one text column. */
    public String pluginsText() {
        return String.join(",", new TreeSet<>(plugins));
    }

    /** From the stored columns. Throws {@link IllegalArgumentException} for a text it can't read. */
    public static TakeOver read(UUID player, UUID profile, String server, @Nullable String moved,
                                @Nullable String plugins, boolean done) {
        Map<String, Moved> values = new LinkedHashMap<>();
        for (String line : moved == null || moved.isEmpty() ? new String[0] : moved.split("\n")) {
            String[] parts = line.split(" ", -1);
            if (parts.length != 3) {
                throw new IllegalArgumentException("not a stored value: " + line);
            }
            values.put(parts[0], new Moved(new String(Base64.getDecoder().decode(parts[2]), StandardCharsets.UTF_8),
                    parts[1].startsWith("L"), parts[1].endsWith("+")));
        }
        return new TakeOver(player, profile, server, values,
                plugins == null || plugins.isEmpty() ? Set.of() : Set.of(plugins.split(",")), done);
    }
}
