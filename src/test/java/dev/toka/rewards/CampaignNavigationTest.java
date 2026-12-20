package dev.toka.rewards;

import cn.nukkit.Player;
import cn.nukkit.event.player.PlayerFormRespondedEvent;
import cn.nukkit.form.window.FormWindow;
import cn.nukkit.command.data.*;
import cn.nukkit.network.protocol.AvailableCommandsPacket;
import dev.toka.rewards.campaign.Catalog;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class CampaignNavigationTest {
    @Test public void adminCompletionUsesTheShortRouteAndOmitsRemovedOrLegacyRoutes() {
        Player player=mock(Player.class);when(player.hasPermission("tokaRewards.admin")).thenReturn(true);
        var versions=new CommandDataVersions();var version=new CommandData();versions.versions.add(version);
        var old=new CommandOverload();old.input.parameters=new CommandParameter[]{CommandParameter.newEnum("action",new CommandEnum("old",List.of("menu","activityadmin")))};
        version.overloads.put("old",old);
        var data=BundleCommands.prepare(player,versions,new Catalog(Map.of(),Map.of()),(key,args)->key);
        Set<String> words=new HashSet<>();
        data.versions.getFirst().overloads.values().forEach(o->{if(o.input.parameters[0].enumData!=null)words.addAll(o.input.parameters[0].enumData.getValues());});
        assertTrue(words.contains("admin"));assertFalse(words.contains("activityadmin"));assertFalse(words.contains("menu"));assertFalse(words.contains("claim"));
        var packet=new AvailableCommandsPacket();packet.commands=new LinkedHashMap<>();packet.commands.put("reward",data);packet.encode();assertTrue(packet.getBuffer().length>0);
    }
    @Test public void revokedAdminPermissionBlocksAnAlreadyOpenManagementMenu() throws Exception {
        Main plugin = mock(Main.class); Player player = mock(Player.class); when(player.isOnline()).thenReturn(true);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID()); when(player.hasPermission("tokaRewards.admin")).thenReturn(true);
        when(plugin.campaignText(anyString(), any(Object[].class))).thenAnswer(c -> c.getArgument(0));
        Windows windows = new Windows(plugin); when(plugin.bundleWindows()).thenReturn(windows);
        Campaigns campaigns = mock(Campaigns.class, CALLS_REAL_METHODS);
        var field = Campaigns.class.getDeclaredField("plugin"); field.setAccessible(true); field.set(campaigns, plugin);
        List<FormWindow> forms = new ArrayList<>(); when(player.showFormWindow(any())).thenAnswer(c -> { forms.add(c.getArgument(0)); return forms.size(); });
        campaigns.admin(player); assertEquals(1, forms.size()); assertTrue(forms.getFirst().getJSONData().contains("textures/"));
        when(player.hasPermission("tokaRewards.admin")).thenReturn(false);
        forms.getFirst().setResponse("0"); windows.handle(new PlayerFormRespondedEvent(player, 1, forms.getFirst()));
        assertEquals(1, forms.size());
        assertFalse(campaigns.command(player, new String[]{"activityadmin"})); assertEquals(1, forms.size());
    }
    @Test public void completionDoesNotAdvertiseAdminActionsToPlayersAndPacketEncodes() {
        Player player = mock(Player.class); when(player.hasPermission("tokaRewards.use")).thenReturn(true);
        var versions = new CommandDataVersions(); versions.versions.add(new CommandData());
        var data = BundleCommands.prepare(player, versions, new Catalog(Map.of(), Map.of()), (key, args) -> key);
        Set<String> words = new HashSet<>();
        data.versions.getFirst().overloads.values().forEach(o -> { if(o.input.parameters[0].enumData != null) words.addAll(o.input.parameters[0].enumData.getValues()); });
        assertTrue(words.contains("menu")); assertTrue(words.contains("history")); assertTrue(words.contains("checkins")); assertTrue(words.contains("inbox")); assertFalse(words.contains("packgrant")); assertFalse(words.contains("admin")); assertFalse(words.contains("activityadmin"));
        var packet = new AvailableCommandsPacket(); packet.commands = new LinkedHashMap<>(); packet.commands.put("reward", data); packet.encode(); assertTrue(packet.getBuffer().length > 0);
    }
}
