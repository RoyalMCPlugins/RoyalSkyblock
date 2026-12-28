package com.mystipixel.royalskyblock.command;

import com.mystipixel.royalcommon.storage.DbExecutor;
import com.mystipixel.royalskyblock.RoyalSkyblockPlugin;
import com.mystipixel.royalskyblock.profile.Gamemode;
import com.mystipixel.royalskyblock.profile.Profile;
import com.mystipixel.royalskyblock.takeover.EcoMove;
import com.mystipixel.royalskyblock.takeover.EcoMoves;
import com.mystipixel.royalskyblock.takeover.TakeOver;
import org.bukkit.command.CommandSender;
import org.jetbrains.annotations.Nullable;

import java.util.Comparator;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * {@code /is admin ecodata <player> [move <key|all> [add|replace] [confirm]|cancel [all]]}: what a player still
 * has in eco under their own id, and moving it to a profile. See {@link EcoMoves}.
 */
final class EcoDataTool {

    private static final int VALUE_LENGTH = 60;

    private record View(@Nullable Profile profile, Map<String, EcoMoves.Line> lines, @Nullable EcoMove pending) {
    }

    /** @param key null when it can't be read */
    record Request(@Nullable String key, @Nullable EcoMove.Mode mode, boolean confirmed) {

        /** From {@code <key|all> [add|replace] [confirm]}. */
        static Request parse(String[] args) {
            Request unreadable = new Request(null, null, false);
            if (args.length == 0 || args.length > 3) {
                return unreadable;
            }
            EcoMove.Mode mode = null;
            boolean confirmed = false;
            for (int i = 1; i < args.length; i++) {
                String word = args[i].toLowerCase(Locale.ROOT);
                if (word.equals("confirm") && i == args.length - 1) {
                    confirmed = true;
                } else if (i == 1 && (word.equals("add") || word.equals("replace"))) {
                    mode = EcoMove.Mode.valueOf(word.toUpperCase(Locale.ROOT));
                } else {
                    return unreadable;
                }
            }
            String key = args[0].toLowerCase(Locale.ROOT);
            return key.equals("all") && mode != null ? unreadable : new Request(key, mode, confirmed);
        }
    }

    private final RoyalSkyblockPlugin plugin;
    private final Consumer<Runnable> onMain;
    private final Function<Throwable, String> errorText;

    EcoDataTool(RoyalSkyblockPlugin plugin, Consumer<Runnable> onMain, Function<Throwable, String> errorText) {
        this.plugin = plugin;
        this.onMain = onMain;
        this.errorText = errorText;
    }

    void run(CommandSender sender, UUID player, String name, String[] args) {
        EcoMoves moves = plugin.profiles().ecoMoves();
        DbExecutor db = plugin.db();
        if (moves == null || db == null) {
            say(sender, "unavailable");
            return;
        }
        String action = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        Request request = action.equals("move")
                ? Request.parse(java.util.Arrays.copyOfRange(args, 1, args.length)) : null;
        boolean all = args.length == 2 && args[1].equalsIgnoreCase("all");
        if (action.equals("cancel") && (args.length == 1 || all)) {
            db.submit("cancel moving eco data", () -> moves.cancel(player, all)).whenComplete((done, error) ->
                    onMain.accept(() -> {
                        if (error != null) {
                            failed(sender, error);
                            return;
                        }
                        if (done) {
                            log(sender, "called off moving eco data of " + name);
                        }
                        say(sender, done ? "cancelled" : "nothing-to-cancel", "player", name);
                    }));
            return;
        }
        if (args.length > 0 && (request == null || request.key() == null)) {
            say(sender, "usage");
            return;
        }
        db.submit("read eco data", () -> view(moves, player)).whenComplete((view, error) -> onMain.accept(() -> {
            if (error != null) {
                failed(sender, error);
            } else if (view.profile() == null) {
                say(sender, "no-profile", "player", name);
            } else if (request == null) {
                show(sender, name, view);
            } else {
                move(sender, moves, db, player, name, view, request);
            }
        }));
    }

    private View view(EcoMoves moves, UUID player) throws Exception {
        Profile profile = plugin.storage().getProfilesByOwner(player).stream()
                .filter(p -> p.gamemode() != Gamemode.IRONMAN && !plugin.profiles().isDeleting(p.id()))
                .min(Comparator.comparingLong(Profile::createdAt)).orElse(null);
        if (profile == null) {
            return new View(null, Map.of(), null);
        }
        TakeOver first = plugin.storage().findTakeOver(player);
        EcoMove pending = moves.pending(player);
        return new View(profile, moves.look(player, profile.id(), first, pending), pending);
    }

    private void show(CommandSender sender, String name, View view) {
        say(sender, view.lines().isEmpty() ? "none" : "header", "player", name, "profile", view.profile().name());
        view.lines().forEach((key, line) -> line(sender, key, line));
        if (view.pending() != null) {
            view.pending().steps().forEach((key, step) -> {
                if (step.open()) {
                    say(sender, "state-" + step.state().name().toLowerCase(Locale.ROOT), "key", key);
                }
            });
        }
        if (!view.lines().isEmpty()) {
            say(sender, "hint", "player", name);
        }
    }

    private void line(CommandSender sender, String key, EcoMoves.Line line) {
        say(sender, line.moved() == null ? "line" : "line-moved", "key", key, "own", text(line.own()),
                "there", text(line.profile()), "moved", line.moved() == null ? "" : line.moved());
    }

    private void move(CommandSender sender, EcoMoves moves, DbExecutor db, UUID player, String name, View view,
                      Request request) {
        Set<String> keys = new TreeSet<>();
        if (request.key().equals("all")) {
            view.lines().forEach((key, line) -> {
                if (line.profile() == null) {
                    keys.add(key);
                }
            });
        } else if (view.lines().containsKey(request.key())) {
            keys.add(request.key());
        }
        if (keys.isEmpty()) {
            say(sender, request.key().equals("all") ? "nothing-to-move-all" : "nothing-to-move",
                    "player", name, "key", request.key());
            return;
        }
        EcoMove.Mode mode = EcoMove.Mode.FILL;
        EcoMoves.Line only = view.lines().get(request.key());
        if (only != null && only.profile() != null) {
            if (request.mode() == null) {
                line(sender, request.key(), only);
                say(sender, "both", "player", name, "key", request.key());
                return;
            }
            if (request.mode() == EcoMove.Mode.ADD
                    && !(only.own() instanceof Number && only.profile() instanceof Number)) {
                say(sender, "not-a-number", "key", request.key());
                return;
            }
            mode = request.mode();
        }
        if (!request.confirmed()) {
            keys.forEach(key -> line(sender, key, view.lines().get(key)));
            say(sender, "confirm", "player", name, "profile", view.profile().name(), "command", "/is admin ecodata "
                    + name + " move " + request.key()
                    + (mode == EcoMove.Mode.FILL ? "" : " " + mode.name().toLowerCase(Locale.ROOT)) + " confirm");
            return;
        }
        EcoMove.Mode chosen = mode;
        db.submit("move eco data", () -> moves.ask(player, view.profile().id(), keys, chosen))
                .whenComplete((stored, error) -> onMain.accept(() -> {
                    if (error != null) {
                        failed(sender, error);
                        return;
                    }
                    if (stored) {
                        log(sender, "asked for moving " + keys + " of " + name + " to profile " + view.profile().id()
                                + " (" + chosen.name().toLowerCase(Locale.ROOT) + ")");
                    }
                    say(sender, stored ? "asked" : "busy", "player", name, "count", String.valueOf(keys.size()));
                }));
    }

    private static String text(@Nullable Object value) {
        String text = value == null ? "-" : String.valueOf(value);
        return text.length() <= VALUE_LENGTH ? text : text.substring(0, VALUE_LENGTH) + "…";
    }

    private void failed(CommandSender sender, Throwable error) {
        plugin.messages().sendPlain(sender, "admin.tools.unreadable", "error", errorText.apply(error));
    }

    private void log(CommandSender sender, String what) {
        plugin.getLogger().info("[admin] " + sender.getName() + " " + what + ".");
    }

    private void say(CommandSender sender, String key, String... placeholders) {
        plugin.messages().sendPlain(sender, "admin.ecodata." + key, placeholders);
    }
}
