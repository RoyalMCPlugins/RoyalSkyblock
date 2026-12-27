# RoyalSkyblock

Scalable, per-island Skyblock for Paper: profiles, coop, a built-in bank, island levels, and
upgrades, all driven by clean configurable menus. Part of the Royal plugin suite, but **self-contained**:
no other Royal plugin is required.

Every island is its own [Advanced Slime Paper](https://github.com/InfernalSuite/AdvancedSlimePaper)
world, loaded on demand and unloaded when empty, so a server can host thousands of
islands without a bloated single world.

## Requirements

| | |
|---|---|
| **eco** | **Required**: RoyalSkyblock is an eco plugin and will not load without the platform. Install [eco](https://polymart.org/resource/eco.773) first, and keep it on the same `YEAR.WEEK` version line as the rest of the suite. |
| **Advanced Slime Paper** | **Required**: the ASP server fork on 26.2 or newer, *not* vanilla Paper. Without it the plugin still enables, but island create/teleport are disabled (everything else works). |
| **Java 25** | Required: Paper 26.2 and the ASP API both require JVM 25. |
| **Vault + an economy** | Needed for the bank and upgrade/coin costs. Any Vault economy works (EcoBits, Essentials, CMI, …). Without it, the bank and coin costs are disabled. |
| **EcoItems** | Optional. Makes skills/jobs/coins *per-profile* (swapped on profile switch) and enables EcoItems in upgrade/bank item costs. |
| **EcoSkills** | Optional. The stat bonuses of Sanctuary tiers 3 to 5 and the `homefield` and `scholar` perks come from it. Without it those tiers give their potion effects only, and the two perks are hidden. |
| **PlaceholderAPI** | Optional. Used by command-based currencies (e.g. gems) and placeholders. |
| **WorldEdit / FastAsyncWorldEdit** | Optional. Enables `.schem` starter islands; without it, a built-in generator makes the starter island (grass platform + a cozy oak hut, pond, crop farm, and tree). |
| **EconGuard** | Optional. If installed, bank deposits, withdrawals, coop bank activity, interest and coins spent on island upgrades are reported to its shared audit ledger. See [EconGuard integration](#econguard-integration). |

### Tested eco versions

| RoyalSkyblock | Built against | Tested on |
|---|---|---|
| 2026.39.3 | eco 2026.35, libreforge 2026.35.1 | eco 2026.38 (with the 2026.38 Auxilor suite) |
| 2026.39.2 | eco 2026.35, libreforge 2026.35.1 | eco 2026.38 (with the 2026.38 Auxilor suite) |

Newer eco releases usually work, but these are the ones confirmed. Before moving a server to a newer
eco, boot a test copy, open `/is` and its menus, and check the log for RoyalSkyblock errors.

For developers: eco and libreforge types are kept to a fixed set of adapter files (the plugin class,
commands, `gui/Eco*`/`GuiManager`, `hooks/`, `libreforge/`, `data/EcoStorage`). `EcoBoundaryTest` fails
the build if eco is imported anywhere else, so an eco API change only ever touches those files.

## Quick start

1. Drop the jar on an **ASP** server that has **Vault + an economy**. Start once to generate the configs.
2. Open `config.yml` and set **`spawn.world`** to your hub/spawn world (where players go when they leave
   or delete an island).
3. Check **`currencies:`** in `config.yml`: `coins` is your Vault economy (works out of the box); `gems`
   is an example command-based currency (edit or remove it to match your setup).
4. (Optional) tune `bank.yml` (levels/interest), `upgrades.yml` (island upgrades), `levels.yml` (island
   level block values). Every menu lives in `gui/*.yml`.
5. `/is reload` to apply config/message/menu changes without a restart.

The console prints a status panel on boot showing which dependencies are active and what to configure first.

## Configuration files

Settings in one place, text and content split out, the same layout across the Royal suite.

| File / folder | Holds |
|---|---|
| `config.yml` | Core settings: storage, world backend, island generation, currencies, coop, spawn, flow limiter, teleport. |
| `lang.yml` | Every player-facing string. `&` colours, `%token%` placeholders. Also eco's language file. |
| `bank.yml` | The built-in bank: levels, max balances, interest, upgrade costs. |
| `levels.yml` | Island-level block values + scan/auto-recalc tuning + level-up rewards. |
| `upgrades.yml` | Island upgrades (size / guest limit / coop slots): tiers, costs, wait/skip times. |
| `gamemodes/*.yml` | One ruleset per gamemode (Solo / Coop / Ironman): display, icon, blocked features and commands, `pickup-from-others`. |
| `gui/<category>/*.yml` | One file per menu, grouped into folders: `core`, `profile`, `island`, `coop`, `bank`, `level`. Rows, a filler mask, and slots placed by row/column with click effects. |

Run `/is reload` to reload **all** of the above (config, messages, gamemodes, currencies, upgrades,
levels, bank, and menus).

## Storage

- **Island metadata** (`storage.type`): `sqlite` (default, zero-setup), `mysql`,
  or `eco` (eco's own data layer, like the rest of the suite; **single server only**: eco caches data per
  server and has no atomic updates, so servers sharing one eco database overwrite each other's island and
  profile lists; the plugin warns at startup if it sees eco storage on a shared eco handler).
- **Island worlds** (`world.slime-data-source`): `file` (default), `mysql` or `mongo`. RoyalSkyblock ships
  its own `SlimeLoader`s, so no ASP companion plugin is required. Changing the setting doesn't move the
  worlds. Restart with the new one, then run `/is admin worlds copy file-to-mysql` (or `mysql-to-file`)
  before anyone joins: it copies island and Garden worlds, checks each copy and leaves the originals.
  Worlds the other store has already are left alone; `overwrite` at the end replaces them (what the
  database had goes to the island trash). Do that only with every other server on that database stopped.
  While worlds are missing from the database the log says so at startup.

### Several servers, one database

Servers may share one MySQL or MariaDB database. Set on every server:

- `storage.type: mysql` and the same `storage.mysql` block.
- `world.slime-data-source: mysql`, so island blocks live in the shared database too. With `file`, each
  server keeps its own copy of the blocks and the plugin warns at startup.
- `storage.server-id`: a name of your choosing per server (`hub`, `islands-1`). Players see it when an
  island is open somewhere else. Left blank, an id is generated and kept in `server-id.txt`; a copied
  server folder copies that file too, so give copies their own id. Two running servers with the same id
  are reported in the log.

How it behaves:

- **One host per island.** The server that loads an island holds a claim on it in `rsb_island_hosts`
  and renews it every 30 seconds. Another server refuses to load it while the claim stands and tells
  the player which server has it (`island.hosted-elsewhere`, `visit.hosted-elsewhere`). The claim is
  released when the island unloads (after `world.unload-grace-seconds`) or the server stops. A crashed
  server's claims expire after 90 seconds.
- **Player hand-off.** A player joining one server while the last one is still saving them is held at
  the login screen for up to 5 seconds, then turned away with `profile.still-saving` if the save hasn't
  landed. To let players change server through a proxy, see below.
- **Shared data.** Island and profile changes are written column by column, so a change on one server
  never undoes one made on another; other servers pick it up within 5 seconds. Bank movements lock the
  account row, so a coop balance can't be spent twice from two servers.
- **Upgrade timers** finish on the server hosting the island, or when it next loads. A purchase reserves
  the tier before charging for it; if a server crashes in that instant, an instant tier is granted
  unpaid about 5 minutes later.
- **Schema.** The first server to start on a new plugin version migrates the database; the others wait
  for it. A server running an older plugin version than the database refuses to start.
- Coop invites are kept in the database, so they survive a restart.
- With `world.slime-data-source: mysql` deleted islands go to a trash in the database, so any server can
  list and restore them. Archives already in a server's `trash/` folder stay there and are still listed.
- Keep the servers' clocks in sync: offline catch-up and upgrade timers use the server clock.

### Changing server through a proxy

With Velocity or BungeeCord in front, set `network.enabled: true` on every server sharing the database
(off by default, needs a restart). Players then change server with everything they have, are sent to the
server that has an island open when they go home, visit it or switch to its profile, and `/is invite
<player>` reaches players on the other servers. On top of the settings above it needs:

- `storage.server-id` set to the server's name in the proxy's config.
- eco 2026.48 or newer, with `profiles.eco-resolver` on and eco's `data-handler` on one database all
  servers share. eco moves its data to a new handler by itself and then stops the server once.
- On Velocity, `bungee-plugin-message-channel` left on.
- If RoyalGarden is installed: `storage.type: mysql` in its own `config.yml`, on every server.

If something is missing, the log says what, and it stays off on that server.

How a change works: the new server asks for the player while they log in. The old one stops everything
they do, writes their inventory, ender chest, XP and eco data, and gives them up in the same database
step, so two servers never have the same player. A player with a trade or purchase still running, or who
is dead, is told to try again. If the new server doesn't let them in (whitelist, full), they get
everything back and play on where they were.

If a server crashes, its players can log in elsewhere after at most a minute, with their last save (see
`profiles.autosave-interval-seconds`). A server that can't reach the database for 40 seconds kicks its
players, because the others will soon take them over from their last save.

Good to know:

- RoyalSkyblock moves its own data and what eco stores. Other plugins with their own player data need
  their own support for several servers.
- Coins paid to a player from a server they are not on (`/pay`, an auction or bazaar sale) can get lost or
  be overwritten, unless the plugin that pays them supports several servers.
- Give every server its own `storage.server-id`. A player on one of two servers with the same id can't
  join the other.
- Reloading the plugin with a plugin manager kicks everyone online, after saving them.
- Slots in `profile.externally-managed-hotbar-slots` and items other plugins keep across profiles stay on
  the server they are on.
- The invite menu lists the players on the same server; use `/is invite <player>` for the others.

## Commands

Aliases for `/island`: `/is`, `/sb`, `/skyblock`.

**Players**

| Command | Description |
|---|---|
| `/is menu` | Open the island hub menu |
| `/is create` | Create your island |
| `/is home` (`/is go`) | Teleport to your island |
| `/is visit [player]` | Visit an island, or open the visit browser |
| `/is profile` | Manage profiles (Solo / Coop / Ironman) |
| `/is invite\|accept\|deny\|kick\|leave\|members` | Coop membership. With `coop.kick.mode: vote`, `/is kick <player>` is a vote |
| `/is chat <message>` | Message the coop members online on this server |
| `/is claim [player]` | Take what a removed member left with the coop (only with `coop.leaving.settlement: forfeit`) |
| `/is transfer\|promote\|demote <player>` | Coop ownership / ranks |
| `/is takeover` | A co-owner becomes the owner once the owner has been offline for `coop.kick.inactive-days` (not with `coop.kick.mode: vote`) |
| `/is history` | Who joined, left, was removed or changed rank on the coop |
| `/is manage` | Island management (spawns, kick-all, coop) |
| `/is settings` | Island privacy / visitor settings: visits, doors and buttons, item pickup, animals, mob spawns |
| `/is upgrade` | Island upgrades menu |
| `/is level [recalc]` · `/is top` | Island level + leaderboard |
| `/bank` | Your bank (personal, and the coop bank on a coop profile) |
| `/is setspawn` · `/is setguestspawn` · `/is kickall` | Owner island controls |
| `/is expel <player>` · `/is ban <player>` · `/is unban <player>` | Send a visitor away, or keep them out |
| `/is trust <player>` · `/is untrust <player>` · `/is guests` | Let a non-member build while a member is around; list bans and trusted players |
| `/is delete confirm` | Delete your island (sends you to spawn) |

**Admin** (`royalskyblock.admin`)

| Command | Description |
|---|---|
| `/is reload` | Reload all config, messages, and menus |
| `/is admin status` | Dependency + config health panel (in-game) |
| `/is admin border <blue\|red\|green\|off>` | Set the island border colour, live |
| `/is admin info <player>` | Profile, members, island, upgrades and bank balances of a player's active profile |
| `/is admin tp <player>` | Go to a player's island |
| `/is admin worlds copy <file-to-mysql\|mysql-to-file>` | Copy the worlds after changing `world.slime-data-source` |
| `/is admin delete <player> [confirm]` | Move a player's island into the trash |
| `/is admin transfer <player> <member>` | Make a member the owner of a player's coop, for an absent owner |
| `/is admin bank <player> [coop] [set <amount>]` | View a bank account and its last movements, or set its balance |
| `/is admin items <player> [give]` | See or hand over what a player carried while the server ran without RoyalSkyblock |
| `/is admin ecodata <player> [move <key\|all> [add\|replace]\|cancel [all]]` | See or move eco data from before a player's profiles |
| `/is admin testworld` | Diagnostic: ASP world round-trip |
| `/is admin schematic save <name>` | Save your WorldEdit selection as a starter schematic |
| `/is admin upgrade <key> <tier>` | Set an island upgrade tier instantly |

## Placeholders

`%royalskyblock_<id>%`, through PlaceholderAPI or in any eco config.

| Id | Value |
|---|---|
| `level` · `rank` · `size` · `radius` · `members` · `visitors` | The player's island (`level_raw` for the exact number) |
| `profile` · `profile_id` · `gamemode` · `role` | The active profile |
| `bank` · `bank_level` · `bank_cap` · `bank_interest_in` | Personal bank (`bank_raw` for the exact number) |
| `coop_bank` | Coop bank, 0 off a coop profile (`coop_bank_raw`) |
| `upgrade_<key>` · `upgrade_<key>_time` | Tier of an upgrade, and the time left while one is in progress (PlaceholderAPI only) |
| `top_<n>_name` · `top_<n>_level` | Leaderboard places 1 to 10, updated every minute. Need no player in PlaceholderAPI, so they work in holograms |
| `has_island` · `on_island` · `on_own_island` · `island_level` | `true`/`false` checks, and the level of the island the player stands on |

Extensions can add their own (`Integrations.registerPlaceholder`), as well as `/is` subcommands
(`Integrations.registerSubcommand`).

## Permissions

| Node | Default | Grants |
|---|---|---|
| `royalskyblock.use` / `.create` / `.home` / `.visit` / `.invite` / `.upgrade` / `.settings` / `.bank` | true | Normal player actions |
| `royalskyblock.admin` | op | `/is reload`, `/is admin …` |
| `royalskyblock.bypass` | op | Ignore island build protection / flow limiter |
| `royalskyblock.gamemode.bypass` | false | Ignore gamemode rules (e.g. Ironman blocked commands and item pickup). **Not** given to ops. |
| `royalskyblock.playmode.bypass` | op | Ignore the per-world gamemode enforcement |

## EconGuard integration

If [EconGuard](https://github.com/RoyalMCPlugins/EconGuard) is installed, the island bank reports its
movements to the shared ledger (`bank` source), the same way RoyalBank does, so `/eg history <player>`
shows them next to the player's other economy activity. There is nothing to enable.

How each movement counts in EconGuard's detection:

- Moving your own money between purse and bank (personal deposit and withdrawal, coop deposit, the
  personal balance paid out after leaving a coop) is not incoming.
- A coop bank withdrawal is split by who paid the money in. Your own deposits coming back are not
  incoming. Money another member deposited is incoming, with that member as counterparty. Money with no
  known depositor (paid in before the last restart, or coop interest) is incoming with no counterparty.
- What a former coop member left behind and another member claims (`coop.leaving.settlement: forfeit`) is incoming
  as `coop-claimed`, with the former member as counterparty.
- Interest on a personal account is incoming with no counterparty. Coop interest is not reported when
  it is claimed, because no member has it yet; it counts when someone withdraws it.

Coins spent on island upgrades are reported too (`skyblock` source): `upgrade` for a tier, `upgrade-skip` for
skipping its wait, and `upgrade-refund` or `upgrade-skip-refund` when the plugin gives the cost back. Only
the server's Vault money counts; upgrades paid in gems or another command currency are not reported.

Coins paid by rewards are incoming with no counterparty: `level-reward` for island levels, `upgrade-reward` and
`perk-reward` for the unlock commands of a tier or perk. The amount is what the player's Vault balance gained while
the reward ran, so a command that pays later is not seen.

With an EconGuard newer than 2026.52.1 each row also says which profile the money was on: the account's profile for the
bank, the player's active one for the rest. An older EconGuard gets the same rows without it.

A failed report never fails the bank action or the purchase.

## Adding RoyalSkyblock to a server that already has players

A player's first profile takes over what they carry. It also takes over what they have in the eco plugins (EcoBits
coins, skills, pets, jobs and so on): that moves to the profile once, while they log in for the first time.
`profiles.take-over-eco-data` controls it. It needs eco 2026.48 or newer with `profiles.eco-resolver` on.

If eco keeps its data in a shared database, nothing moves unless you set the option to `true`. Do that **before players
join**, because it only happens for a player's very first profile. And only when no server without RoyalSkyblock uses
that database, since players would be at zero there afterwards.

If an eco plugin was missing on that first login, its data follows at the first login with the plugin back, unless the
player already has something there on that profile. For everything else, such as players who already had profiles before
this was added, `/is admin ecodata <player>` lists what is still under the player's own id next to what the profile has.
`move <key|all>` at the end moves it to their oldest profile that isn't Ironman, when they next log in to the
server where you typed it. Don't use it for what is only a copy: with `profiles.eco-resolver` off, a player's own data
mirrors the profile they last played on.

With several servers that each had their own player files, a player's first profile takes over what they carry on the
server they join first. What they still have on another one is put aside at their first join there, for staff to see and
hand over with `/is admin items <player>`. Add RoyalSkyblock to all of them at the same time: a server that players
visit without it, after they got a profile, can't tell. Back up the player files first.

Because everything is kept per profile, **starting the server without RoyalSkyblock shows zero coins and levels** in
the eco plugins. Nothing is lost: with RoyalSkyblock back, the profiles are as they were. What players earn in between
stays stored under the player and does not reach a profile.

## RoyalBank

RoyalSkyblock has its own bank, with an account for every profile and one for every coop. Don't run RoyalBank beside it:
it keeps one account per player for all profiles. The console warns when both are installed.

## Removing RoyalSkyblock

Nothing is deleted when you remove the jar, but most of what players have is kept per profile, and **can't be reached
without RoyalSkyblock**:

- islands and everything on them,
- the inventory, ender chest and XP of every profile except the last one the player was on,
- the money in the island bank,
- coins, skills, pets and everything else in the eco plugins, on every profile. They show zero
  (with `profiles.eco-resolver` off, the values of the profile they last played on).

There is no command that pays this out. A player keeps only the items they carry on the profile they last played on.

Put the jar back and everything is there again. A player's inventory is then replaced by the one from their profile.
What they carried is put aside first, less what the profile holds anyway, and the console names the player.
`/is admin items <player>` shows it, and `give` at the end hands it over into the profile they are on.

Look before you give: an item that only changed in between, such as a worn sword, is in both. With several servers, a
server's own copy of an inventory can be older than the profile, so items can show up that the player has used up since.

It works for players who were online at least once since this was added, and needs the server's player statistics
(`stats.disable-saving: false` in spigot.yml).

## Graceful degradation

RoyalSkyblock adapts to whatever the server has:

- **No ASP** → enables, but island create/teleport are off (clear console message).
- **No Vault** → bank and coin costs disabled; everything else works.
- **No EcoItems** → progression isn't per-profile (islands/profiles still work). eco itself is required and the plugin will not load without it.
- **No WorldEdit/FAWE** → starter islands use the built-in generator.

## API for other plugins

Does your plugin save anything for players? [PER-PROFILE.md](PER-PROFILE.md) shows step by step, with examples, how to
keep it per profile.

`com.mystipixel.royalskyblock.api.RoyalSkyblockApi` holds static methods that use JDK types only, so a
plugin can call them by reflection without depending on RoyalSkyblock at build time.

`savePlayerNow(UUID player)` saves the player's active profile (inventory, ender chest, XP, health,
hunger, eco progression) right away instead of at the next autosave or quit. Call it after anything
that moves items or money between players, such as a completed trade, so a crash can't roll one side
back. It uses the same path as the periodic autosave: captured on the main thread, written on the
storage thread, and never written over a later save. Several calls in one tick share
a save on the next tick, and after 40 saves in quick succession a player gets one a second. It
returns false if RoyalSkyblock isn't enabled or the player has no loaded profile, and can be called
from any thread.

```java
try {
    Class.forName("com.mystipixel.royalskyblock.api.RoyalSkyblockApi")
            .getMethod("savePlayerNow", UUID.class)
            .invoke(null, player.getUniqueId());
} catch (ReflectiveOperationException | LinkageError notInstalled) {
    // RoyalSkyblock not installed, or too old to have the method
}
```

Resolve the `Method` once at startup rather than on every call. Extensions that compile against
RoyalSkyblock can call `RoyalSkyblockApi.savePlayerNow` directly.

`activeProfileId(UUID player)` returns the player's active profile id (the same value as
`%royalskyblock_profile_id%`) and `profileGamemode(UUID player)` its game mode in lower case (`solo`,
`coop` or `ironman`). Both answer from memory only, so they never block, and return null while the
player's profile is still loading or when the player is not on this server.

`savePlayerNowAsync(UUID player)` does the same and returns a `CompletableFuture<Boolean>` that
completes on the main thread with true once a row holding the player's state as it was at the call is
written, and false when the write failed or there was nothing to save. Use it when something is held
back until the save is in the store, such as trade escrow.

`setProfileNote(UUID player, String key, String value)` keeps a small value with the player's active profile, in
the same database row as its inventory, and `profileNote(UUID player, String key)` reads it back once the profile
is loaded (from `ProfileSwitchEvent` on). The two are always written together, so after a crash the note tells
which of your changes the stored inventory already holds. Set it on the main thread, in the same tick as the items
it is about; it saves nothing by itself. Use your plugin's name in the key.

`profileNoteOf(UUID player, UUID profile, String key)` (in versions after 2026.52.4) reads a saved note of any of the
player's profiles from the database (the player has to be online on this server) and returns a `CompletableFuture<String>`, which completes on the storage thread:
blank when there is no such note, null when nothing is saved for the player on that profile. It fails when the note
can't be read or a newer save of that profile isn't written yet; ask again later then.

`hasIslandRights(UUID player, String worldName)` answers whether the player may act as a member in that
world right now: true outside island worlds, on the island of their active profile when their role may
build, and for `royalskyblock.bypass`. A coop member who is on another of their profiles is a visitor on
the coop island (`island.protection.members-need-active-profile`). Use it instead of reading the roster.

`canBuild(UUID player, Location at)` is the protection's own answer for one place, border and trusted
players included; call it on the main thread.

`islandMayTake(Item item)` tells something that collects items by itself on an island, such as a minion, whether it
may take one from the ground. It is false where a hopper may not take it either: on an island whose gamemode has
`pickup-from-others: false`, for an item dropped on another profile. Call it on the main thread.

`payIntoBank(UUID player, UUID profile, double amount, String reference, String source)` pays money your plugin holds
for a player into their bank on one of their profiles, online or not. It returns a `CompletableFuture<Double>` with
what has been credited under that reference: less than the amount when the bank is full, 0 when nothing was credited,
-1 when it can't be said right now. A reference is credited once per profile, so write down both before you call, and
call again with the same profile and reference after -1 or a crash.

`islandIn(String worldName)` and `islandOf(UUID player)` return an `IslandInfo` (id,
profile, world, radius, level, upgrade tiers) or null, and `membersOf(UUID profileId)` the roster with
each role. These three never wait for the database: something not read yet is null or empty the first time.

`profilesOf(UUID player)` lists every profile a player owns or belongs to (id, name, game mode, owner,
creation time, whether it is active), oldest first, read on the storage thread.

### Gamemode features (Ironman)

A gamemode file lists `blocked-features` (`trade`, `auctions`, `bazaar`, or any name a plugin uses).
A plugin fires its own cancellable event wherever the feature starts and registers the class once:

```java
RoyalSkyblockApi.gate(TradeRequestEvent.class, "trade");
```

The class must implement `Cancellable` and have a public `Player getPlayer()`. Optional getters:
`Player getOtherPlayer()` or `UUID getOtherPlayerId()` for a second party, and `String getFeature()`
to name the feature per event (`auctions.bid`; blocking `auctions` blocks every `auctions.*`).
RoyalSkyblock cancels the event at LOW priority when either player's active profile blocks the feature
and tells the acting player why, so the firing plugin stays silent on a cancel.
`featureBlocked(UUID player, String feature)` is the same check without an event or a message, for
greying out a button; it also answers true while the player's profile is still loading. A gamemode file without a `blocked-features` list blocks a feature when its
`blocked-commands` list holds one of the feature's command words.

### Items that stay with the player

An item whose persistent data holds `royalskyblock:keep_across_profiles` (BYTE `1`) is left out of
every saved profile and stays in the inventory through a profile switch. Tag menu items this way
instead of listing their slot under `profile.externally-managed-hotbar-slots`.

### Events

Bukkit events in `com.mystipixel.royalskyblock.api`, all fired on the main thread:

- `ProfilePreSwitchEvent` (cancellable; `getPlayer()`, `getFrom()`, `getTo()`, `getCause()`,
  `isForced()`, `setDenyMessage(String)`): a switch is about to happen and the old profile is still
  active. What a plugin puts into the player's inventory here, or in the `InventoryCloseEvent` that
  follows, is saved with the old profile. Cancel while a write for the player is in flight. A forced
  switch (the player lost the coop they were on) cannot be cancelled. Not fired on join or quit. With
  `network.enabled` it also comes with the cause `SERVER_CHANGE` before a player goes to another server:
  `getTo()` is the same profile, no `ProfileSwitchEvent` follows, and cancelling keeps them here.
- `ProfileCreateEvent` (`getProfileId()`, `getOwner()`, `getGamemode()`): a profile was created.
- `CoopMemberRemoveEvent` (`getProfileId()`, `getIslandId()`, `getMember()`, `getMemberName()`,
  `getCause()`, `getActor()`, `getSettlement()`): a member left, was kicked, or the coop was deleted.
  The settlement is `PAYOUT` (the default: they get their things on another profile, see `CoopPayoutEvent`)
  or `FORFEIT` (`coop.leaving.settlement: forfeit`: the coop keeps them, see the next two events).
- `CoopForfeitClaimEvent` (`getPlayer()`, `getProfileId()`, `getFormerMember()`): a remaining member
  claimed what a removed member left behind. Move the former member's data to them. It can fire again after
  a crash.
- `CoopForfeitExpireEvent` (`getProfileId()`, `getFormerMember()`): nobody claimed it in time, or the coop
  was deleted. Delete the former member's data on that profile. Neither event fires if they rejoin first.
- `CoopPayoutEvent` (`getPlayer()`, `getFromProfile()`, `getToProfile()`, and `getNote(String key)` in versions after
  2026.52.4 for a profile note that was stored with their items): a removed member's savings
  and items were delivered to their active profile. Move per-member data kept for the coop here. It can
  fire again after a crash, so the move should be safe to repeat.
- `CoopMemberJoinEvent` (`getProfileId()`, `getMember()`, `getInviter()`): a player accepted an invite.
- `IslandCreateEvent` and `IslandLoadEvent` (`getIslandId()`, `getProfileId()`, `getWorld()`): a new island
  was built, or an island's world is loaded here and ready. A new island fires both.
- `IslandLevelChangeEvent` (`getIslandId()`, `getProfileId()`, `getOldLevel()`, `getNewLevel()`): a scan
  gave the island another level.
- `IslandUpgradeEvent` (`getIslandId()`, `getProfileId()`, `getUpgrade()`, `getOldTier()`, `getNewTier()`):
  the island reached a higher upgrade tier.
- `IslandPreDeleteEvent` (cancellable; `getIslandId()`, `getProfileId()`, `getWorldName()`,
  `getCause()`, `getActor()`, `setDenyMessage(String)`): an island is about to be deleted and its
  world still exists. Cancel while a write for it is in flight; don't clean up yet, the delete can fail.
- `IslandDeleteEvent` (`getIslandId()`, `getProfileId()`, `getWorldName()`): the island is gone. Remove
  per-island data here. A profile delete fires `ProfileDeleteEvent` after it.
- `ProfileSwitchEvent` (`getPlayer()`, `getFrom()`, `getTo()`, `isJoin()`): the player's active profile
  changed and the new profile's state, eco data included, is loaded. It also fires once on join when
  the profile has loaded, with `getFrom()` null. Drop anything cached per profile here.
- `ProfileDeleteEvent` (`getProfileId()`, `getOwner()`, `getFormerMembers()`): a profile and its island
  were deleted. Former members are still owed what they had there: keep their data until `CoopPayoutEvent`.

A plugin without a build dependency can listen by class name with
`Bukkit.getPluginManager().registerEvent(...)` and read the getters by reflection.

## License / attribution

Part of the Royal suite by Mystipixel. Built for Advanced Slime Paper (MC 26.2 / Java 25) on the eco platform.
