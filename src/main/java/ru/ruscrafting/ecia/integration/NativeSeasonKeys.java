package ru.ruscrafting.ecia.integration;

import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import ru.ruscrafting.ecia.catalog.Crate;
import ru.ruscrafting.ecia.catalog.CrateCatalog;
import ru.ruscrafting.ecia.catalog.CrateKey;

import java.time.Instant;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;

/** Physical keys retain the string tag written by ExcellentCrates 6.6.1 for existing inventories. */
public final class NativeSeasonKeys implements AutoCloseable {
    public static final String LEGACY_SEASON = "launch";
    static final NamespacedKey KEY_ID = new NamespacedKey("excellentcrates", "crate_key.id");
    private static final NamespacedKey SEASON = new NamespacedKey("ecia", "season");
    private final CrateCatalog catalog;
    private Map<String, String> templateSeasons = Map.of();

    public NativeSeasonKeys(CrateCatalog catalog) {
        this.catalog = Objects.requireNonNull(catalog);
    }

    CrateCatalog catalog() { return catalog; }

    public record KeyCost(String keyId, int amount) { }
    public record KeyIdentity(String keyId, String season, String crateId) {
        public KeyIdentity(String keyId, String season) {
            this(keyId, season, null);
        }
    }

    public KeyCost cost(Crate crate) {
        var cost = crate.getCost();
        if (cost == null || !cost.enabled()) throw new IllegalStateException("Unsupported key cost: " + crate.getId());
        return new KeyCost(key(cost.keyId()).getId(), cost.amount());
    }

    public void stampTemplates(Map<String, String> seasonsByCrate) {
        Map<String, String> seasonsByKey = new HashMap<>();
        for (var entry : seasonsByCrate.entrySet()) {
            Crate crate = catalog.getCrateById(entry.getKey());
            if (crate == null) throw new IllegalStateException("Missing crate " + entry.getKey());
            String keyId = cost(crate).keyId();
            String existing = seasonsByKey.putIfAbsent(keyId, entry.getValue());
            if (existing != null && !existing.equals(entry.getValue())) {
                throw new IllegalStateException("A shared key cannot issue different current seasons: " + keyId);
            }
        }
        templateSeasons = Map.copyOf(seasonsByKey);
    }

    public Predicate<ItemStack> matches(String keyId, String season) {
        return item -> identify(item).filter(key -> key.keyId().equals(keyId) && key.season().equals(season)).isPresent();
    }

    /** Managed cases accept existing physical keys regardless of season. */
    public Predicate<ItemStack> matches(String keyId) {
        return item -> identify(item).filter(key -> key.keyId().equals(keyId)).isPresent();
    }

    public Optional<KeyIdentity> identify(ItemStack item) {
        // Older periodic keys may still carry both markers. Never downgrade them to ordinary keys.
        if (item == null || item.isEmpty() || !catalog.isLoaded() || PeriodicPhysicalKey.isMarked(item)) {
            return Optional.empty();
        }
        var data = item.getItemMeta().getPersistentDataContainer();
        if (!data.has(KEY_ID, PersistentDataType.STRING)
                || data.has(SEASON) && !data.has(SEASON, PersistentDataType.STRING)) return Optional.empty();
        String id = data.get(KEY_ID, PersistentDataType.STRING);
        if (id == null || catalog.getKeyById(id) == null) return Optional.empty();
        return Optional.of(new KeyIdentity(id, data.getOrDefault(SEASON, PersistentDataType.STRING, LEGACY_SEASON)));
    }

    /** Identifies an ordinary key or this player's valid automatic key for a configured managed case. */
    public Optional<KeyIdentity> identifyForPlayer(ItemStack item, UUID playerId, ZoneId zone,
            Map<String, ManagedCratesSettings.CaseSettings> configuredCases) {
        return identifyForPlayer(item, playerId, zone, configuredCases, Instant.now());
    }

    /** Clock-injected form keeps period-bound glow matching deterministic in tests. */
    public Optional<KeyIdentity> identifyForPlayer(ItemStack item, UUID playerId, ZoneId zone,
            Map<String, ManagedCratesSettings.CaseSettings> configuredCases, Instant now) {
        Objects.requireNonNull(configuredCases);
        if (!PeriodicPhysicalKey.isMarked(item)) return identify(item);
        PeriodicPhysicalKey.Identity identity = PeriodicPhysicalKey.identify(item).orElse(null);
        if (identity == null || !catalog.isLoaded()) return Optional.empty();
        ManagedCratesSettings.CaseSettings configured = configuredCases.get(identity.crateId());
        if (configured == null || configured.freeOpenPeriod() != identity.period()
                || !PeriodicPhysicalKey.valid(item, playerId, identity.crateId(), identity.period(), zone, now)) {
            return Optional.empty();
        }
        Crate crate = catalog.getCrateById(identity.crateId());
        if (crate == null) return Optional.empty();
        KeyCost configuredCost;
        try {
            configuredCost = cost(crate);
        } catch (IllegalStateException unsupported) {
            return Optional.empty();
        }
        return configuredCost.keyId().equals(identity.keyId())
                ? Optional.of(new KeyIdentity(identity.keyId(), season(item), identity.crateId()))
                : Optional.empty();
    }

    /** Prefer the held key, then the first matching inventory key; never combine seasons. */
    public Optional<String> selectedSeason(Player player, KeyCost cost) {
        Predicate<ItemStack> matches = matches(cost.keyId());
        ItemStack held = player.getInventory().getItemInMainHand();
        if (matches.test(held)) return Optional.of(season(held));
        for (ItemStack item : player.getInventory().getStorageContents()) {
            if (matches.test(item)) return Optional.of(season(item));
        }
        ItemStack offHand = player.getInventory().getItemInOffHand();
        return matches.test(offHand) ? Optional.of(season(offHand)) : Optional.empty();
    }

    public ItemStack create(String keyId, String season, int amount) {
        CrateKey key = key(keyId);
        return createKeyStack(key, CrateItems.resolve(key.getItem(), catalog), amount, season);
    }

    public ItemStack create(String keyId, int amount) {
        return create(keyId, null, amount);
    }

    public ItemStack createFromCurrentTemplate(String keyId, int amount) {
        CrateKey key = key(keyId);
        ItemStack model = CrateItems.resolve(key.getItem(), catalog);
        String season = templateSeasons.get(keyId);
        return season == null ? copyCurrentTemplate(key, model, amount) : createKeyStack(key, model, amount, season);
    }

    static ItemStack createKeyStack(CrateKey key, ItemStack model, int amount, String season) {
        ItemStack item = copyCurrentTemplate(key, model, amount);
        item.editMeta(meta -> {
            if (season == null) meta.getPersistentDataContainer().remove(SEASON);
            else meta.getPersistentDataContainer().set(SEASON, PersistentDataType.STRING, season);
        });
        return item;
    }

    static ItemStack copyCurrentTemplate(CrateKey key, ItemStack model, int amount) {
        if (amount < 1 || amount > 64) throw new IllegalArgumentException("Key stack amount outside 1..64");
        if (PeriodicPhysicalKey.isMarked(model)) throw new IllegalStateException("Periodic key cannot be a key template");
        ItemStack item = model.clone();
        item.editMeta(meta -> {
            meta.displayName(CrateItems.text(key.getName()));
            meta.setMaxStackSize(null);
            meta.getPersistentDataContainer().set(KEY_ID, PersistentDataType.STRING, key.getId());
        });
        item.setAmount(amount);
        return item;
    }

    public String season(ItemStack key) {
        return key.getItemMeta().getPersistentDataContainer().getOrDefault(SEASON, PersistentDataType.STRING, LEGACY_SEASON);
    }

    private CrateKey key(String id) {
        CrateKey key = catalog.getKeyById(id);
        if (key == null) throw new IllegalStateException("Physical key required: " + id);
        return key;
    }

    @Override public void close() {
        templateSeasons = Map.of();
    }
}
