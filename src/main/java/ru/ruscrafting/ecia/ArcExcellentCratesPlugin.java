package ru.ruscrafting.ecia;

import org.bukkit.entity.Player;
import org.bukkit.Location;
import ru.ruscrafting.ecia.admin.CratePositionEdits;
import ru.ruscrafting.ecia.catalog.CrateCatalog;
import org.bukkit.plugin.java.JavaPlugin;
import ru.ruscrafting.ecia.api.CrateLocationService;
import ru.ruscrafting.ecia.api.CrateAcquisitionSnapshot;
import ru.ruscrafting.ecia.runtime.EciaLocale;
import ru.ruscrafting.ecia.runtime.EciaRuntime;
import ru.ruscrafting.ecia.integration.CrateOpeningEffects;
import ru.ruscrafting.ecia.integration.ItemsAdderFurnitureAccess;
import ru.ruscrafting.ecia.integration.ManagedCratesService;
import ru.ruscrafting.ecia.integration.CrateKeyShopService;
import ru.ruscrafting.ecia.integration.ArcActivityTelemetryBridge;
import ru.arc.paper.display.PaperPacketDisplays;
import ru.arc.paper.api.ArcNativeCleanupService;
import ru.arc.paper.api.ArcSceneObservationService;
import ru.arc.paper.api.ArcRedisService;
import ru.arc.paper.redis.PaperRedisClient;
import ru.arc.paper.playerstate.NativePaperItemStackBinaryCodec;
import ru.arc.redis.network.ArcTaskRedisRequestTimeoutScheduler;
import ru.arc.paper.runtime.PaperPluginHotload;
import ru.arc.logging.ArcLogging;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BiFunction;

public class ArcExcellentCratesPlugin extends JavaPlugin {
    private static final String LEGACY_DATA_FOLDER = "ExcellentCratesItemsAdder";
    private volatile CrateCatalog catalog = CrateCatalog.empty();
    private CrateProtectionListener protectionListener;
    private EciaRuntime runtime;
    private ManagedCratesService managedCrates;
    private CrateKeyShopService keyShop;
    private CrateHologramService crateHolograms;
    private CrateAmbientEffectService ambientEffects;
    private PaperPacketDisplays packetDisplays;
    private CrateVisualSettingsStore visualSettings;
    private CrateVisualEditor visualEditor;
    private CrateLocationServiceRegistration crateLocationRegistration;
    private CompletableFuture<CrateReadNetwork> crateReadNetwork;
    private ru.arc.core.BoundedAsyncExecutor storage;
    private CompletableFuture<Void> nativeCleanupTail = CompletableFuture.completedFuture(null);
    private CompletableFuture<kotlin.Unit> storageDrain = CompletableFuture.completedFuture(kotlin.Unit.INSTANCE);
    private CompletableFuture<Void> closeDrain = CompletableFuture.completedFuture(null);
    private final PaperPluginHotload hotload = new PaperPluginHotload(this, this::stopRuntime);

    public CompletableFuture<Void> drained() {
        return CompletableFuture.allOf(storageDrain, nativeCleanupTail, closeDrain);
    }

    @Override
    public void onEnable() {
        try {
            hotload.beginGeneration();
            hotload.register();
            nativeCleanupTail = CompletableFuture.completedFuture(null);
            storageDrain = CompletableFuture.completedFuture(kotlin.Unit.INSTANCE);
            closeDrain = CompletableFuture.completedFuture(null);
            var cleanup = java.util.Objects.requireNonNull(getServer().getServicesManager().load(ArcNativeCleanupService.class),
                    "Required ARC native cleanup provider is not registered");
            ArcActivityTelemetryBridge.INSTANCE.install();
            ru.arc.core.PaperArcRuntime.installScheduling(this);
            storage = new ru.arc.core.BoundedAsyncExecutor("arc-excellent-crates", 1, 256);
            var prepared = storage.submit(this::prepare).get();
            finishEnable(prepared, cleanup);
        } catch (Exception | LinkageError failure) { failStartup("Could not start ArcExcellentCrates", failure); }
    }

    private void failStartup(String message, Throwable failure) {
        getLogger().log(java.util.logging.Level.SEVERE, message, failure);
        getServer().getPluginManager().disablePlugin(this);
    }

    private Prepared prepare() {
        migrateLegacyDataFolder();
        saveDefaultConfig();
        reloadConfig();
        var logging = new ru.arc.config.Config(getDataFolder().toPath(), "modules/logging.yml");
        var locale = new EciaLocale(getDataFolder().toPath(), legacyMessages());
        CrateCatalog loaded;
        try {
            loaded = CrateCatalog.load(getDataFolder().toPath());
        } catch (java.io.IOException failure) {
            throw new java.io.UncheckedIOException("Invalid crate catalog", failure);
        }
        var visuals = new CrateVisualSettingsStore(this, storage);
        visualSettings = visuals;
        return new Prepared(logging, locale, loaded, visuals);
    }

    private void finishEnable(Prepared prepared, ArcNativeCleanupService cleanup) {
        runtime = EciaRuntime.create(this, prepared.logging(), storage, cleanup);
        var activeRuntime = runtime;
        packetDisplays = new PaperPacketDisplays(this, "crate-visuals", runtime.nativeWork());
        var activeDisplays = packetDisplays;
        runtime.registerService(() -> { activeRuntime.trackNativeCleanup(activeDisplays.closeAsync()); });
        EciaLocale locale = runtime.installPreparedLocale(prepared.locale());
        var shopCommand = java.util.Objects.requireNonNull(getCommand("cratekeys"));
        shopCommand.setTabCompleter((sender, command, alias, arguments) -> java.util.List.of());
        shopCommand.setExecutor((sender, command, label, arguments) -> {
            sender.sendMessage(locale.renderPadded("key-shop.unavailable", sender, Map.of()));
            return true;
        });
        catalog = prepared.catalog();
        if (catalog.isLoaded() && getServer().getPluginManager().getPlugin("ExcellentCrates") != null) {
            throw new IllegalStateException("Remove ExcellentCrates before activating the local crate catalog");
        }
        startCrateReadNetwork();
        registerCrateLocationService();
        protectionListener = new CrateProtectionListener(catalog, runtime, locale.render("protected"));
        getServer().getPluginManager().registerEvents(protectionListener, this);
        visualSettings = registerService(prepared.visuals());
        runtime.registerStorageFlush(visualSettings::flushLatest);

        refreshRegistry();
        runtime.info("Protecting {} crate position(s).", catalog.positionCount());
        NetworkKeyReceiver networkKeyReceiver = registerService(new NetworkKeyReceiver(this));
        if (catalog.isLoaded()) {
            try {
                crateHolograms = registerService(new CrateHologramService(this, visualSettings, packetDisplays));
                ambientEffects = registerService(new CrateAmbientEffectService(this, visualSettings, packetDisplays));
                ArcSceneObservationService scenes = java.util.Objects.requireNonNull(
                        getServer().getServicesManager().load(ArcSceneObservationService.class), "ArcCore public scene observer is required");
                registerService(scenes.registerEntitySource(this, "crate-captions", crateHolograms));
                registerService(scenes.registerEntitySource(this, "crate-ambient", ambientEffects));
            } catch (RuntimeException | LinkageError failure) {
                runtime.error("Compact crate holograms are unavailable: {}", failure.toString());
            }
        }
        if (catalog.isLoaded()
                && getServer().getPluginManager().isPluginEnabled("ARC")) {
            try {
                ItemsAdderFurnitureAccess furniture = ItemsAdderFurnitureAccess.create();
                var positionEdits = registerService(new CratePositionEdits(this));
                visualEditor = registerService(new CrateVisualEditor(this, positionEdits, visualSettings, furniture, anchor -> {
                    if (crateHolograms != null) crateHolograms.refresh(anchor);
                    if (ambientEffects != null) ambientEffects.refresh();
                    if (keyShop != null) keyShop.reload();
                }, () -> {
                    refreshRegistry();
                }));
                protectionListener.setVisualEditorHandler(visualEditor::open);
                CrateOpeningEffects openingEffects = registerService(new CrateOpeningEffects(furniture, ambientEffects));
                registerService(new ArcCrateCommand(this, positionEdits, furniture, networkKeyReceiver, () -> {
                    if (crateHolograms != null) crateHolograms.reload();
                    if (ambientEffects != null) ambientEffects.refresh();
                    return kotlin.Unit.INSTANCE;
                }));
                managedCrates = registerService(new ManagedCratesService(
                        this, visualSettings, openingEffects, ambientEffects, packetDisplays, furniture));
                if (getServer().getPluginManager().isPluginEnabled("RedisEconomy")) {
                    try {
                        keyShop = registerService(new CrateKeyShopService(this));
                    } catch (RuntimeException | LinkageError failure) {
                        getLogger().log(java.util.logging.Level.SEVERE,
                                "Crate key shop could not start", failure);
                    }
                }
            } catch (RuntimeException | LinkageError failure) {
                runtime.error("Managed crate service is unavailable; furniture protection remains active: {}", failure.toString());
            }
        }
    }

    @Override
    public void onDisable() {
        try { hotload.prepare(); } finally { hotload.close(); }
    }

    private Map<String, CompletionStage<?>> stopRuntime() {
        var failures = new java.util.ArrayList<Throwable>();
        attempt(failures, this::unregisterCrateLocationService);
        if (protectionListener != null) {
            attempt(failures, protectionListener::clearManagedPreviewHandler);
            attempt(failures, protectionListener::clearVisualEditorHandler);
            attempt(failures, protectionListener::clear);
        }
        var active = runtime;
        var visuals = visualSettings;
        var worker = storage;
        storage = null;
        attempt(failures, () -> { if (active != null) active.close(); });
        if (active != null) {
            try { nativeCleanupTail = active.nativeCleanupDrain(); }
            catch (Throwable failure) { nativeCleanupTail = CompletableFuture.failedFuture(failure); }
        }
        runtime = null;
        // The host's detached native cursor needs future Main ticks; never join it here.
        attempt(failures, () -> {
            if (worker != null) storageDrain = worker.closeAsync(() -> {
                var persistenceFailures = new java.util.ArrayList<Throwable>();
                attempt(persistenceFailures, () -> { if (visuals != null) visuals.close(); });
                attempt(persistenceFailures, () -> { if (active != null) active.flushStorage(); });
                if (!persistenceFailures.isEmpty()) throw aggregate(persistenceFailures);
                return kotlin.Unit.INSTANCE;
            });
            storageDrain.join();
        });
        attempt(failures, hotload::retireGameplayRegistrations);
        attempt(failures, ArcLogging::close);
        closeDrain = failures.isEmpty() ? CompletableFuture.completedFuture(null)
                : CompletableFuture.failedFuture(aggregate(failures));
        if (!failures.isEmpty()) getLogger().log(java.util.logging.Level.SEVERE,
                "Could not close ArcExcellentCrates storage", aggregate(failures));
        catalog = CrateCatalog.empty();
        protectionListener = null;
        managedCrates = null;
        keyShop = null;
        crateHolograms = null;
        ambientEffects = null;
        packetDisplays = null;
        visualSettings = null;
        visualEditor = null;
        crateReadNetwork = null;
        Map<String, CompletionStage<?>> phases = new java.util.LinkedHashMap<>();
        phases.put("storage", storageDrain);
        phases.put("native", nativeCleanupTail);
        phases.put("close", closeDrain);
        return phases;
    }

    private static void attempt(java.util.List<Throwable> failures, Runnable close) {
        try { close.run(); } catch (Throwable failure) { failures.add(failure); }
    }

    private static RuntimeException aggregate(java.util.List<Throwable> failures) {
        var result = new IllegalStateException("Could not close every ArcExcellentCrates resource", failures.getFirst());
        failures.stream().skip(1).filter(error -> error != failures.getFirst()).forEach(result::addSuppressed);
        return result;
    }

    public boolean isPoolReady(String crateId) {
        return managedCrates != null && managedCrates.isPoolReady(crateId);
    }

    public CrateCatalog catalog() {
        return catalog;
    }

    String ambientDebugStatus() {
        requirePaperThread();
        return ambientEffects == null ? null : ambientEffects.debugStatus();
    }

    ManagedCratesService.OpeningStatus openingStatus() {
        requirePaperThread();
        return managedCrates == null ? null : managedCrates.openingStatus();
    }

    String readNetworkStatus() {
        var network = crateReadNetwork;
        if (network == null) return "unavailable";
        if (!network.isDone()) return "starting";
        return network.isCompletedExceptionally() ? "failed" : "initialized";
    }

    public void refreshRegistry() {
        if (runtime != null) runtime.updateRegistrySize(catalog.positionCount());
    }

    private record Prepared(ru.arc.config.Config logging, EciaLocale locale, CrateCatalog catalog,
                            CrateVisualSettingsStore visuals) { }

    public EciaRuntime runtime() {
        return runtime;
    }

    public boolean isCrateEditMode(Player player) {
        return protectionListener != null && protectionListener.isEditMode(player);
    }

    public boolean openCrateVisualEditor(Player player, CrateVisualTarget target) {
        return visualEditor != null && visualEditor.open(player, target);
    }

    /** Stable read-only boundary used by optional player-facing integrations. */
    public boolean isCrateLocation(Location location) {
        return location != null && location.getWorld() != null
                && catalog.getCrateAt(CratePosition.from(location)) != null;
    }

    private void registerCrateLocationService() {
        crateLocationRegistration = registerService(
                new CrateLocationServiceRegistration(this, new CrateLocationService() {
                    @Override
                    public boolean isCrateLocation(Location location) {
                        return ArcExcellentCratesPlugin.this.isCrateLocation(location);
                    }

                    @Override
                    public List<String> acquisitionCrateIds() {
                        return managedCrates == null ? List.of() : managedCrates.acquisitionCrateIds();
                    }

                    @Override
                    public CompletableFuture<CrateAcquisitionSnapshot> acquisitionSnapshotAsync(String crateId) {
                        return managedCrates == null
                                ? CompletableFuture.completedFuture(CrateAcquisitionSnapshot.unavailable(crateId))
                                : managedCrates.acquisitionSnapshotAsync(crateId);
                    }

                    @Override
                    public CompletableFuture<List<CrateAcquisitionSnapshot>> acquisitionSnapshotsAsync() {
                        requirePaperThread();
                        if (ownsCatalog()) return localAcquisitionSnapshots();
                        var network = crateReadNetwork;
                        return network == null ? CompletableFuture.completedFuture(List.of())
                                : network.thenCompose(CrateReadNetwork::acquisitionSnapshotsAsync)
                                        .exceptionally(failure -> List.of());
                    }

                    @Override
                    public CompletableFuture<org.bukkit.inventory.ItemStack> keyTemplateAsync(String keyId) {
                        requirePaperThread();
                        if (ownsCatalog()) return CompletableFuture.completedFuture(localKeyTemplate(keyId));
                        var network = crateReadNetwork;
                        return network == null ? CompletableFuture.completedFuture(null)
                                : network.thenCompose(reader -> reader.keyTemplateAsync(keyId))
                                        .exceptionally(failure -> null);
                    }
                })
        );
    }

    private void startCrateReadNetwork() {
        ArcRedisService service = getServer().getServicesManager().load(ArcRedisService.class);
        if (service == null) {
            getLogger().warning("Crate read network is unavailable: ArcRedisService is not registered");
            return;
        }
        var scheduler = ru.arc.core.Tasks.INSTANCE.getScheduler();
        String owner = getName();
        var opening = runtime.storage().submit(() -> {
            var redis = PaperRedisClient.openPrimary(service, owner);
            CrateReadNetwork reader = null;
            try {
                reader = new CrateReadNetwork(redis, this::ownsCatalog,
                        this::localAcquisitionSnapshots, this::localKeyTemplate,
                        NativePaperItemStackBinaryCodec.INSTANCE, System::currentTimeMillis,
                        scheduler, ArcTaskRedisRequestTimeoutScheduler.INSTANCE);
                redis.init();
                return reader;
            } catch (RuntimeException | Error failure) {
                try { if (reader == null) redis.close(); else reader.close(); }
                catch (Throwable cleanup) { failure.addSuppressed(cleanup); }
                throw failure;
            }
        });
        crateReadNetwork = opening;
        var activeRuntime = runtime;
        runtime.registerService(() -> {
            CompletableFuture<Void> closing = opening.handle((reader, failure) -> {
                if (reader != null) reader.close();
                return null;
            });
            if (closing.isDone()) closing.join();
            else activeRuntime.trackNativeCleanup(closing);
        });
        opening.whenComplete((reader, failure) -> {
            if (failure != null) getLogger().log(java.util.logging.Level.WARNING,
                    "Crate read network could not start; local read service remains available", failure);
        });
    }

    private boolean ownsCatalog() {
        return isEnabled() && catalog.isLoaded();
    }

    private CompletableFuture<List<CrateAcquisitionSnapshot>> localAcquisitionSnapshots() {
        return managedCrates == null ? CompletableFuture.completedFuture(List.of())
                : managedCrates.acquisitionSnapshotsAsync();
    }

    private org.bukkit.inventory.ItemStack localKeyTemplate(String keyId) {
        return managedCrates == null ? null : managedCrates.keyTemplate(keyId);
    }

    private static void requirePaperThread() {
        if (!org.bukkit.Bukkit.isPrimaryThread()) throw new IllegalStateException("Crate reads require the Paper thread");
    }

    private void unregisterCrateLocationService() {
        if (crateLocationRegistration == null) return;
        crateLocationRegistration.close();
        crateLocationRegistration = null;
    }

    /** Register a managed preview route without coupling protection to domain services. */
    public void setManagedPreviewHandler(BiFunction<Player, String, Boolean> handler) {
        if (protectionListener == null) {
            throw new IllegalStateException("Crate protection is not enabled");
        }
        protectionListener.setManagedPreviewHandler(handler);
    }

    public void clearManagedPreviewHandler() {
        if (protectionListener != null) {
            protectionListener.clearManagedPreviewHandler();
        }
    }

    public void setManagedOpenHandler(BiFunction<Player, CrateVisualTarget, Boolean> handler) {
        if (protectionListener == null) throw new IllegalStateException("Crate protection is not enabled");
        protectionListener.setManagedOpenHandler(handler);
    }

    public void clearManagedOpenHandler() {
        if (protectionListener != null) protectionListener.clearManagedOpenHandler();
    }

    public void resolveCompensatedOpening(java.util.UUID id) {
        if (managedCrates == null) throw new IllegalStateException("Managed crate service is unavailable");
        managedCrates.resolveCompensatedOpening(id);
    }

    /** Register an AutoCloseable feature service under the shared lifecycle. */
    public <T extends AutoCloseable> T registerService(T service) {
        if (runtime == null) {
            throw new IllegalStateException("ECIA runtime is not enabled");
        }
        return runtime.registerService(service);
    }

    private Map<String, String> legacyMessages() {
        Map<String, String> messages = new java.util.HashMap<>();
        for (String key : EciaLocale.REQUIRED_KEYS) {
            String value = getConfig().getString("messages." + key);
            if (value != null && !value.isBlank() && !value.toLowerCase(java.util.Locale.ROOT).contains("/ecia")) {
                messages.put(key, value);
            }
        }
        return Map.copyOf(messages);
    }

    private void migrateLegacyDataFolder() {
        Path current = getDataFolder().toPath();
        Path parent = current.getParent();
        if (parent == null) return;
        Path legacy = parent.resolve(LEGACY_DATA_FOLDER);
        if (!Files.isDirectory(legacy) || legacy.equals(current)) return;

        try {
            if (Files.exists(current)) {
                try (var entries = Files.list(current)) {
                    if (entries.findAny().isPresent()) {
                        throw new IllegalStateException("Both legacy and ArcExcellentCrates data folders contain files");
                    }
                }
                Files.delete(current);
            }
            Files.move(legacy, current);
            getLogger().info("Migrated data folder from " + LEGACY_DATA_FOLDER + " to ArcExcellentCrates.");
        } catch (IOException exception) {
            throw new IllegalStateException("Could not migrate the legacy plugin data folder", exception);
        }
    }
}
