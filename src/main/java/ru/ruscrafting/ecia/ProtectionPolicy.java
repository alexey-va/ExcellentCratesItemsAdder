package ru.ruscrafting.ecia;

final class ProtectionPolicy {
    private ProtectionPolicy() {
    }

    static boolean shouldProtect(boolean editMode, boolean itemsAdderFurniture, boolean registeredCrate) {
        return !editMode && itemsAdderFurniture && registeredCrate;
    }
}
