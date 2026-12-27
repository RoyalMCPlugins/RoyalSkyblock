# Making your plugin work per profile

This is for developers of other plugins. Every call and event is described in the README under [API for other
plugins](README.md#api-for-other-plugins); this guide shows how to use them together.

On a RoyalSkyblock server a player can have several profiles: solo, coop and Ironman. Each is a fresh start. If your
plugin saves something for a player, it should belong to the profile they are on, or progress and items leak from one
profile to another.

Without RoyalSkyblock nothing changes: your plugin keeps working per player, and there is nothing to set up.

## What RoyalSkyblock already does

These change with the profile by themselves:

- inventory, ender chest, XP, health and hunger
- data that eco plugins keep in eco's player data (EcoSkills levels, EcoBits currencies and so on)
- the Vault balance, but only when the economy keeps it in eco's player data, as EcoBits does. With any other economy
  a player has one balance for all profiles

These do not, so they are up to you:

- your own files and tables, and anything you keep in memory by player UUID
- the player's `PersistentDataContainer`, scoreboard tags, vanilla statistics and advancements

Some things should stay with the person: votes from vote sites, punishments and reports, "do not disturb" settings,
and rewards meant once per person that anyone could collect again by making a new profile.

## The rules

1. The key is **player and profile**, never the profile alone. Coop members share the island; each has their own
   things.
2. "No profile yet" means wait. A profile is still loading for a moment after joining. Never use the per-player data
   instead.
3. Remember the key when something starts, and use that same key when it finishes. The player may have switched in
   between.
4. Only give items or money while the player is online and on the profile it belongs to. Otherwise save it as owed.
5. If RoyalSkyblock was there before and is not running now, keep profile data closed until it is back.

## 1. Set up

Add RoyalSkyblock as an optional dependency in `plugin.yml`, so it starts before you:

```yaml
softdepend: [RoyalSkyblock]
```

There is no Maven repository. Download the jar from the
[releases](https://github.com/RoyalMCPlugins/RoyalSkyblock/releases) and compile against it, for example with Gradle.
Don't put it inside your own jar.

```kotlin
dependencies {
    compileOnly(files("libs/RoyalSkyblock-2026.52.2.jar"))
}
```

The API needs Java 25, like Paper 26.2. This guide needs RoyalSkyblock 2026.52.2 or newer; treat an older one as "not
running", as the example below does. Use only the package `com.mystipixel.royalskyblock.api`; everything else can
change without notice.

## 2. Ask whose data to use

One small interface keeps RoyalSkyblock out of the rest of your plugin.

```java
package example;

import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;

/** Which of a player's data is in use. */
public interface ProfileScope {

    /** The key without RoyalSkyblock. */
    String ACCOUNT = "account";

    /** The profile key, or null for "not now": still loading, or RoyalSkyblock is not running. */
    String keyOf(Player player);

    static ProfileScope choose(JavaPlugin plugin) {
        Plugin skyblock = plugin.getServer().getPluginManager().getPlugin("RoyalSkyblock");
        File seen = new File(plugin.getDataFolder(), "per-profile.txt");
        if (skyblock != null && skyblock.isEnabled() && SkyblockScope.supported()) {
            try {
                plugin.getDataFolder().mkdirs();
                seen.createNewFile();
            } catch (IOException e) {
                plugin.getLogger().severe("Could not write " + seen + ", so player data stays closed: " + e.getMessage());
                return player -> null;
            }
            return new SkyblockScope();
        }
        if (skyblock != null || seen.exists()) {
            plugin.getLogger().severe("Player data here belongs to RoyalSkyblock profiles, but RoyalSkyblock is not running or too old."
                    + " It stays closed until RoyalSkyblock is back. If you removed RoyalSkyblock for good, delete " + seen + ".");
            return player -> null;
        }
        return player -> ACCOUNT;
    }
}
```

```java
package example;

import com.mystipixel.royalskyblock.api.RoyalSkyblockApi;
import org.bukkit.entity.Player;

import java.util.UUID;

/** Only loaded when RoyalSkyblock is running. */
final class SkyblockScope implements ProfileScope {

    @Override
    public String keyOf(Player player) {
        UUID profile = RoyalSkyblockApi.activeProfileId(player.getUniqueId());
        return profile == null ? null : profile.toString();
    }

    /** False on a RoyalSkyblock older than 2026.52.2. */
    static boolean supported() {
        try {
            RoyalSkyblockApi.class.getMethod("profileNote", UUID.class, String.class);
            return true;
        } catch (NoSuchMethodException e) {
            return false;
        }
    }
}
```

`activeProfileId` answers from memory, so you can call it as often as you like. It is null for offline players.

Why the file? If RoyalSkyblock fails to start once, a player's inventory and your data would no longer belong
together. So your plugin waits instead of falling back to per-player data. Keep the file on each server, also when
servers share a database: a server that never had RoyalSkyblock simply goes on per player.

If your plugin already saved per profile before you added this file, there is one more case: the file is missing, but
your data has profile rows and the folder `plugins/RoyalSkyblock` exists. Treat that as "seen" too.

## 3. Store it by player and profile

```sql
CREATE TABLE IF NOT EXISTS mined (
    player  CHAR(36)    NOT NULL,
    profile VARCHAR(36) NOT NULL,
    block   VARCHAR(64) NOT NULL,
    amount  BIGINT      NOT NULL,
    PRIMARY KEY (player, profile, block)
);
```

The profile is a profile id or `account`. A profile's id never changes and is never used again.

## 4. Load on join and on every switch

`ProfileSwitchEvent` fires after a switch, and also once after joining (`isJoin()`). So with RoyalSkyblock you load
there, and without it in `PlayerJoinEvent`. If your plugin can start while players are online, treat them in
`onEnable` as if they had just joined. Loading takes time, so check that the player is still on that profile when the
answer arrives, and that it is the answer to your latest question.

```java
package example;

import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;

/** What is loaded for the players online. Main thread. */
public final class MinedCache {

    /** Your database. */
    public interface Store {
        CompletableFuture<Map<String, Long>> load(UUID player, String profile);

        /** Must run after the calls before it, so a later load sees it. */
        CompletableFuture<Void> add(UUID player, String profile, String block, long amount);
    }

    private record Loaded(String profile, Map<String, Long> amounts) {
    }

    private final JavaPlugin plugin;
    private final ProfileScope scope;
    private final Store store;
    private final Map<UUID, Loaded> loaded = new HashMap<>();
    private final Map<UUID, Integer> latest = new HashMap<>();

    public MinedCache(JavaPlugin plugin, ProfileScope scope, Store store) {
        this.plugin = plugin;
        this.scope = scope;
        this.store = store;
    }

    public void load(Player player) {
        UUID id = player.getUniqueId();
        int number = latest.merge(id, 1, Integer::sum);   // an answer to an earlier load is ignored
        loaded.remove(id);
        String profile = scope.keyOf(player);
        if (profile == null) {
            return;
        }
        store.load(id, profile).whenComplete((amounts, error) -> plugin.getServer().getScheduler().runTask(plugin, () -> {
            Player now = plugin.getServer().getPlayer(id);   // they may have left and joined again
            if (error != null) {
                plugin.getLogger().log(Level.SEVERE, "Could not load " + player.getName() + ", nothing counts until the next switch", error);
            } else if (now != null && latest.getOrDefault(id, 0) == number && profile.equals(scope.keyOf(now))) {
                loaded.put(id, new Loaded(profile, new HashMap<>(amounts)));
            }
        }));
    }

    /** False while nothing is loaded; don't count anything then. */
    public boolean add(Player player, String block, long amount) {
        Loaded data = loaded.get(player.getUniqueId());
        if (data == null || !data.profile().equals(scope.keyOf(player))) {
            return false;
        }
        data.amounts().merge(block, amount, Long::sum);
        store.add(player.getUniqueId(), data.profile(), block, amount)   // the key it was loaded with
                .exceptionally(error -> {
                    plugin.getLogger().log(Level.SEVERE, "Could not save " + amount + " " + block + " for " + player.getName(), error);
                    return null;
                });
        return true;
    }

    /** Nothing is in use for this player until the next load. Also call it when they quit. */
    public void forget(UUID player) {
        latest.merge(player, 1, Integer::sum);
        loaded.remove(player);
    }
}
```

```java
package example;

import com.mystipixel.royalskyblock.api.ProfileSwitchEvent;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;

/** Register this only when RoyalSkyblock is running. Section 9 has a version that also moves old data. */
final class SkyblockLoads implements Listener {

    private final MinedCache cache;

    SkyblockLoads(MinedCache cache) {
        this.cache = cache;
    }

    @EventHandler
    public void onSwitch(ProfileSwitchEvent event) {
        cache.load(event.getPlayer());
    }
}
```

## 5. Before a switch

`ProfilePreSwitchEvent` fires while the old profile is still active. The order is: this event, open menus are closed,
the old profile is saved, the new one is loaded, `ProfileSwitchEvent`.

- Items you put back in this event, or when your menu closes, stay on the old profile. Items you give back a tick
  later land on the new one.
- If you are waiting for a database answer that will give or take something, cancel the event. Keep it short; the
  player simply tries again.
- With `getCause()` `SERVER_CHANGE` the player is going to another server. The profile stays the same and no
  `ProfileSwitchEvent` follows here, even if they end up staying. So don't unload anything in this event.
- A forced switch can't be cancelled, for example when a player is kicked from a coop.

```java
package example;

import com.mystipixel.royalskyblock.api.ProfilePreSwitchEvent;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;

import java.util.function.Consumer;
import java.util.function.Predicate;

final class SkyblockLeaving implements Listener {

    private final Predicate<Player> busy;
    private final Consumer<Player> handBack;

    SkyblockLeaving(Predicate<Player> busy, Consumer<Player> handBack) {
        this.busy = busy;
        this.handBack = handBack;
    }

    @EventHandler
    public void onLeaving(ProfilePreSwitchEvent event) {
        Player player = event.getPlayer();
        if (busy.test(player) && !event.isForced()) {
            event.setDenyMessage("&cYour purchase is still being saved. Try again in a moment.");
            event.setCancelled(true);
            return;
        }
        handBack.accept(player);   // now, not in a later tick
    }
}
```

After a forced switch, a late answer still belongs to the old profile. Undo it there, or save it as owed to that
profile.

## 6. Items and money

Before you hand something over, check that the player is on the right profile. If not, keep it and try again on
`ProfileSwitchEvent`.

```java
package example;

import net.milkbowl.vault.economy.Economy;
import org.bukkit.entity.Player;

public final class Payouts {

    /** Somewhere on disk: money waiting for a player's profile. */
    public interface Owed {
        void save(java.util.UUID player, String profile, double amount);
    }

    private final ProfileScope scope;
    private final Economy economy;
    private final Owed owed;

    public Payouts(ProfileScope scope, Economy economy, Owed owed) {
        this.scope = scope;
        this.economy = economy;
        this.owed = owed;
    }

    /** Pay what {@code player} earned on {@code profile}. Main thread. */
    public void pay(Player player, String profile, double amount) {
        if (player.isConnected() && profile.equals(scope.keyOf(player))
                && economy.depositPlayer(player, amount).transactionSuccess()) {
            return;
        }
        owed.save(player.getUniqueId(), profile, amount);
    }
}
```

Collecting is where money gets doubled. Mark the row as taken first, then pay. If you pay first and the server stops
before the row is gone, it is paid again; and two servers can pay the same row.

```java
package example;

import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Pays what is owed to the profile a player is on. Call it after ProfileSwitchEvent. */
public final class Collecting {

    public record Row(long id, double amount) {
    }

    /** Your database. */
    public interface Rows {
        /** Marks the rows as taken and returns only those this call marked, in one transaction. */
        CompletableFuture<List<Row>> take(UUID player, String profile);

        void paid(long id);

        void putBack(long id);
    }

    /** Pays now, or returns false and changes nothing. */
    public interface Payer {
        boolean pay(Player player, double amount);
    }

    private final JavaPlugin plugin;
    private final ProfileScope scope;
    private final Rows rows;
    private final Payer payer;

    public Collecting(JavaPlugin plugin, ProfileScope scope, Rows rows, Payer payer) {
        this.plugin = plugin;
        this.scope = scope;
        this.rows = rows;
        this.payer = payer;
    }

    public void collect(Player player) {
        UUID id = player.getUniqueId();
        String profile = scope.keyOf(player);
        if (profile == null) {
            return;
        }
        rows.take(id, profile).thenAccept(taken -> plugin.getServer().getScheduler().runTask(plugin, () -> {
            for (Row row : taken) {
                Player now = plugin.getServer().getPlayer(id);   // never the old object: they may have joined again
                if (now != null && profile.equals(scope.keyOf(now)) && payer.pay(now, row.amount())) {
                    rows.paid(row.id());
                } else {
                    rows.putBack(row.id());
                }
            }
        }));
    }
}
```

After a crash some rows may be taken but neither paid nor put back. Show those to staff once they are more than a
minute old, and don't pay them again by yourself. For items, a profile note (below) tells you which of the two
happened.

Don't pay offline players through Vault here: you can't tell which profile gets it. The same goes for console commands
such as `give`. To pay a certain profile, online or not, put the money into its bank with
`RoyalSkyblockApi.payIntoBank` (in versions after 2026.52.2). You give it a reference of your own, and the same
reference is never credited twice, so you can simply repeat the call after a crash or an error.

After you gave or took something valuable, call `RoyalSkyblockApi.savePlayerNow(uuid)`, so a crash can't undo one side
of it. If you have to know that the save is done, use `savePlayerNowAsync(uuid)` and wait for `true`. To find out
after a crash whether the saved inventory already has your items, set a note with `setProfileNote` in the same tick as
the items. It is saved together with the inventory, and `profileNote` reads it back after `ProfileSwitchEvent`.

## 7. Coop

Each member has their own rows for the coop profile. When someone leaves, follow the same events as RoyalSkyblock's
own items:

| Event | What to do with (player, coop profile) |
|---|---|
| `CoopMemberRemoveEvent` | Nothing yet. Keep it, and don't let the player use it |
| `CoopPayoutEvent` | Move it to the same player on `getToProfile()` |
| `CoopForfeitClaimEvent` | Move it to `getPlayer()`, on the same coop profile |
| `CoopForfeitExpireEvent` | Delete it |
| `ProfileDeleteEvent` | Delete the owner's rows only. Former members still get their payout |

A payout can come days later, and after a crash both payout and claim can come twice. RoyalSkyblock forgets about it
as soon as your handler returns. So write the move down on disk or in the database **before** you return, and repeat
it at the next start until it is done. Move rows, don't copy them, in one transaction, and add the amounts together
when the target already has a row. What a player should not hand on, such as records and statistics, you can leave out
of a claim.

```java
package example;

import com.mystipixel.royalskyblock.api.CoopForfeitClaimEvent;
import com.mystipixel.royalskyblock.api.CoopForfeitExpireEvent;
import com.mystipixel.royalskyblock.api.CoopPayoutEvent;
import com.mystipixel.royalskyblock.api.ProfileDeleteEvent;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;

import java.util.UUID;

final class SkyblockCoops implements Listener {

    /** Your database. Written down before they return, and safe to run twice. */
    interface Rows {
        void move(UUID player, UUID profile, UUID toPlayer, UUID toProfile);

        void delete(UUID player, UUID profile);
    }

    private final Rows rows;
    private final MinedCache cache;

    SkyblockCoops(Rows rows, MinedCache cache) {
        this.rows = rows;
        this.cache = cache;
    }

    @EventHandler
    public void onPayout(CoopPayoutEvent event) {
        UUID player = event.getPlayer().getUniqueId();
        cache.forget(player);   // a load that is still running would miss the moved rows
        rows.move(player, event.getFromProfile(), player, event.getToProfile());
        cache.load(event.getPlayer());
    }

    @EventHandler
    public void onClaim(CoopForfeitClaimEvent event) {
        cache.forget(event.getPlayer().getUniqueId());
        rows.move(event.getFormerMember(), event.getProfileId(), event.getPlayer().getUniqueId(), event.getProfileId());
        cache.load(event.getPlayer());
    }

    @EventHandler
    public void onExpire(CoopForfeitExpireEvent event) {
        rows.delete(event.getFormerMember(), event.getProfileId());
    }

    @EventHandler
    public void onDelete(ProfileDeleteEvent event) {
        rows.delete(event.getOwner(), event.getProfileId());
    }
}
```

A payout always lands on the profile the player is on, often right after `ProfileSwitchEvent`. That is why the example
loads again. `load` must run after the move in your database.

## 8. Ironman

A gamemode can block features, listed under `blocked-features` in `gamemodes/*.yml`. If your feature moves items or
money between players, give it a name and let RoyalSkyblock decide. **Your own name blocks nothing until the server
owner adds it** to `blocked-features` in `gamemodes/ironman.yml`, so put that in your setup steps. If your feature is
really a trade, use the name `trade`, which is blocked already. Fire your own cancellable event wherever the feature
starts, and register its class once when you enable:

```java
package example;

import com.mystipixel.royalskyblock.api.RoyalSkyblockApi;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

import java.util.logging.Logger;

public final class GiftSendEvent extends Event implements Cancellable {

    private static final HandlerList HANDLERS = new HandlerList();

    private final Player player;
    private final Player receiver;
    private boolean cancelled;

    public GiftSendEvent(Player player, Player receiver) {
        this.player = player;
        this.receiver = receiver;
    }

    /** Call once in onEnable, only when RoyalSkyblock is running. */
    static void register(Logger logger) {
        if (!RoyalSkyblockApi.gate(GiftSendEvent.class, "gifts")) {
            logger.severe("RoyalSkyblock did not accept the gift check, so Ironman is not protected");
        }
    }

    public Player getPlayer() {
        return player;
    }

    /** Also checked by RoyalSkyblock. */
    public Player getOtherPlayer() {
        return receiver;
    }

    @Override
    public boolean isCancelled() {
        return cancelled;
    }

    @Override
    public void setCancelled(boolean cancel) {
        cancelled = cancel;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
```

If the event comes back cancelled, stop. When RoyalSkyblock cancelled it, it has told the player why.
`featureBlocked(uuid, "gifts")` asks without an event, for example to grey out a button; while the profile is loading
it answers true. Remember collecting: something bought or won on another profile must not be collectable on Ironman.

## 9. Data from before

A server may add RoyalSkyblock when your plugin already has data. Give the old `account` rows to one profile, once:
the oldest one the player owns that is not Ironman.

Only do this by yourself when there are no profile rows yet. Decide it once, at the first start with RoyalSkyblock,
and save the answer. In every other case let staff move it with a command: when your plugin already saved per profile,
when RoyalSkyblock was removed and came back, or when a server without RoyalSkyblock uses the same database.

```java
package example;

import com.mystipixel.royalskyblock.api.ProfileInfo;
import com.mystipixel.royalskyblock.api.ProfileSwitchEvent;
import com.mystipixel.royalskyblock.api.RoyalSkyblockApi;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;

/** Use this instead of SkyblockLoads on a server whose old data may be moved. */
final class OldData implements Listener {

    /** Your database. */
    interface Rows {
        /**
         * In one transaction: insert "this player is done" first, then add their account rows to the profile's rows. Does
         * nothing if that first row exists, so two servers can never both move them.
         */
        CompletableFuture<Void> moveOnce(UUID player, UUID toProfile);
    }

    private final JavaPlugin plugin;
    private final MinedCache cache;
    private final Rows rows;
    private final Map<UUID, CompletableFuture<Void>> running = new HashMap<>();

    OldData(JavaPlugin plugin, MinedCache cache, Rows rows) {
        this.plugin = plugin;
        this.cache = cache;
        this.rows = rows;
    }

    @EventHandler
    public void onSwitch(ProfileSwitchEvent event) {
        Player player = event.getPlayer();
        UUID id = player.getUniqueId();
        cache.forget(id);   // nothing is in use until the move is done, on any profile
        CompletableFuture<Void> move = running.computeIfAbsent(id, this::move);
        move.whenComplete((done, error) -> plugin.getServer().getScheduler().runTask(plugin, () -> {
            running.remove(id, move);
            Player now = plugin.getServer().getPlayer(id);
            if (error != null) {
                plugin.getLogger().log(Level.SEVERE, "Could not move the old data of " + player.getName(), error);
                if (now != null) {
                    now.sendMessage("Your data could not be loaded. Please join again.");
                }
            } else if (now != null) {
                cache.load(now);
            }
        }));
    }

    private CompletableFuture<Void> move(UUID player) {
        return RoyalSkyblockApi.profilesOf(player).thenCompose(profiles -> pick(player, profiles)
                .map(profile -> rows.moveOnce(player, profile))
                .orElseGet(() -> CompletableFuture.completedFuture(null)));   // keep it, and ask again at the next switch
    }

    /** Empty when they own only Ironman profiles, or are only on someone else's coop. The list is oldest first. */
    static Optional<UUID> pick(UUID player, List<ProfileInfo> profiles) {
        return profiles.stream()
                .filter(profile -> profile.owner().equals(player) && !profile.gamemode().equals("ironman"))
                .map(ProfileInfo::id)
                .findFirst();
    }
}
```

- `profilesOf` answers on RoyalSkyblock's storage thread, so don't touch players there. An error means "could not
  read, try again", not "no profiles".
- `activeProfileId` already answers while the move is running. Menus must therefore ask your cache whether the data is
  loaded, not only for the key.
- The player can delete the receiving profile while the move runs. Let your `ProfileDeleteEvent` handler wait for a
  running move, or check with `profilesOf` afterwards and move the rows on if the profile is gone.
- If data stays behind because there is no suitable profile, tell the player that it is waiting.
- What you keep in eco's player data is not your job: RoyalSkyblock moves that by itself (in versions after
  2026.52.2).
- Make a backup before the first move, and don't delete anything you could not move.

## 10. When RoyalSkyblock is removed

The owner tells you by deleting `per-profile.txt`. Then your plugin works per player again and uses only the `account`
rows. Keep the profile rows and give staff a command to hand one profile's rows to its player, but not an Ironman
profile's or onto one. Never do that for all profiles by yourself: it merges Ironman with the rest.

## Test it

1. Without RoyalSkyblock: everything works per player, with no warnings.
2. Two profiles: each has its own data, also after a restart.
3. Switch with your menu open, and while something is being saved.
4. Leave a coop, get kicked while online and while offline, delete a profile.
5. An Ironman profile can't get anything from another profile through your plugin.
6. Start once without RoyalSkyblock's jar, then put it back: everything is there, exactly once.
7. Add RoyalSkyblock to a server with old data: it arrives on one profile, once, also when you switch while it is
   moving.
8. Remove RoyalSkyblock for good, play a while, and add it again: nothing disappears, and staff can see what is left
   over.
