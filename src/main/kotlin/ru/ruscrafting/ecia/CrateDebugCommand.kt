package ru.ruscrafting.ecia

import org.bukkit.command.CommandSender
import org.bukkit.entity.Player
import ru.arc.observability.StructuredDebugLine

/** Read-only diagnostics shared by both /arc-crate handlers. */
internal class CrateDebugCommand(private val plugin: ArcExcellentCratesPlugin) {
    fun matches(args: Array<out String>): Boolean = args.firstOrNull().equals(NAME, ignoreCase = true)

    fun execute(sender: CommandSender, args: Array<out String>): Boolean {
        if (!isAllowed(sender)) {
            sender.sendMessage(plugin.runtime().locale().renderPadded("no-permission", sender, emptyMap()))
            return true
        }
        if (args.size != 1) {
            sender.sendMessage("Команда /arc-crate debug")
            return true
        }

        val ambient = plugin.ambientDebugStatus()
        sender.sendMessage(FORMAT.line(
            "version" to plugin.pluginMeta.version,
            "catalog_loaded" to plugin.catalog().isLoaded,
            "ambient_available" to (ambient != null),
        ))
        ambient?.let { sender.sendMessage("ECIA_AMBIENT $it") }
        return true
    }

    fun complete(sender: CommandSender, args: Array<out String>): List<String> =
        if (isAllowed(sender) && args.size == 1 && NAME.startsWith(args[0], ignoreCase = true)) listOf(NAME)
        else emptyList()

    private fun isAllowed(sender: CommandSender): Boolean =
        if (sender is Player) sender.hasPermission(ARC_CRATE_ADMIN_PERMISSION)
        else sender === plugin.server.consoleSender

    private companion object {
        const val NAME = "debug"
        val FORMAT = StructuredDebugLine("ECIA_DEBUG")
    }
}
