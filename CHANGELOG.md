## 2026.53.0 - 2026-12-28

A small update with fixes for profiles. If you use RoyalSacks or RoyalWardrobe, update those to 2026.53.0 too.

### Before you update
- Back up `plugins/RoyalSkyblock/`, your database and your islands, as before any update. This version changes no settings and no database tables, so you can go back to 2026.52.6. Coming from an older version? Read the notes of the versions in between first.
- If several servers share one database, stop them all and update them together.
- Two new messages are added to your language file by themselves: `messages.profile.delete-running` and `messages.profile.errors.deleting`. That file is `lang.yml`, or with a newer eco the one in `plugins/RoyalSkyblock/lang/` that eco's `language` setting picks. Change them there if you translate your messages.

### Fixes
- While a profile is being deleted, players can't delete it a second time or switch to it. They get a message instead.
- A player who has to be moved to another profile is no longer put on one that is being deleted when they have another.
- **For developers of other plugins:** `RoyalSkyblockApi.profilesOf` leaves out a profile that is being deleted. If the delete fails, the profile is back in the list.

## 2026.52.6 - 2026-12-27

MariaDB works as a storage type, island permissions count everywhere, and Minion Slots is only offered together with EcoMinions.

### Before you update
- Back up `plugins/RoyalSkyblock/`, your database and your islands, as before any update. This version changes no database tables. Coming from a version older than 2026.52.4? Read the 2026.52.4 notes first.
- **If `storage.type` is `mariadb`:** older versions didn't know that word and kept islands in the local file (`islands.db`). **From this version the server uses the database**, so islands from the file won't be there. To go on with the file, set `storage.type: sqlite` before you start the new version. If you use the database and later go back to an older version, write `mysql` there first, or it uses the file again. The console tells you when a local file is still there. `mysql`, `sqlite` and `eco` work as before.
- **If `world.slime-data-source` is `mariadb`:** the same goes for the island worlds, which older versions kept in files. Set it to `file` before you start the new version, or, to move them, start the new version, run `/is admin worlds copy file-to-mysql` before anyone joins, and check an island. This copies only the worlds, not what is in `islands.db`: if your islands are in that file, set `storage.type: sqlite`. The files stay where they are. If you use the database and later go back to an older version, write `mysql` here too.
- **Permissions:** `royalskyblock.home`, `.bank` and `.upgrade` now also count for `/is home`, `/is go`, `/is bank` and `/is upgrades`, and the menus check `.home`, `.bank`, `.upgrade`, `.settings`, `.visit` and `.invite`. All players have them by default. If you took one away from a group, check that this is still what you want.
- `island.starting-member-limit` never did anything and is gone from the default config. Use `coop.max-members`. If you had changed the old setting, the console reminds you.
- Update RoyalGarden to 2026.52.4 too if other plugins listen to its events, or if `world.slime-data-source` is `mariadb`.

### Features
- `mariadb` works for `storage.type` and `world.slime-data-source`, and means the same as `mysql`. `mongo` never worked and is no longer listed.
- **For developers of other plugins:** the Garden events are now in RoyalSkyblock, in `com.mystipixel.royalskyblock.api.garden`, where other plugins can use them. They need RoyalGarden 2026.52.4 or newer.

### Fixes
- The Minion Slots upgrade is only offered when the server has EcoMinions and the EcoMinions extension with its `island-limit` on and set to this upgrade (the default). If a plugin of your own reads the tier, set the upgrade's `effect` to `none` and it is offered again.
- `/is admin orphans purge` asks for `/is admin orphans purge confirm` when the database knows fewer of the stored worlds than it doesn't know, for example after a change of storage type.

## 2026.52.5 - 2026-12-27

Players on an Ironman profile can no longer be paid by others.

### Before you update
- Back up `plugins/RoyalSkyblock/`, your database and your islands, as before any update. This version changes no settings and no database tables, so you can go back to 2026.52.4.
- Coming from a version older than 2026.52.4? Read the 2026.52.4 notes first. That update upgrades the database.
- Servers that share one MySQL database should be updated together.
- **Payments work differently now.** When a gamemode has `pay` in its `blocked-commands`, its players can't pay or be paid, online or offline. Ironman has it by default. If you don't want this rule, take `pay` out of `gamemodes/ironman.yml` and run `/is reload`.

### Features
- The `pay` rule covers `/pay` of EcoBits and EssentialsX, and also `/ecobits pay` and the commands of single currencies, such as `/coins pay`. Commands of other plugins in the form `/<command> pay <player> <amount>` follow the same rule. The sender is told why, and no money moves.
- Players with `royalskyblock.gamemode.bypass` can still be paid while they are online.
- **For developers of other plugins:** `profileNoteOf` reads a saved note of any profile of a player who is online on this server, and `CoopPayoutEvent` has `getNote`. With `storage.type: eco`, `savePlayerNowAsync` answers true once the save is in eco's database, and false if that can't be confirmed within about 10 seconds.

### Fixes
- `/is admin ecodata <player> move all` says clearly when there is nothing left to move.

## 2026.52.4 - 2026-12-26

Players who are new to RoyalSkyblock now keep what they had in the eco plugins, and our other plugins can keep their data per profile.

### Before you update
- **Back up first.** Copy `plugins/RoyalSkyblock/`, your database, your islands and eco's player data. A SQLite or MySQL database is upgraded at the first start (from version 8 to 11), and older versions refuse to open it afterwards. The only way back is to restore the backup, eco's data included.
- Servers that share one MySQL database have to be stopped and updated together.
- **Update these too, if you use them:** royalskyblock-extensions 2026.52.2, RoyalGarden 2026.52.2, RoyalLevels 2026.52.3, RoyalTrade 2026.52.2, RoyalBazaar 2026.52.4, RoyalAuctions 2026.52.3, RoyalSacks 2026.52.3, RoyalWardrobe 2026.52.3, RoyalContests 2026.52.2, RoyalRegen 2026.52.2, RoyalVotes 2026.52.2, RoyalHunger 2026.52.2 and EconGuard 2026.52.2. Read the notes of each one.
- **On by default:** when a player gets their very first profile, their coins, skills, pets and other eco data move to it, once, while they log in. This needs eco 2026.48 or newer and `profiles.eco-resolver` on (the default). Players who already have a profile keep everything as it is.
- **Is eco's data in a shared database (MySQL, MongoDB)?** Then nothing moves by itself, and new players start at zero. To move it, set `profiles.take-over-eco-data: true` **before players join**. Do this only if no server without RoyalSkyblock uses that database. The default is `auto`, and `false` turns the move off.
- Don't run RoyalBank next to RoyalSkyblock, which has its own bank per profile. The console now warns about it.
- New settings are added to your `config.yml` at the first start.
- **Removing RoyalSkyblock:** nothing is deleted when you take the jar out, but islands, bank money, the eco data of all profiles and the items on a player's other profiles can't be reached without it. Put it back and the profiles are as they were. What players earn in the eco plugins in between does not reach a profile. The README has more under "Removing RoyalSkyblock".
- Other Royal plugins that keep data per profile stay closed while RoyalSkyblock is missing. If it is gone for good, staff confirm that with the command in their notes. **Only confirm when no server on that database runs RoyalSkyblock any more.**

### Features
- `/is admin ecodata <player>` shows eco data from before a player's profiles. Add `move <key|all>` to move it to their oldest profile that isn't Ironman. It happens when they next log in to that server.
- If an eco plugin was missing at a player's first login, its data follows at the next login with the plugin back, unless the profile already has some of it.
- What a player carried while the server ran without RoyalSkyblock is put aside, if they were online there at least once since this update. So is what they still had on another server from before RoyalSkyblock. Staff see it with `/is admin items <player>` and hand it over with `give` at the end.
- `/is admin worlds copy <file-to-mysql|mysql-to-file>` copies island and Garden worlds after you change `world.slime-data-source` and restart. Run it before anyone joins. The originals stay.
- With `world.slime-data-source: mysql`, deleted islands go to a trash in the database, so every server can list and restore them. Archives in the `trash/` folder still work.
- `network.enabled` now works together with RoyalGarden 2026.52.2. RoyalGarden needs `storage.type: mysql` in its own `config.yml` on every server.
- EconGuard 2026.52.2 shows which profile the money was on. A claim of what a former coop member left behind is listed as `coop-claimed`.
- **For developers of other plugins:** the new guide [PER-PROFILE.md](https://github.com/RoyalMCPlugins/RoyalSkyblock/blob/main/PER-PROFILE.md) shows step by step how to keep your data per profile. New in the API: `payIntoBank` and `islandMayTake`.

### Not tested
- Changing servers through BungeeCord (only Velocity), and MariaDB (only MySQL 8.4).

## 2026.52.3 - 2026-12-25

A small safety release. We recommend updating soon.

### Before you update
- Back up `plugins/RoyalSkyblock/`, your database and your islands, as before any update. This version changes no settings and no database tables, so you can go back to 2026.52.2.
- Coming from a version older than 2026.52.2? Read the 2026.52.2 notes first. That update upgrades the database.
- Servers that share one MySQL database should be updated together.

### Fixes
- When a player joins and gets a new profile, their items, XP and coins are handled more safely, so everything ends up in one place.
- If a new profile can't be saved to the database, it is not used. Before, a player could end up on a profile that was not stored.

### Setup tip for networks
- Adding RoyalSkyblock to a network whose servers already have their own player files? Back up those files on every server first. A player's first profile takes over what they carry on the server they join first. When they first join another server, the inventory of the profile replaces what that server had stored for them.

## 2026.52.2 - 2026-12-25

### Before you update
- **Back up first.** Copy `plugins/RoyalSkyblock/`, your database and your islands. A SQLite or MySQL database is upgraded at the first start (to version 8), and older versions refuse to open it afterwards. The only way back is to restore the backup.
- **Update these together:** RoyalSkyblock 2026.52.2, RoyalTrade 2026.52.1 and royalskyblock-extensions 2026.52.1.
- Servers that share one MySQL database have to be stopped and updated together.
- **On by default:** a co-owner can become the owner with `/is takeover` once the owner has been offline for `coop.kick.inactive-days` (35). The old owner stays on as a co-owner. This is not possible with `coop.kick.mode: vote`. Set `inactive-days: 0` if you don't want it; under the vote rules, that also turns off removing an inactive member or voting out an inactive owner.
- New settings are added to your `config.yml` at the first start. Your menu and language files keep your own text, and new buttons and messages use the built-in version.

### Features
- Players can change between servers behind a proxy with their inventory, ender chest, XP and eco data. They are sent to the server that has the island open when they go home, visit it or switch to its profile. Off by default: `network.enabled`, needs a restart.
- Before you turn on `network.enabled`, read "Changing server through a proxy" in the README. It needs MySQL for `storage.type` and `world.slime-data-source`, the proxy's server name in `storage.server-id`, and eco 2026.48 or newer with one database for all servers and `profiles.eco-resolver` on (the default). If something is missing, the log says what, and it stays off.
- RoyalGarden does not support several servers yet, so `network.enabled` stays off while RoyalGarden is installed. Other plugins that keep their own player data need their own support for several servers.
- With SQLite or MySQL storage, coop invites are kept in the database, so a restart does not lose them. With `network.enabled`, `/is invite <player>` also reaches players on the other servers.
- `/is history` and a button in the coop menu show who joined, left, was removed or changed rank. The history starts with this version.
- Two new switches in `/is settings`: island owners can let visitors pick up items, and let them milk, shear and feed farm animals. Both are off by default, never work for or with an Ironman profile, and do nothing with `island.protection.visitor-mode: strict`. If you made your own `gui/island/settings.yml`, it needs six free (`0`) slots to show them.
- Coins paid by rewards for island levels, upgrades and perks are reported to EconGuard when it is installed.
- For developers: `setProfileNote` and `profileNote` keep a small value together with a profile's saved inventory. `ProfilePreSwitchEvent` has the new cause `SERVER_CHANGE`.

### Fixes
- The default MySQL settings can log in on MySQL 8.4. An unchanged old `properties` line works too. If you wrote your own line and the login is refused, add `allowPublicKeyRetrieval=true` to it.
- No more errors from the shipped perks and Sanctuary tiers when EcoSkills is not installed. The `homefield` and `scholar` perks are hidden then, and Sanctuary tiers 3 to 5 give only their potion effects.
- An upgrade tier that does nothing without EcoSkills can't be bought when EcoSkills is missing.
- Skipping the wait of an upgrade sends the player one message instead of two.
- Saving is more reliable while a player changes profile.

### Not tested
- The EcoSkills stat bonus of Sanctuary tiers 3 to 5.
- Changing servers through BungeeCord (only Velocity), and MariaDB (only MySQL 8.4).

## 2026.52.1 - 2026-12-24

### Before you update
- **Back up first.** Copy `plugins/RoyalSkyblock/`, your database and your islands. A SQLite or MySQL database is upgraded at the first start, and older versions refuse to open it afterwards.
- **Update these together:** RoyalSkyblock 2026.52.1, RoyalBazaar 2026.52.2 and royalskyblock-extensions 2026.52.0. RoyalGarden 2026.52.0 is built against this version too.
- Servers that share one MySQL database have to be stopped and updated together.
- A coop member now has member rights on the coop island only while the coop is their active profile. `island.protection.members-need-active-profile: false` brings back the old behaviour.
- Resetting or deleting an island now respects the reset cooldown that was already in `config.yml`.
- `perks/overseer.yml` now counts 7 minions instead of 10. Your own copy is not changed, so edit it if you use the EcoMinions extension.
- Your gamemode files are not changed. If `ironman.yml` has no `blocked-features` list, its `blocked-commands` list is used: blocking `/ah`, `/bz` or `/trade` there now blocks that whole feature, also through menus and NPCs. Add `blocked-features` or `pickup-from-others` by hand if you want something else.

### Features
- Coop rules you can choose: what a member who leaves takes along (`coop.leaving.settlement`, payout or forfeit with `/is claim`) and who may kick (`coop.kick.mode`, owner or vote). By default the owner still kicks and a member who leaves is still paid out. With an economy that keeps a purse per profile, such as EcoBits, the payout now includes that purse.
- Visitors: `/is expel`, `/is ban`, `/is unban`, `/is trust`, `/is untrust` and `/is guests`.
- `/is chat` for coop members.
- Staff commands: `/is admin info`, `tp`, `delete`, `transfer` and `bank`.
- `blocked-features` in a gamemode file switches trading, auctions and the Bazaar off for a gamemode such as Ironman, however the player reaches them. Needs this release round of RoyalTrade, RoyalAuctions and RoyalBazaar.
- `pickup-from-others` in a gamemode file can stop players picking up what others dropped. Off by default.
- New placeholders for the top 10 islands, the coop bank, bank level, limit and interest time, role, visitors, and the time left on an upgrade.
- An optional profile switch cooldown (`switch-cooldown-seconds`). Level rewards can count once per player instead of once per profile: add `rewards-per: player` to `levels.yml`.
- Coins spent on island upgrades are reported to EconGuard when it is installed.
- For developers: more events, island and profile lookups, build checks, confirmed saves, and extensions can add placeholders and `/is` subcommands.

### Fixes
- Items, coins and upgrades stay correct through crashes, reloads, restarts and profile switches.
- Bank, upgrade and island actions no longer get stuck or lost when the server reloads at the same moment.
- Level rewards go to the right profile.
- Islands no longer load twice, and an island whose save wrote nothing stays loaded.
- The plugin always uses the current Vault economy, also when it registers late.
- Placeholders and lookups never make the server wait for the database.
- Two running servers with the same server id are reported in the log.

## 2026.52.0 - 2026-12-23

### Features
- profile switch and delete events, profile lookups in the API (`21bcf7a`)

### Fixes
- config.yml keeps keys the shipped defaults don't have (`b97f8d5`)

### Other
- Strip tool attribution footers from PRs and comments (#34) (`021e2ac`)

## 2026.50.3 - 2026-12-11

### Features
- mayor perks for island upgrade cost and bank interest (`632b20f`)

## 2026.50.2 - 2026-12-10

### Fixes
- /is profile create no longer also says a new island is being made (`dd604d3`)
- /bank says the bank is off instead of opening an empty menu, and switching to a profile without an island says a new one is being made (`ec35f9b`)

## 2026.50.1 - 2026-12-10

### Fixes
- retry a coop move while a bank write is in flight, log payout balance read before the write, skip parked yml on reload (`baa4b0e`)
- load after MythicMobs when it is installed (`d6fa655`)
- island worlds made under an old world-name-prefix are still recognised (`44729a2`)
- a bank movement is never refunded twice after an unclear database failure (`559014d`)
- report bank level upgrades to EconGuard (`0dcf3f5`)
- the bank interest button no longer says ready before the first deposit (`779cfc1`)
- /is home without an island says to use /is create instead of making one (`bdab0ed`)
- wait for the starter island to save before recording a new island (`e828c93`)
- a coop payout can no longer be paid twice when saving its leftover fails (`c3bb2da`)
- /is reload with a YAML error names the file and line and reloads nothing (`3bc7a66`)
- never delete a paid upgrade timer whose track is missing (`f6f3d11`)
- a YAML error in a gamemode, upgrade or bank.yml file keeps the rules already loaded (`08b64fb`)

## 2026.50.0 - 2026-12-10

### Fixes
- unload an island's chunks and entities before the unload save (`9ff1f4c`)
- minion slots upgrade no longer grants LuckPerms limits (`8703155`)
- track the worlds the service loaded instead of comparing slime loaders (`6272410`)
- save extension worlds (Gardens) at shutdown before the slime loader closes (`3b73315`)
- review follow-ups for profile read errors and disabled upgrade tiers (`48fac00`)
- refuse join/switch on profile read errors, keep cursor items on switch, no free upgrade skips (`2c218f8`)

### Other
- Unload save: fallback completes on the main thread; stop waiting if the world goes away (`235e19c`)

## 2026.42.0 - 2026-10-15

### Features
- complete pending upgrades only where the island is hosted (`d43b1f2`)
- hand players off between servers (`bede0ad`)
- host each island on one server at a time (`22f07ca`)
- write island and profile changes as targeted updates (`2319742`)
- version the schema and run one database thread (`dd8201b`)

### Fixes
- per-player list change counter; keep deleted and stale profiles out (`54b7888`)
- offline profile placeholders and first profile Tab (`d81011f`)
- visit from the menu with the island's own copy, not the shared listing (`5c36825`)
- ask the database for due upgrades every 5 seconds unless one is known to be due (`2398893`)
- drop level scan stamps once their cooldown has passed (`c812696`)
- spread island catch-up snapshots and block writes over ticks (`3b8be73`)
- serve the visit and top menus from the leaderboard snapshot (`5ca5183`)
- drop profiles and islands from the caches once nothing here needs them (`9a7edf6`)
- keep each online player's profile list instead of querying it per keystroke (`98d61a1`)
- keep offline players' active profile for a few seconds (`66ac89a`)
- read the void settings once per config instead of on every move (`32a2a98`)
- remember which island each world belongs to (`82b42c9`)
- load the joining player's island with their profile so placeholders see it (`7718c68`)
- close review gaps in the island lookup and profile save changes (`3843fcb`)
- run bank menu transactions on the database thread (`f29dbad`)
- write the quit and profile switch saves on the database thread (`566e67b`)
- remember profiles without an island and keep placeholders off the database (`7afe835`)
- harden the shared database after review (`7e89b01`)
- make every bank movement one locked transaction (`e9dc80e`)

### Refactors
- build SqlStorage from a settings record (`a95e2f1`)

### Documentation
- note the instant upgrade crash window (`3807a75`)
- say each server needs its own database for now (`63ac53d`)

### Other
- Pay the overseer fee on minion_owner_mine (`313c7eb`)
- Pay the overseer perk on minion_collect, once a minute at most (`15c5526`)

## 2026.41.2 - 2026-10-11

### Features
- let other plugins save a player's profile state right away (`e6d5788`)

### Fixes
- report island bank movements to EconGuard (`ae838f9`)

### Refactors
- name bank result and note keys the way RoyalBank does (`ecdd624`)

## 2026.41.1 - 2026-10-11

### Fixes
- save online players' profile state periodically (`078f167`)

## 2026.41.0 - 2026-10-10

### Refactors
- read menu item text and positions from the gui files (`b3beb98`)
- read chat, coop, bank and admin text from lang.yml (`9dfb014`)

### Documentation
- add AGENTS.md with the suite's development standards (`246cdb0`)

## 2026.40.0 — 2026-10-03

### ✨ Features
- make listed commands NPC-only, opened via /is admin npc-open (`1c39aa7`)
- send players who fall off the hub back to spawn (`cb95d0e`)

## 2026.39.3 — 2026-09-24

### ♻️ Refactors
- render dynamic menus into a canvas, not a scratch inventory (`d4a03f7`)

### 📝 Documentation
- list 2026.39.3 in the tested eco versions (`d37b6d9`)

## 2026.39.2 — 2026-09-24

### 🐛 Fixes
- catch up server downtime for islands loaded at shutdown (`0d43ea2`)
- pay interest on the lowest balance since the last claim (`f650518`)
- give a new owner the island's grants, and respect their profile cap (`a68b552`)
- stop three per-player and per-world maps growing forever (`8571460`)
- stop debiting the bank when the purse refuses the money (`94e8815`)
- check chosen profile names and report failed deletes (`59be059`)
- refuse path characters in schematic names (`732b39b`)
- report broken menu chains at /is reload again (`9a577f5`)
- hide vanished players from completion and complete trash/orphans (`b75b536`)
- stop ageing pitcher crops offline (`0286ada`)
- leave creative, spectator and bypass players alone (`52ea683`)
- keep islands.db until eco has saved the migration (`e1feb5c`)
- never leave an island without its row, or a row without its world (`317f8fc`)
- stop an accepted invite bringing a deleted profile back (`7400503`)
- finish queued metadata saves before shutdown (`736c2c1`)
- stop split-content losing items and settings (`88bcae8`)
- stop name lookups blocking the server thread (`6995bf9`)
- declare ECO storage single-server and warn on shared handlers (`9ae4ec8`)
- apply every SQLite connection setting (`7618882`)
- keep coop members on their coop across logins (`dba0de6`)
- re-check the island and role when a settings toggle is clicked (`d7318ab`)
- treat deleting a coop as kicking its other members (`9b497ad`)
- keep coop payouts off Ironman profiles (`8bb0db2`)
- switch onto a coop on accept and refuse ambiguous names (`b75d5a8`)
- pay a leaving member their savings and items (`3363108`)
- stop calling every empty bank the coop bank (`439d998`)
- discard a login preload when the session quits (`dc7eb71`)

### ⚡ Performance
- load catch-up chunks asynchronously (`208e911`)
- stop server-thread queries queueing behind background ones (`a9498b3`)

### 📝 Documentation
- say max-offline-hours 0 means no clamp on catch-up time (`18120b0`)

## 2026.39.1 — 2026-09-24

### 🐛 Fixes
- remember paid level rewards per profile (`672c540`)
- start the interest clock on the first deposit (`4c22aa3`)
- close read-only visitor gaps (`b638c1b`)
- enforce the island radius on the server (`efc02c6`)
- keep repeating work alive across /is reload (`c0793a3`)
- fill the visit browser and leaderboard (`6aac1a5`)
- tell a failed island lookup apart from a missing one (`ea0abe0`)
- stop treating a failed island save as a success (`aa89231`)
- write island files atomically (`2213860`)
- stop /island and /bank being op-only (`0250018`)
- stop namespaced commands and aliases slipping the gate (`0947907`)
- re-check access when a bank button is clicked (`10bcda0`)
- let only the owner delete a coop island (`884ae48`)
- use the ISO week-year for release versions (`3c4f7b6`)

### 📝 Documentation
- add MIT license (`0094729`)

## 2026.39.0 — 2026-09-23

### 🔧 Other
- paper-api 26.2.build.121-stable -> 26.2.build.123-stable (`ccd1d6f`)

## 2026.38.0 — 2026-09-20

### 🐛 Fixes
- stop listening to PlayerLoginEvent (`2fc335b`)

## 2026.37.0 — 2026-09-13

### 🐛 Fixes
- release at 10:00 Central or later, not exactly 10:00 (`01df30b`)

## 2026.36.1 — 2026-09-06

### 🐛 Fixes
- declare the expand placeholders as processResources inputs (`7cf7a8f`)

## 2026.36.0 — 2026-09-06

### ✨ Features
- island trash can - deletes archive, restores exist, orphans park (`d177b5c`)
- extensions.disabled, so an extension can be switched off without deleting it (`2a7acc6`)
- registry for third-party backends, so integrations can be extensions (`8aa2845`)
- let eco resolve profiles directly instead of copying keys (`85c680b`)
- starter chest accepts any eco item, not just vanilla materials (`a13098e`)
- migrate an existing islands.db into eco on the switch to it (`cdb05e1`)
- ship overseer enabled, parked only where EcoMinions is absent (`22c66d8`)
- /is admin split-content — convert monoliths to the folder layout (`b22fe96`)
- EcoStorage — islands and profiles on eco's data layer (`13d9468`)
- upgrades and perks as one file per thing (`65b20e3`)
- register with eco, not just PlaceholderAPI (`8c191db`)
- level-up rewards can be libreforge effect chains (`f6fc05d`)
- menu buttons run libreforge effect chains (`9bface0`)
- publish island events as triggers (`c6b0294`)
- publish island state as conditions (`48e8556`)
- per-button click sounds, no hardcoded sound anywhere (`1e142e3`)
- minion_count_above condition (`74c57c8`)
- publish EcoMinions activity as libreforge triggers (`05fc7e2`)
- rebuild perks and add a pure-effects upgrade track (`f15c061`)
- render the data-driven menus through eco (`6b6bb7a`)
- render the fully config-driven menus through eco (`b1da941`)
- EcoMenuFactory — build eco Menus from the existing templates (`c513cf3`)
- perks and island upgrades as libreforge effect holders (`f57d79e`)
- make the plugin a first-class eco/libreforge plugin (`cb19c49`)
- minions slot-upgrade track for the RoyalMinions cap (`75d195c`)

### 🐛 Fixes
- declare condition arguments without libreforge's default-argument bridge (`d506343`)
- recompile against eco 2026.35 and libreforge 2026.35.1 (`2111c35`)
- deduplicate concurrent island creation per profile (`175c5a0`)
- never save a profile whose items failed to deserialize (`ed060ca`)
- only clear per-player borders this service applied (`e9370a1`)
- create indexes without IF NOT EXISTS on MySQL (`6a76888`)
- scope minion-slot grants to the island's own world (`897fbb5`)
- a configured starter schematic that doesn't resolve now says so (`86dc7f4`)
- make the minion-slot track actually grant minion slots (`f3c2822`)
- compile perk and upgrade chains from the content folders (`19ff223`)
- warn when a generator upgrade tier has no generators.yml entry (`4b79d2b`)
- personal bank menu was missing its Back button (`923ebbb`)
- don't let shipped defaults shadow an existing perks.yml (`0bafd4f`)
- compile menu chains at load, not on first click (`5c49b71`)
- give generated buttons a sound again (`1227506`)
- register minion elements before compiling perk and upgrade chains (`de41606`)
- add EcoMinions to softdepend so the minion triggers actually register (`7d1f878`)
- derive the click sound for buttons that open another menu (`d0bdea4`)
- restore click parity for data-driven slots (`e0ac529`)
- make the build reproducible off this machine (`8085d43`)
- read config.yml off disk instead of eco's toBukkit conversion (`7b3b827`)
- add the lang.yml EcoPlugin requires to load (`289cfa6`)

### ♻️ Refactors
- remove the minion elements - the core now hooks no third-party plugin (`c9c9974`)
- remove the built-in EcoMobs and EcoSkills integrations (`4f865f0`)
- perk switches move to config.yml, perks.yml stops shipping (`8d98562`)
- /island and /bank on eco's command framework (`6c10011`)
- rename the renewal perk id to regen (`ed9a117`)
- extract Storage into an interface (`e046306`)
- compact cost form, a NONE effect, and one sound debounce (`f70047e`)
- remove the legacy inventory rendering path (`e8570a8`)
- fold messages.yml into eco's lang.yml (`2a8d6b9`)

### 📝 Documentation
- runbook for rebuilding when Auxilor releases (`b4a08cd`)
- state the Paper 26.2-or-newer requirement (`0b28814`)
- correct the engine line in every menu header (`3016dc4`)

## 2026.32.0 — 2026-08-07

### ✨ Features
- let a slot opt out of the menu's click sound (`9d276e9`)
- rebuild the generated starter island around a house and a portal isle (`daaa00b`)
- make menu sounds configurable (`2b43fc6`)
- tiered ore generator (`b295b3f`)
- let another plugin own a hotbar slot (`ec7c07d`)
- report anonymous usage stats via bStats (`0286c68`)

### 🐛 Fixes
- protect visitors' theft routes, not just their block edits (`e9984fb`)
- never persist a null inventory blob over a good profile row (`132bcd2`)
- shutdown island save never ran — use a synchronous save path (`0a13278`)

### ⚡ Performance
- keep player join and hot reads off the main thread (`d8fd34c`)
- take the island browser and leaderboard off the main thread (`e58c831`)

### 📝 Documentation
- drop internal roadmap language and correct the command list (`e2b61de`)

## 2026.29.5 — 2026-07-18

### ✨ Features
- intimidation targeting bridge — weak mobs ignore the player (`96cbf5e`)
- pluggable, player-driven island mob spawning (`495a6a9`)
- %royalskyblock_profile_id% — stable active-profile id (`4b0dfd3`)

### 🐛 Fixes
- stop witches — clear target and block damage from intimidated mobs (`d97723e`)
- disable vanilla hostiles alongside tiered mobs; show intimidation state (`a9ac128`)
- save online players + loaded islands on shutdown (onDisable) (`d9b5a91`)
- resolve EcoSkills combat skill lazily (registry empty at startup) (`c6542c7`)
- soft-depend EcoMobs + EcoSkills so they load before RoyalSkyblock (`e805327`)

## 2026.29.4 — 2026-07-18

### ✨ Features
- void protection — catch the fall instead of slow void ticks (`7144f18`)
- configurable per-island world rules (gamemode + gamerules) (`e48d56f`)
- disable hunger server-wide (gameplay.disable-hunger, default on) (`4c5d42c`)

### 🔧 Other
- move hunger control out to the standalone NoHunger plugin (`df8f3b9`)

## 2026.29.3 — 2026-07-17

### ✨ Features
- scale custom-mob strength by island level (`65dee82`)
- %royalskyblock_island_level% — level of the island you're IN (`8b106f7`)
- /is admin loadtest — island lifecycle benchmark (`b5b92b8`)
- per-simulator catch-up logging + accept any air for stacking plants (`8dfc7d0`)
- BlockSimulator registry, and cane/cactus catch-up (`1be36d0`)
- unload empty islands and pay back the missed time (`34afc73`)

### 🐛 Fixes
- save an island the moment it empties, not 60s later (`961e138`)
- section index is measured from the world's min height (`3101f76`)
- take chunk snapshots with the height map (`a3b8c6c`)
- scan the island's own chunks, not the loaded ones (`623fb08`)
- SELECT the unloaded_at column the reader expects (`af73a32`)
- pass the Modrinth payload as a file, not inline (`6630430`)

### ⚡ Performance
- cap islands unloaded per pass (`58eb6fd`)

## 2026.29.2 — 2026-07-17

### ✨ Features
- on_island / on_own_island for gating eco effects to islands (`01435c5`)
- route bedless respawns to spawn (hub), respect beds (`e3f921e`)
- teleport players to spawn on join (skip island-loggers) (`1919a8e`)
- PlaceholderAPI expansion (%royalskyblock_...%) (`5653bb9`)

### 🐛 Fixes
- defer boot config check to first tick (`2699b96`)
- correct EcoBits currency example syntax (`d0b95df`)

## 2026.29.1 — 2026-07-16

_Maintenance release._

## 2026.29.0 — 2026-07-16

### ✨ Features
- add a cozy starter hut to the built-in generator (`9f45457`)
- /is admin border command + debug toggle (`4fa4f1d`)
- show island size as NxN in the upgrades menu (`fa4e4c6`)
- per-player island border — scales with size, colour, admin-bypass (`e8a474b`)
- optional level-gated perks (off by default) (`63f626f`)
- graceful degradation & config validation (`22786f7`)
- in-game admin experience (`e229cf5`)
- native self-contained bank — no RoyalBank required (`f8256e5`)
- per-profile personal banks + full coop bank + bank hub (`51e9c62`)
- shared coop bank via RoyalBank (Vault fallback) (`d64b25a`)
- ownership transfer + co-owner promote/demote (`67b17de`)
- level-up rewards + background auto-recalc (`0c79c43`)
- island levels — block scan, /is level, /is top (`a52cd1e`)
- coop management + island management menus (`46bc1f9`)
- pin dynamic entries to exact slots + clean upgrades configs (`be40a93`)
- visit browser + click sounds (`b0fca82`)
- wait-or-skip purchasing + upgrades GUI (U-3, U-4) (`f932b2d`)
- upgrade framework + effects (size/guest-limit/coop-slots) (`f8ff4df`)
- richer code-generated starter island (`357a0e8`)
- configurable currency layer for upgrade costs (`a2bb3ee`)
- admin bucket bypass window (`5075f3a`)
- spawn commands + anti-crash liquid flow limiter (`67dfc12`)
- per-island settings + visitor privacy (`eed99a8`)
- invite/accept/kick/leave for shared-island Coop profiles (`387a7ef`)
- WorldEdit/FAWE schematic support + code-gen fallback (`c03a1da`)
- profile switcher + gamemode picker menus (`4ec407b`)
- Hypixel-style profile backbone (islands now belong to profiles) (`9eb55a5`)
- port the suite EcoMenus engine + island main menu (`f332f6f`)
- configurable starter island + per-island world border (`696a203`)
- eco per-profile data bridge (spike) (`5740340`)
- build protection + /is visit (`c7e76fc`)
- RoyalSkyblock foundation — per-island SlimeWorld backend (`5610e62`)

### 🐛 Fixes
- world-border max is 59,999,968 not 60,000,000 (`95765a1`)
- starter chest items now actually populate (`16a75c3`)
- gate uses dedicated royalskyblock.gamemode.bypass (default false) (`9cbc716`)
- connection-pool deadlock on profile load (`de59e94`)

### ⚡ Performance
- live GUI countdown, guarded to near-zero idle cost (`0ec9f29`)

### ♻️ Refactors
- organize menus into category folders (`a6f378a`)
- externalize player-facing text to messages.yml (`ec6932a`)

### 📝 Documentation
- document currency versatility + more examples (`fbd32a2`)
- message audit + beta changelog (`136e265`)
- truth & first-run orientation (`0aa4e0c`)

### 🔧 Other
- config coherence & sane defaults (`237767b`)
- accept cap re-check, clickable invites, join notices, cleanup (`9920699`)
- invite error names your current profile + gamemode (`a3138ed`)

