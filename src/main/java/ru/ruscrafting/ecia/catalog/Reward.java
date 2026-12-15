package ru.ruscrafting.ecia.catalog;

import java.util.List;

public record Reward(String id, String name, double weight, List<String> description, Delivery delivery, ItemSpec preview) {
    public sealed interface Delivery permits CatalogEntry, KeyGrant { }
    public record CatalogEntry(String category, String entry) implements Delivery { }
    public record KeyGrant(String keyId, int amount) implements Delivery { }

    public Reward {
        description = List.copyOf(description);
    }

    public String getId() { return id; }
    public String getName() { return name; }
    public double getWeight() { return weight; }
    public List<String> getDescription() { return description; }
    public Delivery getDelivery() { return delivery; }
    public ItemSpec getPreview() { return preview; }

    /** Legacy command strings are only references. Nothing is dispatched to the console. */
    public static Delivery parseDelivery(String command) {
        String[] parts = command.strip().split("\\s+");
        if (parts.length == 4 && parts[0].equals("arc-reward-issue") && player(parts[1])
                && CatalogYaml.validId(parts[2]) && CatalogYaml.validId(parts[3])) {
            return new CatalogEntry(parts[2], parts[3]);
        }
        if (parts.length == 6 && parts[0].equals("excellentcrates") && parts[1].equals("key")
                && parts[2].equals("give") && player(parts[3]) && CatalogYaml.validId(parts[4])) {
            int amount = Integer.parseInt(parts[5]);
            if (amount > 0 && amount <= 64) return new KeyGrant(parts[4], amount);
        }
        throw new IllegalArgumentException("Expected an ARC catalog entry or a physical key grant");
    }

    private static boolean player(String token) {
        return token.equals("%player%") || token.equals("%player_name%");
    }
}
