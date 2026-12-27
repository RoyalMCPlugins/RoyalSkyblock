package com.mystipixel.royalskyblock.listener;

import com.mystipixel.royalskyblock.RoyalSkyblockPlugin;
import com.mystipixel.royalskyblock.data.StorageException;
import com.mystipixel.royalskyblock.profile.Gamemode;
import com.mystipixel.royalskyblock.profile.Profile;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.OfflinePlayer;
import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Applies a gamemode's blocked {@code pay} to both sides of a payment, however it is typed: {@code /pay},
 * {@code /ecobits pay} or {@code /coins pay}. A gamemode without {@code pay} in its {@code blocked-commands} has no
 * such rule.
 */
final class PayRule {

    private static final String PAY = "pay";
    private static final Set<String> CHAT = Set.of("msg", "tell", "w", "whisper", "m", "r", "reply", "pm", "dm", "me",
            "say", "mail");
    private static final Pattern PLAYER_NAME = Pattern.compile("[A-Za-z0-9_]{3,16}");

    /** A typed payment: the command word, who gets it, and whether {@code pay} is that word or a subcommand. */
    record Payment(String word, String receiver, boolean subcommand) {
    }

    private final RoyalSkyblockPlugin plugin;
    private final Server server;

    PayRule(RoyalSkyblockPlugin plugin, Server server) {
        this.plugin = plugin;
        this.server = server;
    }

    /** Whether this is a payment that the sender's or the receiver's gamemode rules out; if so, tells the sender. */
    boolean refuse(Player sender, String commandLine) {
        Payment payment = payment(commandLine);
        if (payment == null || !anyBlocks(payment)) {
            return false;
        }
        List<? extends OfflinePlayer> receivers = receivers(sender, payment);
        if (receivers.isEmpty()) {
            return false;   // nobody we know: the command says so itself
        }
        // the plain command word is checked for the sender before this
        if (payment.subcommand() && !bypasses(sender)) {
            Profile own = plugin.profiles().getActiveProfile(sender);
            if (own != null && blocks(own.gamemode(), payment)) {
                plugin.messages().send(sender, "profile.blocked-command", "gamemode", own.gamemode().key());
                return true;
            }
        }
        for (OfflinePlayer receiver : receivers) {
            Gamemode mode;
            Player online = server.getPlayer(receiver.getUniqueId());
            if (online != null) {
                if (bypasses(online)) {
                    continue;
                }
                Profile profile = plugin.profiles().cachedProfile(
                        plugin.profiles().loadedActiveProfileId(online.getUniqueId()));
                if (profile == null) {
                    plugin.messages().send(sender, "profile.feature-loading");
                    return true;
                }
                mode = profile.gamemode();
            } else {
                try {
                    mode = plugin.profiles().storedGamemode(receiver.getUniqueId());
                } catch (StorageException e) {
                    plugin.getLogger().warning("Could not check the profile of " + receiver.getUniqueId()
                            + " for a payment, so it was refused: " + e.getMessage());
                    plugin.messages().send(sender, "profile.feature-loading");
                    return true;
                }
            }
            if (mode != null && blocks(mode, payment)) {
                String name = receiver.getName();
                plugin.messages().send(sender, "profile.blocked-feature-other",
                        "player", name != null ? name : payment.receiver(), "gamemode", mode.key());
                return true;
            }
        }
        return false;
    }

    private static boolean bypasses(Player player) {
        return player.hasPermission("royalskyblock.gamemode.bypass");
    }

    private boolean anyBlocks(Payment payment) {
        for (Gamemode mode : Gamemode.values()) {
            if (blocks(mode, payment)) {
                return true;
            }
        }
        return false;
    }

    private boolean blocks(Gamemode mode, Payment payment) {
        return plugin.gamemodes().isBlocked(mode, payment.subcommand() ? PAY : payment.word());
    }

    @Nullable Payment payment(String commandLine) {
        String line = commandLine.strip();
        String[] words = (line.startsWith("/") ? line.substring(1) : line).split("\\s+");
        if (words.length >= 3 && isPay(words[0])) {
            return new Payment(words[0].toLowerCase(Locale.ROOT), words[1], false);
        }
        if (words.length >= 4 && words[1].equalsIgnoreCase(PAY) && !isChat(words[0])) {
            return new Payment(words[0].toLowerCase(Locale.ROOT), words[2], true);
        }
        return null;
    }

    private boolean isPay(String typed) {
        return names(typed).contains(PAY);
    }

    // "/r pay Alex 5 tomorrow" is a message
    private boolean isChat(String typed) {
        String word = typed.toLowerCase(Locale.ROOT);
        Command command = server.getCommandMap().getCommand(word);
        if (command instanceof PluginIdentifiableCommand owned && owned.getPlugin().getName().equals("EcoBits")) {
            return false;   // a currency may go by a short word too
        }
        return CHAT.contains(word.substring(word.indexOf(':') + 1))
                || command != null && CHAT.contains(command.getName().toLowerCase(Locale.ROOT));
    }

    private Set<String> names(String typed) {
        String word = typed.toLowerCase(Locale.ROOT);
        Set<String> names = new HashSet<>();
        names.add(word.substring(word.indexOf(':') + 1));
        Command command = server.getCommandMap().getCommand(word);
        if (command != null) {
            names.add(command.getName().toLowerCase(Locale.ROOT));
            command.getAliases().forEach(alias -> names.add(alias.toLowerCase(Locale.ROOT)));
        }
        return names;
    }

    // Who a pay command would find under that name. Economy plugins take an exact name, online or not; some also a
    // unique id, a part of an online name, or * for everyone.
    private List<? extends OfflinePlayer> receivers(Player sender, Payment payment) {
        String typed = payment.receiver();
        if (typed.equals("*") || typed.equals("**")) {
            return server.getOnlinePlayers().stream().filter(player -> !player.equals(sender)).toList();
        }
        OfflinePlayer found = find(typed, payment);
        List<? extends OfflinePlayer> matches = found != null ? List.of(found)
                : payment.subcommand() ? List.of() : similar(typed);
        return matches.stream().filter(match -> !match.getUniqueId().equals(sender.getUniqueId())).toList();
    }

    // Essentials also takes a part of a name or nickname, and picks one of these players
    private List<Player> similar(String typed) {
        List<Player> matches = server.matchPlayer(typed);
        if (!matches.isEmpty()) {
            return matches;
        }
        String part = typed.toLowerCase(Locale.ROOT);
        return server.getOnlinePlayers().stream().<Player>map(player -> player)
                .filter(player -> PlainTextComponentSerializer.plainText().serialize(player.displayName())
                        .toLowerCase(Locale.ROOT).contains(part)).toList();
    }

    private @Nullable OfflinePlayer find(String typed, Payment payment) {
        OfflinePlayer found = server.getPlayerExact(typed);
        if (found == null) {
            found = byId(typed);
        }
        if (found == null) {
            found = server.getOfflinePlayerIfCached(typed);
        }
        if (found != null || !(server.getCommandMap().getCommand(payment.word()) instanceof PluginIdentifiableCommand command)) {
            return found;
        }
        // The server's own list of names is short and forgets, so ask as the command itself is about to. For EcoBits
        // that can be a lookup at Mojang, which no other plugin is made to wait for.
        return switch (command.getPlugin().getName()) {
            case "EcoBits" -> PLAYER_NAME.matcher(typed).matches() ? server.getOfflinePlayer(typed) : null;
            case "Essentials" -> essentialsUser(command.getPlugin(), typed);
            default -> null;
        };
    }

    private @Nullable OfflinePlayer essentialsUser(Plugin essentials, String name) {
        try {
            Object user = essentials.getClass().getMethod("getOfflineUser", String.class).invoke(essentials, name);
            return user != null && user.getClass().getMethod("getUUID").invoke(user) instanceof UUID id
                    ? server.getOfflinePlayer(id) : null;
        } catch (ReflectiveOperationException | RuntimeException otherVersion) {
            return null;
        }
    }

    private @Nullable OfflinePlayer byId(String typed) {
        String id = typed.length() == 32
                ? typed.replaceFirst("(.{8})(.{4})(.{4})(.{4})(.{12})", "$1-$2-$3-$4-$5") : typed;
        if (id.length() != 36) {
            return null;
        }
        try {
            return server.getOfflinePlayer(UUID.fromString(id));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
