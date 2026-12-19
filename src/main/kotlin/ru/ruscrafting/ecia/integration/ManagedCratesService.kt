package ru.ruscrafting.ecia.integration

import ru.ruscrafting.ecia.catalog.Crate
import ru.ruscrafting.ecia.catalog.CrateCatalog
import ru.ruscrafting.ecia.catalog.Reward

import org.bukkit.Location
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.command.CommandSender
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.server.ServerLoadEvent
import org.bukkit.inventory.ItemStack
import ru.arc.config.Config
import ru.arc.core.LifecycleTaskScope
import ru.arc.core.whenCompleteSync
import ru.arc.paper.display.PaperPacketDisplays
import ru.arc.paper.menu.PaperMenuConfiguration
import ru.arc.paper.api.ArcRedisService
import ru.arc.paper.redis.PaperRedisClient
import ru.ruscrafting.ecia.ARC_CRATE_ADMIN_PERMISSION
import ru.ruscrafting.ecia.ArcExcellentCratesPlugin
import ru.ruscrafting.ecia.KeyGrantRequest
import ru.ruscrafting.ecia.CrateAmbientEffectService
import ru.ruscrafting.ecia.CrateVisualSettingsStore
import ru.ruscrafting.ecia.CrateVisualTarget
import ru.ruscrafting.ecia.api.CrateAcquisitionSnapshot
import ru.ruscrafting.ecia.inventory.NativeItemPayload
import ru.ruscrafting.ecia.inventory.OpeningInventoryTransactions
import ru.ruscrafting.ecia.journal.DurableOpeningStore
import ru.ruscrafting.ecia.journal.OpeningLedger
import ru.ruscrafting.ecia.journal.OpeningRecord
import ru.ruscrafting.ecia.journal.PeriodicKeyLedger
import ru.ruscrafting.ecia.roll.PoolSnapshot
import ru.ruscrafting.ecia.roll.RewardDefinition
import ru.ruscrafting.ecia.roll.WeightedOfferGenerator
import ru.ruscrafting.ecia.screens.EciaMenuActions
import ru.ruscrafting.ecia.screens.EciaMenuConfiguration
import ru.ruscrafting.ecia.screens.EciaMenuScreens
import java.time.Clock
import java.time.Instant
import java.util.IdentityHashMap
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CancellationException
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.random.RandomGenerator

/** Owns managed openings and their player-facing entry points. */
class ManagedCratesService(
    private val plugin: ArcExcellentCratesPlugin,
    visualSettings: CrateVisualSettingsStore,
    openingEffects: CrateOpeningEffects,
    private val ambientEffects: CrateAmbientEffectService,
    packetDisplays: PaperPacketDisplays,
    furniture: ItemsAdderFurnitureAccess,
) : AutoCloseable, Listener {
    private val runtime = plugin.runtime()
    private val root = plugin.dataFolder.toPath()
    private val payload = NativeItemPayload()
    private val inventory = OpeningInventoryTransactions(payload)
    private val keys = NativeSeasonKeys(plugin.catalog())
    private val keyGlow = KeyCrateGlowService(plugin, keys, furniture, packetDisplays)
    private val rewards = CatalogRewardBridge(payload)
    private val rewardPools = NativeRewardPools(keys, rewards, payload) { issue ->
        runtime.error("Managed reward excluded: {}", issue)
    }
    private val lifecycleTasks = runtime.tasks()
    private val lifecycleToken = lifecycleTasks.token()
    private val storageExecutor = runtime.storage()
    private var settings = ManagedCratesSettings(false, emptyMap())
    private var configurationFailed = true
    private var pools = emptyMap<String, PoolSnapshot>()
    private var ledger: OpeningLedger? = null
    private var engine: ManagedOpeningEngine? = null
    private var mailExpiry: CompletableFuture<OpeningMailExpiry>? = null
    private var screens: EciaMenuScreens? = null
    private var router: NativeCrateInteractionRouter? = null
    private val roulette = WorldRouletteAnimator(plugin, runtime, payload, visualSettings, openingEffects, packetDisplays)
    private val inFlight = mutableSetOf<UUID>()
    private val playerSessions = mutableMapOf<UUID, Long>()
    private val activePlayers = mutableMapOf<UUID, Player>()
    private val recoveredPlayers = mutableSetOf<UUID>()
    private val dataSync = if (plugin.server.pluginManager.isPluginEnabled("HuskSync")) {
        HuskSyncReadiness(plugin, lifecycleTasks, ::recoverJoinedPlayer)
    } else null
    private var periodicKeys: PeriodicKeysService? = null
    @Volatile private var storageHealthy = false
    @Volatile private var pendingOpeningCount = 0
    private var pendingConfiguration: Configuration? = null
    private var ledgerLoadInProgress = false
    private var reloadGeneration = 0L
    private var modelRefresh = 0L
    private var modelListener: Listener? = null
    private var ready = false
    private var closed = false
    private var preparation = "config"

    class OpeningStatus(
        val ready: Boolean, preparation: String, val storageHealthy: Boolean?,
        val pools: Int?, val inFlight: Int, val pending: Int?,
    ) {
        val stage = when {
            preparation == "closed" -> "closed"
            storageHealthy == false -> "storage_unavailable"
            // A successful health probe does not re-enable a suspended opening engine.
            preparation == "ready" && !ready -> "reload_required"
            else -> preparation
        }
    }

    /** Only the cached owner state. Never request a fresh ledger count on the command path. */
    fun openingStatus() = OpeningStatus(
        ready = acquisitionReady() && storageHealthy && pools.isNotEmpty(),
        preparation = if (closed) "closed" else preparation,
        storageHealthy = storageHealthy.takeIf { ledger != null },
        pools = pools.size.takeUnless { configurationFailed },
        inFlight = inFlight.size,
        pending = pendingOpeningCount.takeIf { ledger != null },
    )

    init {
        plugin.server.pluginManager.registerEvents(this, plugin)
        ensureRouter()
        if (plugin.server.pluginManager.isPluginEnabled("ItemsAdder")) {
            modelListener = ItemsAdderModelsLoaded {
                lifecycleTasks.runSync(lifecycleToken) { if (!closed) refreshModels() }
            }.also { plugin.server.pluginManager.registerEvents(it, plugin) }
        }
        reload()
        plugin.setManagedPreviewHandler { player, id ->
            if (!configurationFailed && id !in settings.cases) false else {
                guarded(player) { preview(player, id) }
                true
            }
        }
        plugin.setManagedOpenHandler { player, target ->
            if (!configurationFailed && target.crateId() !in settings.cases) false else {
                guarded(player) { open(player, target.crateId(), target.anchor()) }
                true
            }
        }
    }

    /** Files prepare on the worker; native provider capture yields through the runtime tick budget. */
    fun reload() {
        roulette.close()
        ambientEffects.setRewards(emptyMap())
        keyGlow.configure(emptyMap(), settings.freeOpeningZone())
        ready = false
        configurationFailed = true
        preparation = "config"
        pendingConfiguration = null
        val generation = ++reloadGeneration
        asyncStorage { readSettings() to EciaMenuConfiguration.load(root) }
            .whenCompleteSync(lifecycleTasks, lifecycleToken) { prepared, failure ->
                if (closed || generation != reloadGeneration) return@whenCompleteSync
                if (failure != null || prepared == null) {
                    preparation = "config_failed"
                    runtime.error("Managed crate configuration rejected: {}", failure?.toString() ?: "empty candidate")
                    return@whenCompleteSync
                }
                val (nextSettings, menus) = prepared
                if (nextSettings.enabled && nextSettings.cases.keys != plugin.catalog().crates.map { it.id }.toSet()) {
                    preparation = "catalog_mismatch"
                    runtime.error("Configured cases do not match the local crate catalog")
                    return@whenCompleteSync
                }
                preparation = "pools"
                val pendingPools = if (nextSettings.enabled) rewardPools.installAsync(nextSettings, runtime.nativeWork(), storageExecutor)
                    else CompletableFuture.completedFuture(emptyMap())
                pendingPools.whenCompleteSync(lifecycleTasks, lifecycleToken) { nextPools, poolFailure ->
                    if (closed || generation != reloadGeneration) return@whenCompleteSync
                    if (poolFailure != null || nextPools == null) {
                        preparation = "pools_failed"
                        runtime.error("Managed native pools rejected: {}", poolFailure?.toString() ?: "empty pools")
                    } else configurationPrepared(Configuration(nextSettings, menus, nextPools), generation)
                }
            }
    }

    private fun configurationPrepared(candidate: Configuration, generation: Long) {
        settings = candidate.settings
        pendingConfiguration = candidate
        if (ledger != null) {
            install(candidate, generation, storageHealthy)
            return
        }
        preparation = "ledger"
        if (ledgerLoadInProgress) return
        ledgerLoadInProgress = true
        asyncStorage {
            val opened = OpeningLedger(DurableOpeningStore(root), Clock.systemUTC())
            val grants = PeriodicKeyLedger(root)
            LoadedLedger(opened, grants, grants.deliveredIds(),
                opened.pendingCount(), opened.available())
        }.whenCompleteSync(lifecycleTasks, lifecycleToken) { loaded, failure ->
            ledgerLoadInProgress = false
            if (failure != null) {
                if (pendingConfiguration != null) preparation = "ledger_failed"
                runtime.error("Managed opening storage could not load: {}", failure.toString())
                return@whenCompleteSync
            }
            val value = loaded ?: return@whenCompleteSync
            ledger = value.ledger
            startMailExpiry(value.ledger)
            val periodicInventory = OpeningInventoryTransactions(payload)
            val periodicIssuer = PeriodicKeyIssuer(value.periodicKeys, value.ledger, payload, periodicInventory,
                Clock.systemUTC(), storageExecutor, runtime.nativeWork(), this::isCurrentSession)
            periodicKeys = PeriodicKeysService(plugin, keys, periodicIssuer, value.periodicKeys, storageExecutor,
                object : PeriodicKeysService.PlayerAccess {
                    override fun acquire(player: Player): Long? {
                        if (!ready || !storageHealthy || roulette.isRolling(player.uniqueId)
                            || !playerDataReady(player)
                            || activePlayers[player.uniqueId] !== player || !inFlight.add(player.uniqueId)) return null
                        return session(player.uniqueId)
                    }
                    override fun recover(player: Player, session: Long) = checkNotNull(engine).recover(player, session)
                    override fun current(player: Player, session: Long) = isCurrentSession(player, session)
                    override fun release(player: Player, session: Long) {
                        if (isCurrentSession(player, session)) inFlight.remove(player.uniqueId)
                    }
                }, value.deliveredIds)
            storageHealthy = value.available
            runtime.updateRecoveryBacklog(value.pendingCount)
            pendingOpeningCount = value.pendingCount
            val latest = pendingConfiguration
            if (!closed && latest != null) {
                install(latest, reloadGeneration, value.available)
            }
        }
    }

    private fun install(candidate: Configuration, generation: Long, available: Boolean) {
        if (closed || generation != reloadGeneration) return
        val activeLedger = checkNotNull(ledger)
        runtime.installMenu(candidate.menuConfiguration)
        screens = EciaMenuScreens(candidate.menuConfiguration, payload)
        engine = ManagedOpeningEngine(activeLedger, WeightedOfferGenerator(RandomGenerator.getDefault()),
            inventory, payload, rewards::materialize, storageExecutor, runtime.nativeWork(),
            { player, session -> isCurrentSession(player, session) },
            ArcActivityTelemetryBridge::openingTransition)
        settings = candidate.settings
        storageHealthy = available
        publishModels(candidate.pools, generation, ++modelRefresh, initial = true)
    }

    fun isPoolReady(crateId: String): Boolean = acquisitionReady() && storageHealthy && crateId in pools

    /** A data reload must not destroy an active roulette, re-open the ledger or exchange the engine. */
    private fun refreshModels() {
        if (configurationFailed) {
            reload()
            return
        }
        if (!settings.enabled) return
        val generation = reloadGeneration
        val epoch = ++modelRefresh
        preparation = "models"
        pools = emptyMap()
        periodicKeys?.configure(settings, emptySet())
        rewardPools.installAsync(settings, runtime.nativeWork(), storageExecutor)
            .whenCompleteSync(lifecycleTasks, lifecycleToken) { updated, failure ->
                if (closed || generation != reloadGeneration || epoch != modelRefresh) return@whenCompleteSync
                if (failure != null || updated == null) {
                    preparation = "models_failed"
                    runtime.error("Crate model refresh failed: {}", failure.toString())
                } else publishModels(updated, generation, epoch, initial = false)
            }
    }

    private fun publishModels(updated: Map<String, PoolSnapshot>, generation: Long, epoch: Long, initial: Boolean) {
        preparation = "previews"
        val previews = mutableMapOf<String, List<ItemStack>>()
        val crates = updated.iterator()
        var rewards = emptyList<RewardDefinition>().iterator()
        var crateId: String? = null
        var items = mutableListOf<ItemStack>()
        runtime.nativeWork().submit({ !closed && generation == reloadGeneration && epoch == modelRefresh }) {
            if (rewards.hasNext()) {
                val reward = rewards.next()
                runCatching { payload.items(reward.previewPayload()).firstOrNull()?.takeUnless(ItemStack::isEmpty)?.clone() }
                    .getOrNull()?.let(items::add)
                false
            } else {
                crateId?.let { previews[it] = java.util.Collections.unmodifiableList(items) }
                if (crates.hasNext()) {
                    val (id, pool) = crates.next()
                    crateId = id
                    rewards = pool.rewards().iterator()
                    items = mutableListOf()
                    false
                } else true
            }
        }.thenCompose {
            ambientEffects.setRewards(previews)
        }.whenCompleteSync(lifecycleTasks, lifecycleToken) { _, failure ->
            if (closed || generation != reloadGeneration || epoch != modelRefresh) return@whenCompleteSync
            if (failure != null) {
                preparation = "previews_failed"
                runtime.error("Managed crate preview preparation failed: {}", failure.toString())
                return@whenCompleteSync
            }
            pools = updated
            preparation = when {
                !settings.enabled -> "disabled"
                updated.isEmpty() -> "no_pools"
                else -> "ready"
            }
            keyGlow.configure(settings.cases.filterKeys { it in updated }, settings.freeOpeningZone())
            periodicKeys?.configure(settings, updated.keys)
            if (initial) {
                ready = settings.enabled && storageHealthy
                configurationFailed = false
                recoverOnlinePlayersAfterInitialLedgerLoad()
                updateHealth()
            }
            runtime.info("Managed crate services loaded: cases={}, pending={}", pools.size, pendingOpeningCount)
        }
    }

    private fun ensureRouter() {
        if (router != null) return
        router = NativeCrateInteractionRouter(plugin, plugin.catalog(), { configurationFailed || it in settings.cases },
            { player, target -> guarded(player) { open(player, target.crate().id, target.anchor()) } },
            { player, crate -> guarded(player) { preview(player, crate.id) } },
            { player, target -> plugin.openCrateVisualEditor(player, CrateVisualTarget(target.crate().id, target.anchor())) },
            plugin::isCrateEditMode)
    }

    private fun open(player: Player, crateId: String, anchor: Location) {
        if (!ready || !storageHealthy || !player.hasPermission("ecia.use")) return message(player, "managed.unavailable")
        if (!playerDataReady(player)) return message(player, "managed.busy")
        if (roulette.isRolling(player.uniqueId)) return message(player, "managed.busy")
        val playerId = player.uniqueId
        val connected = activePlayers[playerId]
        if (connected != null && connected !== player) return message(player, "managed.busy")
        activePlayers[playerId] = player
        if (!inFlight.add(player.uniqueId)) return message(player, "managed.busy")
        val session = session(playerId)
        try {
        val crate = plugin.catalog().getCrateById(crateId)
        if (crate == null || !crate.hasPermission(player)) {
            inFlight.remove(player.uniqueId)
            return message(player, if (crate == null) "managed.unavailable" else "no-permission")
        }
        val caseRules = settings.cases[crateId]
        val period = caseRules?.freeOpenPeriod() ?: PeriodicVirtualOpening.Period.NONE
        val zone = settings.freeOpeningZone()
        val now = Instant.now()
        if (PeriodicPhysicalKey.expiredFor(player.inventory.itemInMainHand, playerId, crateId, period, now)) {
            // A pending inventory receipt must be settled before changing its preimage.
            observe(player, session, checkNotNull(engine).pending(playerId)) { pending ->
                if (pending.isPresent) {
                    if (pending.get().stage() == OpeningRecord.Stage.MAIL) finishSelection(player, pending.get())
                    else show(player, pending.get(), anchor)
                } else if (PeriodicPhysicalKey.discardExpiredHeldKey(player, crateId, period, Instant.now())) {
                    message(player, "key.periodic-expired")
                }
            }
            return
        }
        val generation = reloadGeneration
        currentPoolAsync(crateId).whenCompleteSync(lifecycleTasks, lifecycleToken) { loaded, failure ->
            val pool = loaded?.pool()
            if (!isCurrentSession(player, session)) return@whenCompleteSync
            if (failure != null || pool == null || generation != reloadGeneration || !ready) {
                inFlight.remove(playerId)
                if (failure != null) runtime.error("Could not capture managed reward pool: crate={}, error={}", crateId, failure.toString())
                message(player, "managed.unavailable")
            } else runCatching { openPrepared(player, crateId, anchor, session, pool) }.onFailure {
                inFlight.remove(playerId)
                runtime.error("Could not start managed opening: player={}, crate={}, error={}", playerId, crateId, it.toString())
                message(player, "managed.operation-refused")
            }
        }
        } catch (failure: Throwable) {
            inFlight.remove(player.uniqueId)
            throw failure
        }
    }

    private fun openPrepared(player: Player, crateId: String, anchor: Location, session: Long, pool: PoolSnapshot) {
        val playerId = player.uniqueId
        val crate = plugin.catalog().getCrateById(crateId)
        if (crate == null || !crate.hasPermission(player) || !player.hasPermission("ecia.use") || !ready || !storageHealthy) {
            inFlight.remove(playerId)
            return message(player, "managed.unavailable")
        }
        val period = settings.cases[crateId]?.freeOpenPeriod() ?: PeriodicVirtualOpening.Period.NONE
        val zone = settings.freeOpeningZone()
        val now = Instant.now()
        if (router?.allowManagedOpen(player, crate, anchor) != true) {
            inFlight.remove(player.uniqueId)
            return message(player, "managed.vetoed")
        }
        val cost = keys.cost(crate)
        val current = checkNotNull(engine)
        val window = if (period == PeriodicVirtualOpening.Period.NONE) null
            else PeriodicVirtualOpening.window(period, now, zone)
        val physicalAttempt: () -> CompletableFuture<OpeningRecord?> = {
            current.openPhysical(player, session, pool, keys.matches(cost.keyId()), cost.amount())
                .thenApply { opening -> opening.orElse(null) }
        }
        val matcher = periodicKeys?.matches(player, crateId, period)
        val attempt = if (window != null && matcher != null && cost.amount() == 1) {
            val id = PeriodicVirtualOpening.openingId(playerId, crateId, period, window)
            val exactKey = matcher.and { item -> PeriodicPhysicalKey.identify(item).map { it.id() == id }.orElse(false) }
            current.openPeriodicKey(player, session, pool, exactKey, id).thenCompose { opening ->
                if (opening.isPresent) CompletableFuture.completedFuture(opening.get()) else physicalAttempt()
            }
        } else physicalAttempt()
        observe(player, session, attempt) { record ->
            if (record != null) {
                if (record.stage() == OpeningRecord.Stage.MAIL) finishSelection(player, record)
                else show(player, record, anchor)
            } else {
                messageNoKeyUntilReset(player, period)
            }
        }
    }

    fun preview(player: Player, crateId: String) {
        if (!ready) return message(player, "managed.unavailable")
        val manager = plugin.catalog()
        val crate = manager.getCrateById(crateId) ?: return message(player, "managed.unavailable")
        if (!crate.hasPermission(player)) return message(player, "no-permission")
        val generation = reloadGeneration
        currentPoolAsync(crateId).whenCompleteSync(lifecycleTasks, lifecycleToken) { loaded, failure ->
            val pool = loaded?.pool()
            if (!player.isOnline || closed || !ready || generation != reloadGeneration || !crate.hasPermission(player)) return@whenCompleteSync
            if (failure != null || pool == null) {
                if (failure != null) runtime.error("Could not capture crate preview pool: crate={}, error={}", crateId, failure.toString())
                message(player, "managed.unavailable")
            } else presentPreview(player, crateId, manager, crate, pool, generation)
        }
    }

    private fun deliverAdminReward(player: Player, definition: RewardDefinition) {
        if (!player.isOnline || !storageHealthy || player.uniqueId in inFlight || roulette.isRolling(player.uniqueId)
            || !playerDataReady(player)) return message(player, "managed.busy")
        guarded(player) {
            val items = rewards.materialize(definition)
            if (items.isNullOrEmpty()) message(player, "managed.unavailable")
            else if (!inventory.grantPreview(player, items)) message(player, "managed.inventory-full")
        }
    }

    private fun presentPreview(player: Player, crateId: String,
        manager: CrateCatalog,
        crate: Crate, pool: PoolSnapshot, generation: Long) {
        if (plugin.catalog() !== manager || manager.getCrateById(crateId) !== crate) {
            return message(player, "managed.unavailable")
        }
        val grant = if (player.hasPermission(ARC_CRATE_ADMIN_PERMISSION)) {
            val displayedRewards = IdentityHashMap<RewardDefinition, Reward>()
            pool.rewards().forEach { definition ->
                crate.getReward(definition.id())?.let { displayedRewards[definition] = it }
            }
            ManagedPoolPreviewRewardGrant(
                player = player,
                crateId = crateId,
                manager = manager,
                crate = crate,
                rewardsByDefinition = displayedRewards,
                generation = generation,
                currentManager = { plugin.catalog() },
                currentGeneration = { reloadGeneration },
                isReady = { ready && !closed },
                hasAdminPermission = { player.hasPermission(ARC_CRATE_ADMIN_PERMISSION) },
                deliver = { deliverAdminReward(player, it) },
                auditAttempt = { playerId, targetCrateId, rewardId ->
                    plugin.logger.info(
                        "admin_pool_preview_reward_grant_attempt player_uuid=$playerId " +
                            "crate_id=$targetCrateId reward_id=$rewardId",
                    )
                },
            )
        } else null
        checkNotNull(screens).openPoolPreview(
            checkNotNull(runtime.menuOrNull()).runtime(),
            player,
            pool,
            EciaMenuActions(),
            grant?.let { it::grant },
        )
    }

    /** Main-thread, memory-only enumeration; each listed crate still needs a current capture. */
    fun acquisitionCrateIds(): List<String> =
        if (!acquisitionReady()) emptyList() else java.util.List.copyOf(settings.cases.keys.sorted())

    /** Read-only capture; accepted work always completes, including lifecycle invalidation. */
    fun acquisitionSnapshotAsync(crateId: String): CompletableFuture<CrateAcquisitionSnapshot> {
        val unavailable = CrateAcquisitionSnapshot.unavailable(crateId)
        if (!acquisitionReady() || crateId !in settings.cases) {
            return CompletableFuture.completedFuture(unavailable)
        }
        val generation = reloadGeneration
        return try {
            val manager = plugin.catalog()
            val crate = manager.getCrateById(crateId)
                ?: return CompletableFuture.completedFuture(unavailable)
            currentPoolAsync(crateId).thenCompose { loaded ->
                lifecycleTasks.callSync(lifecycleToken) {
                    if (loaded == null || !acquisitionReady() || generation != reloadGeneration
                        || plugin.catalog() !== manager || manager.getCrateById(crateId) !== crate) unavailable
                    else loaded.acquisition()
                }
            }
        } catch (failure: RuntimeException) {
            CompletableFuture.failedFuture<CrateAcquisitionSnapshot>(failure)
        }.exceptionally { failure ->
            if (failure !is CancellationException && failure.cause !is CancellationException) {
                runtime.error("Could not capture crate acquisition pool: crate={}, error={}", crateId, failure.toString())
            }
            unavailable
        }
    }

    /** One current generation; every individual pool retains its full native denominator. */
    fun acquisitionSnapshotsAsync(): CompletableFuture<List<CrateAcquisitionSnapshot>> {
        val generation = reloadGeneration
        val captures = acquisitionCrateIds().map(::acquisitionSnapshotAsync)
        return CompletableFuture.allOf(*captures.toTypedArray()).thenCompose {
            lifecycleTasks.callSync(lifecycleToken) {
                if (!acquisitionReady() || generation != reloadGeneration) emptyList()
                else java.util.List.copyOf(captures.map { it.join() })
            }
        }.exceptionally { emptyList() }
    }

    /** Memory-only native factory; no inventory, player, ledger or grant is involved. */
    fun keyTemplate(keyId: String): ItemStack? {
        check(org.bukkit.Bukkit.isPrimaryThread()) { "Native key templates require the Paper thread" }
        if (!acquisitionReady() || !KeyGrantRequest.safeKeyId(keyId) || !plugin.catalog().isLoaded) return null
        if (plugin.catalog().getKeyById(keyId) == null) return null
        return keys.create(keyId, 1)
    }

    private fun acquisitionReady(): Boolean = !closed && ready && !configurationFailed
        && plugin.catalog().isLoaded

    private fun currentPoolAsync(crateId: String): CompletableFuture<NativeRewardPools.LoadedPool?> =
        settings.cases[crateId]?.let { rewardPools.loadCurrentWithAcquisitionAsync(it, runtime.nativeWork(), storageExecutor) }
            ?: CompletableFuture.completedFuture(null)

    private fun show(player: Player, record: OpeningRecord, anchor: Location? = null) {
        when (record.stage()) {
            OpeningRecord.Stage.CHOOSING -> selectAndAnimate(player, record, anchor)
            OpeningRecord.Stage.MAIL -> {
                player.closeInventory()
                message(player, if (record.preparedReward().isEmpty()) "managed.pending" else "managed.inventory-full")
            }
            OpeningRecord.Stage.DELIVERED -> player.closeInventory()
            OpeningRecord.Stage.EXPIRED -> { player.closeInventory(); message(player, "managed.expired") }
            OpeningRecord.Stage.ABORTED -> { player.closeInventory(); message(player, "managed.key-not-consumed") }
            else -> { player.closeInventory(); message(player, "managed.review") }
        }
    }

    private fun selectAndAnimate(player: Player, opening: OpeningRecord, anchor: Location?) {
        if (!inFlight.add(player.uniqueId)) return message(player, "managed.busy")
        val session = session(player.uniqueId)
        val reward = opening.offers().firstOrNull()
        if (reward == null) {
            inFlight.remove(player.uniqueId)
            return message(player, "managed.operation-refused")
        }
        observe(player, session, checkNotNull(engine).select(player, opening.id(), opening.revision(), reward.id())) { selected ->
            player.closeInventory()
            val animated = anchor != null && roulette.start(player, anchor, selected) {
                guarded(player) { finishSelection(player, selected) }
            }
            if (!animated) finishSelection(player, selected)
        }
    }

    private fun finishSelection(player: Player, selected: OpeningRecord) {
        if (!player.isOnline) return
        val session = session(player.uniqueId)
        if (!inFlight.add(player.uniqueId)) return message(player, "managed.busy")
        observe(player, session, checkNotNull(engine).claim(player, session, selected.id(), selected.revision())) { claimed ->
            show(player, claimed)
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onJoin(event: PlayerJoinEvent) {
        val player = event.player
        val id = player.uniqueId
        playerSessions[id] = (playerSessions[id] ?: 0L) + 1L
        activePlayers[id] = player
        recoveredPlayers.remove(id)
        recoverJoinedPlayer(player)
    }

    /** A join can precede asynchronous ledger loading; recover it once installation completes. */
    private fun recoverOnlinePlayersAfterInitialLedgerLoad() {
        val players = plugin.server.onlinePlayers.toTypedArray().iterator()
        runtime.nativeWork().submit({ !closed }) {
            if (players.hasNext()) {
                val player = players.next()
                val id = player.uniqueId
                val current = activePlayers[id]
                if (player.isOnline && (current == null || current === player)) {
                    activePlayers[id] = player
                    playerSessions.putIfAbsent(id, 1L)
                    recoverJoinedPlayer(player)
                }
            }
            !players.hasNext()
        }.whenComplete { _, failure -> if (failure != null && !closed) runtime.error("Could not finish crate player recovery: {}", failure.toString()) }
    }

    private fun recoverJoinedPlayer(player: Player) {
        val current = engine ?: return
        val id = player.uniqueId
        if (!player.isOnline || activePlayers[id] !== player || !playerDataReady(player) || id in recoveredPlayers) return
        if (!inFlight.add(id)) return
        recoveredPlayers.add(id)
        val session = session(id)
        current.playerDataLoaded(player, session).thenCompose { current.pending(id) }.also { future ->
            observe(player, session, future) { pending ->
                if (pending.isPresent) message(player, "managed.pending")
                periodicKeys?.playerDataLoaded(player)
            }
        }
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        val id = event.player.uniqueId
        roulette.cancel(id)
        periodicKeys?.playerLeft(event.player)
        recoveredPlayers.remove(id)
        inventory.playerLeft(id)
        inFlight.remove(id)
        playerSessions[id] = (playerSessions[id] ?: 0L) + 1L
        if (activePlayers[id] === event.player) activePlayers.remove(id)
    }

    @EventHandler
    fun onServerLoad(event: ServerLoadEvent) {
        reloadManagedCratesAfterServerLoad(settings.enabled, configurationFailed, lifecycleTasks) {
            if (!closed) reload()
        }
    }

    private fun readSettings(): ManagedCratesSettings {
        Config(root, "features.yml").mergeMissingFromBundled("features.yml")
        return ManagedCratesSettings.read(
            YamlConfiguration.loadConfiguration(root.resolve("features.yml").toFile()),
        ) { warning -> runtime.warn("Managed crate setting: {}", warning) }
    }

    private fun messageNoKeyUntilReset(player: Player, period: PeriodicVirtualOpening.Period) {
        if (period == PeriodicVirtualOpening.Period.NONE) return message(player, "managed.no-key")
        val whenKey = if (period == PeriodicVirtualOpening.Period.DAILY) "key.next-daily" else "key.next-weekly"
        val reset = PlainTextComponentSerializer.plainText().serialize(runtime.locale().render(whenKey, player, emptyMap()))
        message(player, "managed.no-key-until-reset", mapOf("next_reset" to reset))
    }

    private fun <T> observe(player: Player, session: Long, future: CompletableFuture<T>, success: (T) -> Unit) {
        future.whenCompleteSync(lifecycleTasks, lifecycleToken) { value, failure ->
            val id = player.uniqueId
            if (!isCurrentSession(player, session)) return@whenCompleteSync
            inFlight.remove(id)
            if (failure != null) {
                runtime.warn("Managed crate operation refused for {}: {}", player.name, failure.toString())
                refreshStorageHealth()
                message(player, "managed.operation-refused")
                updateHealth()
                return@whenCompleteSync
            }
            if (closed) return@whenCompleteSync
            try {
                @Suppress("UNCHECKED_CAST")
                success(value as T)
            } catch (thrown: Throwable) {
                runtime.warn("Managed crate completion refused for {}: {}", player.name, thrown.toString())
                message(player, "managed.operation-refused")
                refreshStorageHealth()
            }
            updateHealth()
        }
    }

    private fun refreshStorageHealth() {
        val current = engine ?: return
        current.available().whenCompleteSync(lifecycleTasks, lifecycleToken) { available, failure ->
            if (failure != null || available == null) return@whenCompleteSync
            storageHealthy = available
            if (!available) ready = false
        }
    }

    fun resolveCompensatedOpening(id: UUID) {
        check(!closed) { "Managed crate service is closed" }
        val current = checkNotNull(engine) { "Managed opening storage is not ready" }
        current.resolveCompensatedOpening(id)
            .thenCompose { resolved -> current.pendingCount().thenApply { resolved to it } }
            .whenCompleteSync(lifecycleTasks, lifecycleToken) { result, failure ->
                if (failure != null || result == null) {
                    runtime.warn("Compensated opening resolution refused id={}: {}", id, failure.toString())
                    plugin.server.consoleSender.sendMessage("Opening $id resolution refused: ${failure?.cause?.message ?: failure?.message}")
                    refreshStorageHealth()
                    return@whenCompleteSync
                }
                val (resolved, count) = result
                pendingOpeningCount = count
                runtime.updateRecoveryBacklog(count)
                runtime.info("Resolved compensated opening id={} player={}", resolved.id(), resolved.playerId())
                plugin.server.consoleSender.sendMessage("Opening $id marked DELIVERED after manual compensation. No items granted.")
            }
    }

    private fun updateHealth() {
        engine?.pendingCount()?.whenCompleteSync(lifecycleTasks, lifecycleToken) { count, failure ->
            if (failure == null && count != null) {
                pendingOpeningCount = count
                runtime.updateRecoveryBacklog(count)
            }
        }
    }

    private fun session(playerId: UUID): Long = playerSessions.getOrPut(playerId) { 1L }

    private fun isCurrentSession(player: Player, expected: Long): Boolean =
        player.isOnline && playerSessions[player.uniqueId] == expected && activePlayers[player.uniqueId] === player && playerDataReady(player)

    private fun playerDataReady(player: Player): Boolean = dataSync?.isReady(player) != false

    private fun <T> asyncStorage(action: () -> T): CompletableFuture<T> = storageExecutor.submit(action)

    private fun startMailExpiry(opened: OpeningLedger) {
        if (mailExpiry != null) return
        val service = plugin.server.servicesManager.load(ArcRedisService::class.java)
        if (service == null) {
            runtime.warn("Inactive crate mail expiry is unavailable: ArcRedisService is not registered")
            return
        }
        val owner = plugin.name
        mailExpiry = asyncStorage {
            val redis = PaperRedisClient.openPrimary(service, owner)
            var expiry: OpeningMailExpiry? = null
            try {
                expiry = OpeningMailExpiry(redis, opened, storageExecutor, lifecycleTasks,
                    onExpired = { count ->
                        runtime.info("Expired {} crate mail record(s) after seven days of network inactivity", count)
                        lifecycleTasks.runSync(lifecycleToken) { if (!closed) updateHealth() }
                    },
                    report = { operation, failure ->
                        if (failure == null) runtime.info("Crate mail expiry {}", operation)
                        else {
                            plugin.logger.log(java.util.logging.Level.WARNING, "Crate mail expiry $operation", failure)
                            lifecycleTasks.runSync(lifecycleToken) {
                                if (!closed) { refreshStorageHealth(); updateHealth() }
                            }
                        }
                    })
                redis.init()
                expiry
            } catch (failure: Throwable) {
                try { if (expiry == null) redis.close() else expiry.close() }
                catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
                throw failure
            }
        }.whenComplete { _, failure ->
            if (failure != null) plugin.logger.log(java.util.logging.Level.WARNING, "Could not start inactive crate mail expiry", failure)
        }
    }

    private fun guarded(sender: CommandSender, action: () -> Unit) {
        runCatching(action).onFailure { failure ->
            runtime.warn("Crate operation refused for {}: {}", sender.name, failure.toString())
            message(sender, "managed.operation-refused")
        }
    }

    private fun message(sender: CommandSender, key: String, values: Map<String, String> = emptyMap()) {
        sender.sendMessage(runtime.locale().renderPadded(key, sender, values))
    }

    override fun close() {
        if (closed) return
        closed = true
        mailExpiry?.handle<Void> { expiry, _ -> expiry?.close(); null }?.let { closing ->
            if (closing.isDone) closing.join() else runtime.trackNativeCleanup(closing)
        }
        ready = false
        roulette.close()
        plugin.clearManagedPreviewHandler()
        plugin.clearManagedOpenHandler()
        modelListener?.let { HandlerList.unregisterAll(it) }
        router?.close()
        periodicKeys?.close()
        dataSync?.close()
        keyGlow.close()
        keys.close()
        HandlerList.unregisterAll(this)
    }

    private data class Configuration(
        val settings: ManagedCratesSettings,
        val menuConfiguration: PaperMenuConfiguration,
        val pools: Map<String, PoolSnapshot>,
    )

    private data class LoadedLedger(
        val ledger: OpeningLedger,
        val periodicKeys: PeriodicKeyLedger,
        val deliveredIds: Set<UUID>,
        val pendingCount: Int,
        val available: Boolean,
    )

}

// Keep the event type out of listeners registered on servers without ItemsAdder.
private class ItemsAdderModelsLoaded(private val refresh: () -> Unit) : Listener {
    @EventHandler
    fun onLoad(@Suppress("UNUSED_PARAMETER") event: dev.lone.itemsadder.api.Events.ItemsAdderLoadDataEvent) = refresh()
}

internal class ManagedPoolPreviewRewardGrant(
    private val player: Player,
    private val crateId: String,
    private val manager: CrateCatalog,
    private val crate: Crate,
    rewardsByDefinition: IdentityHashMap<RewardDefinition, Reward>,
    private val generation: Long,
    private val currentManager: () -> CrateCatalog,
    private val currentGeneration: () -> Long,
    private val isReady: () -> Boolean,
    private val hasAdminPermission: () -> Boolean,
    private val auditAttempt: (UUID, String, String) -> Unit,
    private val deliver: (RewardDefinition) -> Unit,
) {
    private val rewardsByDefinition = IdentityHashMap(rewardsByDefinition)

    fun grant(definition: RewardDefinition) {
        if (!hasAdminPermission() || !isReady() || currentGeneration() != generation) return
        if (runCatching(currentManager).getOrNull() !== manager) return
        if (runCatching { manager.getCrateById(crateId) !== crate || !crate.hasPermission(player) }.getOrDefault(true)) return
        val reward = rewardsByDefinition[definition] ?: return
        if (runCatching {
                reward.id != definition.id() || crate.getReward(reward.id) !== reward
            }.getOrDefault(true)
        ) return
        auditAttempt(player.uniqueId, crateId, reward.id)
        deliver(definition)
    }
}

internal fun reloadManagedCratesAfterServerLoad(
    settingsEnabled: Boolean,
    configurationFailed: Boolean,
    tasks: LifecycleTaskScope,
    reload: () -> Unit,
) {
    // PlayerParticles 8.13 parses preset groups three ticks after enable, after ServerLoadEvent.
    if (settingsEnabled || configurationFailed) tasks.runLater(4L, reload)
}
