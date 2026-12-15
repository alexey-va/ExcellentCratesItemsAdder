package ru.ruscrafting.ecia.catalog;

public record CrateKey(String id, String name, ItemSpec item) {
    public String getId() { return id; }
    public String getName() { return name; }
    public ItemSpec getItem() { return item; }
}
