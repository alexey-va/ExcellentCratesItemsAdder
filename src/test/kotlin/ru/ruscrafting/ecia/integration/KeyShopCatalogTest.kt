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
        val ops = Path.of("../ruscrafting-ops/classic/plugins")
        val prices = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(
            ops.resolve("ArcExcellentCrates/key-shop.yml").toFile())
        val activeLocale = EciaLocale(root, emptyMap())
        for (language in listOf("ru", "en")) {
            java.nio.file.Files.copy(ops.resolve("ArcExcellentCrates/lang/$language.yml"),
                root.resolve("lang/$language.yml"), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }
        activeLocale.reload()
        val mini = net.kyori.adventure.text.minimessage.MiniMessage.miniMessage()
        val offers = KeyShopSettings.SUPPORTED_CASES.map { id ->
            val crate = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(
                ops.resolve("ExcellentCrates/crates/$id.yml").toFile())
            val name = PlainTextComponentSerializer.plainText().serialize(mini.deserialize(requireNotNull(crate.getString("Name"))))
            val price = prices.getLong("offers.$id").toString()
            PaperDialogButton(PaperDialogActionId.of("offer_$id"),
                activeLocale.render("key-shop.offer", player, mapOf("crate" to name,"price" to price)), width = 190) {
                error("Unexpected key purchase")
            }
        }
        val screen = keyShopCatalog(player, activeLocale, offers)
        val snapshot = org.bukkit.configuration.file.YamlConfiguration()
        snapshot.set("name", mini.serialize(screen.title))
        snapshot.set("external_title", mini.serialize(screen.externalTitle))
        snapshot.set("columns", screen.columns)
        screen.body.forEachIndexed { index, body ->
            snapshot.set("body.row_$index.text", mini.serialize(body.text))
            snapshot.set("body.row_$index.width", body.width)
        }
        screen.buttons.forEach { button ->
            snapshot.set("buttons.${button.id.value}.text", mini.serialize(button.label))
            snapshot.set("buttons.${button.id.value}.tooltip", mini.serialize(button.tooltip))
            snapshot.set("buttons.${button.id.value}.width", button.width)
        }
        screen.exitButton?.let {
            snapshot.set("exit.text", mini.serialize(it.label))
            snapshot.set("exit.tooltip", mini.serialize(it.tooltip))
            snapshot.set("exit.width", it.width)
        }
        snapshot.save(Path.of("build/catalog.yml").toFile())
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
