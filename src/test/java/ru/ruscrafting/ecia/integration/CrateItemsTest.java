package ru.ruscrafting.ecia.integration;

import net.kyori.adventure.nbt.BinaryTagIO;
import org.junit.jupiter.api.Test;
import ru.arc.paper.testing.MockBukkitTestRuntime;
import ru.ruscrafting.ecia.catalog.CrateCatalog;
import ru.ruscrafting.ecia.catalog.ItemSpec;

import java.io.ByteArrayInputStream;
import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;

class CrateItemsTest {
    @Test
    void vanillaPreviewPreservesCountVersionAndComponentsForPaperDataFixer() throws IOException {
        var spec = new ItemSpec("vanilla", """
                {count:32,id:"minecraft:paper",components:{"minecraft:custom_model_data":{floats:[91027.0f]},"minecraft:tooltip_style":"lzblocks:tooltip/uncommon"}}
                """, 1, 4440);
        // MockBukkit's native item codec uses Java serialization. Inspect Paper's real compressed NBT envelope.
        var tag = BinaryTagIO.reader().read(new ByteArrayInputStream(CrateItems.vanillaBytes(spec)),
                BinaryTagIO.Compression.GZIP);
        assertEquals(4440, tag.getInt("DataVersion"));
        assertEquals(32, tag.getInt("count"));
        assertEquals("minecraft:paper", tag.getString("id"));
        var components = tag.getCompound("components");
        assertEquals("lzblocks:tooltip/uncommon", components.getString("minecraft:tooltip_style"));
        assertEquals(91027.0f, components.getCompound("minecraft:custom_model_data").getList("floats").getFloat(0));
        assertThrows(IOException.class, () -> CrateItems.vanillaBytes(new ItemSpec("vanilla", "{", 1, 4440)));
    }

    @Test
    void missingItemsAdderAndUnknownKeysCannotBecomeFallbackItems() {
        try (var runtime = MockBukkitTestRuntime.Companion.open()) {
            var empty = CrateCatalog.empty();
            var unavailable = assertThrows(IllegalStateException.class, () ->
                    CrateItems.resolve(new ItemSpec("itemsadder", "deceaseset:decease_key", 1, 0), empty));
            assertTrue(unavailable.getMessage().contains("deceaseset:decease_key"));
            assertThrows(IllegalStateException.class, () ->
                    CrateItems.resolve(new ItemSpec("excellentcrates_key", "case_daily", 1, 0), empty));
        }
    }
}
