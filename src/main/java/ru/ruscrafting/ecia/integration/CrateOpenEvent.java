package ru.ruscrafting.ecia.integration;

import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerEvent;

/** Synchronous veto point before a physical or periodic key can be consumed. */
public final class CrateOpenEvent extends PlayerEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final String crateId;
    private boolean cancelled;

    CrateOpenEvent(Player player, String crateId) {
        super(player);
        this.crateId = crateId;
    }

    public String getCrateId() { return crateId; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean cancelled) { this.cancelled = cancelled; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
