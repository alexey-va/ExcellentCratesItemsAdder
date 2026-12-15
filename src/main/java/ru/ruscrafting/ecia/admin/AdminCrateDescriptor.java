package ru.ruscrafting.ecia.admin;

import ru.ruscrafting.ecia.CratePosition;
import ru.ruscrafting.ecia.catalog.Crate;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** A stable snapshot of the installed anchors and their physical key cost. */
public record AdminCrateDescriptor(String crateId, List<CratePosition> positions,
        NativeKeyCost nativeKeyCost) {
    public AdminCrateDescriptor {
        Objects.requireNonNull(crateId);
        positions = List.copyOf(positions);
    }

    static AdminCrateDescriptor from(Crate crate) {
        var anchors = crate.getBlockPositions().stream()
                .sorted(Comparator.comparing(CratePosition::world)
                        .thenComparingInt(CratePosition::x)
                        .thenComparingInt(CratePosition::y)
                        .thenComparingInt(CratePosition::z))
                .toList();
        return new AdminCrateDescriptor(crate.getId(), anchors, crate.getCost());
    }

    public record NativeKeyCost(String costId, String keyId, int amount, boolean enabled) {
        public NativeKeyCost {
            Objects.requireNonNull(costId);
            Objects.requireNonNull(keyId);
            if (amount < 1) throw new IllegalArgumentException("Native key cost amount must be positive");
        }
    }
}
