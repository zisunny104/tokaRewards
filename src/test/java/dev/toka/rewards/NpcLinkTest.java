package dev.toka.rewards;

import cn.nukkit.Player;
import cn.nukkit.Server;
import cn.nukkit.plugin.Plugin;
import cn.nukkit.plugin.PluginManager;
import org.junit.Before;
import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import java.util.function.Function;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

public class NpcLinkTest {
    private record Offer(List<String> required, BiPredicate<Player, Map<String, String>> available, BiFunction<Player, Map<String, String>, CompletionStage<Map<String, String>>> run) {}

    /** The signatures of dev.toka.npc.Main. */
    public static final class Api {
        static final Map<String, Offer> offers = new LinkedHashMap<>();
        static final Map<String, Function<Map<String, String>, String>> checks = new LinkedHashMap<>();

        public static void registerAction(Plugin owner, String id, String name, String description, String[] required, String[] optional,
                                          BiPredicate<Player, Map<String, String>> available, BiFunction<Player, Map<String, String>, CompletionStage<Map<String, String>>> run) {
            offers.put(id, new Offer(List.of(required), available, run));
        }

        public static void registerActionCheck(Plugin owner, String id, Function<Map<String, String>, String> check) { checks.put(id, check); }
    }

    private final Main plugin = mock(Main.class);
    private final Player player = mock(Player.class);
    private final Campaigns campaigns = mock(Campaigns.class);
    private static final Map<String, String> BREAD = Map.of("activity", "bread", "npc.id", "baker-1");

    @Before public void clear() {
        Api.offers.clear();
        Api.checks.clear();
        when(plugin.campaignText(anyString(), any(Object[].class))).thenAnswer(call -> call.getArgument(0));
    }

    @Test public void theActionsReachTheCampaigns() throws Exception {
        new NpcLink(plugin, () -> campaigns).register(Api.class);
        assertEquals("[rewards.claim, rewards.activity, rewards.menu]", Api.offers.keySet().toString());
        var claim = Api.offers.get("rewards.claim");
        assertEquals(List.of("activity"), claim.required());
        assertFalse(claim.available().test(player, BREAD));
        when(campaigns.open(player, "bread")).thenReturn(true);
        assertTrue(claim.available().test(player, BREAD));
        var claimed = new CompletableFuture<Map<String, String>>();
        when(campaigns.handOut(player, "bread")).thenReturn(claimed);
        assertSame(claimed, claim.run().apply(player, BREAD));
        assertEquals(Map.of("result", "done"), Api.offers.get("rewards.activity").run().apply(player, BREAD).toCompletableFuture().join());
        verify(campaigns).activity(player, "bread", false);
        assertFalse(Api.offers.get("rewards.menu").available().test(player, Map.of()));
        when(player.hasPermission("tokaRewards.use")).thenReturn(true);
        assertTrue(Api.offers.get("rewards.menu").available().test(player, Map.of()));
        assertEquals("campaign.npc.unknown", Api.checks.get("rewards.claim").apply(BREAD));
        when(campaigns.exists("bread")).thenReturn(true);
        assertNull(Api.checks.get("rewards.claim").apply(BREAD));
    }

    @Test public void withoutActivitiesTheButtonsStayAway() throws Exception {
        new NpcLink(plugin, () -> null).register(Api.class);
        for (var offer : Api.offers.values()) assertFalse(offer.available().test(player, BREAD));
        // A role that is clicked asks anyway.
        assertEquals(Map.of("result", "failed"), Api.offers.get("rewards.claim").run().apply(player, BREAD).toCompletableFuture().join());
    }

    @Test public void withoutTokaNpcNothingIsSaid() {
        Server server = mock(Server.class);
        when(plugin.getServer()).thenReturn(server);
        when(server.getPluginManager()).thenReturn(mock(PluginManager.class));
        new NpcLink(plugin, () -> campaigns).register();
        verify(plugin, never()).getLogger();
        assertTrue(Api.offers.isEmpty());
    }
}
