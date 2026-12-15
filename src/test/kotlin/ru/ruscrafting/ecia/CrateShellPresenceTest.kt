package ru.ruscrafting.ecia

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.bukkit.Material
import org.bukkit.Server
import org.bukkit.World
import org.bukkit.block.Block
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import ru.ruscrafting.ecia.integration.ItemsAdderFurnitureAccess
import java.util.Optional

class CrateShellPresenceTest {
    @Test
    fun deletedShellHidesEffectsButEntityOnlyFurnitureStillRenders() {
        val block = mockk<Block>()
        val server = mockk<Server>()
        val world = mockk<World>()
        val position = CratePosition("world", 8, 64, 8)
        val furniture = mockk<ItemsAdderFurnitureAccess>()
        every { server.getWorld("world") } returns world
        every { world.isChunkLoaded(0, 0) } returns true
        every { world.getBlockAt(8, 64, 8) } returns block
        every { block.type } returns Material.AIR
        every { furniture.at(block) } returns Optional.empty()
        assertNull(CrateShellPresence.findShell(server, position, furniture))
        every { furniture.at(block) } returns Optional.of(mockk())
        assertSame(block, CrateShellPresence.findShell(server, position, furniture))
        every { block.type } returns Material.CHEST
        assertSame(block, CrateShellPresence.findShell(server, position, furniture))
    }

    @Test
    fun unloadedChunkNeverReadsBlockOrLoadsFurniture() {
        val server = mockk<Server>()
        val world = mockk<World>()
        val position = CratePosition("world", -17, 64, 16)
        val furniture = mockk<ItemsAdderFurnitureAccess>()
        every { server.getWorld("world") } returns world
        every { world.isChunkLoaded(-2, 1) } returns false
        assertNull(CrateShellPresence.findShell(server, position, furniture))
        verify(exactly = 0) { world.getBlockAt(any<Int>(), any<Int>(), any<Int>()) }
        verify(exactly = 0) { furniture.at(any()) }
    }
}
