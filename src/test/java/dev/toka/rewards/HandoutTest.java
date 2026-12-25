package dev.toka.rewards;

import cn.nukkit.Player;
import com.google.gson.JsonParser;
import dev.toka.rewards.campaign.CampaignService;
import dev.toka.rewards.campaign.CampaignService.Outcome;
import dev.toka.rewards.campaign.Catalog;
import dev.toka.rewards.core.RewardSettings;
import dev.toka.rewards.core.RewardsService;
import dev.toka.storage.DocumentStore;
import dev.toka.storage.StoreConfig;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/** One click on a role, against the real storage; only the inventory is made up. */
public class HandoutTest {
    private static final ZoneId ZONE = ZoneId.of("Asia/Taipei");
    private static final Instant NOON = Instant.parse("2026-12-25T04:00:00Z");
    private static final Catalog.Entry BREAD = new Catalog.Entry("item", "minecraft:bread", 3, 0, "", List.of(), "", 6);
    private static final Catalog.Entry CAKE = new Catalog.Entry("item", "minecraft:cookie", 100, 0, "Cookie", List.of(), "");

    private final Main plugin = mock(Main.class);
    private final Player player = mock(Player.class);
    private final Clock clock = mock(Clock.class);
    private final RewardsService rewards = mock(RewardsService.class);
    private final Map<String, Outcome> inventory = new java.util.concurrent.ConcurrentHashMap<>();
    private final List<Long> received = java.util.Collections.synchronizedList(new ArrayList<>());
    private Path folder;
    private Catalog catalog;
    private CampaignService service;
    private Handout handout;
    private CompletableFuture<Outcome> held;

    @Before public void bakery() throws Exception {
        folder = Files.createTempDirectory("handout");
        when(plugin.campaignText(anyString(), any(Object[].class))).thenAnswer(call -> call.getArgument(0));
        when(plugin.getConfig()).thenReturn(new cn.nukkit.utils.Config());
        when(plugin.getLogger()).thenReturn(mock(cn.nukkit.plugin.PluginLogger.class));
        var settings = mock(RewardSettings.class);
        when(settings.zone()).thenReturn(ZONE);
        when(rewards.settings()).thenReturn(settings);
        when(rewards.profile(any())).thenReturn(CompletableFuture.completedFuture(JsonParser.parseString("{total: 0, streak: 0, lastDay: ''}").getAsJsonObject()));
        when(plugin.rewardsService()).thenReturn(rewards);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.hasPermission("tokaRewards.use")).thenReturn(true);
        when(clock.instant()).thenReturn(NOON);
        offer("daily", NOON.minusSeconds(60), null, 0, BREAD);
        start();
    }

    @After public void close() throws Exception { service.close(); }

    private void start() throws Exception {
        service = new CampaignService(DocumentStore.open(new StoreConfig(folder, 1)), clock, (id, operation, entry) -> {
            var outcome = inventory.getOrDefault(entry.id(), Outcome.DONE);
            if (outcome == Outcome.DONE) received.add(entry.amountFor(operation));
            return held != null ? held : CompletableFuture.completedFuture(outcome);
        });
        handout = new Handout(plugin, () -> catalog, service, clock);
    }

    private void offer(String period, Instant start, Instant end, int streak, Catalog.Entry... entries) {
        var pack = new Catalog.Pack("bread", Map.of("zh-TW", "麵包"), List.of(entries));
        catalog = new Catalog(Map.of("bread", pack), Map.of("bread", new Catalog.Activity("bread", Map.of(), "bread", true, start, end, "", period, 1, streak, 0)));
    }

    private Map<String, String> click() throws Exception { return handout.give(player, "bread").get(10, TimeUnit.SECONDS); }

    @Test public void oneADayAndTheNextTimeIsKnown() throws Exception {
        var first = click();
        String amount = String.valueOf(received.getFirst());
        assertEquals(Map.of("result", "done", "item", "麵包", "amount", amount, "items", "麵包 ×" + amount), first);
        assertEquals(Map.of("result", "used", "next", "2026-12-25T16:00:00Z"), click());
        when(clock.instant()).thenReturn(NOON.plusSeconds(86400));
        assertEquals("done", click().get("result"));
        assertEquals(2, received.size());
    }

    @Test public void aFullInventoryKeepsTheSameAmountEvenAfterARestart() throws Exception {
        inventory.put(BREAD.id(), Outcome.FULL);
        var full = click();
        assertEquals("full", full.get("result"));
        assertEquals("1", full.get("slots"));
        assertEquals(full, click());
        service.close();
        start();
        assertEquals(full, click());
        // The day is over and the activity too: what was taken is still handed out.
        offer("daily", NOON.minusSeconds(60), NOON.plusSeconds(1), 0, BREAD);
        when(clock.instant()).thenReturn(NOON.plusSeconds(86400));
        inventory.clear();
        var done = click();
        assertEquals("done", done.get("result"));
        assertEquals(full.get("amount"), done.get("amount"));
        assertEquals(List.of(Long.valueOf(full.get("amount"))), received);
        assertEquals(Map.of("result", "closed"), click());
        assertEquals(1, received.size());
    }

    @Test public void whatFitsIsGivenAndTheRestIsNamed() throws Exception {
        offer("once", NOON.minusSeconds(60), null, 0, BREAD, CAKE);
        inventory.put(CAKE.id(), Outcome.FULL);
        var partial = click();
        assertEquals("partial", partial.get("result"));
        assertEquals("Cookie ×100", partial.get("left"));
        assertEquals("2", partial.get("slots"));
        inventory.put(CAKE.id(), Outcome.SAVE_DISABLED);
        assertEquals("kept", click().get("result"));
        inventory.clear();
        assertEquals("Cookie ×100", click().get("items"));
        assertEquals(2, received.size());
        assertEquals("nothing more to come", Map.of("result", "used"), click());
    }

    @Test public void clicksAtOnceGiveOnce() throws Exception {
        held = new CompletableFuture<>();
        var first = handout.give(player, "bread");
        assertNull(handout.give(player, "bread").get(5, TimeUnit.SECONDS));
        held.complete(Outcome.DONE);
        assertEquals("done", first.get(5, TimeUnit.SECONDS).get("result"));
        held = null;
        assertEquals("used", click().get("result"));
        assertEquals(1, received.size());
    }

    @Test public void anUncertainDeliveryIsNeverRepeated() throws Exception {
        inventory.put(BREAD.id(), Outcome.REVIEW);
        assertEquals("review", click().get("result"));
        inventory.clear();
        assertEquals(Map.of("result", "review"), click());
        assertTrue(received.isEmpty());
    }

    @Test public void refusalsSayWhy() throws Exception {
        offer("daily", NOON.plusSeconds(3600), null, 0, BREAD);
        assertEquals(Map.of("result", "closed", "next", "2026-12-25T05:00:00Z"), click());
        offer("daily", NOON.minusSeconds(60), null, 3, BREAD);
        assertEquals(Map.of("result", "unmet", "reason", "campaign.npc.streak"), click());
        catalog = new Catalog(Map.of(), Map.of());
        assertEquals(Map.of("result", "closed"), click());
        when(player.hasPermission("tokaRewards.use")).thenReturn(false);
        assertEquals(Map.of("result", "closed"), click());
        assertTrue(received.isEmpty());
    }

    @Test public void aBrokenServiceIsAFailureAndDoesNotBlockTheNextClick() throws Exception {
        when(rewards.profile(any())).thenReturn(CompletableFuture.failedFuture(new IllegalStateException("storage")));
        assertEquals(Map.of("result", "failed"), click());
        assertEquals(Map.of("result", "failed"), click());
    }
}
