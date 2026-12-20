plugins {
    java
    kotlin("jvm") version "2.3.0"
    id("com.gradleup.shadow") version "9.3.0"
    id("io.github.drownek.plugwright") version "2.0.4"
}

group = "ru.ruscrafting"
version = "0.15.4"

repositories {
    mavenCentral()
    maven("https://repo.rus-crafting.ru/grocermc/") {
        content {
            includeGroup("ru.ruscrafting.arc")
            includeGroup("ru.ruscrafting.thirdparty")
        }
    }
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://repo.codemc.io/repository/maven-public/")
    maven("https://jitpack.io") {
        content {
            includeGroup("com.github.MilkBowl")
            includeGroup("com.github.LoneDev6")
        }
    }
    maven("https://repo.william278.net/releases/") {
        content { includeGroup("net.william278.husksync") }
    }

}

val integrationTest by sourceSets.creating {
    compileClasspath += sourceSets.main.get().output + configurations.testRuntimeClasspath.get()
    runtimeClasspath += output + compileClasspath
}
configurations[integrationTest.implementationConfigurationName].extendsFrom(configurations.testImplementation.get())
configurations[integrationTest.runtimeOnlyConfigurationName].extendsFrom(configurations.testRuntimeOnly.get())

dependencies {
    val adventureNbtVersion = "4.26.1"
    implementation(kotlin("stdlib"))
    implementation(project(":api"))
    implementation("ru.ruscrafting.arc:arc-core:2.7.100")
    implementation("ru.ruscrafting.arc:arc-core-logging:2.7.100")
    implementation("ru.ruscrafting.arc:arc-core-redis:2.7.100")
    implementation("ru.ruscrafting.arc:arc-core-paper:2.7.100")
    implementation("ru.ruscrafting.arc:arc-core-menu:2.7.100")
    implementation("ru.ruscrafting.arc:arc-core-paper-menu:2.7.100")
    implementation("com.fasterxml.jackson.core:jackson-databind:2.18.10")
    implementation("com.google.code.gson:gson:2.11.0")

    compileOnly("io.papermc.paper:paper-api:1.21.11-R0.1-SNAPSHOT")
    compileOnly("ru.ruscrafting.arc:arc-core-paper-api:2.7.100")
    compileOnly("com.github.retrooper:packetevents-spigot:2.12.1")
    compileOnly("com.github.LoneDev6:api-itemsadder:3.6.1") { isTransitive = false }
    implementation("net.kyori:adventure-nbt:$adventureNbtVersion")
    compileOnly("net.william278.husksync:husksync-bukkit:3.8.7+1.21.8")
    // Verified mirror API; production RedisEconomy 4.5.13 keeps these signatures.
    compileOnly("ru.ruscrafting.thirdparty:rediseconomy:4.5.12")
    compileOnly("com.github.MilkBowl:VaultAPI:1.7") { isTransitive = false }

    testImplementation(platform("org.junit:junit-bom:5.13.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation("io.papermc.paper:paper-api:1.21.11-R0.1-SNAPSHOT")
    testImplementation("net.kyori:adventure-nbt") {
        version { strictly(adventureNbtVersion) }
        because("Match the NBT library packaged in the plugin when Paper's Adventure BOM is present")
    }
    testImplementation("io.kotest:kotest-runner-junit5:6.0.7")
    testImplementation("io.kotest:kotest-assertions-core:6.0.7")
    testImplementation("io.mockk:mockk:1.14.7")
    testImplementation("com.github.retrooper:packetevents-spigot:2.12.1")
    testImplementation("ru.ruscrafting.arc:arc-core-paper-testing:2.7.100")
    testImplementation("ru.ruscrafting.arc:arc-core-paper-api:2.7.100")
    testImplementation("ru.ruscrafting.thirdparty:rediseconomy:4.5.12")
    testImplementation("com.github.MilkBowl:VaultAPI:1.7") { isTransitive = false }
    "integrationTestImplementation"("ru.ruscrafting.arc:arc-core-integration-testing:2.7.100")
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
    }
}
kotlin { jvmToolchain(25) }

tasks.register<Test>("integrationTest") {
    description = "Checks the read-only crate API over a disposable Redis transport"
    group = "verification"
    testClassesDirs = integrationTest.output.classesDirs
    classpath = integrationTest.runtimeClasspath
    useJUnitPlatform()
    shouldRunAfter(tasks.test)
}
tasks.check { dependsOn("integrationTest") }

tasks {
    withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
        options.release.set(25)
    }
    withType<Test>().configureEach {
        jvmArgs("-Djdk.attach.allowAttachSelf=true", "-XX:+EnableDynamicAgentLoading")
    }
    test {
        useJUnitPlatform()
    }
    processResources {
        inputs.property("pluginVersion", project.version)
        filesMatching("plugin.yml") {
            expand("version" to project.version)
        }
    }
    jar {
        archiveClassifier.set("plain")
        archiveBaseName.set("ArcExcellentCrates")
    }
    shadowJar {
        archiveBaseName.set("ArcExcellentCrates")
        archiveClassifier.set("")
        mergeServiceFiles()
        exclude("META-INF/DEPENDENCIES", "META-INF/LICENSE", "META-INF/NOTICE")
        exclude("ru/arc/paper/api/**")
        exclude("ru/arc/paper/sql/PaperSqlServiceProvider*.class")
        exclude("ru/arc/paper/sql/SharedPaperSqlService*.class")
        exclude("ru/arc/paper/redis/PaperRedisServiceProvider*.class")
        exclude("ru/arc/paper/redis/SharedPaperRedisService*.class")
        exclude("ru/arc/paper/metrics/PaperArcMetricsProvider*.class")
        exclude("ru/arc/paper/packet/PaperVisualPacketRuntime*.class")
        exclude("ru/arc/paper/display/PaperDisplayPassengerServiceProvider*.class")
        exclude("ru/arc/paper/runtime/PaperNativeCleanupServiceProvider*.class")
        exclude("ru/arc/paper/scene/PaperSceneObservationServiceProvider*.class")
        exclude("ru/arc/paper/scene/PaperSceneEntityInfoServiceProvider*.class")
        relocate("com.github.stefvanschie.inventoryframework", "ru.ruscrafting.ecia.libs.inventoryframework")
        relocate("com.fasterxml.jackson", "ru.ruscrafting.ecia.libs.jackson")
    }
    build { dependsOn(shadowJar) }
}

val e2eArcJar = providers.gradleProperty("e2eArcJar").map { file(it) }
    .orElse(rootProject.file("build/paper-e2e/ARC.jar"))

plugwright {
    minecraftVersion.set("26.3")
    runDir.set(layout.buildDirectory.dir("plugwright"))
    testsDir.set(layout.buildDirectory.dir("paper-client/e2e"))
    downloadNode.set(true)
    nodeVersion.set("22.14.0")
    acceptEula.set(true)
    jvmArgs.set(listOf("-Xms512M", "-Xmx2G", "-XX:ActiveProcessorCount=2"))
    writeFiles {
        for (plugin in listOf("ArcCore", "PacketEvents")) {
            file("plugins/$plugin.jar", rootProject.file("build/paper-e2e/$plugin.jar"))
        }
        file("plugins/ARC.jar", e2eArcJar.get())
        val fixtures = projectDir.resolve("src/test/e2e/fixtures")
        file("server.properties", fixtures.resolve("server.properties"))
        file("plugins/ARC/modules/runtime.yml", fixtures.resolve("arc-runtime.yml"))
        for (name in listOf("features.yml", "crates/e2e.yml", "keys/e2e_cost.yml", "keys/e2e_reward.yml")) {
            file("plugins/ArcExcellentCrates/$name", fixtures.resolve(name))
        }
    }
}

tasks.named<me.drownek.plugwright.PlugwrightTestTask>("plugwrightTest") {
    dependsOn(tasks.shadowJar)
    serverJarPath.set(rootProject.file("build/paper-e2e/paper.jar").absolutePath)
}
