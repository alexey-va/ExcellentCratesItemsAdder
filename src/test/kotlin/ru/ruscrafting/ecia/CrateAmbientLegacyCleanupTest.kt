package ru.ruscrafting.ecia

import io.mockk.clearMocks
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import org.bukkit.Location
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Chunk
import org.bukkit.Server
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.BlockDisplay
import org.bukkit.entity.Entity
import org.bukkit.entity.ItemDisplay
import org.bukkit.entity.Player
import org.bukkit.entity.TextDisplay
import org.bukkit.event.world.EntitiesLoadEvent
import org.bukkit.persistence.PersistentDataContainer
import org.bukkit.persistence.PersistentDataType
import org.bukkit.inventory.ItemStack
import org.bukkit.scheduler.BukkitScheduler
import org.bukkit.util.Transformation
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import ru.arc.core.BudgetedTaskQueue
import ru.arc.core.LifecycleTaskScope
import ru.arc.core.TestTaskScheduler
import ru.arc.paper.display.PacketDisplayAudienceGroup
import ru.arc.paper.display.PacketItemDisplay
import ru.arc.paper.display.PaperPacketDisplays
import ru.arc.paper.display.PaperVisualAudience
import ru.arc.paper.display.VisualDetail
import ru.ruscrafting.ecia.catalog.Crate
import ru.ruscrafting.ecia.catalog.CrateCatalog
import ru.ruscrafting.ecia.catalog.Reward
import ru.ruscrafting.ecia.integration.CrateItems
import ru.ruscrafting.ecia.runtime.EciaRuntime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.joml.Quaternionf
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CompletableFuture

class CrateAmbientLegacyCleanupTest {
    @Test
    fun consecutiveAnimationTicksAuthorCompleteFramesWhileNativeWorkIsPending(@TempDir directory: Path) {
        val scheduler = TestTaskScheduler()
        val scope = LifecycleTaskScope(scheduler)
        val queue = BudgetedTaskQueue(scope, nanoTime = { 0 })
        val plugin = mockk<ArcExcellentCratesPlugin>(relaxed = true)
        val runtime = mockk<EciaRuntime>(relaxed = true)
        val server = mockk<Server>(relaxed = true)
        val bukkitScheduler = mockk<BukkitScheduler>()
        val config = YamlConfiguration().apply { set("case-ambient.max-view-distance-blocks", 10.0) }
        every { plugin.name } returns "ArcExcellentCrates"
        every { plugin.server } returns server
        every { plugin.config } returns config
        every { plugin.runtime() } returns runtime
        every { runtime.nativeWork() } returns queue
        every { runtime.submitNativeCleanup(any(), any()) } returns CompletableFuture.completedFuture(null)
        every { server.worlds } returns emptyList()
        every { server.scheduler } returns bukkitScheduler
        val online = mutableListOf<Player>()
        every { server.onlinePlayers } returns online
        lateinit var animationTick: Runnable
        every { bukkitScheduler.runTaskTimer(plugin, any<Runnable>(), any<Long>(), any<Long>()) } answers {
            if (arg<Long>(3) == 1L) {
                assertEquals(1L, arg<Long>(2))
                animationTick = arg(1)
            }
            mockk(relaxed = true)
        }

        val world = mockk<World>(relaxed = true)
        every { world.uid } returns UUID.randomUUID()
        every { world.name } returns "world"
        every { world.isChunkLoaded(0, 0) } returns true
        val anchor = Location(world, 8.0, 64.0, 8.0)
        val position = CratePosition("world", 8, 64, 8)
        val block = mockk<Block>()
        every { block.type } returns Material.ENDER_CHEST
        every { block.location } answers { anchor.clone() }
        every { server.getWorld("world") } returns world
        every { world.getBlockAt(8, 64, 8) } returns block
        val items = listOf(Material.PAPER, Material.DIAMOND, Material.EMERALD).map { material ->
            mockk<ItemStack>(relaxed = true).also { item ->
                every { item.clone() } returns item
                every { item.isEmpty } returns false
                every { item.type } returns material
                every { item.amount } returns 1
                every { item.itemMeta } returns null
            }
        }
        val rewards = items.map { mockk<Reward>() }
        val unavailable = mockk<Reward>()
        val crate = mockk<Crate>(relaxed = true)
        every { crate.id } returns "test"
        every { crate.blockPositions } returns setOf(position)
        every { crate.rewards } returns listOf(unavailable) + rewards
        val catalog = mockk<CrateCatalog>()
        every { plugin.catalog() } returns catalog
        every { catalog.isLoaded } returns true
        every { catalog.crates } returns listOf(crate)
        val positions = List(8) { mutableListOf<Location>() }
        val transformations = List(8) { mutableListOf<Transformation>() }
        val shownItems = List(8) { mutableListOf<ItemStack>() }
        fun newDisplays() = List(8) { slot ->
            mockk<PacketItemDisplay>(relaxed = true).also { display ->
                every { display.isValid } returns true
                every { display.isVisibleByDefault } returns true
                var group: PacketDisplayAudienceGroup? = null
                every { display.audienceGroup } answers { group }
                every { display.audienceGroup = any() } answers { group = firstArg() }
                every { display.billboard } returns org.bukkit.entity.Display.Billboard.CENTER
                every { display.teleport(any()) } answers { positions[slot].add(firstArg<Location>().clone()); Unit }
                every { display.transformation = any() } answers { transformations[slot].add(firstArg()); Unit }
                every { display.itemStack = any() } answers { shownItems[slot].add(firstArg()); Unit }
            }
        }
        val displays = newDisplays()
        val pluginManager = server.pluginManager
        val packetDisplays = mockk<PaperPacketDisplays>()
        val gates = mutableListOf<PaperVisualAudience>()
        val centers = mutableListOf<Location>()
        val groups = mutableListOf<PacketDisplayAudienceGroup>()
        every { CrateAmbientEffectServiceTest.detailGroup(packetDisplays, capture(gates), capture(centers), any()) } answers {
            mockk<PacketDisplayAudienceGroup>(relaxed = true).also { groups.add(it) }
        }
        every { packetDisplays.spawnItem(any(), any()) } returnsMany displays
        val settings = CrateVisualSettingsStore(directory, config)
        fun assertFrame(frame: Double, updates: Int) {
            displays.indices.forEach { slot ->
                val expected = CrateAmbientEffectService.frame(frame, slot, settings.defaults().ambient(), items.size)
                assertEquals(updates, positions[slot].size)
                assertEquals(updates, transformations[slot].size)
                val actual = positions[slot].last()
                assertEquals(8.5 + expected.x(), actual.x, 1.0e-9)
                assertEquals(64.45 + expected.y(), actual.y, 1.0e-9)
                assertEquals(8.5 + expected.z(), actual.z, 1.0e-9)
                assertEquals(Quaternionf().rotateZ(expected.rotation()), transformations[slot].last().leftRotation)
                assertEquals(items[expected.rewardIndex()], shownItems[slot].last())
            }
        }
        mockkStatic(CrateItems::class)
        every { CrateItems.preview(unavailable, catalog) } throws IllegalStateException("Model not ready")
        rewards.zip(items).forEach { (reward, item) ->
            every { CrateItems.preview(reward, catalog) } returns item
        }
        mockkStatic(Bukkit::class)
        every { Bukkit.isPrimaryThread() } returns true
        try {
            val service = CrateAmbientEffectService(plugin, settings, packetDisplays)
            try {
                scheduler.tick()
                verify(exactly = 8) { packetDisplays.spawnItem(any(), any()) }
                verify(exactly = 1) { pluginManager.registerEvents(service, plugin) }
                transformations.forEach { it.clear() }
                val unrelatedWork = queue.submit({ true }) { false }

                clearMocks(world, answers = false)
                repeat(50) { animationTick.run() }
                assertTrue(positions.all { it.isEmpty() } && transformations.all { it.isEmpty() } && shownItems.all { it.isEmpty() })
                verify(exactly = 0) { world.isChunkLoaded(0, 0) }
                val bounds = ru.arc.paper.api.ArcSceneBounds(world.uid, 0.0, 0.0, 0.0, 16.0, 100.0, 16.0)
                assertEquals(25.0, service.displays(bounds, 1).single().timeline!!.capturedFrame)
                val viewer = mockk<Player>()
                every { viewer.location } answers { anchor.clone() }
                every { viewer.x } returns 8.5
                every { viewer.y } returns 64.5
                every { viewer.z } returns 18.5
                val gate = gates.single()
                assertTrue(displays.all { it.audienceGroup === groups.single() })
                val center = centers.single()
                assertEquals(anchor.clone().add(.5, .5, .5), center)
                fun tier() = gate.atOffset(viewer.x - center.x, viewer.y - center.y, viewer.z - center.z)
                assertEquals(VisualDetail.FULL, tier())
                every { viewer.z } returns 18.501
                assertEquals(VisualDetail.HIDDEN, tier())
                every { viewer.z } returns 8.5
                assertEquals(VisualDetail.FULL, tier())
                online.add(viewer)
                service.onPlayerJoin(mockk())
                assertFrame(25.0, 1)
                repeat(2) { tick ->
                    animationTick.run()
                    assertFalse(unrelatedWork.isDone)
                    assertFrame(25.0 + (tick + 1) * .5, tick + 2)
                }
                online.clear()
                repeat(50) { animationTick.run() }
                assertFrame(26.0, 3)
                online.add(viewer)
                service.onPlayerJoin(mockk())
                assertFrame(51.0, 4)
                every { world.isChunkLoaded(0, 0) } returns false
                animationTick.run()
                assertFrame(51.0, 4)
                assertTrue(service.displays(bounds, 128).isEmpty())
                every { world.isChunkLoaded(0, 0) } returns true
                animationTick.run()
                assertFrame(52.0, 5)
                displays.forEach { display ->
                    verify(exactly = 1) { display.teleportDuration = 2 }
                    verify(exactly = 1) { display.interpolationDuration = 2 }
                }
                val captured = service.displays(bounds, 128)
                assertEquals(8, captured.size)
                assertTrue(captured.all { it.viewRange * 64f == 10f })
                val otherGate = mockk<PacketDisplayAudienceGroup>()
                displays.first().audienceGroup = otherGate
                assertEquals(7, service.displays(bounds, 128).size)
                displays.first().audienceGroup = groups.single()
                assertEquals(21, captured.first().timeline!!.samples.size)
                assertEquals(100, captured.first().timeline!!.samplePeriodMillis)
                assertEquals(1, service.displays(bounds, 1).size)
                every { displays.first().isVisibleByDefault } returns false
                assertEquals(7, service.displays(bounds, 128).size, "default-hidden private handles never export")
                service.setOpening(anchor, true)
                assertEquals(emptyList<ru.arc.paper.api.ArcSceneDisplay>(), service.displays(bounds, 128))
                service.setOpening(anchor, false)
                assertEquals(7, service.displays(bounds, 128).size)
                assertEquals(emptyList<ru.arc.paper.api.ArcSceneDisplay>(), service.displays(
                    ru.arc.paper.api.ArcSceneBounds(UUID(0, 2), 0.0, 0.0, 0.0, 16.0, 100.0, 16.0), 128))

                online.clear()
                animationTick.run()
                every { packetDisplays.spawnItem(any(), any()) } returnsMany newDisplays()
                service.refresh()
                scheduler.tick()
                displays.forEach { display -> verify(exactly = 1) { display.remove() } }
                assertEquals(2, groups.size)
                verify(exactly = 1) { groups.first().close() }
                verify(exactly = 0) { groups.last().close() }
                assertEquals(8, service.displays(bounds, 128).size)
                positions.forEach { it.clear() }
                transformations.forEach { it.clear() }
                shownItems.forEach { it.clear() }
                online.add(viewer)
                service.onPlayerJoin(mockk())
                assertFrame(52.5, 1)
                every { viewer.location } returns Location(world, 500.0, 64.0, 500.0)
                repeat(6) { animationTick.run() }
                every { viewer.location } returns Location(mockk<World>(), 8.0, 64.0, 8.0)
                repeat(4) { animationTick.run() }
                assertFrame(52.5, 1)
                assertEquals(57.5, service.displays(bounds, 1).single().timeline!!.capturedFrame)
                val teleport = mockk<org.bukkit.event.player.PlayerTeleportEvent>()
                every { teleport.to } returns anchor
                service.onTeleport(teleport)
                assertFrame(57.5, 2)
                every { viewer.location } answers { anchor.clone() }
                service.setOpening(anchor, true)
                repeat(4) { animationTick.run() }
                assertTrue(positions.all { it.size == 3 }, "Only one hide pose per opening")
                service.setOpening(anchor, false)
                animationTick.run()
                assertFrame(60.0, 4)

                every { viewer.location } returns Location(world, 500.0, 64.0, 500.0)
                animationTick.run()
                val portal = mockk<org.bukkit.event.player.PlayerPortalEvent>()
                every { portal.to } returns anchor
                service.onPortal(portal)
                assertFrame(60.5, 5)
                animationTick.run()
                val respawn = mockk<org.bukkit.event.player.PlayerRespawnEvent>()
                every { respawn.respawnLocation } returns anchor
                service.onRespawn(respawn)
                assertFrame(61.0, 6)
                service.close()
                assertEquals(emptyList<ru.arc.paper.api.ArcSceneDisplay>(), service.displays(bounds, 128))
            } finally { service.close() }
        } finally {
            queue.close()
            scope.close()
            settings.close()
            unmockkStatic(CrateItems::class)
            unmockkStatic(Bukkit::class)
        }
    }

    @Test
    fun lateEntityLoadRemovesOnlyLegacyAmbientDisplays() {
        val marker = NamespacedKey("arc-excellent-crates", "case_ambient")
        val ambientItem = taggedDisplay<ItemDisplay>(marker, true)
        val hologram = taggedDisplay<TextDisplay>(NamespacedKey("arc-excellent-crates", "case_hologram"), true)
        val ambientBlock = taggedDisplay<BlockDisplay>(marker, true)
        val ordinary = mockk<Entity>(relaxed = true)

        val scheduler = TestTaskScheduler()
        val scope = LifecycleTaskScope(scheduler)
        val queue = BudgetedTaskQueue(scope, maximumSteps = 2, nanoTime = { 0 })
        CrateAmbientEffectService.LegacyAmbientCleanup(marker, queue, mockk(relaxed = true))
            .onEntitiesLoad(EntitiesLoadEvent(mockk<Chunk>(relaxed = true), listOf(
                ambientItem, hologram, ambientBlock, ordinary,
            )))

        verify(exactly = 0) { ambientItem.remove() }
        scheduler.tick()
        verify(exactly = 0) { ambientBlock.remove() }
        scheduler.tick(2)
        verify(exactly = 1) { ambientItem.remove() }
        verify(exactly = 1) { ambientBlock.remove() }
        verify(exactly = 0) { hologram.remove() }
        verify(exactly = 0) { ordinary.remove() }
        queue.close()
        scope.close()
    }

    @Test
    fun largeEntityLoadsShareOneBudgetAndCloseStopsUnfinishedCleanup() {
        val marker = NamespacedKey("arc-excellent-crates", "case_ambient")
        val scheduler = TestTaskScheduler()
        val scope = LifecycleTaskScope(scheduler)
        val queue = BudgetedTaskQueue(scope, maximumSteps = 128, nanoTime = { 0 })
        val display = taggedDisplay<ItemDisplay>(marker, true)
        var removed = 0
        every { display.remove() } answers { removed++; Unit }
        val listener = CrateAmbientEffectService.LegacyAmbientCleanup(marker, queue, mockk(relaxed = true))
        repeat(2) { listener.onEntitiesLoad(EntitiesLoadEvent(mockk(relaxed = true), List(300) { display })) }
        assertEquals(0, removed)
        scheduler.tick()
        assertEquals(128, removed)
        queue.close()
        scheduler.tick(10)
        assertEquals(128, removed)
        scope.close()
    }

    private inline fun <reified T : Entity> taggedDisplay(marker: NamespacedKey, tagged: Boolean): T {
        val display = mockk<T>(relaxed = true)
        val pdc = mockk<PersistentDataContainer>()
        every { display.persistentDataContainer } returns pdc
        every { pdc.has(marker, PersistentDataType.BYTE) } returns tagged
        return display
    }
}
