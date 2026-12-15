package ru.ruscrafting.ecia

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.bukkit.Bukkit
import org.bukkit.plugin.ServicePriority
import ru.arc.paper.api.ArcNativeCleanupService
import ru.arc.paper.testing.MockBukkitTestRuntime
import ru.arc.paper.testing.loadPlugin
import ru.ruscrafting.ecia.catalog.CrateCatalog
import java.io.IOException

class ArcExcellentCratesPluginLifecycleTest : FreeSpec({
    "catalog load failure is observed before enable finishes and never falls back to local grants" {
        MockBukkitTestRuntime.open().use { paper ->
            val host = paper.createSimplePlugin("ARC")
            paper.createSimplePlugin("ArcCore")
            paper.createSimplePlugin("packetevents")
            paper.server.servicesManager.register(ArcNativeCleanupService::class.java, mockk<ArcNativeCleanupService>(), host, ServicePriority.Normal)
            var preparations = 0
            mockkStatic(CrateCatalog::class)
            every { CrateCatalog.load(any()) } answers {
                Bukkit.isPrimaryThread() shouldBe false
                preparations++
                throw IOException("isolated catalog failure")
            }
            try {
                val plugin = paper.loadPlugin<ArcExcellentCratesPlugin>()
                preparations shouldBe 1
                plugin.isEnabled shouldBe false
                plugin.onDisable()
                plugin.catalog().isLoaded shouldBe false
                preparations shouldBe 1
            } finally { unmockkStatic(CrateCatalog::class) }
        }
    }
})
