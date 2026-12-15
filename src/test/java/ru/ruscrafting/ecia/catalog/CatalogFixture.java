package ru.ruscrafting.ecia.catalog;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.stream.Collectors;

public final class CatalogFixture {
    private CatalogFixture() { }

    public static CrateCatalog load(Path folder, String... positions) throws IOException {
        var key = Files.createDirectories(folder.resolve("keys")).resolve("case_daily.yml");
        Files.writeString(key, """
                Name: <yellow>Ключ
                Virtual: false
                ItemData:
                  Provider: itemsadder
                  Data: {ID: 'deceaseset:decease_key', Amount: 1}
                ItemStackable: true
                """);
        var crate = Files.createDirectories(folder.resolve("crates")).resolve("case_daily.yml");
        String anchors = Arrays.stream(positions).map(p -> "'" + p + "'").collect(Collectors.joining(", "));
        Files.writeString(crate, """
                # Operator comment
                Name: <green>Ежедневный тайник
                Permission_Required: false
                OpeningCooldown: {Enabled: false}
                OpeningLimits: {Amount: -1}
                CostOptions:
                  key_case_daily:
                    Enabled: true
                    Entries:
                      '0': {Type: key, Key: case_daily, Amount: 1}
                Block:
                  Positions: [ANCHORS]
                  Hologram: {Enabled: true}
                Post-Open: {Commands: []}
                Rewards:
                  List:
                    stone:
                      Type: COMMAND
                      Weight: 9500.0
                      Rarity: common
                      Broadcast: false
                      Limits: {Enabled: false}
                      Ignored_For_Permissions: []
                      Required_Permissions: []
                      Name: <blue>Камень
                      Description: ['', '<red>16 шт.']
                      PreviewData:
                        Provider: vanilla
                        Data: {Value: '{count:16,id:"minecraft:stone"}', DataVersion: 4440}
                      Commands: ['arc-reward-issue %player% case_daily stone']
                    another_key:
                      Type: COMMAND
                      Weight: 500.0
                      Rarity: common
                      Broadcast: false
                      Limits: {Enabled: false}
                      Ignored_For_Permissions: []
                      Required_Permissions: []
                      Name: Ключ
                      Description: []
                      PreviewData:
                        Provider: excellentcrates_key
                        Data: {ID: case_daily, Amount: 1}
                      Commands: ['excellentcrates key give %player_name% case_daily 1']
                Custom: {preserve: 'operator override'}
                """.replace("ANCHORS", anchors));
        return CrateCatalog.load(folder);
    }
}
