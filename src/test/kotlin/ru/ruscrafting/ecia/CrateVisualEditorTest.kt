package ru.ruscrafting.ecia

import io.mockk.every
import io.mockk.mockk
import org.bukkit.Material
import org.bukkit.block.BlockFace
import org.bukkit.block.data.Directional
import org.bukkit.configuration.MemoryConfiguration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import ru.arc.core.BoundedAsyncExecutor
import ru.arc.core.LifecycleTaskScope
import ru.arc.core.TestTaskScheduler
import ru.arc.paper.chunk.PaperChunkTicketAddResult
import ru.arc.paper.chunk.PaperChunkTicketBackend
import ru.arc.paper.chunk.PaperChunkTicketRegistry
import ru.arc.paper.testing.MockBukkitTestRuntime
import ru.arc.paper.testing.failOnUnsupportedMockBukkitOperation
import ru.ruscrafting.ecia.admin.CratePositionEdits
import ru.ruscrafting.ecia.admin.placeVanilla
import ru.ruscrafting.ecia.catalog.CatalogFixture
import ru.ruscrafting.ecia.catalog.CrateCatalog
import ru.ruscrafting.ecia.integration.ItemsAdderFurnitureAccess
import ru.ruscrafting.ecia.runtime.EciaRuntime
import java.nio.file.Files
import java.nio.file.Path
import java.util.Optional
import java.util.logging.Logger

class CrateVisualEditorTest {
    @TempDir lateinit var directory: Path

    @Test
    fun deletionPersistsOnlyTheSelectedAnchorAndDoesNotNeedOtherWorldsLoaded() = withEditor {
        assertTrue(editor.deleteCrate(player, target))
        assertEquals(Material.AIR, block.type)
        assertTrue(catalog.isEditing(selected))
        assertEquals(1, tickets.activeLeaseCount)
        assertEquals(0, refreshed)
        settle()

        assertFalse(catalog.hasPendingEdits())
        assertEquals(0, tickets.activeLeaseCount)
        assertEquals(setOf(retained), crate.blockPositions)
        assertEquals(setOf(retained), CrateCatalog.load(directory).getCrateById("case_daily").blockPositions)
        assertEquals(1, refreshed)
        assertEquals(1, changed)
    }

    @Test
    fun concurrentFileChangeRollsBackTheShellWithoutOverwritingTheNewerFile() = withEditor {
        val file = directory.resolve("crates/case_daily.yml")
        val edited = Files.readString(file) + "\n# external edit\n"
        Files.writeString(file, edited)
        assertTrue(editor.deleteCrate(player, target))
        assertFalse(editor.deleteCrate(player, target))
        settle()

        assertEquals(setOf(selected, retained), crate.blockPositions)
        assertEquals(edited, Files.readString(file))
        assertEquals(Material.ENDER_CHEST, block.type)
        assertFalse(catalog.hasPendingEdits())
        assertEquals(0, refreshed)
        assertEquals(0, changed)
    }

    @Test
    fun shutdownReconcilesARejectedSaveOnceEvenIfItsMainCallbackIsCancelled() = withEditor {
        worker.closeAsync().join()
        assertTrue(editor.deleteCrate(player, target))
        tasks.close()
        edits.close()
        scheduler.executeAll()

        assertEquals(Material.ENDER_CHEST, block.type)
        assertEquals(setOf(selected, retained), crate.blockPositions)
        assertEquals(0, tickets.activeLeaseCount)
        assertFalse(catalog.hasPendingEdits())
        assertEquals(0, refreshed)
    }

    @Test
    fun failedDeletionDoesNotOverwriteAForeignReplacementBlock() = withEditor {
        worker.closeAsync().join()
        assertTrue(editor.deleteCrate(player, target))
        block.type = Material.STONE
        scheduler.executeAll()
        assertEquals(Material.STONE, block.type)
        assertFalse(catalog.hasPendingEdits())
        assertEquals(0, tickets.activeLeaseCount)
    }

    @Test
    fun placementIsReservedUntilSavedAndCannotReuseTheSamePosition() = withEditor {
        val next = block.getRelative(0, 0, 1)
        next.type = Material.AIR
        val position = CratePosition.from(next.location)
        var saved = false
        fun place() = edits.submit(crate, next, adding = true, changeShell = {
            placeVanilla(next, Material.ENDER_CHEST, BlockFace.NORTH)
        }, rollback = { next.type = Material.AIR }) { saved = it }

        assertTrue(place())
        assertFalse(place())
        assertFalse(saved)
        settle()
        assertTrue(saved)
        assertFalse(place())
        assertEquals(crate, catalog.getCrateAt(position))
        assertEquals(Material.ENDER_CHEST, next.type)
        assertEquals(BlockFace.SOUTH, (next.blockData as Directional).facing)
        assertEquals(0, tickets.activeLeaseCount)
    }

    @Test
    fun staleDialogAndWithdrawnPermissionCannotRemoveAShell() = withEditor {
        assertFalse(editor.deleteCrate(player, CrateVisualTarget("other", block.location)))
        player.isOp = false
        assertFalse(editor.deleteCrate(player, target))
        assertEquals(Material.ENDER_CHEST, block.type)
        assertFalse(catalog.hasPendingEdits())
    }

    private fun withEditor(test: Fixture.() -> Unit) = failOnUnsupportedMockBukkitOperation {
        MockBukkitTestRuntime.open().use { paper ->
            Fixture(paper).use { it.test() }
        }
    }

    private inner class Fixture(paper: MockBukkitTestRuntime) : AutoCloseable {
        val player = paper.addPlayer("Editor").apply { isOp = true }
        val block = player.world.getBlockAt(7, 65, -4).apply {
            world.getChunkAt(x shr 4, z shr 4)
            type = Material.ENDER_CHEST
        }
        val target = CrateVisualTarget("case_daily", block.location)
        val selected = CratePosition.from(block.location)
        val retained = CratePosition("other_world", 9, 65, -4)
        val catalog = CatalogFixture.load(directory, "7,65,-4,${player.world.name}", "9,65,-4,other_world")
        val crate = catalog.getCrateById("case_daily")
        val scheduler = TestTaskScheduler()
        val tasks = LifecycleTaskScope(scheduler)
        val worker = BoundedAsyncExecutor("crate-edits-test")
        private val backend = mockk<PaperChunkTicketBackend>()
        val tickets = PaperChunkTicketRegistry(backend)
        val edits: CratePositionEdits
        val editor: CrateVisualEditor
        var changed = 0
        var refreshed = 0

        init {
            val plugin = mockk<ArcExcellentCratesPlugin>(relaxed = true)
            val runtime = mockk<EciaRuntime>()
            val furniture = mockk<ItemsAdderFurnitureAccess>()
            every { plugin.name } returns "CrateVisualEditorTest"
            every { plugin.server } returns paper.server
            every { plugin.isEnabled } returns true
            every { plugin.logger } returns Logger.getLogger("CrateVisualEditorTest")
            every { plugin.catalog() } returns catalog
            every { plugin.runtime() } returns runtime
            every { runtime.tasks() } returns tasks
            every { runtime.storage() } returns worker
            every { backend.add(any()) } returns PaperChunkTicketAddResult.ADDED
            every { backend.remove(any()) } returns true
            every { furniture.at(block) } returns Optional.empty()
            edits = CratePositionEdits(plugin, tickets)
            editor = CrateVisualEditor(plugin, edits, CrateVisualSettingsStore(directory, MemoryConfiguration()),
                furniture, { changed++ }, { refreshed++ })
        }

        fun settle() {
            worker.submit { Unit }.join()
            scheduler.executeAll()
        }

        override fun close() {
            editor.close()
            tasks.close()
            edits.close()
            worker.closeAsync().join()
        }
    }
}
