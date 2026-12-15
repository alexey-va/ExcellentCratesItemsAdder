package ru.ruscrafting.ecia.catalog;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.ruscrafting.ecia.CratePosition;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class CrateCatalogTest {
    @TempDir Path folder;
    private static final CratePosition START = new CratePosition("other", -3, 70, 27);
    private static final CratePosition NEXT = new CratePosition("spawn", 10, 64, 8);

    @Test
    void aReplicaNeedsNoLocalDataAndAnIncompleteInstallationIsRejected() throws IOException {
        var empty = CrateCatalog.load(folder);
        assertFalse(empty.isLoaded());
        assertNull(empty.getCrateById("unknown"));
        assertNull(empty.getKeyById("unknown"));
        assertNull(empty.getCrateAt(START));
        assertFalse(Files.exists(folder.resolve("crates")));
        Files.createDirectory(folder.resolve("keys"));
        assertThrows(IOException.class, () -> CrateCatalog.load(folder));
    }

    @Test
    void preservesCostWeightsExactItemDataAndTypedReferences() throws IOException {
        CrateCatalog catalog = CatalogFixture.load(folder, "-3,70,27,other");
        assertTrue(catalog.isLoaded());
        assertEquals(1, catalog.positionCount());
        Crate crate = catalog.getCrateById("case_daily");
        assertSame(crate, catalog.getCrateAt(START));
        assertTrue(crate.isHologramEnabled());
        assertEquals("<green>Ежедневный тайник", crate.getName());
        assertEquals("case_daily", crate.getCost().keyId());
        assertEquals(1, crate.getCost().amount());
        assertEquals(new ItemSpec("itemsadder", "deceaseset:decease_key", 1, 0), catalog.getKeyById("case_daily").getItem());
        assertEquals(List.of(9500.0, 500.0), crate.getRewards().stream().map(Reward::getWeight).toList());
        Reward first = crate.getReward("stone");
        assertSame(first, crate.getRewards().getFirst());
        assertEquals(List.of("", "<red>16 шт."), first.getDescription());
        assertEquals(new ItemSpec("vanilla", "{count:16,id:\"minecraft:stone\"}", 1, 4440), first.getPreview());
        assertEquals(new Reward.CatalogEntry("case_daily", "stone"), first.getDelivery());
        Reward key = crate.getReward("another_key");
        assertEquals(new Reward.KeyGrant("case_daily", 1), key.getDelivery());
        assertEquals(new ItemSpec("excellentcrates_key", "case_daily", 1, 0), key.getPreview());
        assertThrows(UnsupportedOperationException.class, () -> crate.getRewards().clear());
        assertThrows(UnsupportedOperationException.class, () -> crate.getBlockPositions().clear());
        assertThrows(UnsupportedOperationException.class, () -> catalog.getKeys().clear());
    }

    @ParameterizedTest
    @ValueSource(strings = {"%player%", "%player_name%"})
    void typedReferencesAcceptBothExistingPlaceholders(String player) {
        assertEquals(new Reward.CatalogEntry("case_mounts", "blaze"),
                Reward.parseDelivery("arc-reward-issue " + player + " case_mounts blaze"));
        assertEquals(new Reward.KeyGrant("case_daily", 2),
                Reward.parseDelivery("excellentcrates key give " + player + " case_daily 2"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"arc-reward-issue player case_daily stone", "op %player%", "eco give %player% 50",
            "arc-reward-issue %player% case_daily stone extra", "excellentcrates key give %player% case_daily -1",
            "excellentcrates key give %player% case_daily 65", "excellentcrates key give other case_daily 1"})
    void rejectsUntypedCommandsAndInvalidKeyGrants(String raw) {
        assertThrows(IllegalArgumentException.class, () -> Reward.parseDelivery(raw));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Weight: 9500.0|Weight: 0", "Weight: 9500.0|Weight: .nan",
            "Weight: 9500.0|Weight: 9500.0\n      Weight: 1.0",
            "Key: case_daily|Key: removed", "Amount: 1}|Amount: 1.5}",
            "Permission_Required: false|Permission_Required: true", "Limits: {Enabled: false}|Limits: {Enabled: true}",
            "Required_Permissions: []|Required_Permissions: [vip]", "Post-Open: {Commands: []}|Post-Open: {Commands: [give]}",
            "excellentcrates_key|invalid", "case_daily 1'|absent 1'", "case_daily 1'|case_daily 2'",
            "arc-reward-issue %player% case_daily stone|op %player%", "-3,70,27,other|bad-position"
    })
    void oneInvalidEntryRejectsTheWholeCatalogInsteadOfRedistributingChances(String change) throws IOException {
        CatalogFixture.load(folder, "-3,70,27,other");
        String[] parts = change.split("\\|", 2);
        Path file = crateFile();
        String original = Files.readString(file);
        String changed = original.replace(parts[0], parts[1]);
        assertNotEquals(original, changed);
        Files.writeString(file, changed);
        IOException failure = assertThrows(IOException.class, () -> CrateCatalog.load(folder));
        assertTrue(failure.getMessage().contains("case_daily.yml"), failure::getMessage);
    }

    @Test
    void rejectsRecursiveKeysDuplicatePositionsAndDuplicateFileIds() throws IOException {
        CatalogFixture.load(folder, "-3,70,27,other");
        var key = folder.resolve("keys/case_daily.yml");
        String original = Files.readString(key);
        Files.writeString(key, original.replace("itemsadder", "excellentcrates_key")
                .replace("deceaseset:decease_key", "case_daily"));
        assertThrows(IOException.class, () -> CrateCatalog.load(folder));
        Files.writeString(key, original);
        Files.copy(crateFile(), folder.resolve("crates/second.yml"));
        assertThrows(IOException.class, () -> CrateCatalog.load(folder));
        Files.move(folder.resolve("crates/second.yml"), folder.resolve("crates/case_daily.yaml"));
        assertThrows(IOException.class, () -> CrateCatalog.load(folder));
    }

    @Test
    void validatesEditOwnershipAndPersistsOnlyPositionsAcrossRepeatedEdits() throws IOException {
        var catalog = CatalogFixture.load(folder, "-3,70,27,other");
        var crate = catalog.getCrateAt(START);
        var previous = CrateCatalog.load(folder).getCrateAt(START);
        assertFalse(catalog.tryBeginEdit(previous, NEXT));
        assertThrows(IOException.class, () -> catalog.addPosition(previous, NEXT));
        assertThrows(IOException.class, () -> catalog.addPosition(crate, START));
        assertThrows(IOException.class, () -> catalog.removePosition(crate, NEXT));
        assertTrue(catalog.tryBeginEdit(crate, NEXT));
        assertFalse(catalog.tryBeginEdit(crate, NEXT));
        assertTrue(catalog.isEditing(NEXT));
        assertTrue(catalog.hasPendingEdits());
        catalog.addPosition(crate, NEXT);
        catalog.endEdit(NEXT);
        assertFalse(catalog.hasPendingEdits());
        assertSame(crate, catalog.getCrateAt(NEXT));
        assertEquals(Set.of(START, NEXT), CrateCatalog.load(folder).getCrateAt(NEXT).getBlockPositions());
        catalog.removePosition(crate, START);
        catalog.removePosition(crate, NEXT);
        var reloaded = CrateCatalog.load(folder);
        assertEquals(0, reloaded.positionCount());
        assertEquals(crate.getRewards(), reloaded.getCrateById("case_daily").getRewards());
        assertTrue(Files.readString(crateFile()).contains("# Operator comment"));
        assertTrue(Files.readString(crateFile()).contains("operator override"));
    }

    @Test
    void refusesToOverwriteAnyNewerCatalogGeneration() throws IOException {
        var first = CatalogFixture.load(folder, "-3,70,27,other");
        var stale = CrateCatalog.load(folder);
        first.addPosition(first.getCrateAt(START), NEXT);
        String saved = Files.readString(crateFile());
        assertThrows(IOException.class, () -> stale.removePosition(stale.getCrateAt(START), START));
        assertEquals(saved, Files.readString(crateFile()));
        assertEquals(Set.of(START), stale.getCrateAt(START).getBlockPositions());
        Files.writeString(folder.resolve("keys/case_daily.yml"), "# pending operator edit");
        assertThrows(IOException.class, () -> first.removePosition(first.getCrateAt(NEXT), NEXT));
        assertSame(first.getCrateAt(START), first.getCrateAt(NEXT));
        assertEquals(saved, Files.readString(crateFile()));
    }

    private Path crateFile() { return folder.resolve("crates/case_daily.yml"); }
}
