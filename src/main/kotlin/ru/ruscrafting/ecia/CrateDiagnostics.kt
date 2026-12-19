package ru.ruscrafting.ecia

import org.bukkit.command.CommandSender
import org.bukkit.command.ConsoleCommandSender
import org.bukkit.command.RemoteConsoleCommandSender
import org.bukkit.entity.Player
import ru.arc.observability.StructuredDebugLine

/** Read-only diagnostics shared by both /arc-crate handlers. */
internal class CrateDiagnostics(
    private val plugin: ArcExcellentCratesPlugin,
    private val receiver: NetworkKeyReceiver,
    private val localCommands: Boolean,
) {
    fun handle(sender: CommandSender, args: Array<out String>): Boolean {
        when (args.firstOrNull()?.lowercase()) {
            "debug" -> if (localConsole(sender) && args.size == 1) debug(sender)
            "admin" -> if (canAdmin(sender) && args.size == 1) admin(sender)
            else -> return false
        }
        return true
    }

    private fun admin(sender: CommandSender) {
        val catalog = plugin.catalog()
        if (!catalog.isLoaded) return sender.sendMessage("Кейсы · здесь только приём ключей")
        if (!localCommands) return sender.sendMessage("Кейсы · управление недоступно")
        val opening = if (plugin.openingStatus()?.ready == true) "доступно" else "недоступно"
        sender.sendMessage("Кейсы · точек ${catalog.positionCount()} · открытие $opening")
        if (sender is Player) sender.sendMessage("/arc-crate menu — управление кейсами")
        else if (catalog.keys.isNotEmpty()) sender.sendMessage("/arc-crate key игрок ключ — выдать ключ")
    }

    private fun debug(sender: CommandSender) {
        val catalog = plugin.catalog()
        val ambient = plugin.ambientDebugStatus()
        val openings = plugin.openingStatus()
        sender.sendMessage(FORMAT.line(
            "version" to plugin.pluginMeta.version,
            "catalog_loaded" to catalog.isLoaded,
            "ambient_available" to (ambient != null),
            "local_commands" to localCommands,
            "positions" to catalog.positionCount(),
            "crates" to catalog.crates.size,
            "keys" to catalog.keys.size,
            "retained_grants" to receiver.retainedGrantCount,
            "read_network" to plugin.readNetworkStatus(),
            "opening_ready" to openings?.ready,
            "stage" to openings?.stage,
            "storage_healthy" to openings?.storageHealthy,
            "pools" to openings?.pools,
            "in_flight" to openings?.inFlight,
            "pending_cached" to openings?.pending,
        ))
        ambient?.let { sender.sendMessage("ECIA_AMBIENT $it") }
    }

    fun complete(sender: CommandSender, args: Array<out String>): List<String> {
        if (args.size != 1 || !canAdmin(sender)) return emptyList()
        return (if (localConsole(sender)) listOf("admin", "debug") else listOf("admin"))
            .filter { it.startsWith(args[0], ignoreCase = true) }
    }

    private fun localConsole(sender: CommandSender) =
        sender is ConsoleCommandSender && sender !is RemoteConsoleCommandSender

    private fun canAdmin(sender: CommandSender) = localConsole(sender) ||
        (sender is Player && sender.isOnline && sender.hasPermission(ARC_CRATE_ADMIN_PERMISSION))

    private companion object {
        val FORMAT = StructuredDebugLine("ECIA_DEBUG")
    }
}
