package ru.ruscrafting.ecia.catalog;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import ru.ruscrafting.ecia.CratePosition;
import ru.ruscrafting.ecia.admin.AdminCrateDescriptor.NativeKeyCost;

import java.io.ByteArrayInputStream;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Only the rules implemented by the managed opening flow are accepted. */
final class CatalogYaml {
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]*");
    private final Yaml yaml;

    CatalogYaml() {
        var options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setMaxAliasesForCollections(0);
        yaml = new Yaml(new SafeConstructor(options));
    }

    static boolean validId(String value) { return ID.matcher(value).matches(); }

    Map<?, ?> read(byte[] source) {
        return section(yaml.load(new ByteArrayInputStream(source)), "document");
    }

    CrateKey key(String id, byte[] source) {
        var data = read(source);
        require(Boolean.FALSE.equals(data.get("Virtual")), "Physical key required");
        require(Boolean.TRUE.equals(data.get("ItemStackable")), "Stackable key required");
        return new CrateKey(id, text(data, "Name"), item(child(data, "ItemData"), Set.of()));
    }

    Crate crate(String id, byte[] source, Set<String> keys) {
        var data = read(source);
        require(Boolean.FALSE.equals(data.get("Permission_Required")), "Per-crate permissions are unsupported");
        require(Boolean.FALSE.equals(child(data, "OpeningCooldown").get("Enabled")), "Opening cooldown unsupported");
        // With cooldowns disabled these two legacy values have no effect on managed openings.
        if (data.containsKey("OpeningLimits")) {
            Object limit = child(data, "OpeningLimits").get("Amount");
            require(Integer.valueOf(-1).equals(limit) || Integer.valueOf(1).equals(limit), "Unsupported OpeningLimits");
        }
        require(!data.containsKey("Milestones") && strings(child(data, "Post-Open"), "Commands").isEmpty(),
                "Milestones and post-open commands are unsupported");

        var block = child(data, "Block");
        Set<CratePosition> positions = new LinkedHashSet<>();
        for (String line : strings(block, "Positions")) {
            var position = CratePosition.parse(line).orElseThrow(() -> new IllegalArgumentException("Invalid Block.Positions: " + line));
            require(positions.add(position), "Duplicate position " + position);
        }
        Object hologram = block.containsKey("Hologram") ? child(block, "Hologram").get("Enabled") : Boolean.TRUE;
        require(hologram instanceof Boolean, "Invalid Block.Hologram.Enabled");

        var rewards = new LinkedHashMap<String, Reward>();
        for (var entry : child(child(data, "Rewards"), "List").entrySet()) {
            String rewardId = identifier(entry.getKey());
            try {
                rewards.put(rewardId, reward(rewardId, section(entry.getValue(), rewardId), keys));
            } catch (IllegalArgumentException failure) {
                throw new IllegalArgumentException("Reward " + rewardId + ": " + failure.getMessage(), failure);
            }
        }
        require(!rewards.isEmpty(), "Rewards.List is empty");
        return new Crate(id, text(data, "Name"), cost(data, keys), (boolean) hologram,
                Collections.unmodifiableSet(positions), rewards);
    }

    private static NativeKeyCost cost(Map<?, ?> data, Set<String> keys) {
        var costs = child(data, "CostOptions");
        require(costs.size() == 1, "Exactly one cost required");
        String costId = identifier(costs.keySet().iterator().next());
        var cost = child(costs, costId);
        var entries = child(cost, "Entries");
        require(Boolean.TRUE.equals(cost.get("Enabled")) && entries.size() == 1, "Expected one enabled key cost");
        var entry = section(entries.values().iterator().next(), "Entries");
        String key = text(entry, "Key");
        require("key".equals(entry.get("Type")) && keys.contains(key), "Invalid key cost " + key);
        return new NativeKeyCost(costId, key, amount(entry), true);
    }

    private static Reward reward(String id, Map<?, ?> data, Set<String> keys) {
        var commands = strings(data, "Commands");
        require("COMMAND".equals(data.get("Type")) && commands.size() == 1, "Expected exactly one reward reference");
        require(Boolean.FALSE.equals(child(data, "Limits").get("Enabled"))
                && strings(data, "Required_Permissions").isEmpty() && strings(data, "Ignored_For_Permissions").isEmpty()
                && Boolean.FALSE.equals(data.get("Broadcast")) && "common".equals(data.get("Rarity")),
                "Unsupported reward rules");
        Object weight = data.get("Weight");
        require(weight instanceof Number value && value.doubleValue() > 0 && Double.isFinite(value.doubleValue()),
                "Expected a positive finite Weight");
        var delivery = Reward.parseDelivery(commands.getFirst());
        var preview = item(child(data, "PreviewData"), keys);
        if (delivery instanceof Reward.KeyGrant grant) {
            require(keys.contains(grant.keyId()), "Unknown key " + grant.keyId());
        }
        if ("excellentcrates_key".equals(preview.provider())) {
            require(delivery instanceof Reward.KeyGrant grant && grant.keyId().equals(preview.value())
                    && grant.amount() == preview.amount(), "Key preview does not match delivery");
        }
        return new Reward(id, text(data, "Name"), ((Number) weight).doubleValue(),
                strings(data, "Description"), delivery, preview);
    }

    private static ItemSpec item(Map<?, ?> item, Set<String> keys) {
        String provider = text(item, "Provider");
        var data = child(item, "Data");
        if ("vanilla".equals(provider)) {
            String snbt = text(data, "Value");
            require(snbt.startsWith("{") && snbt.endsWith("}"), "Invalid vanilla item");
            require(data.get("DataVersion") instanceof Integer v && v > 0, "Invalid item DataVersion");
            return new ItemSpec(provider, snbt, 1, (int) data.get("DataVersion"));
        }
        String id = text(data, "ID");
        require(("itemsadder".equals(provider) && id.matches("[a-z0-9._-]+:[a-z0-9_./-]+"))
                || ("excellentcrates_key".equals(provider) && keys.contains(id)), "Unsupported item " + provider + " " + id);
        return new ItemSpec(provider, id, amount(data), 0);
    }

    private static int amount(Map<?, ?> data) {
        require(data.get("Amount") instanceof Integer amount && amount > 0 && amount <= 64, "Invalid Amount");
        return (int) data.get("Amount");
    }

    private static String identifier(Object key) {
        require(key instanceof String id && validId(id), "Invalid identifier " + key);
        return (String) key;
    }

    private static Map<?, ?> child(Map<?, ?> data, String key) {
        return section(data.get(key), key);
    }

    private static Map<?, ?> section(Object data, String key) {
        require(data instanceof Map, "Expected a mapping at " + key);
        return (Map<?, ?>) data;
    }

    private static String text(Map<?, ?> data, String key) {
        require(data.get(key) instanceof String value && !value.isBlank(), "Expected text at " + key);
        return (String) data.get(key);
    }

    @SuppressWarnings("unchecked")
    private static List<String> strings(Map<?, ?> data, String key) {
        Object value = data.get(key);
        require(value instanceof List<?> list && list.stream().allMatch(String.class::isInstance), "Expected text list at " + key);
        return (List<String>) value;
    }

    private static void require(boolean valid, String reason) {
        if (!valid) throw new IllegalArgumentException(reason);
    }
}
