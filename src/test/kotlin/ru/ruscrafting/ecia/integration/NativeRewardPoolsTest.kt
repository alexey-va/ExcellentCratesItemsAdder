package ru.ruscrafting.ecia.integration

import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.bukkit.Material
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import ru.arc.paper.testing.MockBukkitTestRuntime
import ru.ruscrafting.ecia.admin.AdminCrateDescriptor
import ru.ruscrafting.ecia.catalog.Crate
import ru.ruscrafting.ecia.catalog.CrateCatalog
import ru.ruscrafting.ecia.catalog.CrateKey
import ru.ruscrafting.ecia.catalog.ItemSpec
import ru.ruscrafting.ecia.catalog.Reward
import ru.ruscrafting.ecia.inventory.NativeItemPayload

class NativeRewardPoolsTest {
    @Test
    fun newlyLoadedPoolsReflectAddedRemovedRewardsAndEditedWeightsWithoutPreparingProviders() {
        MockBukkitTestRuntime.open().use {
            mockkStatic(CrateItems::class)
            try {
                val crate = mockk<Crate>()
                val catalog = mockk<CrateCatalog>()
                every { catalog.getCrateById("case_daily") } returns crate
                every { catalog.isLoaded } returns true
                every { crate.name } returns "Daily"
                every { crate.cost } returns AdminCrateDescriptor.NativeKeyCost("cost", "daily", 1, true)
                val model = ItemSpec("itemsadder", "demo:daily", 1, 0)
                every { catalog.getKeyById("daily") } returns CrateKey("daily", "Daily key", model)
                every { CrateItems.resolve(model, catalog) } answers { ItemStack(Material.PAPER) }
                fun reward(id: String, weight: Double) = Reward(
                    id, id, weight, listOf("Description"), Reward.CatalogEntry("case_daily", id), model,
                )
                var currentRewards = listOf(reward("removed", 30.0), reward("kept", 70.0))
                every { crate.rewards } answers { currentRewards }
                val payload = NativeItemPayload()
                val keys = NativeSeasonKeys(catalog)
                val issues = mutableListOf<String>()
                val bridge = CatalogRewardBridge(payload)
                val pools = NativeRewardPools(keys, bridge, payload, issues::add)
                val settings = ManagedCratesSettings.CaseSettings("case_daily", 1, 0, 1, "")

                val before = pools.loadCurrent(settings)!!
                currentRewards = listOf(reward("kept", 40.0), reward("added", 60.0))
                val after = pools.loadCurrent(settings)!!

                assertEquals(listOf("kept", "removed"), before.rewards().map { it.id() })
                assertEquals(listOf("added", "kept"), after.rewards().map { it.id() })
                assertEquals(listOf(60.0, 40.0), after.rewards().map { it.weight() })
                assertTrue(issues.isEmpty())
                assertTrue(after.rewards().all {
                    payload.read(it.deliveryPayload(), CatalogRewardBridge.Recipe::class.java).provider() ==
                        CatalogRewardBridge.Provider.ARC_CURRENT
                })

                // A preview of a key is inert. Only the frozen delivery recipe contains a spendable item.
                val keyPreview = ItemSpec("excellentcrates_key", "daily", 2, 0)
                val stamped = keys.create("daily", 2)
                every { CrateItems.resolve(keyPreview, catalog) } answers { stamped.clone() }
                currentRewards = listOf(Reward("bonus", "<green>Prize", 1.0, listOf("Lore"),
                    Reward.KeyGrant("daily", 2), keyPreview))
                val bonus = requireNotNull(pools.loadCurrent(settings)) { issues.joinToString() }.rewards().single()
                val shown = payload.items(bonus.previewPayload()).single()
                assertEquals(CrateItems.text("<green>Prize"), shown.itemMeta.displayName())
                assertEquals(listOf(CrateItems.text("Lore")), shown.itemMeta.lore())
                assertTrue(keys.identify(shown).isEmpty)
                val prize = bridge.materialize(bonus)!!.single()
                assertEquals(2, prize.amount)
                assertTrue(keys.matches("daily").test(prize))
                assertNull(pools.loadCurrent(ManagedCratesSettings.CaseSettings("case_daily", 1, 0, 2, "")))
                assertTrue(issues.single().contains("insufficient rewards"))
            } finally {
                unmockkStatic(CrateItems::class)
            }
        }
    }
}
