package ru.ruscrafting.ecia.integration;

import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.plugin.Plugin;
import ru.ruscrafting.ecia.CratePosition;
import ru.ruscrafting.ecia.catalog.Crate;
import ru.ruscrafting.ecia.catalog.CrateCatalog;

import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

/** Owns only the physical anchors in the local catalog. Furniture has a separate entity event. */
public final class NativeCrateInteractionRouter implements Listener, AutoCloseable {
    private final CrateCatalog catalog;
    private final Predicate<String> managed;
    private final BiConsumer<Player, ManagedOpenTarget> open;
    private final BiConsumer<Player, Crate> preview;
    private final BiPredicate<Player, ManagedOpenTarget> visualEditor;
    private final Predicate<Player> editor;
    private boolean closed;

    public NativeCrateInteractionRouter(Plugin plugin, CrateCatalog catalog, Predicate<String> managed,
            BiConsumer<Player, ManagedOpenTarget> open, BiConsumer<Player, Crate> preview,
            BiPredicate<Player, ManagedOpenTarget> visualEditor, Predicate<Player> editor) {
        this.catalog = catalog;
        this.managed = managed;
        this.open = open;
        this.preview = preview;
        this.visualEditor = visualEditor;
        this.editor = editor;
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onInteract(PlayerInteractEvent event) {
        if (closed || event.getClickedBlock() == null) return;
        boolean left = event.getAction() == Action.LEFT_CLICK_BLOCK;
        if (!left && event.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        var block = event.getClickedBlock();
        var position = CratePosition.from(block.getLocation());
        if (catalog.isEditing(position)) {
            event.setCancelled(true);
            return;
        }
        Crate crate = catalog.getCrateAt(position);
        if (crate == null) return;
        boolean cancelled = event.useInteractedBlock() == Event.Result.DENY;
        event.setCancelled(true);
        Player player = event.getPlayer();
        if (event.getHand() != EquipmentSlot.HAND || editor.test(player) || !managed.test(crate.getId())) return;
        var target = new ManagedOpenTarget(crate, block.getLocation());
        // Authorized position editing must also work inside protected spawn regions.
        if (left && player.isSneaking() && visualEditor.test(player, target)) return;
        if (cancelled) return;
        if (left) preview.accept(player, crate);
        else open.accept(player, target);
    }

    /** Recheck after asynchronous pool loading, immediately before preparing a debit. */
    public boolean allowManagedOpen(Player player, Crate crate, Location anchor) {
        if (closed || !managed.test(crate.getId()) || catalog.getCrateById(crate.getId()) != crate) return false;
        if (anchor != null) {
            var position = CratePosition.from(anchor);
            if (catalog.isEditing(position) || catalog.getCrateAt(position) != crate) return false;
        }
        return new CrateOpenEvent(player, crate.getId()).callEvent();
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        HandlerList.unregisterAll(this);
    }
}
