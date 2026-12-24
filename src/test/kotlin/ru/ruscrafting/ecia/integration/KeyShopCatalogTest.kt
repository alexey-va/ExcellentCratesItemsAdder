package ru.ruscrafting.ecia.integration

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Server
import org.bukkit.command.PluginCommand
import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import ru.arc.paper.menu.PaperDialogActionId
import ru.arc.paper.menu.PaperDialogButton
import ru.arc.paper.menu.PaperDialogClickContext
import ru.ruscrafting.ecia.runtime.EciaLocale
import java.nio.file.Path

class KeyShopCatalogTest {
    @Test
    fun voteLeavesTheCatalogAndRunsAsThePlayerWithoutSelectingAKey(@TempDir root: Path) {
        val locale = EciaLocale(root, emptyMap())
        val player = mockk<Player>()
        val server = mockk<Server>()
        val vote = mockk<PluginCommand>()
        val plugin = mockk<Plugin>()
        every { player.server } returns server
        every { server.getPluginCommand("vote") } returns vote
        every { vote.plugin } returns plugin
        every { plugin.isEnabled } returns true
        every { vote.testPermissionSilent(player) } returns true
        every { player.performCommand("vote") } returns true
        val offers = KeyShopSettings.SUPPORTED_CASES.map { id ->
            PaperDialogButton(PaperDialogActionId.of("offer_$id"), Component.text(id)) {
                error("Unexpected key purchase")
            }
        }
        val screen = keyShopCatalog(player, locale, offers)
        val plain = PlainTextComponentSerializer.plainText()
        assertTrue(plain.serialize(locale.render("key-shop.body")).contains("Голосуйте за сервер"))
        assertEquals(offers, screen.buttons.dropLast(1))
        val action = screen.buttons.last()
        assertEquals("shop_vote", action.id.value)
        assertTrue(plain.serialize(action.label).contains("/vote"))
        assertTrue(action.closeDialogBeforeAction)
        val context = mockk<PaperDialogClickContext>()
        every { context.player } returns player
        action.onClick.handle(context)
        verify(exactly = 1) { player.performCommand("vote") }

        every { vote.testPermissionSilent(player) } returns false
        assertEquals(offers, keyShopCatalog(player, locale, offers).buttons)
        every { server.getPluginCommand("vote") } returns null
        assertEquals(offers, keyShopCatalog(player, locale, offers).buttons)
    }
}
