package dev.toka.rewards;

import cn.nukkit.Player;
import cn.nukkit.Server;
import cn.nukkit.event.player.PlayerFormRespondedEvent;
import cn.nukkit.form.window.FormWindow;
import cn.nukkit.scheduler.ServerScheduler;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.toka.rewards.campaign.CampaignService;
import dev.toka.rewards.campaign.Catalog;
import dev.toka.rewards.campaign.CatalogStore;
import dev.toka.rewards.core.RewardSettings;
import dev.toka.rewards.core.RewardsService;
import org.junit.Before;
import org.junit.Test;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** What claim() reports to a role: the claim itself, not that the window was opened. */
public class CampaignClaimTest {
    private final Main plugin = mock(Main.class);
    private final Player player = mock(Player.class);
    private final Windows windows = new Windows(plugin);
    private final CampaignService service = mock(CampaignService.class);
    private final Campaigns campaigns = mock(Campaigns.class, CALLS_REAL_METHODS);
    private final List<FormWindow> forms = new ArrayList<>();

    private static JsonObject json(String text) { return JsonParser.parseString(text).getAsJsonObject(); }

    private void set(String name, Object value) throws ReflectiveOperationException {
        var field = Campaigns.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(campaigns, value);
    }

    @Before public void bakery() throws Exception {
        when(plugin.isEnabled()).thenReturn(true);
        when(plugin.campaignText(anyString(), any(Object[].class))).thenAnswer(call -> call.getArgument(0));
        when(plugin.getConfig()).thenReturn(new cn.nukkit.utils.Config());
        when(plugin.bundleWindows()).thenReturn(windows);
        when(plugin.getLogger()).thenReturn(mock(cn.nukkit.plugin.PluginLogger.class));
        var scheduler = mock(ServerScheduler.class);
        when(scheduler.scheduleTask(eq(plugin), any(Runnable.class))).thenAnswer(call -> { call.<Runnable>getArgument(1).run(); return null; });
        var server = mock(Server.class);
        when(server.getScheduler()).thenReturn(scheduler);
        when(plugin.getServer()).thenReturn(server);
        var settings = mock(RewardSettings.class);
        when(settings.zone()).thenReturn(ZoneOffset.UTC);
        var rewards = mock(RewardsService.class);
        when(rewards.settings()).thenReturn(settings);
        when(rewards.profile(any())).thenReturn(CompletableFuture.completedFuture(json("{total: 0, streak: 0, lastDay: ''}")));
        when(plugin.rewardsService()).thenReturn(rewards);
        when(player.isOnline()).thenReturn(true);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.hasPermission("tokaRewards.use")).thenReturn(true);
        when(player.showFormWindow(any())).thenAnswer(call -> { forms.add(call.getArgument(0)); return forms.size(); });

        var pack = new Catalog.Pack("bread", Map.of(), List.of(new Catalog.Entry("money", "coin", 1, 0, "", List.of(), "")));
        var activity = new Catalog.Activity("bread", Map.of(), "bread", true, Instant.EPOCH, null, "", "daily", 1, 0, 0);
        var store = mock(CatalogStore.class);
        when(store.catalog()).thenReturn(new Catalog(Map.of("bread", pack), Map.of("bread", activity)));
        set("plugin", plugin);
        set("catalog", store);
        set("service", service);
        used(0);
        when(service.claim(any(), anyString(), any(), any(), anyLong(), anyLong())).thenReturn(CompletableFuture.completedFuture("key"));
        when(service.page(any(), anyBoolean(), anyInt(), anyInt())).thenReturn(new CompletableFuture<>());
    }

    private void used(int count) { when(service.used(any(), any(), any())).thenReturn(CompletableFuture.completedFuture(count)); }

    private void answer(String button) {
        var form = forms.getLast();
        form.setResponse(button);
        windows.handle(new PlayerFormRespondedEvent(player, forms.size(), form));
    }

    @Test public void theResultWaitsForTheClaim() {
        var delivery = new CompletableFuture<JsonObject>();
        when(service.deliver(any(), eq("key"))).thenReturn(delivery);
        var claimed = campaigns.claim(player, "bread");
        assertEquals(1, forms.size());
        assertFalse(claimed.isDone());
        answer("true");
        assertFalse(claimed.isDone());
        delivery.complete(json("{states: [WAIT]}"));
        assertEquals(true, claimed.join());
        verify(player).sendMessage("campaign.pending");
    }

    @Test public void notConfirmingIsNeitherSuccessNorRefusal() {
        var claimed = campaigns.claim(player, "bread");
        answer("false");
        assertTrue(claimed.isDone());
        assertNull(claimed.join());
        verify(service, never()).claim(any(), anyString(), any(), any(), anyLong(), anyLong());
    }

    @Test public void refusalsAndFailuresAreFalse() {
        assertEquals(false, campaigns.claim(player, "none").join());
        used(1);
        assertEquals(false, campaigns.claim(player, "bread").join());
        verify(player).sendMessage("campaign.requirements");
        used(0);
        when(service.deliver(any(), anyString())).thenReturn(CompletableFuture.failedFuture(new IllegalStateException("storage")));
        var claimed = campaigns.claim(player, "bread");
        answer("true");
        assertEquals(false, claimed.join());
        verify(player).sendMessage("campaign.failed");
    }
}
