package ru.ruscrafting.ecia

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.bukkit.GameMode
import org.bukkit.command.BlockCommandSender
import org.bukkit.command.PluginCommand
import org.bukkit.command.PluginCommandYamlParser
import org.bukkit.command.RemoteConsoleCommandSender
import org.bukkit.plugin.PluginDescriptionFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import ru.arc.paper.testing.MockBukkitTestRuntime
import ru.ruscrafting.ecia.catalog.CatalogFixture
import ru.ruscrafting.ecia.catalog.CrateCatalog
import ru.ruscrafting.ecia.integration.ManagedCratesService.OpeningStatus
import java.nio.file.Path

class CrateDebugCommandTest {
    @Test
    fun consoleAndStaffSeeDifferentSummariesOnBothRegisteredHandlers(@TempDir directory: Path) =
        withRegisteredCommand { paper, plugin, command ->
            val console = paper.server.consoleSender
            val admin = paper.addPlayer("CrateAdmin")
            admin.addAttachment(paper.createSimplePlugin("CrateDebugPermissions"), ARC_CRATE_ADMIN_PERMISSION, true)
            assertFalse(admin.isOp)
            val version = plugin.pluginMeta.version

            NetworkKeyReceiver(plugin).use { receiver ->
                assertEquals(listOf("admin", "debug"), command.tabComplete(console, ROOT, arrayOf("")))
                assertEquals(listOf("admin"), command.tabComplete(admin, ALIAS, arrayOf("")))
                assertTrue(command.execute(admin, ALIAS, arrayOf("ADMIN")))
                assertEquals("Кейсы · здесь только приём ключей", admin.nextMessage())
                assertTrue(paper.server.commandMap.dispatch(console, "$ALIAS debug"))
                val receiving = checkNotNull(console.nextMessage())
                assertTrue(receiving.contains("ECIA_DEBUG version=$version catalog_loaded=false ambient_available=false"))
                assertTrue(receiving.contains("local_commands=false positions=0 crates=0 keys=0 retained_grants=0"))
                assertTrue(receiving.contains("read_network=unavailable opening_ready=- stage=- storage_healthy=-"))
                assertEquals(null, console.nextMessage())

                val catalog = CatalogFixture.load(directory, "3,64,5,world")
                every { plugin.catalog() } returns catalog
                var ambient = "previews=0 paused=0 rangeBlocks=10.0 initialized=false reconciling=true"
                every { plugin.ambientDebugStatus() } answers { ambient }
                var status = OpeningStatus(false, "ledger", null, null, 0, null)
                every { plugin.openingStatus() } answers { status }
                ArcCrateCommand(plugin, mockk(), mockk(), receiver) { error("Diagnostics refreshed visuals") }.use {
                    assertEquals(listOf("admin", "key", "menu", "place"), command.tabComplete(admin, ALIAS, arrayOf("")))
                    assertEquals(listOf("admin", "debug", "key", "resolve"), command.tabComplete(console, ROOT, arrayOf("")))
                    assertTrue(command.execute(admin, ROOT, arrayOf("admin")))
                    assertEquals("Кейсы · точек 1 · открытие недоступно", admin.nextMessage())
                    assertEquals("/arc-crate menu — управление кейсами", admin.nextMessage())
                    assertEquals(null, admin.nextMessage())
                    fun inspect(expected: String) {
                        assertTrue(command.execute(console, ALIAS, arrayOf("DeBuG")))
                        val report = checkNotNull(console.nextMessage())
                        assertTrue(report.contains("ECIA_DEBUG version=$version catalog_loaded=true ambient_available=true"))
                        assertTrue(report.contains("local_commands=true positions=1 crates=1 keys=1"))
                        assertTrue(report.contains(expected), report)
                        assertEquals("ECIA_AMBIENT $ambient", console.nextMessage())
                        assertEquals(null, console.nextMessage())
                    }
                    repeat(2) { inspect("opening_ready=false stage=ledger storage_healthy=- pools=- in_flight=0 pending_cached=-") }
                    status = OpeningStatus(false, "ready", false, 1, 0, 4)
                    inspect("opening_ready=false stage=storage_unavailable storage_healthy=false")
                    status = OpeningStatus(false, "ready", true, 1, 0, 4)
                    inspect("opening_ready=false stage=reload_required storage_healthy=true")
                    ambient = "previews=3 paused=1 rangeBlocks=10.0 initialized=true reconciling=false"
                    status = OpeningStatus(true, "ready", true, 1, 2, 4)
                    inspect("opening_ready=true stage=ready storage_healthy=true pools=1 in_flight=2 pending_cached=4")
                    assertTrue(command.execute(console, ALIAS, arrayOf("admin")))
                    assertEquals("Кейсы · точек 1 · открытие доступно", console.nextMessage())
                    assertEquals("/arc-crate key игрок ключ — выдать ключ", console.nextMessage())
                }
            }
            verify(exactly = 6) { plugin.ambientDebugStatus() }
            verify(exactly = 0) { plugin.runtime() }
        }

    @Test
    fun diagnosticsAreHiddenBeforeLookupsEvenForOperatorsAndRemoteConsole() = withRegisteredCommand { paper, plugin, command ->
        val ordinary = paper.addPlayer("CrateVisitor").apply { gameMode = GameMode.CREATIVE }
        val admin = paper.addPlayer("CrateAdmin").apply { isOp = true }
        val remote = mockk<RemoteConsoleCommandSender>(relaxed = true)
        val block = mockk<BlockCommandSender>(relaxed = true)
        every { remote.hasPermission(ARC_CRATE_ADMIN_PERMISSION) } returns true
        every { block.hasPermission(ARC_CRATE_ADMIN_PERMISSION) } returns true

        fun checkDenials() {
            for (label in listOf(ROOT, ALIAS)) {
                for (sender in listOf(ordinary, admin, remote, block)) {
                    assertFalse("debug" in command.tabComplete(sender, label, arrayOf("")))
                    assertTrue(command.tabComplete(sender, label, arrayOf("de")).isEmpty())
                    assertTrue(command.tabComplete(sender, label, arrayOf("debug", "")).isEmpty())
                    for (args in listOf(arrayOf("DeBuG"), arrayOf("debug", "help"), arrayOf("admin", "debug")))
                        assertTrue(command.execute(sender, label, args))
                    if (sender !== admin) {
                        assertTrue(command.execute(sender, label, arrayOf("admin")))
                        assertTrue(command.tabComplete(sender, label, arrayOf("ad")).isEmpty())
                    }
                }
            }
        }

        NetworkKeyReceiver(plugin).use { receiver ->
            checkDenials()
            ArcCrateCommand(plugin, mockk(), mockk(), receiver) { }.use { checkDenials() }
        }
        assertEquals(null, admin.nextMessage())
        verify(exactly = 0) { plugin.catalog() }
        verify(exactly = 0) { plugin.ambientDebugStatus() }
        verify(exactly = 0) { plugin.openingStatus() }
        verify(exactly = 0) { plugin.readNetworkStatus() }
        verify(exactly = 0) { plugin.runtime() }
        verify(exactly = 0) { remote.sendMessage(any<String>()) }
        verify(exactly = 0) { block.sendMessage(any<String>()) }
    }

    private fun withRegisteredCommand(test: (MockBukkitTestRuntime, ArcExcellentCratesPlugin, PluginCommand) -> Unit) {
        MockBukkitTestRuntime.open().use { paper ->
            val descriptor = checkNotNull(javaClass.classLoader.getResourceAsStream("plugin.yml"))
                .use(::PluginDescriptionFile)
            val plugin = mockk<ArcExcellentCratesPlugin>(relaxed = true)
            every { plugin.name } returns descriptor.name
            every { plugin.description } returns descriptor
            every { plugin.pluginMeta } returns descriptor
            every { plugin.server } returns paper.server
            every { plugin.isEnabled } returns true
            every { plugin.catalog() } returns CrateCatalog.empty()
            every { plugin.ambientDebugStatus() } returns null
            every { plugin.openingStatus() } returns null
            every { plugin.readNetworkStatus() } returns "unavailable"

            val command = PluginCommandYamlParser.parse(plugin).single { it.name == ROOT } as PluginCommand
            assertEquals(ARC_CRATE_ADMIN_PERMISSION, command.permission)
            paper.server.commandMap.register("arcexcellentcrates", command)
            assertSame(command, paper.server.commandMap.getCommand(ALIAS))
            every { plugin.getCommand(ROOT) } returns command

            test(paper, plugin, command)
        }
    }

    private companion object {
        const val ROOT = "arc-crate"
        const val ALIAS = "arcexcellentcrates:arc-crate"
    }
}
