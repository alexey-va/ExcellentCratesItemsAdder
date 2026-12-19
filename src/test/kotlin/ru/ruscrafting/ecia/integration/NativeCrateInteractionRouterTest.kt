package ru.ruscrafting.ecia.integration

import org.bukkit.GameMode
import org.bukkit.Material
import org.bukkit.block.BlockFace
import org.bukkit.event.Event.Result.ALLOW
import org.bukkit.event.Event.Result.DENY
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.EventExecutor
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import ru.arc.paper.testing.MockBukkitTestRuntime
import ru.ruscrafting.ecia.CratePosition
import ru.ruscrafting.ecia.catalog.CatalogFixture
import java.nio.file.Path

class NativeCrateInteractionRouterTest {
    @TempDir lateinit var directory: Path

    @Test
    fun mainHandOnlyAndProtectedEventsAreNotReplayed() = withRouter {
        for (mode in listOf(GameMode.SURVIVAL, GameMode.CREATIVE, GameMode.ADVENTURE)) {
            player.gameMode = mode
            player.isSneaking = false
            assertTrue(click(Action.RIGHT_CLICK_BLOCK).isCancelled)
            assertTrue(click(Action.RIGHT_CLICK_BLOCK, hand = EquipmentSlot.OFF_HAND).isCancelled)
            assertTrue(click(Action.RIGHT_CLICK_BLOCK) { isCancelled = true }.isCancelled)
            assertTrue(click(Action.LEFT_CLICK_BLOCK).isCancelled)
            assertEquals(1, opens.size)
            assertEquals(block.location, opens.single().anchor())
            assertSame(crate, opens.single().crate())
            assertEquals(1, previews)
            opens.clear()
            previews = 0
        }
        assertFalse(click(Action.RIGHT_CLICK_BLOCK, other = true).isCancelled)
        assertTrue(opens.isEmpty())
        router.close()
        assertFalse(click(Action.RIGHT_CLICK_BLOCK).isCancelled)
        assertFalse(router.allowManagedOpen(player, crate, block.location))
    }

    @Test
    fun crateOpeningFollowsBlockProtectionAndConsumesBothNativeActions() = withRouter {
        val denied = click(Action.RIGHT_CLICK_BLOCK) {
            setUseInteractedBlock(DENY)
            setUseItemInHand(ALLOW)
        }
        assertTrue(opens.isEmpty())
        assertEquals(DENY, denied.useInteractedBlock())
        assertEquals(DENY, denied.useItemInHand())

        val admitted = click(Action.RIGHT_CLICK_BLOCK) {
            setUseInteractedBlock(ALLOW)
            setUseItemInHand(DENY)
        }
        assertEquals(block.location, opens.single().anchor())
        assertEquals(DENY, admitted.useInteractedBlock())
        assertEquals(DENY, admitted.useItemInHand())
    }

    @Test
    fun sneakingLeftOpensAuthorizedEditorEvenAtSpawnButRightStillOpensCase() = withRouter {
        player.isSneaking = true
        click(Action.LEFT_CLICK_BLOCK) { isCancelled = true }
        click(Action.LEFT_CLICK_BLOCK)
        assertEquals(2, edits)
        assertEquals(0, previews)
        click(Action.RIGHT_CLICK_BLOCK)
        assertEquals(1, opens.size)
        canEdit = false
        click(Action.LEFT_CLICK_BLOCK) { isCancelled = true }
        assertEquals(0, previews)
        click(Action.LEFT_CLICK_BLOCK)
        assertEquals(1, previews)
        editing = true
        click(Action.RIGHT_CLICK_BLOCK)
        assertEquals(1, opens.size)
    }

    @Test
    fun vetoBeforeDebitAndPositionRemovedWhileWaiting() = withRouter {
        assertTrue(router.allowManagedOpen(player, crate, block.location))
        val position = CratePosition.from(block.location)
        assertTrue(catalog.tryBeginEdit(crate, position))
        assertTrue(click(Action.RIGHT_CLICK_BLOCK).isCancelled)
        assertTrue(opens.isEmpty())
        assertFalse(router.allowManagedOpen(player, crate, block.location))
        catalog.removePosition(crate, position)
        catalog.endEdit(position)
        assertFalse(router.allowManagedOpen(player, crate, block.location))
        assertFalse(click(Action.RIGHT_CLICK_BLOCK).isCancelled)
        catalog.addPosition(crate, position)
        var vetoes = 0
        paper.server.pluginManager.registerEvent(
            CrateOpenEvent::class.java, object : Listener {}, EventPriority.NORMAL,
            EventExecutor { _, event ->
                val opening = event as CrateOpenEvent
                assertSame(player, opening.player)
                assertEquals("case_daily", opening.crateId)
                vetoes++
                opening.isCancelled = true
            }, paper.createSimplePlugin("RouterVeto"),
        )
        assertFalse(router.allowManagedOpen(player, crate, block.location))
        assertEquals(1, vetoes)
    }

    private fun withRouter(test: Fixture.() -> Unit) {
        MockBukkitTestRuntime.open().use { paper ->
            val fixture = Fixture(paper, directory)
            fixture.router.use { fixture.test() }
        }
    }

    private class Fixture(val paper: MockBukkitTestRuntime, directory: Path) {
        val player = paper.addPlayer("RouterPlayer")
        val block = player.world.getBlockAt(3, 64, 5).also { it.type = Material.BARREL }
        val catalog = CatalogFixture.load(directory, "3,64,5," + player.world.name)
        val crate = catalog.getCrateById("case_daily")
        val opens = mutableListOf<ManagedOpenTarget>()
        var edits = 0
        var previews = 0
        var canEdit = true
        var editing = false
        val router = NativeCrateInteractionRouter(
            paper.createSimplePlugin("RouterTest"), catalog, { it == "case_daily" },
            { _, target -> opens += target }, { _, _ -> previews++ },
            { _, _ -> if (canEdit) edits++; canEdit }, { editing },
        )
        fun click(action: Action, hand: EquipmentSlot = EquipmentSlot.HAND, other: Boolean = false,
                  beforeDispatch: PlayerInteractEvent.() -> Unit = {}): PlayerInteractEvent {
            val clicked = if (other) block.getRelative(1, 0, 0) else block
            val event = PlayerInteractEvent(player, action, ItemStack(Material.TRIPWIRE_HOOK), clicked, BlockFace.SELF, hand)
            event.beforeDispatch()
            paper.server.pluginManager.callEvent(event)
            return event
        }
    }
}
