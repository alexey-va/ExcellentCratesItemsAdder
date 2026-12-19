package ru.ruscrafting.ecia.runtime

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.bukkit.plugin.PluginDescriptionFile

class EciaPaperContractTest : FunSpec({
    val descriptor = checkNotNull(EciaPaperContractTest::class.java.getResourceAsStream("/plugin.yml"))
        .use(::PluginDescriptionFile)

    test("declares the player key shop and administrator command with separate permissions") {
        descriptor.commands.keys shouldBe setOf("cratekeys", "arc-crate")
        descriptor.commands.getValue("cratekeys")["permission"] shouldBe "ecia.use"
        descriptor.commands.getValue("arc-crate")["permission"] shouldBe "ecia.admin"
        descriptor.commands.values.any { "aliases" in it } shouldBe false
    }

    test("requires ARC as the shared visual packet budget provider") {
        ("ARC" in descriptor.depend) shouldBe true
        ("ARC" in descriptor.softDepend) shouldBe false
    }
})
