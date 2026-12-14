package ru.ruscrafting.ecia.journal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.ruscrafting.ecia.integration.PeriodicVirtualOpening;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static ru.ruscrafting.ecia.integration.PeriodicVirtualOpening.Period.DAILY;
import static ru.ruscrafting.ecia.journal.PeriodicKeyGrant.State.*;

class PeriodicKeyLedgerTest {
    @Test
    void archiveKeepsFullReceiptsOnDiskAndExpiresOnlyTheRequestedPlayer(@TempDir Path root) throws Exception {
        var ledger = new PeriodicKeyLedger(root);
        var first = ledger.save(grant(UUID.randomUUID(), REVIEW));
        var second = ledger.save(grant(UUID.randomUUID(), RETRY));
        var delivered = ledger.save(grant(UUID.randomUUID(), DELIVERED));
        var recovered = new PeriodicKeyLedger(root);
        recovered.expireUnresolved(first.playerId(), first.expires() - 1);
        assertEquals(first, recovered.get(first.id()).orElseThrow());
        recovered.expireUnresolved(first.playerId(), first.expires());
        assertEquals(first.withState(EXPIRED), recovered.get(first.id()).orElseThrow());
        assertEquals(second, recovered.get(second.id()).orElseThrow());
        assertEquals(Set.of(delivered.id()), recovered.deliveredIds());
        assertThrows(IllegalStateException.class, () -> recovered.save(first));
        assertThrows(IllegalStateException.class, () -> recovered.save(delivered.withState(RETRY)));
        var restarted = new PeriodicKeyLedger(root);
        assertEquals(delivered, restarted.get(delivered.id()).orElseThrow());
        assertEquals(first.withState(EXPIRED), restarted.get(first.id()).orElseThrow());
        Files.delete(root.resolve("periodic-keys").resolve(delivered.id() + ".json"));
        assertThrows(IllegalStateException.class, () -> restarted.get(delivered.id()));
        assertThrows(IllegalStateException.class, () -> restarted.save(delivered.withState(RETRY)));
    }

    private PeriodicKeyGrant grant(UUID player, PeriodicKeyGrant.State state) {
        var window = PeriodicVirtualOpening.window(DAILY, Instant.ofEpochMilli(1000), ZoneOffset.UTC);
        var id = PeriodicVirtualOpening.openingId(player, "case_daily", DAILY, window);
        return new PeriodicKeyGrant(id, player, "case_daily", DAILY, window.start().toEpochMilli(),
                window.nextReset().toEpochMilli(), state, "inventory-" + player);
    }
}
