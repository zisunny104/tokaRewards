package dev.toka.rewards.campaign;

import org.junit.Test;
import org.yaml.snakeyaml.Yaml;
import java.util.*;
import static org.junit.Assert.*;

public class CatalogTest {
    private Map<?, ?> resource(String name) { try (var stream = getClass().getClassLoader().getResourceAsStream(name)) { return new Yaml().load(stream); } catch (Exception error) { throw new AssertionError(error); } }
    @Test public void shippedExamplesAreValidAndDisabled() {
        var catalog = Catalog.parse(resource("packs.yml"), resource("activities.yml"));
        assertEquals(3, catalog.packs().get("welcome").rewards().size()); assertFalse(catalog.activities().get("welcome").enabled());
    }
    @Test public void badRewardTypesAndUnsafeActivityValuesAreRejected() {
        var rewards = Map.of("packs", Map.of("one", Map.of("names", Map.of("en-US", "One"), "rewards", List.of(Map.of("type", "command", "command", "op player")))));
        try { Catalog.parse(rewards, Map.of("activities", Map.of())); fail(); } catch (IllegalArgumentException expected) {}
        for (String id : List.of("../path", "UPPER", "", "with.dot")) { try { Catalog.id(id); fail(); } catch (IllegalArgumentException expected) {} }
        var root = resource("activities.yml");
        @SuppressWarnings("unchecked") var activities = (Map<String,Object>) root.get("activities");
        @SuppressWarnings("unchecked") var activity = (Map<String,Object>) activities.get("welcome"); activity.put("limit", 0);
        try { Catalog.parse(resource("packs.yml"), root); fail(); } catch (IllegalArgumentException expected) {}
    }
    @Test public void anActivityWithoutAnEndStaysOpen() {
        var root = resource("activities.yml");
        @SuppressWarnings("unchecked") var activities = (Map<String,Object>) root.get("activities");
        @SuppressWarnings("unchecked") var activity = (Map<String,Object>) activities.get("welcome"); activity.put("enabled", true);
        var start = java.time.Instant.parse("2027-01-01T00:00:00Z"); var late = java.time.Instant.parse("2999-01-01T00:00:00Z");
        var limited = Catalog.parse(resource("packs.yml"), root).activities().get("welcome");
        assertTrue(limited.active(start)); assertFalse(limited.active(limited.end())); assertTrue(limited.ended(late));
        activity.put("end", "");
        var blank = Catalog.parse(resource("packs.yml"), root).activities().get("welcome");
        activity.remove("end");
        assertEquals(blank, Catalog.parse(resource("packs.yml"), root).activities().get("welcome"));
        assertNull(blank.end()); assertTrue(blank.active(late)); assertFalse(blank.ended(late)); assertFalse(blank.active(start.minusSeconds(1)));
        for (String wrong : List.of("never", "2026-01-01T00:00:00Z")) {
            activity.put("end", wrong);
            try { Catalog.parse(resource("packs.yml"), root); fail(wrong); } catch (RuntimeException expected) {}
        }
    }
    @org.junit.Test public void aRandomItemQuantityStaysInRangeAndDoesNotRerollOnRetry() {
        var entry = new Catalog.Entry("item", "297", 3, 0, "", java.util.List.of(), "", 6);
        var seen = new java.util.TreeSet<Long>();
        for (int i = 0; i < 200; i++) {
            long count = entry.amountFor("claim-" + i + "-0");
            seen.add(count);
            org.junit.Assert.assertEquals(count, entry.amountFor("claim-" + i + "-0"));
        }
        org.junit.Assert.assertEquals(java.util.List.of(3L, 4L, 5L, 6L), java.util.List.copyOf(seen));
        org.junit.Assert.assertEquals("3-6", entry.quantity());
        org.junit.Assert.assertArrayEquals(new long[]{3, 6}, Catalog.range(" 3 - 6 "));
        org.junit.Assert.assertArrayEquals(new long[]{4, 0}, Catalog.range("4"));
        org.junit.Assert.assertThrows(IllegalArgumentException.class, () -> Catalog.range("6-3"));
    }
}
