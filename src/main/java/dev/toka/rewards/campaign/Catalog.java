package dev.toka.rewards.campaign;

import java.time.*;
import java.util.*;

public record Catalog(Map<String, Pack> packs, Map<String, Activity> activities) {
    /** @param countMax above amount for an item given in a random quantity from amount to countMax; otherwise 0 */
    public record Entry(String type, String id, long amount, int damage, String name, List<String> lore, String nbt, long countMax) {
        public Entry { nbt = nbt == null ? "" : nbt; lore = List.copyOf(lore); }
        public Entry(String type, String id, long amount, int damage, String name, List<String> lore, String nbt) { this(type,id,amount,damage,name,lore,nbt,0); }
        public String quantity() { return countMax > amount ? amount + "-" + countMax : String.valueOf(amount); }
        /** The quantity of one delivery. The same operation always gets the same number, so retrying cannot reroll it. */
        public long amountFor(String operation) {
            if (countMax <= amount) return amount;
            return amount + new SplittableRandom(UUID.nameUUIDFromBytes(operation.getBytes(java.nio.charset.StandardCharsets.UTF_8)).getMostSignificantBits()).nextLong(countMax - amount + 1);
        }
        public Entry(String type, String id, long amount, int damage, String name, List<String> lore) { this(type,id,amount,damage,name,lore,""); }
    }
    public record Pack(String id, Map<String, String> names, List<Entry> rewards) {
        public String name(String language) { return names.getOrDefault(language, names.getOrDefault("zh-TW", id)); }
    }
    /** @param end null when the activity has no end */
    public record Activity(String id, Map<String, String> names, String pack, boolean enabled, Instant start, Instant end,
                           String permission, String period, int limit, int streak, long checkins) {
        public String name(String language) { return names.getOrDefault(language, names.getOrDefault("zh-TW", id)); }
        public boolean active(Instant now) { return enabled && !now.isBefore(start) && !ended(now); }
        public boolean ended(Instant now) { return end != null && !now.isBefore(end); }
        public String bucket(Instant now, ZoneId zone) { return period.equals("daily") ? LocalDate.ofInstant(now, zone).toString() : "once"; }
    }
    public Catalog { packs = Map.copyOf(packs); activities = Map.copyOf(activities); }
    public static String id(Object value) {
        String id = Objects.toString(value, "");
        if (!id.matches("[a-z0-9][a-z0-9_-]{0,47}")) throw new IllegalArgumentException("Invalid ID: " + id);
        return id;
    }
    private static Map<?, ?> map(Object value) {
        if (!(value instanceof Map<?, ?> m)) throw new IllegalArgumentException("Mapping required"); return m;
    }
    private static long number(Object value, long min, long max) {
        long n = new java.math.BigDecimal(String.valueOf(value)).longValueExact();
        if (n < min || n > max) throw new IllegalArgumentException("Number out of range"); return n;
    }
    /** "4" or "3-6" for an item: {lowest, highest or 0}. */
    public static long[] range(String value) {
        String[] parts = value.strip().split("\\s*-\\s*", -1);
        if (parts.length > 2) throw new IllegalArgumentException("Invalid quantity");
        long low = number(parts[0], 1, 4096), high = parts.length == 2 ? number(parts[1], low, 4096) : low;
        return new long[]{low, high > low ? high : 0};
    }
    private static String text(Object value, int max) {
        if (!(value instanceof String s) || s.isBlank() || s.length() > max || s.chars().anyMatch(Character::isISOControl)) throw new IllegalArgumentException("Invalid text"); return s;
    }
    private static Map<String, String> names(Object value) {
        Map<String, String> out = new TreeMap<>(); map(value).forEach((k, v) -> out.put(text(k, 20), text(v, 128)));
        if (out.isEmpty()) throw new IllegalArgumentException("Names required"); return Map.copyOf(out);
    }
    public static Catalog parse(Map<?, ?> packRoot, Map<?, ?> activityRoot) {
        Map<String, Pack> packs = new TreeMap<>();
        map(packRoot.get("packs")).forEach((key, raw) -> {
            String id = id(key); var row = map(raw); Object rawRewards = row.get("rewards");
            if (!(rawRewards instanceof List<?> entries) || entries.size() > 64) throw new IllegalArgumentException("Pack needs 0–64 rewards");
            List<Entry> rewards = new ArrayList<>();
            for (Object entry : entries) {
                var e = map(entry); String type = String.valueOf(e.get("type"));
                if (type.equals("currency")) {
                    String currency = text(e.get("currency"), 16);
                    if (!currency.matches("[a-z0-9]{2,16}")) throw new IllegalArgumentException("Invalid currency");
                    rewards.add(new Entry(type, currency, number(e.get("amount"), 1, Long.MAX_VALUE), 0, "", List.of()));
                } else if (type.equals("item")) {
                    String item = text(e.get("item"), 128);
                    if (!item.matches("(?:-?[0-9]+|(?:[a-z0-9_.-]+:)?[a-z0-9_./-]+)")) throw new IllegalArgumentException("Invalid item");
                    List<String> lore = new ArrayList<>();
                    if (e.containsKey("lore")) {
                        if (!(e.get("lore") instanceof List<?> lines) || lines.size() > 20) throw new IllegalArgumentException("Invalid lore");
                        for (Object line : lines) lore.add(text(line, 160));
                    }
                    String nbt = e.containsKey("nbt") ? text(e.get("nbt"), 87384) : "";
                    if (!nbt.isEmpty() && Base64.getDecoder().decode(nbt).length > 65536) throw new IllegalArgumentException("Item NBT too large");
                    long count = number(e.get("count"), 1, 4096);
                    long max = e.containsKey("count-max") ? number(e.get("count-max"), count, 4096) : 0;
                    rewards.add(new Entry(type, item, count, (int) number(e.containsKey("damage") ? e.get("damage") : 0, 0, 32767),
                            e.containsKey("name") ? text(e.get("name"), 255) : "", List.copyOf(lore), nbt, max > count ? max : 0));
                } else if (type.equals("title")) {
                    String title = id(e.get("id")); if (title.equals("none")) throw new IllegalArgumentException("Reserved title ID");
                    rewards.add(new Entry(type, title, 1, 0, text(e.get("name"), 255), List.of()));
                } else throw new IllegalArgumentException("Unknown reward type: " + type);
            }
            packs.put(id, new Pack(id, names(row.get("names")), List.copyOf(rewards)));
        });
        Map<String, String> titles = new HashMap<>();
        for (Pack pack : packs.values()) for (Entry reward : pack.rewards()) if (reward.type().equals("title")) {
            String previous = titles.putIfAbsent(reward.id(), reward.name());
            if (previous != null && !previous.equals(reward.name())) throw new IllegalArgumentException("Conflicting title ID: " + reward.id());
        }
        Map<String, Activity> activities = new TreeMap<>();
        map(activityRoot.get("activities")).forEach((key, raw) -> {
            String id = id(key); var row = map(raw); String pack = id(row.get("pack"));
            if (!packs.containsKey(pack)) throw new IllegalArgumentException("Unknown pack: " + pack);
            Instant start = Instant.parse(text(row.get("start"), 40)), end = Objects.toString(row.get("end"), "").isBlank() ? null : Instant.parse(text(row.get("end"), 40));
            if (end != null && !end.isAfter(start)) throw new IllegalArgumentException("End must follow start");
            String period = Objects.toString(row.get("period"), "once");
            if (!Set.of("once", "daily").contains(period)) throw new IllegalArgumentException("Invalid period");
            String permission = Objects.toString(row.get("permission"), "");
            if (!permission.isEmpty() && !permission.matches("[A-Za-z0-9_.-]+")) throw new IllegalArgumentException("Invalid permission");
            if (!(row.get("enabled") instanceof Boolean enabled)) throw new IllegalArgumentException("Boolean enabled required");
            if (enabled && packs.get(pack).rewards().isEmpty()) throw new IllegalArgumentException("Enabled activity needs a nonempty pack");
            activities.put(id, new Activity(id, names(row.get("names")), pack, enabled, start, end, permission, period,
                    (int) number(row.containsKey("limit") ? row.get("limit") : 1, 1, 1000),
                    (int) number(row.containsKey("required-streak") ? row.get("required-streak") : 0, 0, 100000),
                    number(row.containsKey("required-checkins") ? row.get("required-checkins") : 0, 0, Long.MAX_VALUE)));
        });
        return new Catalog(packs, activities);
    }
}
