package dev.toka.rewards;
import cn.nukkit.Player;
import dev.toka.rewards.core.RewardsService;
import dev.toka.i18n.Messages;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import java.nio.file.Files;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
public class HelpPagingTest {
 @Test public void completeAdministratorHelpIsPagedWithoutOpeningWindows() throws Exception {
  Main plugin=mock(Main.class,CALLS_REAL_METHODS);
  set(plugin,"messages",new Messages(getClass().getClassLoader(),Files.createTempDirectory("reward-help"),"zh-TW",ignored->{}));
  var service=mock(RewardsService.class);var windows=mock(Windows.class);set(plugin,"service",service);set(plugin,"windows",windows);set(plugin,"campaigns",mock(Campaigns.class));
  Player player=mock(Player.class);when(player.hasPermission(anyString())).thenReturn(true);
  plugin.onCommand(player,null,"reward",new String[]{"help","2"});
  var lines=ArgumentCaptor.forClass(String.class);verify(player,atMost(8)).sendMessage(lines.capture());
  assertEquals(8,lines.getAllValues().size());assertTrue(lines.getAllValues().stream().anyMatch(line->line.contains("2/3")));
  verifyNoInteractions(service,windows);
 }
 private void set(Main plugin,String name,Object value)throws Exception{var f=Main.class.getDeclaredField(name);f.setAccessible(true);f.set(plugin,value);}
}