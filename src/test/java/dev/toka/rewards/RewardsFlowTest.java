package dev.toka.rewards;

import cn.nukkit.Player;
import dev.toka.rewards.core.RewardsService;
import dev.toka.rewards.core.RewardSettings;
import cn.nukkit.event.player.PlayerFormRespondedEvent;
import cn.nukkit.form.window.FormWindow;
import com.google.gson.JsonObject;
import dev.toka.i18n.Messages;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import java.nio.file.Files;
import java.util.UUID;
import java.util.function.Consumer;
import static org.mockito.Mockito.*;

public class RewardsFlowTest {
    @Test public void shortAdminCommandUsesFullManagementAndRemovedCommandCannotOpenIt() throws Exception {
        Main plugin=mock(Main.class,CALLS_REAL_METHODS);set(plugin,"messages",messages());
        var service=mock(RewardsService.class);set(plugin,"service",service);
        var windows=mock(Windows.class);set(plugin,"windows",windows);
        Player player=mock(Player.class);when(player.hasPermission("tokaRewards.admin")).thenReturn(true);
        plugin.onCommand(player,null,"reward",new String[]{"admin"});
        set(plugin,"campaigns",mock(Campaigns.class,CALLS_REAL_METHODS));
        plugin.onCommand(player,null,"reward",new String[]{"admin"});
        plugin.onCommand(player,null,"reward",new String[]{"activityadmin"});
        when(player.hasPermission("tokaRewards.admin")).thenReturn(false);
        plugin.onCommand(player,null,"reward",new String[]{"admin"});
        verify(windows,times(2)).admin(player);
        verify(service,never()).profile(any());
    }
    private void set(Main plugin, String key, Object value) throws Exception { var field = Main.class.getDeclaredField(key); field.setAccessible(true); field.set(plugin, value); }

    @Test public void rootOnlyShowsGuidanceAndMenuCannotOpenAdministration() throws Exception {
        Main plugin = mock(Main.class, CALLS_REAL_METHODS); set(plugin, "messages", messages());
        RewardsService service = mock(RewardsService.class); set(plugin, "service", service);
        Windows windows = mock(Windows.class); set(plugin, "windows", windows);
        Player player = mock(Player.class); when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.hasPermission("tokaRewards.use")).thenReturn(true);
        plugin.onCommand(player, null, "reward", new String[]{});
        verify(service, never()).profile(any()); verify(windows, never()).admin(any());
        verify(player).sendMessage(contains("/reward menu")); verify(player).sendMessage(contains("/reward help"));
        when(player.hasPermission("tokaRewards.use")).thenReturn(false);
        when(player.hasPermission("tokaRewards.admin")).thenReturn(true);
        plugin.onCommand(player, null, "reward", new String[]{"menu"});
        verify(windows, never()).admin(any()); verify(service, never()).profile(any());
        plugin.onCommand(player, null, "reward", new String[]{"admin"}); verify(windows).admin(player);
    }
    @Test public void disabledDailyRewardsShowAnExplanationWithoutAClaimButton() throws Exception {
        Main plugin = mock(Main.class); when(plugin.messages()).thenReturn(messages());
        RewardsService service = mock(RewardsService.class); RewardSettings settings = mock(RewardSettings.class);
        when(plugin.service()).thenReturn(service); when(service.settings()).thenReturn(settings);
        Player player = mock(Player.class); when(player.hasPermission("tokaRewards.use")).thenReturn(true); when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        new Windows(plugin).open(player, new JsonObject());
        var form = ArgumentCaptor.forClass(FormWindow.class); verify(player).showFormWindow(form.capture());
        org.junit.Assert.assertEquals(1, ((cn.nukkit.form.window.FormWindowSimple) form.getValue()).getButtons().size());
        verify(plugin, never()).lookupVote(any(), any());
    }
    private Messages messages() throws Exception { return new Messages(getClass().getClassLoader(), Files.createTempDirectory("rewards-flow"), "zh-TW", ignored -> {}); }

    @Test public void revokingAdminPermissionStopsAnOpenMenu() throws Exception {
        Main plugin = mock(Main.class); when(plugin.messages()).thenReturn(messages());
        Player player = mock(Player.class); when(player.getUniqueId()).thenReturn(UUID.randomUUID()); when(player.hasPermission("tokaRewards.admin")).thenReturn(true);
        Windows windows = new Windows(plugin); windows.admin(player);
        var form = ArgumentCaptor.forClass(FormWindow.class); verify(player).showFormWindow(form.capture());
        when(player.hasPermission("tokaRewards.admin")).thenReturn(false);
        form.getValue().setResponse("0"); windows.handle(new PlayerFormRespondedEvent(player, 0, form.getValue()));
        verify(plugin, never()).getServer();
    }

    @SuppressWarnings("unchecked")
    @Test public void asyncVoteLookupDoesNotOpenARevokedPlayerWindow() throws Exception {
        Main plugin = mock(Main.class); when(plugin.messages()).thenReturn(messages());
        Player player = mock(Player.class); when(player.hasPermission("tokaRewards.use")).thenReturn(true);
        RewardsService service = mock(RewardsService.class); RewardSettings settings = mock(RewardSettings.class);
        when(plugin.service()).thenReturn(service); when(service.settings()).thenReturn(settings); when(settings.dailyEnabled()).thenReturn(true);
        new Windows(plugin).open(player, new JsonObject());
        ArgumentCaptor<Consumer<VoteClient.Snapshot>> done = ArgumentCaptor.forClass(Consumer.class);
        verify(plugin).lookupVote(eq(player), done.capture());
        when(player.hasPermission("tokaRewards.use")).thenReturn(false); done.getValue().accept(VoteClient.Snapshot.unavailable());
        verify(player, never()).showFormWindow(any());
    }

    @Test public void automaticClaimPreferenceRequiresUsePermissionAtWriteTime() throws Exception {
        Main plugin = mock(Main.class, CALLS_REAL_METHODS); var field = Main.class.getDeclaredField("messages"); field.setAccessible(true); field.set(plugin, messages());
        Player player = mock(Player.class); plugin.setAutomatic(player, true);
        verify(player, never()).getUniqueId();
    }
}
