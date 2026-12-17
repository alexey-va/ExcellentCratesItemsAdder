package ru.ruscrafting.ecia

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import net.kyori.adventure.text.Component
import org.bukkit.GameMode
import org.bukkit.command.PluginCommand
import org.bukkit.command.PluginCommandYamlParser
import org.bukkit.command.RemoteConsoleCommandSender
import org.bukkit.plugin.PluginDescriptionFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import ru.arc.paper.testing.MockBukkitTestRuntime
import ru.ruscrafting.ecia.catalog.CrateCatalog

class CrateDebugCommandTest {
    @Test
    fun localConsoleAndPermittedAdminCanInspectBothRegisteredHandlers() = withRegisteredCommand { paper, plugin, command ->
        val console = paper.server.consoleSender
        val admin = paper.addPlayer("CrateAdmin")
        admin.addAttachment(paper.createSimplePlugin("CrateDebugPermissions"), ARC_CRATE_ADMIN_PERMISSION, true)
        assertFalse(admin.isOp)
        val version = plugin.pluginMeta.version

        NetworkKeyReceiver(plugin).use { receiver ->
            assertEquals(listOf("debug"), command.tabComplete(console, ROOT, arrayOf("")))
            assertTrue(command.execute(console, ROOT, arrayOf("debug")))
            assertEquals("ECIA_DEBUG version=$version catalog_loaded=false ambient_available=false", console.nextMessage())
            console.assertNoMoreSaid()

            val catalog = mockk<CrateCatalog>()
            every { catalog.isLoaded } returns true
            every { plugin.catalog() } returns catalog
            var ambient = "previews=0 paused=0 rangeBlocks=10.0 initialized=false reconciling=true"
            every { plugin.ambientDebugStatus() } answers { ambient }
            ArcCrateCommand(plugin, mockk(), mockk(), receiver) { error("Debug refreshed crate visuals") }.use {
                assertEquals(listOf("debug"), command.tabComplete(admin, ALIAS, arrayOf("De")))
                assertEquals(emptyList<String>(), command.tabComplete(admin, ALIAS, arrayOf("debug", "")))
                assertTrue(command.execute(admin, ALIAS, arrayOf("debug", "help")))
                assertEquals("Команда /arc-crate debug", admin.nextMessage())

                fun inspect() {
                    assertTrue(command.execute(admin, ALIAS, arrayOf("DeBuG")))
                    assertEquals("ECIA_DEBUG version=$version catalog_loaded=true ambient_available=true", admin.nextMessage())
                    assertEquals("ECIA_AMBIENT $ambient", admin.nextMessage())
                    admin.assertNoMoreSaid()
                }
                inspect()
                ambient = "previews=3 paused=1 rangeBlocks=10.0 initialized=true reconciling=false"
                inspect()
                assertEquals(listOf("debug", "key", "resolve"), command.tabComplete(console, ROOT, arrayOf("")))
            }
        }
        verify(exactly = 3) { plugin.ambientDebugStatus() }
        verify(exactly = 0) { plugin.runtime() }
    }

    @Test
    fun debugIsHiddenFromCreativePlayersAndRemoteConsoleOnBothCommandLabels() = withRegisteredCommand { paper, plugin, command ->
        val ordinary = paper.addPlayer("CrateVisitor")
        ordinary.gameMode = GameMode.CREATIVE
        val remote = mockk<RemoteConsoleCommandSender>(relaxed = true)
        every { remote.hasPermission(ARC_CRATE_ADMIN_PERMISSION) } returns true
        every { plugin.runtime().locale().renderPadded("no-permission", any(), any()) } returns Component.text("Denied")

        fun checkDenials(remoteChoices: List<String>) {
            for (label in listOf(ROOT, ALIAS)) {
                for (sender in listOf(ordinary, remote)) {
                    assertEquals(if (sender === remote) remoteChoices else emptyList<String>(),
                        command.tabComplete(sender, label, arrayOf("")))
                    assertTrue(command.tabComplete(sender, label, arrayOf("de")).isEmpty())
                    assertEquals(emptyList<String>(), command.tabComplete(sender, label, arrayOf("debug", "")))
                    assertTrue(command.execute(sender, label, arrayOf("debug")))
                    assertTrue(command.execute(sender, label, arrayOf("debug", "help")))
                }
                assertTrue(command.execute(ordinary, label, arrayOf("help")))
            }
        }

        NetworkKeyReceiver(plugin).use { receiver ->
            checkDenials(emptyList())
            ArcCrateCommand(plugin, mockk(), mockk(), receiver) { }.use {
                checkDenials(listOf("key", "resolve"))
            }
        }
        verify(exactly = 0) { plugin.ambientDebugStatus() }
        verify(exactly = 8) { remote.sendMessage(Component.text("Denied")) }
        verify(exactly = 0) { remote.sendMessage(any<String>()) }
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
