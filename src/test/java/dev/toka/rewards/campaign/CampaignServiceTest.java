package dev.toka.rewards.campaign;

import dev.toka.storage.*;
import org.junit.Test;
import java.nio.file.Files;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.Assert.*;

public class CampaignServiceTest {
    @Test public void aFailedServiceDoesNotBlockOtherRewardTypesAndItsReasonIsRetained() throws Exception {
        var path=Files.createTempDirectory("independent-rewards");UUID player=UUID.randomUUID();var received=new AtomicInteger();
        var pack=new Catalog.Pack("mixed",Map.of("en-US","Mixed"),List.of(pack("currency").rewards().getFirst(),pack("item").rewards().getFirst()));
        try(var service=new CampaignService(DocumentStore.open(new StoreConfig(path,1)),Clock.fixed(NOW,ZoneOffset.UTC),(id,op,entry)->{
            if(entry.type().equals("currency"))return CompletableFuture.failedFuture(new IllegalStateException("economy unavailable"));
            received.incrementAndGet();return CompletableFuture.completedFuture(CampaignService.Outcome.DONE);
        })){
            String key=await(service.grant(player,pack,"one"));var row=await(service.deliver(player,key));
            assertEquals("WAIT",row.getAsJsonArray("states").get(0).getAsString());assertEquals("ERROR",row.getAsJsonArray("reasons").get(0).getAsString());
            assertEquals("DONE",row.getAsJsonArray("states").get(1).getAsString());assertEquals(1,received.get());
        }
    }
    private static final Instant NOW = Instant.parse("2027-01-01T16:00:00Z");
    private static Catalog.Pack pack(String type) { return new Catalog.Pack("test", Map.of("en-US", "Test"), List.of(new Catalog.Entry(type, type.equals("item") ? "minecraft:diamond" : "money", 2, 0, "", List.of()))); }
    private static Catalog catalog(String period, int limit) {
        var pack = pack("currency"); var activity = new Catalog.Activity("event", Map.of("en-US", "Event"), pack.id(), true, NOW.minusSeconds(60), NOW.plusSeconds(172800), "", period, limit, 2, 7);
        return new Catalog(Map.of(pack.id(), pack), Map.of(activity.id(), activity));
    }
    private static <T> T await(CompletableFuture<T> future) throws Exception { return future.get(5, TimeUnit.SECONDS); }
    @Test public void partialDeliveryPersistsAndOnlyUnfinishedComponentsRetryAcrossAllBackends() throws Exception {
        for (Backend backend : Backend.values()) {
            var path = Files.createTempDirectory("reward-packs"); UUID player = UUID.randomUUID(); var currencies = new AtomicInteger(); var items = new AtomicInteger();
            var money = pack("currency").rewards().getFirst(); var goods = pack("item").rewards().getFirst();
            var pack = new Catalog.Pack("mixed", Map.of("en-US", "Mixed"), List.of(money, goods)); String key;
            try (var service = new CampaignService(DocumentStore.open(new StoreConfig(backend, path, 1)), Clock.fixed(NOW, ZoneOffset.UTC), (id, operation, entry) -> {
                if (entry.type().equals("currency")) { currencies.incrementAndGet(); return CompletableFuture.completedFuture(CampaignService.Outcome.DONE); }
                return CompletableFuture.completedFuture(CampaignService.Outcome.WAIT);
            })) {
                key = await(service.grant(player, pack, "stable")); assertEquals(key, await(service.grant(player, pack, "stable")));
                var row = await(service.deliver(player, key)); assertEquals("DONE", row.getAsJsonArray("states").get(0).getAsString()); assertEquals("WAIT", row.getAsJsonArray("states").get(1).getAsString());
                assertEquals(1, await(service.page(player,true,0,8)).total()); assertEquals(1,(int)await(service.pendingCount(player)));
            }
            try (var service = new CampaignService(DocumentStore.open(new StoreConfig(backend, path, 1)), Clock.fixed(NOW, ZoneOffset.UTC), (id, operation, entry) -> {
                if (entry.type().equals("currency")) currencies.incrementAndGet(); else items.incrementAndGet();
                return CompletableFuture.completedFuture(CampaignService.Outcome.DONE);
            })) {
                await(service.deliver(player, key)); await(service.deliver(player, key));
                assertEquals(0,(int)await(service.pendingCount(player)));
                assertEquals(1, currencies.get()); assertEquals(1, items.get());
                try { await(service.deliver(UUID.randomUUID(), key)); fail(); } catch (ExecutionException expected) {}
                try { await(service.grant(player, pack("currency"), "stable")); fail(); } catch (ExecutionException expected) {}
            }
        }
    }
    @Test public void interruptedItemsRequireReviewAndCannotAutomaticallyRepeat() throws Exception {
        var path = Files.createTempDirectory("reward-review"); UUID player = UUID.randomUUID(); var calls = new AtomicInteger();
        try (var service = new CampaignService(DocumentStore.open(new StoreConfig(Backend.JSON, path, 1)), Clock.fixed(NOW, ZoneOffset.UTC), (id, op, e) -> {
            calls.incrementAndGet(); return CompletableFuture.failedFuture(new IllegalStateException("interrupted after inventory change"));
        })) {
            String key = await(service.grant(player, pack("item"), "one"));
            assertEquals("REVIEW", await(service.deliver(player, key)).getAsJsonArray("states").get(0).getAsString());
            assertEquals("REVIEW", await(service.deliver(player, key)).getAsJsonArray("states").get(0).getAsString()); assertEquals(1, calls.get());
            await(service.resolve(player, key, 0, true)); await(service.deliver(player, key)); assertEquals(1, calls.get());
            try { await(service.resolve(player, key, 0, false)); fail(); } catch (ExecutionException expected) {}
        }
    }
    /** A reload or restart while an item is on its way: nothing was handed over, so the player can take it afterwards. */
    @Test public void anItemStillOnItsWayWhenTheServiceClosesCanBeTakenLater() throws Exception {
        for (Backend backend : Backend.values()) {
            var path = Files.createTempDirectory("reward-close"); UUID player = UUID.randomUUID(); String key;
            var asked = new CountDownLatch(1); var open = new CompletableFuture<CampaignService.Outcome>();
            var service = new CampaignService(DocumentStore.open(new StoreConfig(backend, path, 1)), Clock.fixed(NOW, ZoneOffset.UTC), new CampaignService.Delivery() {
                @Override public CompletableFuture<CampaignService.Outcome> deliver(UUID id, String operation, Catalog.Entry entry) { asked.countDown(); return open; }
                @Override public void stop() { open.complete(CampaignService.Outcome.WAIT); }
            });
            key = await(service.grant(player, new Catalog.Pack("two", Map.of("en-US", "Two"), List.of(pack("item").rewards().getFirst(), pack("item").rewards().getFirst())), "one"));
            var delivery = service.deliver(player, key);
            assertTrue(asked.await(5, TimeUnit.SECONDS));
            service.close();
            assertEquals("[\"WAIT\",\"WAIT\"]", await(delivery).getAsJsonArray("states").toString());
            try (var next = new CampaignService(DocumentStore.open(new StoreConfig(backend, path, 1)), Clock.fixed(NOW, ZoneOffset.UTC), (id, op, e) -> CompletableFuture.completedFuture(CampaignService.Outcome.DONE))) {
                assertEquals(1, (int) await(next.claimableCount(player)));
                assertEquals("[\"DONE\",\"DONE\"]", await(next.deliver(player, key)).getAsJsonArray("states").toString());
            }
        }
    }
    @Test public void onlyWhatCanBeTakenIsAnnounced() throws Exception {
        var path = Files.createTempDirectory("reward-count"); UUID player = UUID.randomUUID();
        try (var service = new CampaignService(DocumentStore.open(new StoreConfig(path, 1)), Clock.fixed(NOW, ZoneOffset.UTC), (id, op, e) -> CompletableFuture.completedFuture(CampaignService.Outcome.REVIEW))) {
            String key = await(service.grant(player, pack("item"), "one"));
            assertEquals(1, (int) await(service.claimableCount(player)));
            await(service.deliver(player, key));
            assertEquals(0, (int) await(service.claimableCount(player)));
            assertEquals(1, (int) await(service.pendingCount(player)));
        }
    }
    @Test public void limitsAndRequirementsAreDurableAndEndTimeIsExclusive() throws Exception {
        var path = Files.createTempDirectory("activity-limit"); UUID player = UUID.randomUUID(); Catalog catalog = catalog("once", 1);
        try (var service = new CampaignService(DocumentStore.open(new StoreConfig(path, 1)), Clock.fixed(NOW, ZoneOffset.UTC), (id, op, e) -> CompletableFuture.completedFuture(CampaignService.Outcome.DONE))) {
            try { await(service.claim(player, "event", () -> catalog, ZoneId.of("Asia/Taipei"), 1, 7)); fail(); } catch (ExecutionException expected) {}
            var first = service.claim(player, "event", () -> catalog, ZoneId.of("Asia/Taipei"), 2, 7);
            var duplicate = service.claim(player, "event", () -> catalog, ZoneId.of("Asia/Taipei"), 2, 7);
            await(first); try { await(duplicate); fail(); } catch (ExecutionException expected) {}
            assertEquals(1, (int) await(service.used(player, catalog.activities().get("event"), ZoneOffset.UTC)));
        }
        try (var service = new CampaignService(DocumentStore.open(new StoreConfig(path, 1)), Clock.fixed(NOW.plusSeconds(172800), ZoneOffset.UTC), (id, op, e) -> CompletableFuture.completedFuture(CampaignService.Outcome.DONE))) {
            try { await(service.claim(player, "event", () -> catalog, ZoneOffset.UTC, 2, 7)); fail(); } catch (ExecutionException expected) {}
            assertEquals(1, await(service.page(player,true,0,8)).total());
        }
    }
    @Test public void dailyBucketsUseConfiguredTimezone() {
        var a = catalog("daily", 1).activities().get("event"); ZoneId zone = ZoneId.of("Asia/Taipei");
        assertEquals("2027-01-01", a.bucket(Instant.parse("2027-01-01T15:59:59Z"), zone));
        assertEquals("2027-01-02", a.bucket(Instant.parse("2027-01-01T16:00:00Z"), zone));
    }
}
