package ru.ruscrafting.ecia.catalog;

/** Detached item data. Vanilla SNBT carries the exact stack count and item components. */
public record ItemSpec(String provider, String value, int amount, int dataVersion) { }
