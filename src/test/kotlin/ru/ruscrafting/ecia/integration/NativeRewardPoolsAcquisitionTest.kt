package ru.ruscrafting.ecia.integration

import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.spyk
import io.mockk.unmockkStatic
import io.mockk.verify
import org.bukkit.Material
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import ru.arc.core.BudgetedTaskQueue
import ru.arc.core.LifecycleTaskScope
import ru.arc.core.TestTaskScheduler
import ru.arc.paper.testing.MockBukkitTestRuntime
import ru.ruscrafting.ecia.inventory.NativeItemPayload
import ru.ruscrafting.ecia.catalog.Crate
import ru.ruscrafting.ecia.catalog.CrateCatalog
import ru.ruscrafting.ecia.catalog.ItemSpec
import ru.ruscrafting.ecia.catalog.Reward
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletionException
import java.util.concurrent.Executor

class NativeRewardPoolsAcquisitionTest {
    @Test
    fun acquisitionUsesCurrentEligibleWeightsWithoutRollingOrPreparingRewardsAndRejectsNativeReload() {
        MockBukkitTestRuntime.open().use {
            mockkStatic(CrateItems::class)
            val scheduler = TestTaskScheduler()
            val scope = LifecycleTaskScope(scheduler)
            val work = BudgetedTaskQueue(scope, nanoTime = { 0L })
            try {
                val crate = mockk<Crate>()
                every { crate.name } returns "<gold>Daily crate</gold>"
                var loadedCrate: Crate? = crate
                val catalog = mockk<CrateCatalog>()
                every { catalog.getCrateById("case_daily") } answers { loadedCrate }
                val keys = mockk<NativeSeasonKeys>()
                every { keys.catalog() } returns catalog
                every { keys.cost(crate) } returns NativeSeasonKeys.KeyCost("daily", 1)
                val model = ItemSpec("itemsadder", "demo:box", 1, 0)
                every { CrateItems.resolve(model, catalog) } answers { ItemStack(Material.PAPER) }
                fun reward(id: String, weight: Double, item: ItemSpec = model) = Reward(
                    id, "<yellow>$id</yellow>", weight, emptyList(), Reward.CatalogEntry("case_daily", id), item,
                )
                val first = reward("ae_box", 30.0)
                val second = reward("sf_box", 70.0)
                var nativeRewards = listOf(first, second)
                every { crate.rewards } answers { nativeRewards }
                val payload = NativeItemPayload()
                val bridge = spyk(CatalogRewardBridge(payload))
                val issues = mutableListOf<String>()
                val pools = NativeRewardPools(keys, bridge, payload, issues::add)
                val settings = ManagedCratesSettings.CaseSettings("case_daily", 1, 0, 1, "")
                val worker = Executor { it.run() }

                val pending = pools.loadCurrentWithAcquisitionAsync(settings, work, worker)
                assertFalse(pending.isDone, "Native capture must yield through the shared tick budget")
                scheduler.tick()
                val loaded = pending.join()!!
                val snapshot = loaded.acquisition()
                assertTrue(snapshot.available())
                assertEquals("<gold>Daily crate</gold>", snapshot.displayName())
                assertEquals(loaded.pool().rewards().map { it.id() }, snapshot.rewards().map { it.rewardId() })
                assertEquals(listOf("ae_box", "sf_box"), snapshot.rewards().map { it.rewardId() })
                assertEquals(listOf(30.0, 70.0), snapshot.rewards().map { it.weight() })
                assertEquals(0.3, snapshot.rewards()[0].probability(), 1e-12)
                assertEquals(0.7, snapshot.rewards()[1].probability(), 1e-12)
                assertEquals("<yellow>ae_box</yellow>", snapshot.rewards()[0].displayName())
                assertEquals("case_daily", snapshot.rewards()[0].catalogCategoryId())
                assertEquals("ae_box", snapshot.rewards()[0].catalogEntryId())
                assertTrue(issues.isEmpty())

                val missing = ItemSpec("itemsadder", "missing:model", 1, 0)
                every { CrateItems.resolve(missing, catalog) } throws IllegalStateException("unknown model")
                nativeRewards = listOf(first, reward("bad", 900.0, missing), second)
                val partial = pools.loadCurrentWithAcquisitionAsync(settings, work, worker)
                scheduler.tick()
                assertNull(partial.join(), "Missing models must not redistribute their weight to the other prizes")
                assertTrue(issues.single().contains("reward=bad reason=unknown model"))

                nativeRewards = listOf(reward("added", Double.MAX_VALUE), reward("kept", Double.MAX_VALUE / 3.0))
                val reloaded = pools.loadCurrentWithAcquisitionAsync(settings, work, worker)
                scheduler.tick()
                val updated = reloaded.join()!!.acquisition()
                assertEquals(listOf("added", "kept"), updated.rewards().map { it.rewardId() })
                assertEquals(0.75, updated.rewards()[0].probability(), 1e-12)
                assertEquals(0.25, updated.rewards()[1].probability(), 1e-12)

                val invalidated = pools.loadCurrentWithAcquisitionAsync(settings, work, worker)
                loadedCrate = null
                scheduler.tick()
                val failure = assertThrows(CompletionException::class.java) { invalidated.join() }
                assertInstanceOf(CancellationException::class.java, failure.cause)
                verify(exactly = 0) { bridge.materialize(any()) }
                verify(exactly = 0) { keys.create(any<String>(), any<Int>()) }
            } finally {
                work.close()
                scope.close()
                unmockkStatic(CrateItems::class)
            }
        }
    }
}
