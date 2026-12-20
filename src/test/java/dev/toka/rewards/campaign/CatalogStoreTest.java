package dev.toka.rewards.campaign;

import org.junit.Test;
import org.yaml.snakeyaml.Yaml;
import java.nio.file.*;
import java.util.*;
import static org.junit.Assert.*;

public class CatalogStoreTest {
    @Test public void packsCanHoldMultipleEntriesAndQuantityEditsKeepNbtWhileStaleEditsAreRejected() throws Exception {
        Path folder=Files.createTempDirectory("reward-entry-list");
        for(String name:List.of("packs.yml","activities.yml"))try(var stream=getClass().getClassLoader().getResourceAsStream(name)){Files.copy(stream,folder.resolve(name));}
        var store=new CatalogStore(folder,ignored->{});store.createPack("custom",Map.of("zh-TW","自訂","en-US","Custom"));
        var empty=store.catalog().packs().get("custom");assertTrue(empty.rewards().isEmpty());
        var entry=new Catalog.Entry("item","276",1,7,"Sword",List.of(),java.util.Base64.getEncoder().encodeToString(new byte[]{1,2,3}));
        store.appendItem("custom",empty,entry,"Custom");var first=store.catalog().packs().get("custom");
        store.append("custom",first,new Catalog.Entry("currency","money",50,0,"",List.of()),"Custom");
        var second=store.catalog().packs().get("custom");assertEquals(2,second.rewards().size());
        store.updateEntry("custom",second,0,3L);var edited=store.catalog().packs().get("custom");assertEquals(3,edited.rewards().get(0).amount());assertEquals(entry.nbt(),edited.rewards().get(0).nbt());
        try{store.updateEntry("custom",second,0,9L);fail();}catch(IllegalStateException expected){}
        store.updateEntry("custom",edited,0,null);assertEquals("currency",store.catalog().packs().get("custom").rewards().getFirst().type());
        store.removePack(store.catalog().packs().get("custom"));assertFalse(store.catalog().packs().containsKey("custom"));
        try{store.removePack(store.catalog().packs().get("welcome"));fail();}catch(IllegalStateException expected){}
        store.removeActivity(store.catalog().activities().get("welcome"));store.removePack(store.catalog().packs().get("welcome"));assertTrue(store.catalog().packs().isEmpty());
        assertTrue(Files.exists(folder.resolve("packs.yml.bak")));
    }
    @Test public void savingCreatesBackupAndRejectsStaleFormsAndDuplicateYamlKeys() throws Exception {
        Path folder = Files.createTempDirectory("activity-editor");
        for (String name : List.of("packs.yml", "activities.yml")) try(var stream = getClass().getClassLoader().getResourceAsStream(name)) { Files.copy(stream, folder.resolve(name)); }
        var store = new CatalogStore(folder, ignored -> {}); var old = store.catalog().activities().get("welcome");
        @SuppressWarnings("unchecked") Map<String,Object> root = new Yaml().load(Files.readString(folder.resolve("activities.yml")));
        @SuppressWarnings("unchecked") var activities = (Map<String,Object>) root.get("activities");
        @SuppressWarnings("unchecked") Map<String,Object> value = new LinkedHashMap<>((Map<String,Object>) activities.get("welcome"));
        value.put("enabled", true); store.save("welcome", old, value);
        assertTrue(store.catalog().activities().get("welcome").enabled()); assertTrue(Files.isRegularFile(folder.resolve("activities.yml.bak")));
        try { store.save("welcome", old, value); fail(); } catch (IllegalStateException expected) {}
        Files.writeString(folder.resolve("packs.yml"), "packs: {}\npacks: {}\n");
        try { store.reload(); fail(); } catch (RuntimeException expected) {}
        assertTrue(store.catalog().activities().get("welcome").enabled());
    }
}
