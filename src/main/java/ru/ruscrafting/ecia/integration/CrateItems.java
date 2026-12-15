package ru.ruscrafting.ecia.integration;

import dev.lone.itemsadder.api.CustomStack;
import net.kyori.adventure.nbt.BinaryTagIO;
import net.kyori.adventure.nbt.TagStringIO;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.inventory.ItemStack;
import ru.arc.util.TextUtils;
import ru.ruscrafting.ecia.catalog.CrateCatalog;
import ru.ruscrafting.ecia.catalog.ItemSpec;
import ru.ruscrafting.ecia.catalog.Reward;

import java.io.ByteArrayOutputStream;
import java.io.IOException;

/** Resolves catalog models on Paper's thread. A preview never grants a spendable key. */
public final class CrateItems {
    private CrateItems() { }

    public static ItemStack preview(Reward reward, CrateCatalog catalog) {
        ItemStack item = resolve(reward.getPreview(), catalog);
        item.editMeta(meta -> {
            meta.getPersistentDataContainer().remove(NativeSeasonKeys.KEY_ID);
            meta.displayName(text(reward.getName()));
            meta.lore(reward.getDescription().stream().map(CrateItems::text).toList());
        });
        return item;
    }

    static Component text(String value) {
        return TextUtils.mm(value, true);
    }

    public static ItemStack resolve(ItemSpec spec, CrateCatalog catalog) {
        if (spec.provider().equals("excellentcrates_key")) {
            var key = catalog.getKeyById(spec.value());
            if (key == null || key.getItem().provider().equals("excellentcrates_key")) {
                throw new IllegalStateException("Missing physical key model: " + spec.value());
            }
            ItemStack item = resolve(key.getItem(), catalog);
            item.setAmount(spec.amount());
            return item;
        }
        try {
            ItemStack item = switch (spec.provider()) {
                case "vanilla" -> ItemStack.deserializeBytes(vanillaBytes(spec));
                case "itemsadder" -> {
                    if (!Bukkit.getPluginManager().isPluginEnabled("ItemsAdder")) {
                        throw new IllegalStateException("ItemsAdder is unavailable");
                    }
                    Class.forName("dev.lone.itemsadder.api.CustomStack", false, CrateItems.class.getClassLoader());
                    yield ItemsAdder.model(spec);
                }
                default -> throw new IllegalStateException("Unknown item provider " + spec.provider());
            };
            if (item == null || item.isEmpty()) throw new IllegalStateException("Empty item");
            return item;
        } catch (IOException | ClassNotFoundException | RuntimeException | LinkageError failure) {
            String id = spec.provider().equals("itemsadder") ? " " + spec.value() : "";
            throw new IllegalStateException("Cannot resolve " + spec.provider() + id + ": " + failure.getMessage(), failure);
        }
    }

    /** Paper migrates the original item components using the source version in its native NBT envelope. */
    static byte[] vanillaBytes(ItemSpec spec) throws IOException {
        var tag = TagStringIO.get().asCompound(spec.value()).putInt("DataVersion", spec.dataVersion());
        var bytes = new ByteArrayOutputStream();
        BinaryTagIO.writer().write(tag, bytes, BinaryTagIO.Compression.GZIP);
        return bytes.toByteArray();
    }

    /** Isolated so that loading the plugin on other backends does not resolve optional API types. */
    private static final class ItemsAdder {
        static ItemStack model(ItemSpec spec) {
            CustomStack stack = CustomStack.getInstance(spec.value());
            if (stack == null) throw new IllegalStateException("Model is not registered");
            ItemStack item = stack.getItemStack().clone();
            item.setAmount(spec.amount());
            return item;
        }
    }
}
