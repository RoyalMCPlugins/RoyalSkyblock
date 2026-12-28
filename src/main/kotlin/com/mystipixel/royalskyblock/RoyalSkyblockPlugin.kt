package com.mystipixel.royalskyblock

import com.mystipixel.royalskyblock.bank.BankLevelManager
import com.mystipixel.royalskyblock.bank.BankService
import com.mystipixel.royalskyblock.border.BorderService
import com.mystipixel.royalskyblock.command.BankCommand
import com.mystipixel.royalskyblock.command.CommandIsland
import com.mystipixel.royalskyblock.config.ConfigValidator
import com.mystipixel.royalskyblock.currency.CurrencyService
import com.mystipixel.royalskyblock.data.EcoStorage
import com.mystipixel.royalskyblock.data.SqlSettings
import com.mystipixel.royalskyblock.data.SqlStorage
import com.mystipixel.royalskyblock.data.SqliteMigration
import com.mystipixel.royalskyblock.data.Storage
import com.mystipixel.royalskyblock.gui.GuiManager
import com.mystipixel.royalskyblock.hooks.CombatLevelSource
import com.mystipixel.royalskyblock.hooks.EcoPlayerValues
import com.mystipixel.royalskyblock.hooks.EcoProfileBridge
import com.mystipixel.royalskyblock.hooks.EconGuardHook
import com.mystipixel.royalskyblock.hooks.EcoProfileResolver
import com.mystipixel.royalskyblock.api.Integrations
import com.mystipixel.royalskyblock.api.ProgressionProvider
import com.mystipixel.royalskyblock.hooks.IslandMobProvider
import com.mystipixel.royalskyblock.hooks.IslandMobTargetingBridge
import com.mystipixel.royalskyblock.hooks.IslandPlaceholders
import com.mystipixel.royalskyblock.hooks.RoyalMayorsHook
import com.mystipixel.royalskyblock.hooks.RoyalSkyblockExpansion
import com.mystipixel.royalskyblock.hooks.VaultHook
import com.mystipixel.royalskyblock.island.GeneratorService
import com.mystipixel.royalskyblock.island.Island
import com.mystipixel.royalskyblock.island.IslandManager
import com.mystipixel.royalskyblock.island.IslandMobSpawnService
import com.mystipixel.royalskyblock.island.IslandUnloadService
import com.mystipixel.royalskyblock.island.NoOpSchematics
import com.mystipixel.royalskyblock.island.SchematicService
import com.mystipixel.royalskyblock.island.WorldEditSchematics
import com.mystipixel.royalskyblock.level.LevelService
import com.mystipixel.royalskyblock.libreforge.EcoPlaceholders
import com.mystipixel.royalskyblock.libreforge.IslandConditions
import com.mystipixel.royalskyblock.libreforge.IslandTriggers
import com.mystipixel.royalskyblock.libreforge.MenuChains
import com.mystipixel.royalskyblock.libreforge.RoyalHolderListener
import com.mystipixel.royalskyblock.libreforge.RoyalHolders
import com.mystipixel.royalskyblock.listener.CommandGateListener
import com.mystipixel.royalskyblock.listener.FlowLimiterListener
import com.mystipixel.royalskyblock.listener.ForeignItemListener
import com.mystipixel.royalskyblock.listener.GeneratorListener
import com.mystipixel.royalskyblock.listener.IslandPortalListener
import com.mystipixel.royalskyblock.listener.IslandRulesListener
import com.mystipixel.royalskyblock.listener.ProfileListener
import com.mystipixel.royalskyblock.listener.ProtectionListener
import com.mystipixel.royalskyblock.listener.VoidListener
import com.mystipixel.royalskyblock.message.MessageManager
import com.mystipixel.royalskyblock.network.IslandTravel
import com.mystipixel.royalskyblock.network.LeavingPlayerListener
import com.mystipixel.royalskyblock.network.PlayerSwitches
import com.mystipixel.royalskyblock.perk.PerkService
import com.mystipixel.royalskyblock.profile.GamemodeManager
import com.mystipixel.royalskyblock.profile.PlayerStateService
import com.mystipixel.royalskyblock.profile.ProfileManager
import com.mystipixel.royalskyblock.profile.SaveRotation
import com.mystipixel.royalskyblock.simulation.AgeCropSimulator
import com.mystipixel.royalskyblock.simulation.IslandScanner
import com.mystipixel.royalskyblock.simulation.StackingPlantSimulator
import com.mystipixel.royalskyblock.takeover.EcoMoves
import com.mystipixel.royalskyblock.takeover.EcoTakeOver
import com.mystipixel.royalskyblock.upgrade.UpgradeManager
import com.mystipixel.royalskyblock.util.ReloadSafeTasks
import com.mystipixel.royalskyblock.world.IslandWorldRules
import com.mystipixel.royalskyblock.world.IslandWorldService
import com.mystipixel.royalskyblock.world.NoOpIslandWorldService
import com.mystipixel.royalskyblock.world.asp.AspIslandWorldService
import com.mystipixel.royalcommon.storage.DbExecutor
import com.mystipixel.royalcommon.storage.MainThread
import com.mystipixel.royalcommon.storage.ServerId
import com.willfp.eco.core.bstats.EcoMetricsChart
import com.willfp.eco.core.config.base.ConfigYml
import com.willfp.libreforge.loader.LibreforgePlugin
import com.willfp.libreforge.loader.configs.ConfigCategory
import org.bukkit.configuration.file.FileConfiguration
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Player
import java.io.File
import java.io.IOException
import java.sql.SQLException
import java.time.Duration
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * RoyalSkyblock entry point. Every island is its own Advanced Slime Paper world, loaded on demand and
 * unloaded when empty. Kotlin because [LibreforgePlugin]'s APIs are; the rest of the plugin is Java.
 *
 * `onEnable`/`onDisable`/`reload` are final on `EcoPlugin`, so the work is in
 * [handleEnable]/[handleDisable]/[handleReload]:
 *  - Every repeating task lives in [createTasks]. `EcoPlugin.reload()` cancels all of this plugin's
 *    tasks and then re-invokes [createTasks]; a task registered anywhere else dies on the first reload.
 *  - Config reads go through [conf], never `getConfig()`, which logs a warning on every call under eco.
 */
class RoyalSkyblockPlugin : LibreforgePlugin() {

    // Built with the plugin, not in handleEnable: eco enables extensions before the host's handleEnable,
    // and they register into this.
    private val integrationRegistry = Integrations()

    private var generatorService: GeneratorService? = null
    private var storage: Storage? = null
    private var worldService: IslandWorldService? = null
    private var islandManager: IslandManager? = null
    private var worldRules: IslandWorldRules? = null
    private var mobSpawnService: IslandMobSpawnService? = null
    private var combatSource: CombatLevelSource? = null
    private var intimidationSource: CombatLevelSource? = null
    private var schematicService: SchematicService? = null
    private var profileManager: ProfileManager? = null
    private var stateService: PlayerStateService? = null
    private var playerSwitches: PlayerSwitches? = null
    private var islandTravel: IslandTravel? = null
    private var gamemodeManager: GamemodeManager? = null
    private val resetCooldown = com.mystipixel.royalskyblock.island.ResetCooldown(this)
    private val featureGate = com.mystipixel.royalskyblock.profile.FeatureGate(this)
    private var currencyService: CurrencyService? = null
    private var upgradeManager: UpgradeManager? = null
    private var levelService: LevelService? = null
    private var perkService: PerkService? = null
    private var unloadService: IslandUnloadService? = null
    private var islandScanner: IslandScanner? = null
    private var bankLevels: BankLevelManager? = null
    private val mayorsHook by lazy { RoyalMayorsHook(logger) }
    private var bankService: BankService? = null
    private var borderService: BorderService? = null

    // wallet lookups for the bank "deposit all"
    private var vaultHook: VaultHook? = null
    private var ecoBridge: EcoProfileBridge? = null
    private var foreignItems: ForeignItemListener? = null
    private var messageManager: MessageManager? = null
    private var guiManager: GuiManager? = null
    // resolves every placeholder; independent of PlaceholderAPI, both front ends share it
    private var placeholders: IslandPlaceholders? = null
    private var papiRegistered = false

    // SPIKE: which eco test slot each player is on (defaults to 1)
    private val ecoSlot: MutableMap<UUID, Int> = ConcurrentHashMap()

    // true once the ASP world backend initialised; when false, island world ops are unavailable
    @Volatile
    private var worldBackendReady = false

    // cached Bukkit view of config.yml; invalidated on reload and whenever setConfigValue writes
    @Volatile
    private var cachedConfig: FileConfiguration? = null

    init {
        instance = this
    }

    companion object {
        private var instance: RoyalSkyblockPlugin? = null

        @JvmStatic
        fun get(): RoyalSkyblockPlugin = instance!!

        // null while RoyalSkyblock is not enabled (not loaded yet, failed to enable, or disabled)
        @JvmStatic
        fun enabledOrNull(): RoyalSkyblockPlugin? = instance?.takeIf { it.isEnabled }
    }

    override fun loadConfigCategories(): List<ConfigCategory> = emptyList()

    /**
     * Read-side config accessor. Use this instead of `getConfig()` everywhere in the plugin.
     *
     * Reads `config.yml` off disk rather than via `configYml.toBukkit()`, whose nested sections don't
     * round-trip as Bukkit sections (a section inside `currencies` comes back null). eco still owns
     * writing and merging the file. Safe from [handleEnable] onwards.
     */
    fun conf(): FileConfiguration {
        cachedConfig?.let { return it }
        val loaded = YamlConfiguration.loadConfiguration(File(dataFolder, "config.yml"))
        cachedConfig = loaded
        return loaded
    }

    /**
     * Persist a single `config.yml` value through eco's config. Not `conf().set(...)` + `saveConfig()`:
     * [conf] is a converted copy, so that write would be dropped on the next read.
     */
    fun setConfigValue(path: String, value: Any?) {
        configYml.set(path, value)
        try {
            configYml.save()
        } catch (e: IOException) {
            logger.warning("Failed to save config.yml after setting $path: ${e.message}")
        }
        cachedConfig = null
    }

    // SQLITE/MYSQL use this plugin's own database; ECO uses eco's data layer like the rest of the suite.
    // SQLite stays the default. Switching to ECO migrates islands.db on first boot (migrateSqliteIfPresent).
    private fun createStorage(): Storage {
        val type = conf().getString("storage.type", "SQLITE")!!.trim().uppercase(Locale.ROOT)
        val sqliteFile = conf().getString("storage.sqlite-file", "islands.db")!!
        if (type == "MARIADB" && File(dataFolder, sqliteFile).isFile) {
            // versions up to 2026.52.5 called mariadb invalid and used the file
            logger.severe("storage.type is mariadb, so islands are kept in that database, and $sqliteFile in this folder")
            logger.severe("  is not read any more. If your islands are missing, they are in that file: stop the server and")
            logger.severe("  set storage.type to sqlite to go on using it. If all is well, rename the file.")
        }
        if (type == "ECO") {
            warnIfEcoStorageShared()
            return EcoStorage(this)
        }
        val serverId = ServerId.resolve(conf().getString("storage.server-id", ""), dataFolder.toPath())
        return SqlStorage(SqlSettings.fromConfig(conf().getConfigurationSection("storage"), serverId, dataFolder), logger)
    }

    // ECO storage is single-server: eco caches non-player data for the whole uptime and has no atomic
    // update, so servers sharing a handler drop each other's changes. Warn whenever the handler is shareable.
    private fun warnIfEcoStorageShared() {
        val ecoFolder = server.pluginManager.getPlugin("eco")?.dataFolder ?: return
        val handler = org.bukkit.configuration.file.YamlConfiguration
            .loadConfiguration(java.io.File(ecoFolder, "config.yml"))
            .getString("data-handler", "")!!.lowercase(Locale.ROOT)
        if (handler in setOf("mysql", "mariadb", "mongodb", "mongo")) {
            logger.warning("storage.type is ECO on eco's shared '$handler' handler. ECO storage is for ONE server:")
            logger.warning("  if more than one server runs RoyalSkyblock on this database, they overwrite each other's")
            logger.warning("  island list, pending upgrades and profile lists. For a network, use storage.type: mysql.")
        }
    }

    // Carry an existing islands.db into eco, once, on the boot that switches to it. Returns false to abort
    // startup rather than come up on a half-populated or empty store; the source file stays untouched
    // unless every row was written and read back.
    private fun migrateSqliteIfPresent(store: EcoStorage): Boolean {
        val file = File(dataFolder, conf().getString("storage.sqlite-file", "islands.db")!!)
        if (!file.isFile) {
            return true
        }
        // Migrated on an earlier boot: the marker can only have come from eco's storage, so eco saved the
        // migration and the file can go. (A blank marker just re-runs it; every write is keyed by a stable id.)
        if (store.migrationMarker() == file.name) {
            logger.info("eco has saved everything migrated from ${file.name}: retiring it now.")
            val confirmed = SqliteMigration(this, file, store)
            if (!confirmed.retireSource()) {
                return false
            }
            confirmed.cleanSidecars()
            return true
        }
        // A store with islands and no marker belongs to something else: stop rather than merge two servers'
        // islands. A retry after a half-finished run carries the marker, so it's fine.
        if (store.hasIslands() && store.migrationMarker().isBlank()) {
            logger.severe("${file.name} is present, but eco already holds islands that did not come")
            logger.severe("from a completed migration. Refusing to merge two sets of islands together. If")
            logger.severe("this server migrated last boot and then crashed, eco saved only part of it: move")
            logger.severe("eco's partial data aside, or set storage.type back to sqlite. ${file.name} is untouched.")
            return false
        }

        logger.info("storage.type is ECO and ${file.name} is present: migrating it into eco's data layer.")
        val migration = SqliteMigration(this, file, store)
        val report = migration.run()

        if (!report.ok()) {
            logger.severe("Migration FAILED. ${file.name} has been left exactly as it was:")
            for (problem in report.problems()) {
                logger.severe("  - $problem")
            }
            logger.severe("Nothing was deleted. Set storage.type back to sqlite to keep running on it.")
            return false
        }

        logger.info("Migrated ${report.summary()}: every row read back and matched.")
        store.setMigrationMarker(file.name)
        // Not retired yet: the read-back saw eco's memory, not its storage. The next boot confirms and retires it.
        logger.info("${file.name} is kept until the next restart confirms eco has saved all of it.")
        return true
    }

    // Background metadata writes go to one thread this plugin owns, so they run in order and can be
    // drained at shutdown (Bukkit cancels a disabling plugin's queued async tasks).
    private var dbExecutor: DbExecutor? = null

    /** Run [task] (a storage write) on the database thread; inline if that thread is gone (shutdown). */
    fun writeAsync(task: Runnable) {
        val executor = dbExecutor
        if (executor == null) {
            task.run()
            return
        }
        executor.submit("write", task)
    }

    // set first in handleEnable; the main-thread side of every database result and island world step
    private var reloadSafeTasks: ReloadSafeTasks? = null

    /**
     * For steps that must still run when a reload cancels this plugin's tasks. What is left at disable is
     * dropped; bank movements and upgrade purchases finish theirs there themselves.
     */
    fun reloadSafe(): ReloadSafeTasks = reloadSafeTasks!!

    /** The plugin's database thread. Null before enable finished and after shutdown. */
    fun db(): DbExecutor? = dbExecutor

    /**
     * Keep keys the shipped config.yml doesn't have. eco's default config.yml drops every such key at boot,
     * and several sections here are open lists the admin fills in (island.world-rules.gamerules ships
     * spawn_monsters commented out, island-mobs.families, ...), so a key the admin added vanished on restart.
     * Missing default keys are still added.
     */
    override fun createConfigYml(): ConfigYml = ConfigYml(this, false)

    override fun handleEnable() {
        this.messageManager = MessageManager(this)
        val tasks = ReloadSafeTasks(this)
        this.reloadSafeTasks = tasks
        this.dbExecutor = DbExecutor("RoyalSkyblock", MainThread { tasks.next(it) }, logger)

        val store = try {
            createStorage()
        } catch (e: IllegalArgumentException) {
            logger.severe("${e.message}: disabling RoyalSkyblock.")
            server.pluginManager.disablePlugin(this)
            return
        } catch (e: IOException) {
            logger.severe("Could not read or write ${ServerId.FILE_NAME}: ${e.message}. Disabling RoyalSkyblock.")
            server.pluginManager.disablePlugin(this)
            return
        }
        this.storage = store
        if (!store.connect()) {
            logger.severe("Storage failed to initialise: disabling RoyalSkyblock.")
            server.pluginManager.disablePlugin(this)
            return
        }
        if (store is SqlStorage) {
            releaseIslandClaims(store, "left from the last run")
            releaseLeftPlayers(store)
        }
        if (store is EcoStorage && !migrateSqliteIfPresent(store)) {
            logger.severe("Disabling RoyalSkyblock rather than running on incomplete data.")
            server.pluginManager.disablePlugin(this)
            return
        }

        this.ecoBridge = EcoProfileBridge()
        // Prefer eco resolving a player's data to their active profile (the copying bridge moves every key
        // twice per switch). Only on an eco that supports it; otherwise the bridge stays in charge.
        if (conf().getBoolean("profiles.eco-resolver", true) && ecoBridge!!.isPresent) {
            if (EcoProfileResolver.install(this)) {
                ecoBridge!!.isResolverActive = true
                logger.info("eco resolves profiles directly: progression is per-profile with no copying.")
            }
        }
        this.worldService = if (aspAvailable()) AspIslandWorldService(this) else NoOpIslandWorldService()
        this.schematicService = if (worldEditAvailable()) WorldEditSchematics(this) else NoOpSchematics()
        this.islandManager = IslandManager(this, store, worldService)
        this.worldRules = IslandWorldRules(this)
        this.stateService = PlayerStateService(this, store)
        this.gamemodeManager = GamemodeManager(this)
        this.vaultHook = VaultHook(this)
        this.currencyService = CurrencyService(this)
        this.upgradeManager = UpgradeManager(this)
        this.levelService = LevelService(this)
        this.perkService = PerkService(this)
        this.unloadService = IslandUnloadService(this)
        this.islandScanner = IslandScanner(this)
        this.profileManager = ProfileManager(this, store, stateService)
        if (ecoBridge!!.isResolverActive) {
            setUpEcoTakeOver(store, profileManager!!)
        }
        if (conf().getBoolean("network.enabled", false)) {
            this.playerSwitches = PlayerSwitches.create(this)
        }
        this.bankLevels = BankLevelManager(this)
        this.bankService = BankService(this, bankLevels, vaultHook)
        EconGuardHook.resolve({ profiles().loadedActiveProfileId(it) }, logger)?.let {
            bankService!!.setAuditSink(it)
            currencyService!!.setReport(it)
        }
        this.borderService = BorderService(this)
        this.guiManager = GuiManager(this)

        // Bring up the world backend asynchronously. Without ASP the plugin stays enabled but island world ops
        // are flagged unavailable so commands can explain.
        worldService!!.initialize().whenComplete { _, error ->
            if (error != null) {
                logger.severe("Island world backend unavailable: ${rootMessage(error)}")
                worldBackendReady = false
            } else {
                worldBackendReady = true
            }
            // the boot summary, once ASP status is known and every plugin has enabled (a later one may bring the economy)
            if (isEnabled) {
                server.scheduler.runTask(this, Runnable { printStatusPanel() })
            }
        }

        registerCommands()
        server.pluginManager.registerEvents(ProtectionListener(this), this)
        server.pluginManager.registerEvents(ProfileListener(this), this)
        playerSwitches?.let {
            server.pluginManager.registerEvents(LeavingPlayerListener(it), this)
            this.islandTravel = IslandTravel(this, it)
            it.start()
            logger.info("Players can change between the servers of this network; this one is '${it.sessions().serverId()}'.")
        }
        server.pluginManager.registerEvents(IslandRulesListener(this), this)
        server.pluginManager.registerEvents(VoidListener(this), this)
        server.pluginManager.registerEvents(CommandGateListener(this), this)
        server.pluginManager.registerEvents(FlowLimiterListener(this), this)
        val foreign = ForeignItemListener(this)
        this.foreignItems = foreign
        server.pluginManager.registerEvents(foreign, this)
        if (server.pluginManager.getPlugin("RoyalBank") != null) {
            logger.warning("RoyalBank is installed too. RoyalSkyblock has its own bank with an account per profile, and " +
                "the two are not meant to run together: see \"RoyalBank\" in the README.")
        }
        server.pluginManager.registerEvents(guiManager!!, this)
        server.pluginManager.registerEvents(borderService!!, this)

        // Registered with eco unconditionally, so %royalskyblock_...% resolves in eco configs without
        // PlaceholderAPI; the PAPI expansion is an extra front end onto the same resolver.
        val resolver = IslandPlaceholders(this)
        this.placeholders = resolver
        EcoPlaceholders.register(this, resolver)
        if (server.pluginManager.isPluginEnabled("PlaceholderAPI")) {
            papiRegistered = RoyalSkyblockExpansion(this, resolver).register()
        }

        // Offline simulation: the scanner dispatches a returning island's blocks to registered
        // BlockSimulators. Non-block things (minions) listen to IslandCatchupEvent instead.
        val scanner = islandScanner!!
        scanner.register(AgeCropSimulator(this))
        scanner.register(StackingPlantSimulator(this))
        server.pluginManager.registerEvents(scanner, this)

        this.generatorService = GeneratorService(this)
        server.pluginManager.registerEvents(GeneratorListener(this), this)
        server.pluginManager.registerEvents(IslandPortalListener(this), this)

        // island state published to libreforge as conditions
        IslandConditions.register()
        IslandTriggers.register()
        MenuChains.register()

        // registered after the services they read and every element their chains may use
        RoyalHolders.register(this)
        server.pluginManager.registerEvents(RoyalHolderListener(), this)

        startIslandMobSpawning()

        logger.info(
            "RoyalSkyblock enabled; metadata store: "
                + conf().getString("storage.type", "sqlite")!!.uppercase(Locale.ROOT)
                + ", island world source: " + conf().getString("world.slime-data-source", "file") + "."
        )

        // eco only invokes createTasks() from reload(), so start the repeating tasks once here.
        createTasks()

        // Deferred a tick: worlds and Vault economies register during other plugins' enable, which may run
        // after ours.
        server.scheduler.runTask(this, Runnable { ConfigValidator(this).validate() })
        // the full status panel prints once the ASP backend finishes initialising (see above)
    }

    /**
     * Every repeating task. Re-invoked by eco after `reload()` cancels all of this plugin's tasks, so it
     * runs once per enable and once per reload, always after a cancellation.
     */
    override fun createTasks() {
        val upgrades = upgradeManager ?: return // enable aborted (storage failure); nothing to tick

        // one-off jobs the reload cancelled half-way
        reloadSafeTasks?.resume()
        upgrades.resumePurchases()
        profileManager?.resumeSaves()
        levelService?.resumeScans()
        islandScanner?.resumeCatchups()
        unloadService?.resumeUnloads()

        server.scheduler.runTaskTimer(this, Runnable { upgrades.tick() }, 40L, 20L)
        // keeps this server's player and island claims alive for the other servers on a shared database
        if (storage is SqlStorage) {
            val period = SqlStorage.HANDOFF_STALE.toMillis() / 4 / 50
            server.scheduler.runTaskTimer(this, Runnable { submitHeartbeat() }, period, period)
        }
        playerSwitches?.let { switches ->
            server.scheduler.runTaskTimer(this, Runnable { switches.tick() }, 1L, 1L)
            // coop invites sent on another server
            server.scheduler.runTaskTimer(this, Runnable { profileManager?.announceInvites() }, 40L, 40L)
        }
        // pick up island and profile changes made by other servers on a shared database
        islandManager?.startVersionPoll(100L)
        profileManager?.startVersionPoll(100L)
        server.scheduler.runTaskTimer(this, Runnable { profileManager?.setAside()?.tick() }, 20L, 20L)
        // live upgrade-menu countdowns (no-op when nothing is cooking)
        server.scheduler.runTaskTimer(this, Runnable { guiManager?.tickOpenMenus() }, 20L, 20L)
        // background level refresh for occupied islands (0 = off)
        val autoRecalcMinutes = levelService!!.config().autoRecalcMinutes()
        if (autoRecalcMinutes > 0) {
            val period = autoRecalcMinutes * 60L * 20L
            server.scheduler.runTaskTimer(
                this, Runnable { levelService?.autoRecalcActiveIslands() }, period, period
            )
        }
        // perks tick (no-op when perks are disabled)
        val perkPeriod = perkService!!.refreshSeconds() * 20L
        server.scheduler.runTaskTimer(this, Runnable { perkService?.tick() }, perkPeriod, perkPeriod)
        // things removed coop members left behind that nobody claimed in time
        server.scheduler.runTaskTimer(this, Runnable { profileManager?.forfeits()?.tick() }, 1200L, 1200L)
        // drop empty island worlds
        server.scheduler.runTaskTimer(this, Runnable { unloadService?.tick() }, 200L, 100L)
        // periodic save of online players' profile state, a few players per tick (0 = off)
        val autosaveTicks = SaveRotation.intervalTicks(conf().getInt("profiles.autosave-interval-seconds", 300))
        if (autosaveTicks > 0) {
            val rotation = SaveRotation(autosaveTicks)
            server.scheduler.runTaskTimer(this, Runnable {
                for (uuid in rotation.next { server.onlinePlayers.map { it.uniqueId } }) {
                    server.getPlayer(uuid)?.let { profileManager?.autosave(it) }
                }
            }, 1L, 1L)
        }
        // trash retention pruning, shortly after startup and daily after
        server.scheduler.runTaskTimerAsynchronously(
            this, Runnable { islandManager?.trash()?.pruneOld() }, 20L * 120L, 20L * 60L * 60L * 24L
        )
        // Island mob spawning: null until startIslandMobSpawning has run; here it restarts the timer after a
        // reload. start() stops any old timer first.
        mobSpawnService?.start()

        // leaderboard refresh off-thread; the rank placeholder is served to eco too, so always keep it warm
        server.scheduler.runTaskTimerAsynchronously(this, Runnable {
            try {
                placeholders?.refreshLeaderboard()
            } catch (ex: Exception) {
                logger.warning("Placeholder leaderboard refresh failed: ${ex.message}")
            }
        }, 20L, 60L * 20L)
    }

    @Volatile
    private var heartbeatQueued = false

    // how many more heartbeats look for players a crash left behind; database thread
    private var leftoverPasses = 3

    // On the database thread; a heartbeat still queued there makes the next one skip. Renews this server's
    // island claims, and unloads any island another server took meanwhile (its claim lapsed while the database
    // was unreachable). On an error everything stays loaded and the next beat tries again.
    private fun submitHeartbeat() {
        val sql = storage as? SqlStorage ?: return
        val executor = dbExecutor ?: return
        val islands = islandManager ?: return
        if (heartbeatQueued) {
            return
        }
        heartbeatQueued = true
        val hosted = islands.hostedIslandIds()
        executor.submit("heartbeat", Runnable {
            try {
                sql.handoff().heartbeat()
                // PlayerSwitches refreshes its players itself, so this could free some who are on here
                if (leftoverPasses > 0 && playerSwitches == null) {
                    // straight after the refresh above, so no player who is on here now can be freed
                    leftoverPasses--
                    releaseLeftPlayers(sql)
                }
                profileManager?.retryReleases()
                sql.hosts().renewAll()
                val lost = hosted - sql.hosts().heldBy()
                if (lost.isNotEmpty()) {
                    executor.mainThread().execute { islands.hostLost(lost) }
                }
                sql.duplicates().beat()
            } catch (e: SQLException) {
                logger.warning("Heartbeat failed, island claims may not be renewed: ${e.message}")
            } finally {
                heartbeatQueued = false
            }
        })
    }

    // Players this server still had when it crashed: other servers keep them out until these rows go stale. Only
    // rows nobody refreshed for a while are freed, so after a quick restart the first heartbeats get the rest.
    private fun releaseLeftPlayers(sql: SqlStorage) {
        try {
            val released = sql.handoff().releaseLeftovers()
            if (released > 0) {
                logger.info("Released $released player(s) this server still had when it stopped without saving them.")
            }
        } catch (e: SQLException) {
            logger.warning("Could not release players left from the last run; they free themselves: ${e.message}")
        }
    }

    private fun releaseIslandClaims(sql: SqlStorage, why: String) {
        val hosts = sql.hosts() ?: return // never connected
        try {
            val released = hosts.releaseAll()
            if (released > 0) {
                logger.info("Released $released island claim(s) $why.")
            }
        } catch (e: SQLException) {
            logger.warning("Could not release this server's island claims ($why); they expire on their own: ${e.message}")
        }
    }

    // one-glance boot summary: which dependencies are active and what to configure first
    private fun printStatusPanel() {
        val vault = vaultHook?.isReady == true
        val storageType = conf().getString("storage.type", "sqlite")!!.uppercase(Locale.ROOT)
        val worldSource = conf().getString("world.slime-data-source", "file")
        logger.info("======================== RoyalSkyblock ========================")
        logger.info(
            " Islands (ASP)    : " + if (worldBackendReady) "READY (source: $worldSource)"
            else "UNAVAILABLE: install Advanced Slime Paper (island create/teleport off)"
        )
        logger.info(" Economy (Vault)  : " + if (vault) "READY" else "NOT FOUND: bank & coin costs disabled")
        logger.info(
            " Bank             : " + if (bankService!!.available()) "READY (native, $storageType)"
            else "needs Vault + bank.yml levels"
        )
        logger.info(
            " Schematics       : " + if (schematicService!!.isAvailable) "WorldEdit/FAWE (.schem)"
            else "built-in generator (install WorldEdit/FAWE for .schem)"
        )
        logger.info(
            " Progression (eco): " + if (ecoBridge!!.isPresent) "linked (skills/coins are per-profile)"
            else "not found (progression is not per-profile)"
        )
        logger.info(" Metadata storage : $storageType")
        logger.info(
            " Perks            : " + if (perkService!!.enabled()) "ON (${perkService!!.perkCount()} perks)"
            else "off (optional: set perks.enabled in config.yml)"
        )
        logger.info(
            " Placeholders     : registered with eco (%royalskyblock_...%)"
                + if (papiRegistered) " + PlaceholderAPI" else " (PlaceholderAPI not found)"
        )
        logger.info(" ---------------------------------------------------------------")
        logger.info(" Configure first  : spawn.world + currencies in config.yml")
        logger.info(" Commands: /is help  ·  Reload: /is reload  ·  See README.md")
        logger.info("===============================================================")
    }

    override fun handleDisable() {
        EcoProfileResolver.freeze(this)
        playerSwitches?.closing()
        // Save everyone online and every loaded island synchronously: the scheduler is stopping, so the
        // normal async saves won't run.
        var savedPlayers = 0
        var savedIslands = 0
        // bank and upgrade payments first, so what they take or hand back is in the inventories saved below
        bankService?.finishPending()
        upgradeManager?.finishPending()
        profileManager?.let { profiles ->
            for (player in server.onlinePlayers) {
                try {
                    profiles.handleShutdown(player)
                    savedPlayers++
                } catch (e: Exception) {
                    logger.warning("Failed to save ${player.name} on shutdown: ${e.message}")
                }
            }
        }
        val worlds = worldService
        val islands = islandManager
        if (worlds != null && islands != null) {
            for (world in server.worlds) {
                if (islands.getIslandByWorld(world) == null) {
                    continue // not an island (hub, base world, ...)
                }
                try {
                    // synchronous: Bukkit won't schedule tasks for a disabling plugin
                    worlds.saveIslandNow(world.name)
                    // Its metadata too, synchronously, stamped as unloaded so the downtime is caught up on next load.
                    islands.getIslandByWorld(world)?.let { island ->
                        val now = System.currentTimeMillis()
                        island.setUnloadedAt(now)
                        storage?.updateIslandUnloadedAt(island.id(), now)
                    }
                    savedIslands++
                } catch (e: Exception) {
                    logger.warning("Failed to save island ${world.name} on shutdown: ${e.message}")
                }
            }
        }
        // Worlds an extension loaded through the service (RoyalGarden's gardens) aren't islands, and an
        // extension's own disable runs after the loader below is closed, so save them here too.
        var savedOther = 0
        if (worlds != null) {
            for (name in worlds.loadedWorldNames()) {
                val world = server.getWorld(name)
                if (world != null && islands?.getIslandByWorld(world) != null) {
                    continue // saved above
                }
                try {
                    worlds.saveIslandNow(name)
                    savedOther++
                } catch (e: Exception) {
                    logger.warning("Failed to save world $name on shutdown: ${e.message}")
                }
            }
        }
        logger.info("Shutdown save: $savedPlayers player(s), $savedIslands island(s), $savedOther extension world(s).")

        // Let queued background writes finish before the pool they write to is closed. Queued autosaves taken
        // before the saves above are skipped, not written over them.
        dbExecutor?.let { executor ->
            val report = executor.shutdown(Duration.ofSeconds(15))
            if (!report.drained()) {
                logger.warning("Some background saves did not finish within 15s of shutdown and were dropped: "
                    + report.leftOver())
            }
        }
        dbExecutor = null
        bankService?.finishPending()   // what was still in the queue above when it gave up waiting
        playerSwitches?.close()
        // the writes above are done, but the tick that would hand out their outcome never comes
        profileManager?.finishAnswers()
        (storage as? SqlStorage)?.let { releaseIslandClaims(it, "at shutdown") }

        worldService?.shutdown()
        storage?.close()
        logger.info("RoyalSkyblock disabled.")
        instance = null
    }

    /**
     * Reload config and messages from disk. Called by `EcoPlugin.reload()` after it refreshes eco's
     * configs and cancels this plugin's tasks, and before it re-runs [createTasks]. Doesn't touch the
     * scheduler.
     */
    override fun handleReload() {
        cachedConfig = null // eco reloaded configYml underneath us
        messageManager?.reload()
        gamemodeManager?.reload()
        currencyService?.reload()
        upgradeManager?.reload()
        levelService?.reload()
        generatorService?.reload()
        perkService?.reload()
        bankLevels?.reload()
        borderService?.reload()
        borderService?.refreshAll() // re-apply borders live (colour/size/toggle changes)
        // invalidate before the menus reload, which compiles every chain and reports broken ones
        MenuChains.invalidate()
        guiManager?.reload()
        mobSpawnService?.reloadSettings() // toggling island-mobs.enabled on/off still needs a restart
        RoyalHolders.reload(this) // recompile perk/upgrade effect chains and re-provide them
        ConfigValidator(this).validate()
    }

    /**
     * bStats custom charts. eco registers bStats itself from the id in `eco.yml`; owners opt out in
     * plugins/bStats/config.yml.
     */
    override fun getCustomCharts(): List<EcoMetricsChart> = listOf(
        EcoMetricsChart.simplePie("storage_backend") {
            conf().getString("storage.type", "SQLITE")!!.uppercase(Locale.ROOT)
        },
        EcoMetricsChart.simplePie("island_world_backend") { if (worldBackendReady) "asp" else "none" },
        EcoMetricsChart.simplePie("island_mobs_enabled") {
            conf().getBoolean("island-mobs.enabled", false).toString()
        },
        EcoMetricsChart.simplePie("perks_enabled") { (perkService?.enabled() == true).toString() }
    )

    // eco injects the commands into the command map, so none need a commands: entry in plugin.yml
    private fun registerCommands() {
        CommandIsland(this, integrationRegistry).register()
        BankCommand(this).register()
    }

    /** Whether a Vault economy is present and ready (bank & coin costs depend on it). */
    fun economyReady(): Boolean = vaultHook?.isReady == true

    /** The player's Vault wallet balance (0 if no economy). */
    fun purseBalance(player: Player): Double = vaultHook?.balance(player) ?: 0.0

    /** The server's money; usable, and simply not ready, without Vault. Null only before the plugin has started. */
    fun vault(): VaultHook? = vaultHook

    // whether WorldEdit/FAWE is on the classpath, so the WE schematic impl can load
    private fun worldEditAvailable(): Boolean {
        if (!server.pluginManager.isPluginEnabled("WorldEdit")
            && !server.pluginManager.isPluginEnabled("FastAsyncWorldEdit")
        ) {
            return false
        }
        return try {
            Class.forName("com.sk89q.worldedit.WorldEdit", false, javaClass.classLoader)
            true
        } catch (noWorldEdit: ClassNotFoundException) {
            false
        }
    }

    // whether the ASP world API is on the classpath (the server is the ASP fork)
    private fun aspAvailable(): Boolean = try {
        Class.forName("com.infernalsuite.asp.api.AdvancedSlimePaperAPI", false, javaClass.classLoader)
        true
    } catch (notAsp: ClassNotFoundException) {
        false
    }

    /** Human-readable intimidation state for a player, shown by /is admin mobspawn status. */
    fun intimidationSummary(player: Player): String {
        val combat = combatSource
        val intimidation = intimidationSource
        if (combat == null || intimidation == null) {
            return "intimidation bridge not active"
        }
        val combatLevel = combat.levelOf(player)
        val stat = intimidation.levelOf(player)
        val ignore = if (conf().getBoolean("island-mobs.intimidation.cap-to-combat-level", true)) {
            minOf(combatLevel, stat)
        } else {
            stat
        }
        return "combat $combatLevel, intimidation $stat -> island mobs of level $ignore and below ignore you"
    }

    // The progression backend an admin named, or the only one installed when island-mobs.progression is
    // blank.
    private fun progressionBackend(): ProgressionProvider? {
        val configured = conf().getString("island-mobs.progression", "")?.trim().orEmpty()
        if (configured.isEmpty()) {
            return integrationRegistry.anyProgressionProvider()
        }
        val provider = integrationRegistry.progressionProvider(configured)
        if (provider == null) {
            logger.warning(
                "island-mobs.progression is '$configured' but nothing registered that backend. "
                    + "Registered: ${integrationRegistry.progressionProviderIds()}"
            )
        }
        return provider?.takeIf { it.available() }
    }

    // Start island mob spawning if enabled and a provider is installed. No mob backend: skip; no skills
    // backend: mobs fall back to level 1. Backends come from extensions.
    private fun startIslandMobSpawning() {
        if (!conf().getBoolean("island-mobs.enabled", false)) {
            return
        }
        val providerId = conf().getString("island-mobs.provider", "ecomobs")!!
        val provider = integrationRegistry.mobProvider(providerId)
        if (provider == null || !provider.available()) {
            logger.warning(
                "island-mobs is enabled but provider '$providerId' isn't available: island mob "
                    + "spawning is off. Registered providers: ${integrationRegistry.mobProviderIds()} "
                    + "(a backend comes from an extension in plugins/RoyalSkyblock/extensions/)."
            )
            return
        }

        var combat = CombatLevelSource { 1 }
        val skillId = conf().getString("island-mobs.combat-skill", "combat")!!
        val progression = progressionBackend()
        if (progression == null) {
            logger.info(
                "No skills backend registered: island mobs default to level 1. A backend comes from "
                    + "an extension in plugins/RoyalSkyblock/extensions/."
            )
        } else {
            val source = progression.skill(skillId, 1)
            if (source != null) {
                combat = source
            } else {
                logger.warning(
                    "${progression.id()} could not read skill '$skillId': island mobs default to level 1."
                )
            }
        }

        val service = IslandMobSpawnService(this, provider, combat)
        this.mobSpawnService = service
        service.start()
        logger.info("Island mob spawning: provider ${provider.id()}, ${service.familyCount()} families.")

        // the Talismans chain only grants the intimidation stat; this bridge makes weak island mobs ignore
        // the player
        if (conf().getBoolean("island-mobs.intimidation.enabled", true) && progression != null) {
            val statId = conf().getString("island-mobs.intimidation.stat", "intimidation")!!
            val stat = progression.stat(statId, 0)
            if (stat != null) {
                this.combatSource = combat
                this.intimidationSource = stat
                server.pluginManager.registerEvents(IslandMobTargetingBridge(this, combat, stat), this)
                logger.info("Intimidation bridge active (${progression.id()} stat: $statId).")
            } else {
                logger.warning(
                    "Intimidation bridge off: ${progression.id()} could not read stat '$statId'."
                )
            }
        }
    }

    /**
     * Where extensions register third-party backends (mob plugins, skills plugins). Safe to call from an
     * extension's `onEnable`: it exists from construction. See [Integrations].
     */
    fun integrations(): Integrations = integrationRegistry

    /**
     * Whether an extension may run, per `extensions.disabled` in config.yml. Extensions call this from
     * their own `onEnable` and return early if it says no. A missing or unreadable file reads as nothing
     * disabled.
     */
    fun extensionEnabled(name: String): Boolean =
        conf().getStringList("extensions.disabled").none { it.equals(name, ignoreCase = true) }

    fun generators(): GeneratorService = generatorService!!

    fun upgrades(): UpgradeManager = upgradeManager!!

    fun levels(): LevelService = levelService!!

    fun unloads(): IslandUnloadService = unloadService!!

    /**
     * Offline-simulation registry. Register a [com.mystipixel.royalskyblock.api.BlockSimulator] from your
     * onEnable to teach RoyalSkyblock how a block catches up on time its island spent unloaded.
     */
    fun simulators(): IslandScanner = islandScanner!!

    fun perks(): PerkService = perkService!!

    fun gamemodes(): GamemodeManager = gamemodeManager!!

    /** The wait between two island deletes. */
    fun resetCooldown(): com.mystipixel.royalskyblock.island.ResetCooldown = resetCooldown

    /** Gamemode feature rules applied to other plugins' events. */
    fun featureGate(): com.mystipixel.royalskyblock.profile.FeatureGate = featureGate

    fun currency(): CurrencyService = currencyService!!

    /** RoyalMayors perk multipliers; 1.0 for everything when RoyalMayors isn't installed. */
    fun mayors(): RoyalMayorsHook = mayorsHook

    fun messages(): MessageManager = messageManager!!

    fun gui(): GuiManager = guiManager!!

    fun bank(): BankService = bankService!!

    fun borders(): BorderService = borderService!!

    fun islands(): IslandManager = islandManager!!

    // the leaderboard's last snapshot of every island by level; empty until its first refresh
    fun rankedIslands(): List<Island> = placeholders?.ranked() ?: emptyList()

    fun worldRules(): IslandWorldRules = worldRules!!

    /** Null when island mob spawning is disabled or no provider was available. */
    fun mobSpawns(): IslandMobSpawnService? = mobSpawnService

    fun schematics(): SchematicService = schematicService!!

    fun worlds(): IslandWorldService = worldService!!

    fun storage(): Storage = storage!!

    fun profiles(): ProfileManager = profileManager!!

    /** Players changing between the servers of a network; null unless network.enabled is on and possible here. */
    fun network(): PlayerSwitches? = playerSwitches

    /** eco loads extensions before the plugin is enabled. */
    fun hasExtension(name: String): Boolean = extensionLoader.loadedExtensions.any { it.name == name }

    /**
     * Whether RoyalGarden keeps its Gardens where several servers can share them. Asked by reflection: it is updated
     * separately, and older versions can't.
     */
    fun gardensAreShared(): Boolean {
        val garden = extensionLoader.loadedExtensions.firstOrNull { it.name == "RoyalGarden" } ?: return false
        return try {
            garden.javaClass.getMethod("sharedBetweenServers").invoke(garden) == true
        } catch (_: ReflectiveOperationException) {
            false
        }
    }

    /** Sends players after islands open on another server; null when [network] is. */
    fun travel(): IslandTravel? = islandTravel

    /** The profile manager, or null before it exists (the resolver runs during startup). */
    fun profilesOrNull(): ProfileManager? = profileManager

    fun playerState(): PlayerStateService = stateService!!

    fun isWorldBackendReady(): Boolean = worldBackendReady

    fun eco(): EcoProfileBridge = ecoBridge!!

    fun foreignItems(): ForeignItemListener? = foreignItems

    private fun setUpEcoTakeOver(store: Storage, profiles: ProfileManager) {
        val values = EcoPlayerValues.of(server.pluginManager.getPlugin("eco"))
        if (values == null) {
            logger.warning("What players have in eco from before RoyalSkyblock can't be moved to their first profile " +
                "with this eco version.")
            return
        }
        val setting = { conf().getString("profiles.take-over-eco-data", "auto")!!.lowercase() }
        if (values.shared() && setting() != "true" && setting() != "false") {
            logger.warning("eco keeps its data in a shared database, so coins, skills and the like that players had " +
                "before RoyalSkyblock are not moved to their first profile: a server without RoyalSkyblock may be " +
                "using them. If none does, set profiles.take-over-eco-data to true before players join: it only " +
                "works for a player's very first profile. Set it to false to hide this.")
        }
        val automatic = {
            when (setting()) {
                "true" -> true
                "false" -> false
                else -> !values.shared()
            }
        }
        val serverId = (store as? SqlStorage)?.serverId() ?: ""
        profiles.setTakeOver(EcoTakeOver(values, store, automatic, serverId, logger))
        profiles.setEcoMoves(EcoMoves(values, store, automatic, serverId, logger))
    }

    fun ecoSlot(player: UUID): Int = ecoSlot.getOrDefault(player, 1)

    fun setEcoSlot(player: UUID, slot: Int) {
        ecoSlot[player] = slot
    }
}

private fun rootMessage(t: Throwable): String {
    var cause: Throwable = t
    while (cause.cause != null) {
        cause = cause.cause!!
    }
    return cause.message ?: cause.javaClass.simpleName
}
