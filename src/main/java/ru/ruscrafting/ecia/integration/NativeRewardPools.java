package ru.ruscrafting.ecia.integration;

import org.bukkit.inventory.ItemStack;
import ru.arc.core.BudgetedTaskQueue;
import ru.arc.paper.playerstate.NativePaperItemStackBinaryCodec;
import ru.ruscrafting.ecia.api.CrateAcquisitionReward;
import ru.ruscrafting.ecia.api.CrateAcquisitionSnapshot;
import ru.ruscrafting.ecia.catalog.Crate;
import ru.ruscrafting.ecia.catalog.Reward;
import ru.ruscrafting.ecia.inventory.NativeItemPayload;
import ru.ruscrafting.ecia.roll.PoolSnapshot;
import ru.ruscrafting.ecia.roll.RewardDefinition;

import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/** Builds the managed pool directly from the currently loaded native rewards. */
public final class NativeRewardPools {
    private static final String CURRENT_POOL = "current";

    /** The opening pool and read-only evidence captured from the same native rewards. */
    public record LoadedPool(PoolSnapshot pool, CrateAcquisitionSnapshot acquisition) { }

    private final NativeSeasonKeys keys;
    private final CatalogRewardBridge provider;
    private final NativeItemPayload payload;
    private final Consumer<String> issueSink;

    public NativeRewardPools(NativeSeasonKeys keys, CatalogRewardBridge provider,
            NativeItemPayload payload) {
        this(keys, provider, payload, ignored -> { });
    }

    public NativeRewardPools(NativeSeasonKeys keys, CatalogRewardBridge provider,
            NativeItemPayload payload, Consumer<String> issueSink) {
        this.keys = Objects.requireNonNull(keys, "keys");
        this.provider = Objects.requireNonNull(provider, "provider");
        this.payload = Objects.requireNonNull(payload, "payload");
        this.issueSink = Objects.requireNonNull(issueSink, "issueSink");
    }

    public Map<String, PoolSnapshot> install(ManagedCratesSettings settings) {
        Map<String, PoolSnapshot> installed = new java.util.HashMap<>();
        for (var configured : settings.cases().values()) {
            PoolSnapshot pool = loadCurrent(configured);
            if (pool != null) installed.put(configured.crateId(), pool);
        }
        return Map.copyOf(installed);
    }

    /** Starts on Paper; each native reward capture shares the runtime tick budget. */
    public CompletableFuture<Map<String, PoolSnapshot>> installAsync(ManagedCratesSettings settings,
            BudgetedTaskQueue work, Executor worker) {
        var configured = settings.cases().values().iterator();
        List<CompletableFuture<PoolSnapshot>> pending = new ArrayList<>();
        return work.submit(() -> true, () -> {
            if (configured.hasNext()) pending.add(loadCurrentAsync(configured.next(), work, worker));
            return !configured.hasNext();
        }).thenCompose(ignored -> CompletableFuture.allOf(pending.toArray(CompletableFuture[]::new)))
                .thenApplyAsync(ignored -> {
                    Map<String, PoolSnapshot> result = new java.util.HashMap<>();
                    for (var completed : pending) {
                        PoolSnapshot pool = completed.getNow(null);
                        if (pool != null) result.put(pool.crateId(), pool);
                    }
                    return Map.copyOf(result);
                }, worker);
    }

    public CompletableFuture<PoolSnapshot> loadCurrentAsync(ManagedCratesSettings.CaseSettings configured,
            BudgetedTaskQueue work, Executor worker) {
        return loadCurrentWithAcquisitionAsync(configured, work, worker)
                .thenApply(loaded -> loaded == null ? null : loaded.pool());
    }

    public CompletableFuture<LoadedPool> loadCurrentWithAcquisitionAsync(ManagedCratesSettings.CaseSettings configured,
            BudgetedTaskQueue work, Executor worker) {
        Capture capture = begin(configured);
        if (capture == null) return CompletableFuture.completedFuture(null);
        return work.submit(capture::current, capture::step).thenApplyAsync(ignored -> capture.finish(), worker);
    }

    /** Synchronous counterpart for maintenance. Existing opening receipts always keep their frozen pool. */
    public PoolSnapshot loadCurrent(ManagedCratesSettings.CaseSettings configured) {
        Capture capture = begin(configured);
        if (capture == null) return null;
        while (!capture.step()) { /* capture one reward at a time */ }
        LoadedPool loaded = capture.finish();
        return loaded == null ? null : loaded.pool();
    }

    private Capture begin(ManagedCratesSettings.CaseSettings configured) {
        try {
            Crate crate = keys.catalog().getCrateById(configured.crateId());
            if (crate == null) throw new IllegalStateException("missing crate");
            keys.cost(crate);
            if (configured.bundleSize() > crate.getRewards().size()) {
                throw new IllegalStateException("insufficient rewards for configured bundle");
            }
            return new Capture(crate, configured);
        } catch (RuntimeException failure) {
            issueSink.accept("crate=" + configured.crateId() + " reason=" + failure.getMessage());
            return null;
        }
    }

    /** Never publish a partial pool: omitting one unavailable model would change every other chance. */
    private final class Capture {
        private final Crate crate;
        private final ManagedCratesSettings.CaseSettings configured;
        private final List<Reward> rewards;
        private final List<CapturedReward> captured = new ArrayList<>();

        Capture(Crate crate, ManagedCratesSettings.CaseSettings configured) {
            this.crate = crate;
            this.configured = configured;
            this.rewards = crate.getRewards();
        }

        boolean current() {
            return keys.catalog().getCrateById(configured.crateId()) == crate;
        }

        boolean step() {
            Reward reward = rewards.get(captured.size());
            try {
                captured.add(captureReward(reward));
            } catch (RuntimeException failure) {
                issueSink.accept("crate=" + configured.crateId() + " reward=" + reward.getId()
                        + " reason=" + failure.getMessage());
                return true;
            }
            return captured.size() == rewards.size();
        }

        LoadedPool finish() {
            if (captured.size() != rewards.size()) return null;
            captured.sort(Comparator.comparing(CapturedReward::id));
            List<RewardDefinition> definitions = captured.stream().map(NativeRewardPools.this::encodeReward).toList();
            PoolSnapshot pool = currentPool(configured.crateId(), definitions,
                    configured.choiceCount(), configured.maxRerolls(), configured.bundleSize());
            double maximum = definitions.stream().mapToDouble(RewardDefinition::weight).max().orElseThrow();
            double total = 0.0d;
            for (RewardDefinition definition : definitions) total += definition.weight() / maximum;
            double denominator = total;
            List<CrateAcquisitionReward> acquisition = captured.stream()
                    .map(reward -> new CrateAcquisitionReward(reward.id(), reward.displayName(), reward.weight(),
                            (reward.weight() / maximum) / denominator, reward.category(), reward.entry()))
                    .toList();
            return new LoadedPool(pool, new CrateAcquisitionSnapshot(configured.crateId(), crate.getName(), true, acquisition));
        }
    }

    static PoolSnapshot currentPool(String crateId, List<RewardDefinition> rewards,
            int choiceCount, int maxRerolls, int bundleSize) {
        return new PoolSnapshot(crateId, CURRENT_POOL, rewards, choiceCount, maxRerolls, bundleSize);
    }

    /** Only native bytes and immutable catalog data cross the worker boundary. */
    private CapturedReward captureReward(Reward reward) {
        var codec = NativePaperItemStackBinaryCodec.INSTANCE;
        String category = "";
        String entry = "";
        byte[] delivery = null;
        switch (reward.getDelivery()) {
            case Reward.CatalogEntry ref -> {
                category = ref.category();
                entry = ref.entry();
            }
            case Reward.KeyGrant grant -> delivery = codec.encodeItem(keys.create(grant.keyId(), grant.amount()));
        }
        ItemStack preview = CrateItems.preview(reward, keys.catalog());
        return new CapturedReward(reward.getId(), reward.getName(), reward.getWeight(),
                category, entry, delivery, codec.encodeItem(preview));
    }

    private RewardDefinition encodeReward(CapturedReward captured) {
        String delivery = captured.delivery() == null
                ? provider.catalogReward(captured.category(), captured.entry(), captured.id())
                : payload.write(new CatalogRewardBridge.Recipe(1, CatalogRewardBridge.Provider.NATIVE_ITEMS,
                    "", "", "", "", List.of(Base64.getEncoder().encodeToString(captured.delivery())), captured.id()));
        String preview = payload.write(List.of(Base64.getEncoder().encodeToString(captured.preview())));
        return new RewardDefinition(captured.id(), captured.weight(), delivery, preview);
    }

    private record CapturedReward(String id, String displayName, double weight,
            String category, String entry, byte[] delivery, byte[] preview) { }
}
