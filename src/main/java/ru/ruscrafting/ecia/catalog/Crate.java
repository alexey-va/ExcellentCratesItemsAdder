package ru.ruscrafting.ecia.catalog;

import org.bukkit.entity.Player;
import ru.ruscrafting.ecia.CratePosition;
import ru.ruscrafting.ecia.admin.AdminCrateDescriptor.NativeKeyCost;

import java.util.List;
import java.util.Map;
import java.util.Set;

public final class Crate {
    private final String id;
    private final String name;
    private final NativeKeyCost cost;
    private final boolean hologramEnabled;
    private final List<Reward> rewards;
    private final Map<String, Reward> rewardsById;
    private volatile Set<CratePosition> positions;

    Crate(String id, String name, NativeKeyCost cost, boolean hologramEnabled,
            Set<CratePosition> positions, Map<String, Reward> rewards) {
        this.id = id;
        this.name = name;
        this.cost = cost;
        this.hologramEnabled = hologramEnabled;
        this.positions = positions;
        this.rewards = List.copyOf(rewards.values());
        this.rewardsById = Map.copyOf(rewards);
    }

    public String getId() { return id; }
    public String getName() { return name; }
    public NativeKeyCost getCost() { return cost; }
    public boolean isHologramEnabled() { return hologramEnabled; }
    public Set<CratePosition> getBlockPositions() { return positions; }
    public List<Reward> getRewards() { return rewards; }
    public Reward getReward(String id) { return rewardsById.get(id); }

    /** Per-crate permission rules are rejected on load. The global use permission is checked by the caller. */
    public boolean hasPermission(Player player) { return true; }

    void publishPositions(Set<CratePosition> updated) { positions = updated; }
}
