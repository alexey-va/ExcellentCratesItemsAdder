package ru.ruscrafting.ecia.integration

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import net.kyori.adventure.text.format.TextDecoration
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import ru.arc.paper.testing.MockBukkitTestRuntime
import ru.ruscrafting.ecia.KeyGrantRequest
import ru.ruscrafting.ecia.SerializedKeyDelivery
import ru.ruscrafting.ecia.catalog.CrateCatalog
import ru.ruscrafting.ecia.catalog.CrateKey
import ru.ruscrafting.ecia.catalog.ItemSpec
import java.util.UUID
import java.time.Instant
import java.time.ZoneId

class NativeSeasonKeysTest : FunSpec({
    test("issued key uses configured name and preserves native metadata through network delivery") {
        MockBukkitTestRuntime.open().use {
            val itemsAdderId = NamespacedKey("itemsadder", "vinland_animated_weapon_key")
            val excellentCratesId = NamespacedKey("excellentcrates", "crate_key.id")
            val seasonId = NamespacedKey.fromString("ecia:season")!!
            val native = ItemStack(Material.PAPER)
            native.editMeta { meta ->
                meta.setCustomModelData(12236)
                meta.persistentDataContainer.set(itemsAdderId, PersistentDataType.STRING, "vinland_animated_weapon-key")
                meta.persistentDataContainer.set(excellentCratesId, PersistentDataType.STRING, "daily")
                meta.persistentDataContainer.set(seasonId, PersistentDataType.STRING, "old-season")
            }
            val originalBytes = native.serializeAsBytes()
            val configuredName = "<#fff4a3>Ключ от кейса «<#70f0a5>Ежедневный тайник<#fff4a3>»"
            val key = dailyKey(configuredName)

            val issued = NativeSeasonKeys.createKeyStack(key, native, 3, "daily")

            issued.amount shouldBe 3
            issued.itemMeta.displayName() shouldBe MiniMessage.miniMessage().deserialize(configuredName)
                .decoration(TextDecoration.ITALIC, false)
            issued.itemMeta.persistentDataContainer.get(itemsAdderId, PersistentDataType.STRING) shouldBe
                "vinland_animated_weapon-key"
            issued.itemMeta.persistentDataContainer.get(excellentCratesId, PersistentDataType.STRING) shouldBe "daily"
            issued.itemMeta.persistentDataContainer.get(seasonId, PersistentDataType.STRING) shouldBe "daily"
            issued.itemMeta.customModelData shouldBe 12236
            native.serializeAsBytes().contentEquals(originalBytes) shouldBe true

            val request = KeyGrantRequest.parse(
                "Steve_23", "daily", 3, "survival", "daily",
                UUID.fromString("d83c2c25-c728-49ab-8a80-caf247f4b0d2"),
            )!!
            val restored = SerializedKeyDelivery.create(request, issued)!!.item()
            restored.serializeAsBytes().contentEquals(issued.serializeAsBytes()) shouldBe true
            dailyKeys().matches("daily", "daily").test(restored) shouldBe true
        }
    }

    test("plain issued keys use the configured name and clear only the managed season marker") {
        MockBukkitTestRuntime.open().use {
            val itemsAdderId = NamespacedKey("itemsadder", "vinland_animated_weapon_key")
            val seasonId = NamespacedKey.fromString("ecia:season")!!
            val native = ItemStack(Material.PAPER)
            native.editMeta { meta ->
                meta.setCustomModelData(12236)
                meta.persistentDataContainer.set(itemsAdderId, PersistentDataType.STRING, "vinland_animated_weapon-key")
                meta.persistentDataContainer.set(seasonId, PersistentDataType.STRING, "old-season")
            }
            val configuredName = "<#70f0a5>Case key"
            val key = dailyKey(configuredName)

            val issued = NativeSeasonKeys.createKeyStack(key, native, 1, null)

            issued.itemMeta.displayName() shouldBe MiniMessage.miniMessage().deserialize(configuredName)
                .decoration(TextDecoration.ITALIC, false)
            issued.itemMeta.persistentDataContainer.has(itemsAdderId, PersistentDataType.STRING) shouldBe true
            issued.itemMeta.persistentDataContainer.has(seasonId, PersistentDataType.STRING) shouldBe false
            dailyKeys().identify(issued).orElseThrow() shouldBe NativeSeasonKeys.KeyIdentity("daily", "launch")
            issued.itemMeta.customModelData shouldBe 12236
        }
    }

    test("paid keys clone the current native template and retain season and ItemsAdder metadata") {
        MockBukkitTestRuntime.open().use {
            val itemsAdderId = NamespacedKey("itemsadder", "crate_key")
            val excellentCratesId = NamespacedKey.fromString("excellentcrates:crate_key.id")!!
            val seasonId = NamespacedKey.fromString("ecia:season")!!
            val native = ItemStack(Material.PAPER)
            native.editMeta { meta ->
                meta.setCustomModelData(15501)
                meta.persistentDataContainer.set(itemsAdderId, PersistentDataType.STRING, "crate_key")
                meta.persistentDataContainer.set(excellentCratesId, PersistentDataType.STRING, "daily")
                meta.persistentDataContainer.set(seasonId, PersistentDataType.STRING, "default")
            }
            val before = native.serializeAsBytes()
            val key = dailyKey("<#fff4a3>Ключ от кейса «Ежедневный тайник»")

            val issued = NativeSeasonKeys.copyCurrentTemplate(key, native, 1)

            issued.amount shouldBe 1
            issued.itemMeta.persistentDataContainer.get(itemsAdderId, PersistentDataType.STRING) shouldBe "crate_key"
            issued.itemMeta.persistentDataContainer.get(excellentCratesId, PersistentDataType.STRING) shouldBe "daily"
            issued.itemMeta.persistentDataContainer.get(seasonId, PersistentDataType.STRING) shouldBe "default"
            issued.itemMeta.customModelData shouldBe 15501
            native.serializeAsBytes().contentEquals(before) shouldBe true
        }
    }

    test("only the registered 6.6.1 string tag counts, never a name, replica, unknown id or malformed metadata") {
        MockBukkitTestRuntime.open().use {
            val keys = dailyKeys()
            val name = "<#70f0a5>Case key"
            val legacyId = NamespacedKey("excellentcrates", "crate_key.id")
            val item = ItemStack(Material.PAPER)
            item.editMeta {
                it.displayName(CrateItems.text(name))
                it.setCustomModelData(12236)
                it.persistentDataContainer.set(NamespacedKey("excellentcrates", "key_id"), PersistentDataType.STRING, "daily")
            }
            keys.matches("daily").test(item) shouldBe false
            item.editMeta { it.persistentDataContainer.set(legacyId, PersistentDataType.INTEGER, 1) }
            keys.identify(item).isEmpty shouldBe true
            item.editMeta { it.persistentDataContainer.set(legacyId, PersistentDataType.STRING, "unknown") }
            keys.identify(item).isEmpty shouldBe true
            item.editMeta { it.persistentDataContainer.set(legacyId, PersistentDataType.STRING, "daily") }
            keys.matches("daily").test(item) shouldBe true
            keys.matches("daily", "launch").test(item) shouldBe true
            keys.matches("daily", "other").test(item) shouldBe false
            item.editMeta { it.persistentDataContainer.set(NamespacedKey("ecia", "season"), PersistentDataType.INTEGER, 1) }
            keys.identify(item).isEmpty shouldBe true
        }
    }

    test("automatic periodic keys keep their ItemsAdder model but cannot match as paid native keys") {
        MockBukkitTestRuntime.open().use {
            val itemsAdderId = NamespacedKey("itemsadder", "vinland_animated_weapon_key")
            val excellentCratesId = NamespacedKey.fromString("excellentcrates:crate_key.id")!!
            val template = ItemStack(Material.PAPER)
            template.editMeta { meta ->
                meta.setCustomModelData(12236)
                meta.persistentDataContainer.set(itemsAdderId, PersistentDataType.STRING, "vinland_animated_weapon-key")
                meta.persistentDataContainer.set(excellentCratesId, PersistentDataType.STRING, "daily")
            }
            val playerId = UUID.fromString("fba2d42c-4b2d-4809-b66b-91e38f04aed0")
            val now = Instant.parse("2026-09-25T12:00:00Z")
            val window = PeriodicVirtualOpening.window(
                PeriodicVirtualOpening.Period.DAILY, now, ZoneId.of("Europe/Moscow"))
            val key = PeriodicPhysicalKey.stamp(template, playerId, "case_daily", "daily", window)

            PeriodicPhysicalKey.isMarked(key) shouldBe true
            PeriodicPhysicalKey.identify(key).orElseThrow().playerId() shouldBe playerId
            key.itemMeta.persistentDataContainer.has(excellentCratesId, PersistentDataType.STRING) shouldBe false
            key.itemMeta.persistentDataContainer.get(itemsAdderId, PersistentDataType.STRING) shouldBe
                "vinland_animated_weapon-key"
            key.itemMeta.customModelData shouldBe 12236
            val matcher = dailyKeys().matches("daily")
            matcher.test(key) shouldBe false
            // 0.14.73 removed a different name. Such keys still carry the 6.6.1 tag in inventories.
            key.editMeta { it.persistentDataContainer.set(excellentCratesId, PersistentDataType.STRING, "daily") }
            matcher.test(key) shouldBe false
            PeriodicPhysicalKey.valid(key, playerId, "case_daily", window.period(), ZoneId.of("Europe/Moscow"), now) shouldBe true
            key.editMeta { it.persistentDataContainer.remove(NamespacedKey("ecia", "periodic_key_id")) }
            matcher.test(key) shouldBe false
            PeriodicPhysicalKey.identify(key).isEmpty shouldBe true
        }
    }
})

private fun dailyKey(name: String) = CrateKey("daily", name, ItemSpec("itemsadder", "deceaseset:decease_key", 1, 0))

private fun dailyKeys(): NativeSeasonKeys {
    val catalog = mockk<CrateCatalog>()
    every { catalog.isLoaded } returns true
    every { catalog.getKeyById(any()) } returns null
    every { catalog.getKeyById("daily") } returns dailyKey("Daily")
    return NativeSeasonKeys(catalog)
}
