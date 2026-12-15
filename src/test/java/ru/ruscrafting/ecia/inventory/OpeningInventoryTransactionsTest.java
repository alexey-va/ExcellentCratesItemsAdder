package ru.ruscrafting.ecia.inventory;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;
import ru.arc.paper.playerstate.NativePaperItemStackBinaryCodec;
import ru.arc.paper.playerstate.PaperItemStackBinaryCodec;
import ru.arc.paper.testing.MockBukkitTestRuntime;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class OpeningInventoryTransactionsTest {
    @Test void semanticallyEqualInventoryAcceptsNonCanonicalBinaryEncoding() {
        try (var runtime = MockBukkitTestRuntime.Companion.open()) {
            var player = runtime.addPlayer("CrateQA");
            var codec = new NativeItemPayload(new NonCanonicalItemCodec());
            var transactions = new OpeningInventoryTransactions(codec, p -> { }, () -> true);
            player.getInventory().setItem(10, new ItemStack(Material.TRIPWIRE_HOOK, 56));
            var witness = transactions.debit(player, UUID.randomUUID(), item -> true, 1).orElseThrow();

            assertEquals(OpeningInventoryTransactions.Outcome.APPLIED, transactions.apply(player, witness));
            assertEquals(55, player.getInventory().getItem(10).getAmount());
        }
    }

    @Test void keyDebitUsesExactSeasonAndSurvivesRepeatedApply() {
        try (var runtime = MockBukkitTestRuntime.Companion.open()) {
            var player = runtime.addPlayer("CrateQA");
            var codec = new NativeItemPayload();
            var saves = new AtomicInteger();
            var transactions = new OpeningInventoryTransactions(codec, p -> saves.incrementAndGet(), () -> true);
            var season = NamespacedKey.fromString("ecia:season");
            var old = new ItemStack(Material.TRIPWIRE_HOOK, 2);
            old.editMeta(meta -> meta.getPersistentDataContainer().set(season, PersistentDataType.STRING, "launch"));
            var current = old.clone();
            current.editMeta(meta -> meta.getPersistentDataContainer().set(season, PersistentDataType.STRING, "autumn"));
            player.getInventory().setItem(0, old);
            player.getInventory().setItem(1, current);
            var witness = transactions.debit(player, UUID.randomUUID(), item ->
                    "autumn".equals(item.getItemMeta().getPersistentDataContainer().get(season, PersistentDataType.STRING)), 1).orElseThrow();
            assertEquals(2, player.getInventory().getItem(1).getAmount());
            assertEquals(OpeningInventoryTransactions.Outcome.APPLIED, transactions.apply(player, witness));
            assertEquals(2, player.getInventory().getItem(0).getAmount());
            assertEquals(1, player.getInventory().getItem(1).getAmount());
            assertEquals(OpeningInventoryTransactions.Outcome.APPLIED, transactions.apply(player, witness));
            assertEquals(1, saves.get());
            assertEquals(witness, codec.read(codec.write(witness), InventoryMutationWitness.class));
        }
    }

    @Test void fullInventoryDoesNotPartiallyDeliverOrDropItems() {
        try (var runtime = MockBukkitTestRuntime.Companion.open()) {
            var player = runtime.addPlayer("CrateQA");
            var transactions = new OpeningInventoryTransactions(new NativeItemPayload(), p -> fail("No save expected"), () -> true);
            for (int slot = 0; slot < 36; slot++) player.getInventory().setItem(slot, new ItemStack(Material.STONE, 64));
            player.getInventory().setItem(0, new ItemStack(Material.DIAMOND, 63));
            assertTrue(transactions.delivery(player, UUID.randomUUID(), new ItemStack[]{new ItemStack(Material.DIAMOND, 2)}).isEmpty());
            assertEquals(63, player.getInventory().getItem(0).getAmount());
        }
    }

    @Test void manualPreviewGrantIsAllOrNothingAndDoesNotTouchOpeningReceipt() {
        try (var runtime = MockBukkitTestRuntime.Companion.open()) {
            var player = runtime.addPlayer("CrateQA");
            var transactions = new OpeningInventoryTransactions(new NativeItemPayload(), p -> fail("No journal save expected"), () -> true);
            var receipt = NamespacedKey.fromString("ecia:last_reward_delivery");
            player.getPersistentDataContainer().set(receipt, PersistentDataType.STRING, "existing");
            for (int slot = 0; slot < 36; slot++) player.getInventory().setItem(slot, new ItemStack(Material.STONE, 64));
            player.getInventory().setItem(0, new ItemStack(Material.DIAMOND, 63));
            assertFalse(transactions.grantPreview(player, new ItemStack[]{new ItemStack(Material.DIAMOND), new ItemStack(Material.EMERALD)}));
            assertEquals(63, player.getInventory().getItem(0).getAmount());
            assertTrue(transactions.grantPreview(player, new ItemStack[]{new ItemStack(Material.DIAMOND)}));
            assertEquals(64, player.getInventory().getItem(0).getAmount());
            assertEquals("existing", player.getPersistentDataContainer().get(receipt, PersistentDataType.STRING));
        }
    }

    @Test void changedInventoryRejectsStalePlanAndSaveFailureStaysUncertain() {
        try (var runtime = MockBukkitTestRuntime.Companion.open()) {
            var player = runtime.addPlayer("CrateQA");
            var transactions = new OpeningInventoryTransactions(new NativeItemPayload(), p -> { throw new IllegalStateException("Disk failure"); }, () -> true);
            var first = transactions.delivery(player, UUID.randomUUID(), new ItemStack[]{new ItemStack(Material.DIAMOND)}).orElseThrow();
            player.getInventory().setItem(0, new ItemStack(Material.STONE));
            assertEquals(OpeningInventoryTransactions.Outcome.UNKNOWN, transactions.apply(player, first));
            player.getInventory().clear();
            assertEquals(OpeningInventoryTransactions.Outcome.UNKNOWN, transactions.apply(player, first));
            assertEquals(OpeningInventoryTransactions.Outcome.UNKNOWN, transactions.inspect(player, first));
            assertEquals(1, player.getInventory().getItem(0).getAmount());
            var hotReloaded = new OpeningInventoryTransactions(new NativeItemPayload(), p -> {}, () -> true);
            assertEquals(OpeningInventoryTransactions.Outcome.UNKNOWN, hotReloaded.inspect(player, first),
                    "A hot reload must not trust an in-memory receipt from a failed native save");
        }
    }

    @Test void freshDeliveryRequiresItsLiveRewardPlanAndUnchangedReceipt() {
        try (var runtime = MockBukkitTestRuntime.Companion.open()) {
            var player = runtime.addPlayer("CrateQA");
            var other = runtime.addPlayer("OtherQA");
            var codec = new NativeItemPayload();
            var transactions = new OpeningInventoryTransactions(codec, p -> fail("No save expected"), () -> true);
            var rewards = new ItemStack[]{new ItemStack(Material.DIAMOND)};
            var witness = transactions.delivery(player, UUID.randomUUID(), rewards).orElseThrow();
            var wrongKind = new InventoryMutationWitness(witness.openingId(), witness.playerId(),
                    InventoryMutationWitness.Kind.KEY_DEBIT, witness.before(), witness.after(), witness.previousReceipt());
            assertThrows(IllegalArgumentException.class, () -> transactions.applyFreshDelivery(player, wrongKind, rewards));
            assertThrows(IllegalArgumentException.class, () -> transactions.applyFreshDelivery(other, witness, rewards));
            var wrongId = new InventoryMutationWitness(UUID.randomUUID(), witness.playerId(), witness.kind(),
                    witness.before(), witness.after(), witness.previousReceipt());
            assertEquals(OpeningInventoryTransactions.Outcome.UNKNOWN, transactions.applyFreshDelivery(player, wrongId, rewards));
            var cold = new OpeningInventoryTransactions(codec, p -> fail("No cold replay allowed"), () -> true);
            assertEquals(OpeningInventoryTransactions.Outcome.UNKNOWN, cold.applyFreshDelivery(player, witness, rewards));
            transactions.playerDataLoaded(player);
            assertEquals(OpeningInventoryTransactions.Outcome.UNKNOWN, transactions.applyFreshDelivery(player, witness, rewards));
            assertEquals(OpeningInventoryTransactions.Outcome.NOT_APPLIED, transactions.inspect(player, witness));
            var fresh = transactions.delivery(player, UUID.randomUUID(), rewards).orElseThrow();
            player.getPersistentDataContainer().set(NamespacedKey.fromString("ecia:last_reward_delivery"),
                    PersistentDataType.STRING, "REWARD_DELIVERY:" + UUID.randomUUID());
            assertEquals(OpeningInventoryTransactions.Outcome.UNKNOWN, transactions.applyFreshDelivery(player, fresh, rewards));
            assertTrue(player.getInventory().isEmpty());
        }
    }

    @Test void failedSaveDoesNotBlockOtherOpeningsOrReplayAnOverwrittenReceipt() {
        try (var runtime = MockBukkitTestRuntime.Companion.open()) {
            var player = runtime.addPlayer("CrateQA");
            var saves = new AtomicInteger();
            var transactions = new OpeningInventoryTransactions(new NativeItemPayload(), p -> {
                if (saves.incrementAndGet() == 1) throw new IllegalStateException("Native save failed");
            }, () -> true);
            var oldRewards = new ItemStack[]{new ItemStack(Material.DIAMOND, 2)};
            var old = transactions.delivery(player, UUID.randomUUID(), oldRewards).orElseThrow();
            assertEquals(OpeningInventoryTransactions.Outcome.UNKNOWN,
                    transactions.applyFreshDelivery(player, old, oldRewards));

            player.getInventory().setItem(10, new ItemStack(Material.TRIPWIRE_HOOK, 2));
            var nextDebit = transactions.debit(player, UUID.randomUUID(),
                    item -> item.getType() == Material.TRIPWIRE_HOOK, 1).orElseThrow();
            assertEquals(OpeningInventoryTransactions.Outcome.APPLIED, transactions.apply(player, nextDebit));
            assertEquals(1, player.getInventory().getItem(10).getAmount());
            assertEquals(OpeningInventoryTransactions.Outcome.UNKNOWN, transactions.inspect(player, old),
                    "An unrelated successful save must not release the old operation's uncertainty");
            assertEquals(OpeningInventoryTransactions.Outcome.UNKNOWN,
                    transactions.applyFreshDelivery(player, old, oldRewards));
            assertEquals(2, saves.get());

            transactions.playerDataLoaded(player);
            assertEquals(OpeningInventoryTransactions.Outcome.APPLIED, transactions.inspect(player, old));
            var newRewards = new ItemStack[]{new ItemStack(Material.EMERALD, 3)};
            var nextReward = transactions.delivery(player, UUID.randomUUID(), newRewards).orElseThrow();
            assertEquals(OpeningInventoryTransactions.Outcome.APPLIED,
                    transactions.applyFreshDelivery(player, nextReward, newRewards));
            transactions.playerDataLoaded(player);
            assertEquals(OpeningInventoryTransactions.Outcome.UNKNOWN, transactions.inspect(player, old));
            assertEquals(OpeningInventoryTransactions.Outcome.UNKNOWN, transactions.apply(player, old));
            assertEquals(OpeningInventoryTransactions.Outcome.UNKNOWN,
                    transactions.applyFreshDelivery(player, old, oldRewards));
            assertEquals(2, player.getInventory().getItem(0).getAmount());
            assertEquals(Material.DIAMOND, player.getInventory().getItem(0).getType());
            assertEquals(3, player.getInventory().getItem(1).getAmount());
            assertEquals(Material.EMERALD, player.getInventory().getItem(1).getType());
            assertEquals(3, saves.get());
        }
    }

    private static final class NonCanonicalItemCodec implements PaperItemStackBinaryCodec {
        private final AtomicInteger sequence = new AtomicInteger();
        @Override public byte[] encodeItems(List<? extends ItemStack> items) {
            return NativePaperItemStackBinaryCodec.INSTANCE.encodeItems(items);
        }
        @Override public List<ItemStack> decodeItems(byte[] payload) {
            return NativePaperItemStackBinaryCodec.INSTANCE.decodeItems(payload);
        }
        @Override public byte[] encodeItem(ItemStack item) {
            byte[] encoded = NativePaperItemStackBinaryCodec.INSTANCE.encodeItem(item);
            return ByteBuffer.allocate(encoded.length + Integer.BYTES)
                    .putInt(sequence.incrementAndGet()).put(encoded).array();
        }
        @Override public ItemStack decodeItem(byte[] payload) {
            return NativePaperItemStackBinaryCodec.INSTANCE.decodeItem(Arrays.copyOfRange(payload, Integer.BYTES, payload.length));
        }
    }
}
