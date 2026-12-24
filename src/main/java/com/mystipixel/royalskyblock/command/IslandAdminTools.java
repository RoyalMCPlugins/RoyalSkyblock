package com.mystipixel.royalskyblock.command;

import com.mystipixel.royalskyblock.RoyalSkyblockPlugin;
import com.mystipixel.royalskyblock.api.IslandPreDeleteEvent;
import com.mystipixel.royalskyblock.bank.BankService;
import com.mystipixel.royalskyblock.bank.BankTxn;
import com.mystipixel.royalskyblock.data.StorageException;
import com.mystipixel.royalskyblock.island.Island;
import com.mystipixel.royalskyblock.message.Reason;
import com.mystipixel.royalskyblock.profile.Gamemode;
import com.mystipixel.royalskyblock.profile.Profile;
import com.mystipixel.royalskyblock.profile.ProfileMember;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * {@code /is admin info|tp|delete|transfer|bank <player>}: staff tools for a player's active profile, online or
 * not. Every change is written to the console with who made it. The caller has checked the permission.
 */
final class IslandAdminTools {

    static final List<String> ACTIONS = List.of("info", "tp", "delete", "transfer", "bank");

    private static final int LEDGER_LINES = 10;

    private record Target(OfflinePlayer player, String name, Profile profile, @Nullable Island island) {
    }

    private final RoyalSkyblockPlugin plugin;
    private final Function<String, OfflinePlayer> players;
    private final Consumer<Runnable> onMain;
    private final Function<Throwable, String> errorText;

    IslandAdminTools(RoyalSkyblockPlugin plugin, Function<String, OfflinePlayer> players, Consumer<Runnable> onMain,
                     Function<Throwable, String> errorText) {
        this.plugin = plugin;
        this.players = players;
        this.onMain = onMain;
        this.errorText = errorText;
    }

    void run(CommandSender sender, String[] args) {
        String action = args[1].toLowerCase(Locale.ROOT);
        if (args.length < 3) {
            say(sender, switch (action) {
                case "tp" -> "admin.tools.usage-tp";
                case "delete" -> "admin.tools.usage-delete";
                case "transfer" -> "admin.tools.usage-transfer";
                case "bank" -> "admin.tools.usage-bank";
                default -> "admin.tools.usage-info";
            });
            return;
        }
        Target target;
        try {
            target = target(sender, args[2]);
        } catch (StorageException e) {
            say(sender, "admin.tools.unreadable", "error", String.valueOf(e.getMessage()));
            return;
        }
        if (target == null) {
            return;
        }
        String[] rest = Arrays.copyOfRange(args, 3, args.length);
        switch (action) {
            case "info" -> info(sender, target);
            case "tp" -> teleport(sender, target);
            case "delete" -> delete(sender, target, rest);
            case "transfer" -> transfer(sender, target, rest);
            case "bank" -> bank(sender, target, rest);
            default -> throw new IllegalArgumentException(action);
        }
    }

    private @Nullable Target target(CommandSender sender, String name) {
        OfflinePlayer player = players.apply(name);
        if (player == null || !player.hasPlayedBefore() && !player.isOnline()) {
            say(sender, "admin.trash.unknown-player", "player", name);
            return null;
        }
        UUID active = plugin.profiles().getActiveProfileId(player.getUniqueId());
        Profile profile = active == null ? null : plugin.profiles().getProfile(active);
        if (profile == null) {
            say(sender, "admin.tools.no-profile", "player", name);
            return null;
        }
        String known = player.getName() != null ? player.getName() : name;
        return new Target(player, known, profile, plugin.islands().getIslandByProfileFresh(active));
    }

    private void info(CommandSender sender, Target target) {
        Profile profile = target.profile();
        say(sender, "admin.tools.info.header", "player", target.name(), "profile", profile.name(),
                "gamemode", profile.gamemode().key());
        say(sender, "admin.tools.info.members", "members", profile.members().stream()
                .map(member -> member.name() + " (" + plugin.messages().raw("format.role."
                        + member.role().name().toLowerCase(Locale.ROOT).replace('_', '-')) + ")")
                .collect(Collectors.joining(", ")));
        Island island = target.island();
        if (island == null) {
            say(sender, "admin.tools.info.no-island");
        } else {
            say(sender, "admin.tools.info.island", "level", String.valueOf((long) Math.floor(island.level())),
                    "radius", String.valueOf(island.radius()), "world", island.worldName(),
                    "loaded", plugin.messages().raw(plugin.worlds().isLoaded(island.worldName())
                            ? "admin.tools.info.loaded" : "admin.tools.info.not-loaded"));
            if (!island.upgrades().isEmpty()) {
                say(sender, "admin.tools.info.upgrades", "upgrades", island.upgrades().entrySet().stream()
                        .map(tier -> tier.getKey() + " " + tier.getValue()).collect(Collectors.joining(", ")));
            }
        }
        showBalance(sender, false, BankService.personalId(profile.id(), target.player().getUniqueId()));
        if (profile.gamemode() == Gamemode.COOP) {
            showBalance(sender, true, BankService.coopId(profile.id()));
        }
    }

    private void showBalance(CommandSender sender, boolean coop, String accountId) {
        String text;
        try {
            text = plugin.bank().money(plugin.bank().balance(accountId));
        } catch (StorageException e) {
            text = "?";
        }
        say(sender, coop ? "admin.tools.info.bank-coop" : "admin.tools.info.bank-personal", "balance", text);
    }

    private void teleport(CommandSender sender, Target target) {
        if (!(sender instanceof Player staff)) {
            plugin.messages().send(sender, "general.players-only");
            return;
        }
        if (noIsland(sender, target)) {
            return;
        }
        plugin.islands().teleportToIsland(staff, target.island()).whenComplete((ok, error) -> onMain.accept(() ->
                say(staff, error == null ? "admin.tools.teleported" : "admin.tools.failed",
                        "player", target.name(), "error", error == null ? "" : errorText.apply(error))));
    }

    private void delete(CommandSender sender, Target target, String[] rest) {
        if (noIsland(sender, target)) {
            return;
        }
        if (rest.length == 0 || !rest[0].equalsIgnoreCase("confirm")) {
            say(sender, "admin.tools.delete-confirm", "player", target.name(), "profile", target.profile().name(),
                    "members", String.valueOf(target.profile().memberCount()));
            return;
        }
        UUID actor = sender instanceof Player staff ? staff.getUniqueId() : null;
        plugin.islands().deleteIsland(target.island().id(), IslandPreDeleteEvent.Cause.ADMIN, actor)
                .whenComplete((ignored, error) -> onMain.accept(() -> {
                    if (error != null) {
                        say(sender, "admin.tools.failed", "error", errorText.apply(error));
                        return;
                    }
                    log(sender, "deleted the island " + target.island().id() + " of " + target.name() + " (it is in the trash)");
                    say(sender, "admin.tools.deleted", "player", target.name());
                }));
    }

    private void transfer(CommandSender sender, Target target, String[] rest) {
        if (rest.length == 0) {
            say(sender, "admin.tools.usage-transfer");
            return;
        }
        ProfileMember before = target.profile().member(target.profile().owner());
        Reason refused;
        try {
            refused = plugin.profiles().transferOwnership(target.profile(), rest[0]);
        } catch (StorageException e) {
            say(sender, "admin.tools.unreadable", "error", String.valueOf(e.getMessage()));
            return;
        }
        if (refused != null) {
            say(sender, "admin.tools.failed", "error", plugin.messages().raw(refused));
            return;
        }
        log(sender, "made " + rest[0] + " the owner of the coop " + target.profile().id() + " instead of "
                + (before == null ? target.profile().owner() : before.name()));
        say(sender, "admin.tools.transferred", "player", rest[0], "profile", target.profile().name());
    }

    // bank <player> [personal|coop] [set <amount>]
    private void bank(CommandSender sender, Target target, String[] rest) {
        boolean coop = rest.length > 0 && rest[0].equalsIgnoreCase("coop");
        String[] left = coop || rest.length > 0 && rest[0].equalsIgnoreCase("personal")
                ? Arrays.copyOfRange(rest, 1, rest.length) : rest;
        if (coop && target.profile().gamemode() != Gamemode.COOP) {
            say(sender, "admin.tools.failed", "error", plugin.messages().raw("admin.tools.not-coop"));
            return;
        }
        String account = coop ? BankService.coopId(target.profile().id())
                : BankService.personalId(target.profile().id(), target.player().getUniqueId());
        if (left.length == 0) {
            ledger(sender, coop, account);
            return;
        }
        double amount = left.length == 2 && left[0].equalsIgnoreCase("set") ? parseAmount(left[1]) : -1;
        if (amount < 0) {
            say(sender, "admin.tools.usage-bank");
            return;
        }
        plugin.bank().setBalance(account, target.player().getUniqueId(), target.name(), amount, sender.getName())
                .whenComplete((before, error) -> onMain.accept(() -> {
                    if (error != null || before == null || before < 0) {
                        say(sender, "admin.tools.failed", "error", plugin.messages().raw("admin.tools.bank-not-written"));
                        return;
                    }
                    log(sender, "set the bank account " + account + " of " + target.name() + " from " + before + " to " + amount);
                    say(sender, "admin.tools.bank-set", "player", target.name(),
                            "before", plugin.bank().money(before), "after", plugin.bank().money(amount));
                }));
    }

    private void ledger(CommandSender sender, boolean coop, String account) {
        showBalance(sender, coop, account);
        var db = plugin.db();
        if (db == null) {
            return;
        }
        db.submit("read ledger", () -> plugin.bank().transactions(account, LEDGER_LINES)).whenComplete((rows, error) ->
                onMain.accept(() -> {
                    if (error != null) {
                        say(sender, "admin.tools.unreadable", "error", errorText.apply(error));
                        return;
                    }
                    DateTimeFormatter format = DateTimeFormatter.ofPattern(plugin.messages().raw("admin.trash.date-format"))
                            .withZone(ZoneId.systemDefault());
                    for (BankTxn row : rows) {
                        say(sender, "admin.tools.ledger-line", "date", format.format(Instant.ofEpochSecond(row.timestamp())),
                                "type", row.type(), "amount", plugin.bank().money(row.amount()),
                                "balance", plugin.bank().money(row.balanceAfter()), "note", row.note() == null ? "" : row.note());
                    }
                }));
    }

    /** A plain non-negative amount ("5000", "5,000.50"), or -1. */
    static double parseAmount(String text) {
        if (!text.matches("\\d{1,3}(,\\d{3})*(\\.\\d+)?|\\d{1,15}(\\.\\d+)?")) {
            return -1;
        }
        double amount = Double.parseDouble(text.replace(",", ""));
        return amount <= 1e15 ? amount : -1;
    }

    private boolean noIsland(CommandSender sender, Target target) {
        if (target.island() != null) {
            return false;
        }
        say(sender, "admin.tools.no-island", "player", target.name());
        return true;
    }

    private void log(CommandSender sender, String what) {
        plugin.getLogger().info("[admin] " + sender.getName() + " " + what + ".");
    }

    private void say(CommandSender sender, String key, String... placeholders) {
        plugin.messages().sendPlain(sender, key, placeholders);
    }
}
