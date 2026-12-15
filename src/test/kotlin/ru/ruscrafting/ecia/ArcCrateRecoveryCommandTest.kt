package ru.ruscrafting.ecia

import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.command.PluginCommand
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import ru.arc.paper.testing.MockBukkitTestRuntime
import ru.ruscrafting.ecia.catalog.CatalogFixture
import ru.ruscrafting.ecia.integration.CrateItems
import ru.ruscrafting.ecia.integration.NativeSeasonKeys
import java.nio.file.Path
import java.util.UUID

class ArcCrateRecoveryCommandTest {
    @Test
    fun onlyAdministratorsSeeAndIssueKeysFromTheLoadedCatalog(@TempDir directory: Path) {
        MockBukkitTestRuntime.open().use { paper ->
            val plugin = mockk<ArcExcellentCratesPlugin>(relaxed = true)
            val command = mockk<PluginCommand>(relaxed = true)
            every { plugin.name } returns "CrateCommandTest"
            every { plugin.server } returns paper.server
            every { plugin.isEnabled } returns true
            every { plugin.getCommand("arc-crate") } returns command
            val catalog = CatalogFixture.load(directory)
            every { plugin.catalog() } returns catalog
            every { plugin.runtime().locale().renderPadded(any(), any(), any()) } returns Component.empty()
            mockkStatic(CrateItems::class)
            try {
                every { CrateItems.resolve(any(), catalog) } returns ItemStack(Material.TRIPWIRE_HOOK)
                NetworkKeyReceiver(plugin).use { receiver ->
                    ArcCrateCommand(plugin, mockk(), mockk(), receiver) { }.use { route ->
                        val player = paper.addPlayer("CrateAdmin")
                        val arguments = arrayOf("key", player.name, "case_")
                        fun issue(key: String) {
                            route.onCommand(player, command, "arc-crate", arrayOf("key", player.name, key, "3"))
                        }
                        assertEquals(emptyList<String>(), route.onTabComplete(player, command, "arc-crate", arguments))
                        issue("case_daily")
                        player.isOp = true
                        assertEquals(listOf("case_daily"), route.onTabComplete(player, command, "arc-crate", arguments))
                        issue("case_unknown")
                        issue("case_daily")
                        val stack = player.inventory.storageContents.filterNotNull().single()
                        assertEquals(3, stack.amount)
                        assertEquals("case_daily", NativeSeasonKeys(catalog).identify(stack).orElseThrow().keyId())
                        verify(exactly = 1) { CrateItems.resolve(any(), catalog) }
                    }
                }
            } finally {
                unmockkStatic(CrateItems::class)
            }
        }
    }

    @Test
    fun resolutionRequiresAdminPermissionAndTheLocalConsole() {
        MockBukkitTestRuntime.open().use { paper ->
            val host = paper.createSimplePlugin("RecoveryCommandTest")
            val plugin = mockk<ArcExcellentCratesPlugin>(relaxed = true)
            val command = mockk<PluginCommand>(relaxed = true)
            every { plugin.name } returns host.name
            every { plugin.server } returns paper.server
            every { plugin.isEnabled } returns true
            every { plugin.getCommand("arc-crate") } returns command
            every { plugin.runtime().locale().renderPadded(any(), any(), any()) } returns Component.empty()
            val route = ArcCrateCommand(plugin, mockk(), mockk(), mockk()) { }
            try {
                val id = UUID.randomUUID()
                val player = paper.addPlayer("CrateAdmin")
                route.onCommand(player, command, "arc-crate", arrayOf("resolve", id.toString()))
                player.isOp = true
                route.onCommand(player, command, "arc-crate", arrayOf("resolve", id.toString()))
                route.onCommand(paper.server.consoleSender, command, "arc-crate", arrayOf("resolve", "invalid"))
                route.onCommand(paper.server.consoleSender, command, "arc-crate", arrayOf("resolve", id.toString(), "extra"))
                verify(exactly = 0) { plugin.resolveCompensatedOpening(any()) }

                route.onCommand(paper.server.consoleSender, command, "arc-crate", arrayOf("resolve", id.toString()))
                verify(exactly = 1) { plugin.resolveCompensatedOpening(id) }
            } finally {
                route.close()
            }
        }
    }
}
