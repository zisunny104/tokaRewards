package dev.toka.rewards.campaign;

import cn.nukkit.utils.Config;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Consumer;

public final class CatalogStore {
    private final Path packsFile, activitiesFile;
    private volatile Catalog catalog;
    private final Consumer<Catalog> validate;
    public CatalogStore(Path folder, Consumer<Catalog> validate) {
        packsFile = folder.resolve("packs.yml"); activitiesFile = folder.resolve("activities.yml"); this.validate = validate; reload();
    }
    public Catalog catalog() { return catalog; }
    private Map<?, ?> read(Path path) {
        var options = new org.yaml.snakeyaml.LoaderOptions(); options.setAllowDuplicateKeys(false);
        try (var reader = java.nio.file.Files.newBufferedReader(path)) {
            Object raw = new org.yaml.snakeyaml.Yaml(new org.yaml.snakeyaml.constructor.SafeConstructor(options)).load(reader);
            if (!(raw instanceof Map<?, ?> map)) throw new IllegalArgumentException("Mapping required: " + path.getFileName());
            return map;
        } catch (java.io.IOException error) { throw new IllegalStateException("Cannot read catalog", error); }
    }
    public synchronized void reload() {
        var next = Catalog.parse(read(packsFile), read(activitiesFile));
        validate.accept(next); catalog = next;
    }
    public synchronized void save(String id, Catalog.Activity expected, Map<String, Object> value) {
        Catalog.id(id);
        if (!Objects.equals(catalog.activities().get(id), expected)) throw new IllegalStateException("Activity changed");
        var file = new Config(activitiesFile.toFile(), Config.YAML);
        var diskPacks = new Config(packsFile.toFile(), Config.YAML);
        var disk = Catalog.parse(read(packsFile), read(activitiesFile));
        if (!Objects.equals(disk, catalog)) throw new IllegalStateException("Configuration changed; reload first");
        Map<String, Object> activities = new LinkedHashMap<>(file.getSection("activities")); activities.put(id, value);
        Map<String, Object> root = new LinkedHashMap<>(file.getAll()); root.put("activities", activities);
        var next = Catalog.parse(diskPacks.getAll(), root); validate.accept(next);
        file.set("activities", activities);
        write(file, activitiesFile);
        catalog = next;
    }
    public synchronized void appendItem(String id, Catalog.Pack expected, Catalog.Entry reward, String name) {
        if (!reward.type().equals("item")) throw new IllegalArgumentException("Item required");
        append(id, expected, reward, name);
    }
    public synchronized void append(String id, Catalog.Pack expected, Catalog.Entry reward, String name) {
        Catalog.id(id);
        if (!Objects.equals(catalog.packs().get(id), expected)) throw new IllegalStateException("Pack changed");
        if (!Catalog.parse(read(packsFile), read(activitiesFile)).equals(catalog)) throw new IllegalStateException("Configuration changed; reload first");
        var file = new Config(packsFile.toFile(), Config.YAML);
        Map<String,Object> packs = new LinkedHashMap<>(file.getSection("packs"));
        Map<String,Object> pack = expected == null ? new LinkedHashMap<>() : new LinkedHashMap<>(file.getSection("packs." + id));
        if (expected == null) pack.put("names", Map.of("zh-TW", name, "en-US", name));
        List<Object> rewards = new ArrayList<>();
        if (pack.get("rewards") instanceof List<?> old) rewards.addAll(old);
        Map<String,Object> entry = new LinkedHashMap<>(); entry.put("type", reward.type());
        switch (reward.type()) {
            case "item" -> { entry.put("item", reward.id()); entry.put("count", reward.amount()); if (reward.countMax() > 0) entry.put("count-max", reward.countMax()); entry.put("damage", reward.damage()); }
            case "currency" -> { entry.put("currency", reward.id()); entry.put("amount", reward.amount()); }
            case "title" -> entry.put("id", reward.id());
            default -> throw new IllegalArgumentException("Unknown reward type");
        }
        if (!reward.nbt().isEmpty()) entry.put("nbt", reward.nbt());
        if (!reward.name().isEmpty()) entry.put("name", reward.name());
        if (!reward.lore().isEmpty()) entry.put("lore", reward.lore());
        rewards.add(entry); pack.put("rewards", rewards); packs.put(id, pack);
        var root = new LinkedHashMap<>(file.getAll()); root.put("packs", packs);
        var next = Catalog.parse(root, read(activitiesFile)); validate.accept(next);
        file.set("packs", packs); write(file, packsFile); catalog = next;
    }
    public synchronized void createPack(String id, Map<String,String> names) {
        Catalog.id(id); if (catalog.packs().containsKey(id)) throw new IllegalStateException("Pack exists");
        if (!Catalog.parse(read(packsFile), read(activitiesFile)).equals(catalog)) throw new IllegalStateException("Configuration changed");
        var file = new Config(packsFile.toFile(), Config.YAML); Map<String,Object> packs = new LinkedHashMap<>(file.getSection("packs"));
        packs.put(id, Map.of("names", names, "rewards", List.of())); var root = new LinkedHashMap<>(file.getAll()); root.put("packs", packs);
        var next = Catalog.parse(root, read(activitiesFile)); validate.accept(next); file.set("packs", packs); write(file, packsFile); catalog = next;
    }
    public synchronized void updateEntry(String id, Catalog.Pack expected, int index, Long quantity) {
        updateEntry(id, expected, index, quantity, 0);
    }
    /** @param countMax the top of a random item quantity, or 0 for a fixed one */
    public synchronized void updateEntry(String id, Catalog.Pack expected, int index, Long quantity, long countMax) {
        if (!Objects.equals(catalog.packs().get(id), expected)) throw new IllegalStateException("Pack changed");
        if (!Catalog.parse(read(packsFile), read(activitiesFile)).equals(catalog)) throw new IllegalStateException("Configuration changed");
        var file = new Config(packsFile.toFile(), Config.YAML); Map<String,Object> packs = new LinkedHashMap<>(file.getSection("packs"));
        Map<String,Object> pack = new LinkedHashMap<>(file.getSection("packs." + id));
        if (!(pack.get("rewards") instanceof List<?> old) || index < 0 || index >= old.size()) throw new IllegalArgumentException("Reward missing");
        List<Object> rewards = new ArrayList<>(old);
        if (quantity == null) rewards.remove(index);
        else {
            if (!(rewards.get(index) instanceof Map<?,?> oldEntry)) throw new IllegalArgumentException("Invalid reward");
            Map<String,Object> entry = new LinkedHashMap<>(); oldEntry.forEach((key,value)->entry.put(String.valueOf(key),value));
            String type = String.valueOf(entry.get("type"));
            if (!type.equals("currency") && !type.equals("item")) throw new IllegalArgumentException("Title has no quantity");
            entry.put(type.equals("item") ? "count" : "amount", quantity); entry.remove("count-max"); if (type.equals("item") && countMax > quantity) entry.put("count-max", countMax);
            rewards.set(index, entry);
        }
        pack.put("rewards", rewards); packs.put(id, pack); var root = new LinkedHashMap<>(file.getAll()); root.put("packs", packs);
        var next = Catalog.parse(root, read(activitiesFile)); validate.accept(next); file.set("packs", packs); write(file, packsFile); catalog = next;
    }
    public synchronized void removePack(Catalog.Pack expected) {
        if (!Objects.equals(catalog.packs().get(expected.id()), expected)) throw new IllegalStateException("Pack changed");
        if (catalog.activities().values().stream().anyMatch(a->a.pack().equals(expected.id()))) throw new IllegalStateException("Pack used by activity");
        if (!Catalog.parse(read(packsFile), read(activitiesFile)).equals(catalog)) throw new IllegalStateException("Configuration changed");
        var file = new Config(packsFile.toFile(), Config.YAML); Map<String,Object> packs = new LinkedHashMap<>(file.getSection("packs")); packs.remove(expected.id());
        var root = new LinkedHashMap<>(file.getAll()); root.put("packs", packs); var next = Catalog.parse(root, read(activitiesFile));
        file.set("packs", packs); write(file, packsFile); catalog = next;
    }
    public synchronized void removeActivity(Catalog.Activity expected) {
        if (!Objects.equals(catalog.activities().get(expected.id()), expected)) throw new IllegalStateException("Activity changed");
        if (!Catalog.parse(read(packsFile), read(activitiesFile)).equals(catalog)) throw new IllegalStateException("Configuration changed");
        var file = new Config(activitiesFile.toFile(), Config.YAML); Map<String,Object> activities = new LinkedHashMap<>(file.getSection("activities")); activities.remove(expected.id());
        var root = new LinkedHashMap<>(file.getAll()); root.put("activities", activities); var next = Catalog.parse(read(packsFile), root);
        file.set("activities", activities); write(file, activitiesFile); catalog = next;
    }
    private void write(Config file, Path path) {
        try {
            if (java.nio.file.Files.isSymbolicLink(path)) throw new IllegalStateException("Refusing linked configuration file");
            Path stage = java.nio.file.Files.createTempFile(path.getParent(), "rewards-", ".tmp");
            try {
                if (!file.save(stage.toFile(), false)) throw new IllegalStateException("Cannot save activities.yml");
                java.nio.file.Files.copy(path, path.resolveSibling(path.getFileName() + ".bak"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                java.nio.file.Files.move(stage, path, java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } finally { java.nio.file.Files.deleteIfExists(stage); }
        } catch (java.io.IOException error) { throw new IllegalStateException("Cannot save activities.yml", error); }
    }
}
