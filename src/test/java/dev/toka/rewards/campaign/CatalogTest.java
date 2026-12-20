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
}
