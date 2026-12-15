package ru.ruscrafting.ecia;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProtectionPolicyTest {
    @Test
    void protectsOnlyRegisteredItemsAdderFurniture() {
        assertTrue(ProtectionPolicy.shouldProtect(false, true, true));
        assertFalse(ProtectionPolicy.shouldProtect(true, true, true));
        assertFalse(ProtectionPolicy.shouldProtect(false, false, true));
        assertFalse(ProtectionPolicy.shouldProtect(false, true, false));
    }
}
