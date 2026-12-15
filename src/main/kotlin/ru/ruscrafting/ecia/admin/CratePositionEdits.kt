package ru.ruscrafting.ecia.admin

import org.bukkit.Material
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.data.Directional
import ru.arc.core.whenCompleteSync
import ru.arc.paper.chunk.PaperChunkKey
import ru.arc.paper.chunk.PaperChunkTicketAcquireResult
import ru.arc.paper.chunk.PaperChunkTicketRegistry
import ru.ruscrafting.ecia.ArcExcellentCratesPlugin
import ru.ruscrafting.ecia.CratePosition
import ru.ruscrafting.ecia.catalog.Crate
import java.util.concurrent.CompletableFuture
import java.util.logging.Level

internal val VANILLA_SHELLS = setOf(Material.CHEST, Material.TRAPPED_CHEST, Material.BARREL, Material.ENDER_CHEST)

internal fun placeVanilla(block: Block, material: Material, playerFacing: BlockFace): Boolean {
    val data = material.createBlockData()
    if (data is Directional) data.facing = playerFacing.oppositeFace
    block.blockData = data
    return block.type == material
}

/** Keeps the edited shell and its chunk reserved until the catalog write finishes. */
class CratePositionEdits @JvmOverloads constructor(
    private val plugin: ArcExcellentCratesPlugin,
    private val tickets: PaperChunkTicketRegistry = PaperChunkTicketRegistry(plugin),
) : AutoCloseable {
    private val pending = mutableMapOf<CratePosition, Pending>()
    private var closed = false

    /** Main only. A true return means admitted, confirmation follows the atomic write. */
    internal fun submit(
        crate: Crate,
        block: Block,
        adding: Boolean,
        changeShell: () -> Boolean,
        rollback: () -> Unit,
        committed: () -> Unit = {},
        report: (Boolean) -> Unit,
    ): Boolean {
        val catalog = plugin.catalog()
        val position = CratePosition.from(block.location)
        val chunk = PaperChunkKey(block.world.uid, block.x shr 4, block.z shr 4)
        if (closed || plugin.server.getWorld(chunk.worldId) !== block.world || !block.world.isChunkLoaded(chunk.x, chunk.z) ||
            catalog.getCrateAt(position) !== (if (adding) null else crate) ||
            !catalog.tryBeginEdit(crate, position)
        ) return false

        val acquired = tickets.acquire(chunk) as? PaperChunkTicketAcquireResult.Acquired
        if (acquired == null) {
            catalog.endEdit(position)
            return false
        }
        fun release() {
            catalog.endEdit(position)
            // The registry retains failed removals and retries them during close.
            runCatching { acquired.lease.close() }.onFailure {
                plugin.logger.log(Level.WARNING, "Could not release crate chunk ticket at $position", it)
            }
        }
        val runtime = plugin.runtime()
        val changed = runCatching(changeShell).onFailure {
            plugin.logger.log(Level.WARNING, "Could not change crate shell at $position", it)
        }.getOrDefault(false)
        if (!changed) {
            release()
            return false
        }

        val write = runtime.storage().submit {
            if (adding) catalog.addPosition(crate, position) else catalog.removePosition(crate, position)
        }.handle { _, failure -> failure }
        val edit = Pending(write) { failure ->
            try {
                if (failure != null) {
                    plugin.logger.log(Level.WARNING, "Could not save crate position $position", failure)
                    check(plugin.server.getWorld(chunk.worldId) === block.world &&
                        block.world.isChunkLoaded(chunk.x, chunk.z)) { "World or chunk no longer available" }
                    rollback()
                } else committed()
            } catch (error: Exception) {
                plugin.logger.log(Level.SEVERE, "Could not reconcile crate shell at $position", error)
            } finally {
                release()
            }
            if (!closed && plugin.catalog() === catalog) report(failure == null)
        }
        pending[position] = edit
        write.whenCompleteSync(runtime.tasks()) { failure, _ ->
            if (pending.remove(position, edit)) edit.finish(failure)
        }
        return true
    }

    override fun close() {
        closed = true
        // Disable cancels the normal Main callback. Only wait for worker I/O, never a Paper task.
        try {
            pending.values.forEach { it.finish(it.write.join()) }
        } finally {
            pending.clear()
            tickets.close()
        }
    }

    private class Pending(val write: CompletableFuture<Throwable?>, val finish: (Throwable?) -> Unit)
}
