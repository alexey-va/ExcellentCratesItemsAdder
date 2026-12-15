package ru.ruscrafting.ecia.catalog;

import org.bukkit.block.Block;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import ru.arc.config.ConfigFileSnapshot;
import ru.ruscrafting.ecia.CratePosition;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** One validated generation. Only explicitly committed anchor edits can mutate its positions. */
public final class CrateCatalog {
    private static final int MAX_BYTES = 1 << 20;
    private final Map<String, Crate> crates = new LinkedHashMap<>();
    private final Map<String, CrateKey> keys = new LinkedHashMap<>();
    private final Map<String, Path> crateFiles = new HashMap<>();
    private final Map<Path, byte[]> sources = new LinkedHashMap<>();
    private final Set<CratePosition> editing = new HashSet<>();
    private volatile Map<CratePosition, Crate> byPosition = Map.of();

    private CrateCatalog() { }

    public static CrateCatalog empty() { return new CrateCatalog(); }

    /** Blocking. A replica has neither directory. A broken or partial installation must not publish. */
    public static CrateCatalog load(Path dataFolder) throws IOException {
        var catalog = empty();
        if (Files.notExists(dataFolder.resolve("keys")) && Files.notExists(dataFolder.resolve("crates"))) return catalog;
        var files = files(dataFolder);
        var snapshot = capture(files);
        var yaml = new CatalogYaml();
        var positions = new HashMap<CratePosition, Crate>();
        for (Path path : files.keySet()) {
            String name = path.getFileName().toString();
            String id = name.substring(0, name.lastIndexOf('.'));
            if (!CatalogYaml.validId(id) || id.length() > 64) throw new IOException("Invalid catalog id: " + name);
            byte[] data = bytes(snapshot, path);
            catalog.sources.put(path, data);
            try {
                if (path.getParent().equals(dataFolder.resolve("keys"))) {
                    if (catalog.keys.put(id, yaml.key(id, data)) != null) throw new IOException("Duplicate key " + id);
                } else {
                    Crate crate = yaml.crate(id, data, catalog.keys.keySet());
                    if (catalog.crates.put(id, crate) != null) throw new IOException("Duplicate crate " + id);
                    catalog.crateFiles.put(id, path);
                    for (var position : crate.getBlockPositions()) {
                        if (positions.put(position, crate) != null) throw new IOException("Duplicate crate position " + position);
                    }
                }
            } catch (RuntimeException failure) {
                throw new IOException("Invalid catalog file " + path + ": " + failure.getMessage(), failure);
            }
        }
        if (catalog.crates.isEmpty() || catalog.keys.isEmpty()) throw new IOException("Empty crates or keys directory");
        if (snapshot.getRevision().firstChanged() != null || !files.equals(files(dataFolder))) {
            throw new IOException("Catalog changed during load");
        }
        catalog.byPosition = Map.copyOf(positions);
        return catalog;
    }

    private static Map<Path, Integer> files(Path folder) throws IOException {
        var result = new LinkedHashMap<Path, Integer>();
        // Parse all physical keys before resolving costs and other-case key rewards.
        for (String name : List.of("keys", "crates")) {
            Path dir = folder.resolve(name);
            if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Missing catalog directory " + dir);
            try (var files = Files.list(dir)) {
                for (Path file : files.sorted().toList()) {
                    String filename = file.getFileName().toString();
                    if (!filename.endsWith(".yml") && !filename.endsWith(".yaml")) continue;
                    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid file " + file);
                    result.put(file, MAX_BYTES);
                }
            }
        }
        return result;
    }

    private static ConfigFileSnapshot capture(Map<Path, Integer> limits) throws IOException {
        try {
            return ConfigFileSnapshot.Companion.capture(limits);
        } catch (IllegalArgumentException failure) {
            throw new IOException("Cannot read crate catalog: " + failure.getMessage(), failure);
        }
    }

    private static byte[] bytes(ConfigFileSnapshot snapshot, Path file) throws IOException {
        try (var input = snapshot.open(file)) {
            if (input == null) throw new IOException("Missing catalog file " + file);
            return input.readAllBytes();
        }
    }

    public boolean isLoaded() { return !crates.isEmpty(); }
    public Collection<Crate> getCrates() { return Collections.unmodifiableCollection(crates.values()); }
    public Collection<CrateKey> getKeys() { return Collections.unmodifiableCollection(keys.values()); }
    public Crate getCrateById(String id) { return crates.get(id); }
    public CrateKey getKeyById(String id) { return keys.get(id); }
    public Crate getCrateAt(CratePosition position) { return byPosition.get(position); }
    public int positionCount() { return byPosition.size(); }
    public Crate getCrateByBlock(Block block) {
        return getCrateAt(new CratePosition(block.getWorld().getName(), block.getX(), block.getY(), block.getZ()));
    }

    /** Main-thread reservations never contend for the I/O worker's lock. */
    public boolean tryBeginEdit(Crate expected, CratePosition position) {
        Crate owner = getCrateAt(position);
        return crates.get(expected.getId()) == expected && (owner == null || owner == expected) && editing.add(position);
    }
    public void endEdit(CratePosition position) { editing.remove(position); }
    public boolean isEditing(CratePosition position) { return editing.contains(position); }
    public boolean hasPendingEdits() { return !editing.isEmpty(); }

    public void addPosition(Crate expected, CratePosition position) throws IOException {
        edit(expected, position, true);
    }

    public void removePosition(Crate expected, CratePosition position) throws IOException {
        edit(expected, position, false);
    }

    /** Worker only. Serialize concurrent edits without invalidating active reward or crate references. */
    private synchronized void edit(Crate expected, CratePosition position, boolean adding) throws IOException {
        if (crates.get(expected.getId()) != expected || getCrateAt(position) != (adding ? null : expected)) {
            throw new IOException("Stale crate or position " + position);
        }
        var updated = new LinkedHashSet<>(expected.getBlockPositions());
        var index = new HashMap<>(byPosition);
        if (adding) {
            updated.add(position);
            index.put(position, expected);
        } else {
            updated.remove(position);
            index.remove(position);
        }
        Path file = crateFiles.get(expected.getId());
        var lines = updated.stream().map(p -> p.x() + "," + p.y() + "," + p.z() + "," + p.world()).toList();
        byte[] content = withPositions(sources.get(file), lines);
        Path root = file.getParent().getParent();
        var files = files(root);
        if (!files.keySet().equals(sources.keySet())) throw new IOException("Catalog file list changed, reload required");
        var current = capture(files);
        for (var source : sources.entrySet()) {
            if (!Arrays.equals(source.getValue(), bytes(current, source.getKey()))) {
                throw new IOException("Catalog changed, reload required: " + source.getKey());
            }
        }
        CratePositionFile.write(root, file, MAX_BYTES, content);
        sources.put(file, content);
        expected.publishPositions(Collections.unmodifiableSet(updated));
        byPosition = Map.copyOf(index);
    }

    /** Preserve comments and operator settings. Reject a lossy YAML round trip before the atomic replace. */
    private static byte[] withPositions(byte[] source, List<String> positions) throws IOException {
        var config = new YamlConfiguration();
        try {
            config.loadFromString(new String(source, StandardCharsets.UTF_8));
        } catch (InvalidConfigurationException failure) {
            throw new IOException("Cannot edit crate YAML", failure);
        }
        config.set("Block.Positions", positions);
        byte[] result = config.saveToString().getBytes(StandardCharsets.UTF_8);
        var yaml = new CatalogYaml();
        var before = yaml.read(source);
        var wantedBlock = new LinkedHashMap<Object, Object>((Map<?, ?>) before.get("Block"));
        wantedBlock.put("Positions", positions);
        var wanted = new LinkedHashMap<Object, Object>(before);
        wanted.put("Block", wantedBlock);
        if (!wanted.equals(yaml.read(result))) throw new IOException("Cannot preserve crate settings during position edit");
        return result;
    }
}
