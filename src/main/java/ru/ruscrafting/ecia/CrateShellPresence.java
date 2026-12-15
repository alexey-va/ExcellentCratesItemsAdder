package ru.ruscrafting.ecia;

import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.block.Block;
import ru.ruscrafting.ecia.integration.ItemsAdderFurnitureAccess;

/** Read-only Paper-thread check: a saved anchor without its shell must not render ghost effects. */
final class CrateShellPresence {
    private CrateShellPresence() { }

    static Block findShell(Server server, CratePosition position, ItemsAdderFurnitureAccess furniture) {
        World world = server.getWorld(position.world());
        if (world == null || !world.isChunkLoaded(position.x() >> 4, position.z() >> 4)) return null;
        Block block = world.getBlockAt(position.x(), position.y(), position.z());
        // Some furniture has an entity-only carrier; AIR does not always mean a deleted shell.
        return !block.getType().isAir() || furniture.at(block).isPresent() ? block : null;
    }
}
