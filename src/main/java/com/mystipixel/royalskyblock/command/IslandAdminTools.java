package com.mystipixel.royalskyblock.command;

import com.mystipixel.royalcommon.storage.DbExecutor;
import com.mystipixel.royalskyblock.RoyalSkyblockPlugin;
import com.mystipixel.royalskyblock.api.IslandPreDeleteEvent;
import com.mystipixel.royalskyblock.bank.BankAccount;
import com.mystipixel.royalskyblock.bank.BankService;
import com.mystipixel.royalskyblock.bank.BankTxn;
import com.mystipixel.royalskyblock.data.StorageException;
import com.mystipixel.royalskyblock.island.Island;
import com.mystipixel.royalskyblock.message.Reason;
import com.mystipixel.royalskyblock.profile.Gamemode;
import com.mystipixel.royalskyblock.profile.Profile;
import com.mystipixel.royalskyblock.profile.ProfileManager;
import com.mystipixel.royalskyblock.profile.ProfileMember;
import com.mystipixel.royalskyblock.profile.SetAsideItems;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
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
 * {@code /is admin info|tp|delete|transfer|bank|items|ecodata <player>}: staff tools for a player's active profile, online or
 * not. Every change is written to the console with who made it. The caller has checked the permission.
 */
final class IslandAdminTools {

    static final List<String> ACTIONS = List.of("info", "tp", "delete", "transfer", "bank", "items", "ecodata");

    private static final int LEDGER_LINES = 10;
    private static final int ITEM_LINES = 40;

    private record Target(OfflinePlayer player, String name, Profile profile, @Nullable Island island,
                          double personal, double coop) {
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
                case "items" -> "admin.tools.usage-items";
                case "ecodata" -> "admin.ecodata.usage";
                default -> "admin.tools.usage-info";
            });
            return;
        }
        OfflinePlayer player = players.apply(args[2]);
        if (player == null || !player.hasPlayedBefore() && !player.isOnline()) {
            say(sender, "admin.trash.unknown-player", "player", args[2]);
            return;
        }
        String name = player.getName() != null ? player.getName() : args[2];
        String[] rest = Arrays.copyOfRange(args, 3, args.length);
        DbExecutor db = plugin.db();
        if (db == null) {
            return;
        }
        // read fresh every time: staff may be on another server than the player, and must not act on an old copy
        db.submit("staff " + action, () -> read(player, name)).whenComplete((target, error) -> onMain.accept(() -> {
            if (error != null) {
                say(sender, "admin.tools.unreadable", "error", errorText.apply(error));
            } else if (target == null) {
                say(sender, "admin.tools.no-profile", "player", name);
            } else {
                run(sender, action, target, rest);
            }
        }));
    }

    private void run(CommandSender sender, String action, Target target, String[] rest) {
        switch (action) {
            case "info" -> info(sender, target);
            case "tp" -> teleport(sender, target);
            case "delete" -> delete(sender, target, rest);
            case "transfer" -> transfer(sender, target, rest);
            case "bank" -> bank(sender, target, rest);
            case "items" -> items(sender, target, rest);
            case "ecodata" -> new EcoDataTool(plugin, onMain, errorText)
                    .run(sender, target.player().getUniqueId(), target.name(), rest);
            default -> throw new IllegalArgumentException(action);
        }
    }

    // database thread
    private @Nullable Target read(OfflinePlayer player, String name) {
        ProfileManager.StaffView view = plugin.profiles().staffView(player.getUniqueId());
        if (view == null) {
            return null;
        }
        Profile profile = view.profile();
        return new Target(player, name, profile, view.island(),
                stored(BankService.personalId(profile.id(), player.getUniqueId())),
                profile.gamemode() == Gamemode.COOP ? stored(BankService.coopId(profile.id())) : 0);
    }

    private double stored(String account) {
        BankAccount found = plugin.storage().getBankAccount(account);
        return found == null ? 0 : found.balance();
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
        showBalance(sender, target, false);
        if (profile.gamemode() == Gamemode.COOP) {
            showBalance(sender, target, true);
        }
    }

    private void showBalance(CommandSender sender, Target target, boolean coop) {
        say(sender, coop ? "admin.tools.info.bank-coop" : "admin.tools.info.bank-personal",
                "balance", plugin.bank().money(coop ? target.coop() : target.personal()));
    }

    private void teleport(CommandSender sender, Target target) {
        if (!(sender instanceof Player staff)) {
            plugin.messages().send(sender, "general.players-only");
            return;
        }
        if (noIsland(sender, target)) {
            return;
        }
        Island island = plugin.islands().getIsland(target.island().id());
        if (island == null) {
            say(sender, "admin.tools.no-island", "player", target.name());
            return;
        }
        plugin.islands().teleportToIsland(staff, island).whenComplete((ok, error) -> onMain.accept(() -> {
            if (error != null) {
                say(staff, "admin.tools.tp-failed", "error", errorText.apply(error));
            } else if (staff.getWorld().getName().equals(island.worldName())) {
                say(staff, "admin.tools.teleported", "player", target.name());
            }
            // else something refused the teleport and said why
        }));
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
            refused = plugin.profiles().transferAsStaff(target.profile(), rest[0]);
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
            ledger(sender, target, coop, account);
            return;
        }
        double amount = left.length == 2 && left[0].equalsIgnoreCase("set") ? parseAmount(left[1]) : -1;
        if (amount < 0) {
            say(sender, "admin.tools.usage-bank");
            return;
        }
        plugin.bank().setBalance(account, target.player().getUniqueId(), target.name(), amount, sender.getName())
                .whenComplete((change, error) -> onMain.accept(() -> {
                    if (error != null || !change.written()) {
                        say(sender, error == null && change.uncertain() ? "admin.tools.bank-uncertain"
                                : "admin.tools.bank-not-written");
                        return;
                    }
                    log(sender, "set the bank account " + account + " of " + target.name() + " from "
                            + change.before() + " to " + change.after());
                    say(sender, "admin.tools.bank-set", "player", target.name(),
                            "before", plugin.bank().money(change.before()), "after", plugin.bank().money(change.after()));
                }));
    }

    // what they carried from a time without this plugin, see SetAsideItems
    private void items(CommandSender sender, Target target, String[] rest) {
        boolean give = rest.length == 1 && rest[0].equalsIgnoreCase("give");
        if (rest.length > 0 && !give) {
            say(sender, "admin.tools.usage-items");
            return;
        }
        SetAsideItems aside = plugin.profiles().setAside();
        try {
            if (!give) {
                List<ItemStack> items = aside.stored(target.player().getUniqueId());
                say(sender, items.isEmpty() ? "admin.tools.items-none" : "admin.tools.items-header",
                        "player", target.name(), "count", String.valueOf(items.size()));
                for (ItemStack item : items.subList(0, Math.min(ITEM_LINES, items.size()))) {
                    say(sender, "admin.tools.items-line", "amount", String.valueOf(item.getAmount()), "item",
                            PlainTextComponentSerializer.plainText().serialize(item.effectiveName()));
                }
                if (items.size() > ITEM_LINES) {
                    say(sender, "admin.tools.items-more", "count", String.valueOf(items.size() - ITEM_LINES));
                }
                return;
            }
            Player online = Bukkit.getPlayer(target.player().getUniqueId());   // they may have relogged since
            if (online == null) {
                say(sender, "admin.tools.items-offline", "player", target.name());
                return;
            }
            SetAsideItems.Given given = aside.give(online);
            if (given.problem() != null) {
                say(sender, "admin.tools.failed", "error",
                        plugin.messages().raw(given.problem().key(), given.problem().placeholders()));
                return;
            }
            if (given.given() > 0) {
                log(sender, "handed " + target.name() + " " + given.given() + " item stack(s) that were put aside");
            }
            say(sender, given.given() + given.left() == 0 ? "admin.tools.items-none" : "admin.tools.items-given",
                    "player", target.name(), "count", String.valueOf(given.given()),
                    "left", String.valueOf(given.left()));
        } catch (StorageException e) {
            say(sender, "admin.tools.unreadable", "error", e.getMessage());
        }
    }

    private void ledger(CommandSender sender, Target target, boolean coop, String account) {
        showBalance(sender, target, coop);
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
