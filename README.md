# RoyalSkyblock

Skyblock for Paper servers where every island is its own world, loaded when someone needs it and unloaded when it is empty. It works on its own, without any other Royal plugin.

- Profiles (Solo, Coop and Ironman), each with its own island, inventory and progress
- Coops with roles, a shared bank and coop chat
- A bank with levels and interest, island levels and a leaderboard
- Island upgrades, an ore generator and optional perks
- One server or several behind a proxy

## Requirements

An [Advanced Slime Paper](https://github.com/InfernalSuite/AdvancedSlimePaper) 26.2 or newer server on Java 25, and [eco](https://polymart.org/resource/eco.773). The bank and coin costs also need Vault and an economy plugin.

## Documentation

[Setup, commands and configuration](https://royalmcplugins.github.io/plugins/royalskyblock/)

### RoyalBank

RoyalSkyblock has [its own bank](https://royalmcplugins.github.io/plugins/royalskyblock/progression#bank). Don't run RoyalBank beside it.

### Several servers, one database

See [Storage and several servers](https://royalmcplugins.github.io/plugins/royalskyblock/storage#several-servers-one-database).

### Changing server through a proxy

See [what `network.enabled` needs](https://royalmcplugins.github.io/plugins/royalskyblock/storage#changing-server-through-a-proxy).

### Removing RoyalSkyblock

Read [what can't be reached without it](https://royalmcplugins.github.io/plugins/royalskyblock/storage#removing-royalskyblock) first.

### API for other plugins

See the [API page](https://royalmcplugins.github.io/developers/skyblock-api) and the [per-profile guide](https://royalmcplugins.github.io/developers/per-profile).

## Download

[GitHub releases](https://github.com/RoyalMCPlugins/RoyalSkyblock/releases)

## Building

Needs JDK 25. The jar to use on a server is written to `bin/`. On Windows, use `gradlew.bat`.

```bash
./gradlew build
```

## License

[MIT](LICENSE)
