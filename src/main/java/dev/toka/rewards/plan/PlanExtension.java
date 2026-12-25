package dev.toka.rewards.plan;
import com.google.gson.JsonObject;
import com.djrapitops.plan.capability.CapabilityService;
import com.djrapitops.plan.extension.*;
import com.djrapitops.plan.extension.annotation.*;
import com.djrapitops.plan.extension.builder.ExtensionDataBuilder;
import java.util.*;
import java.time.LocalDate;
import java.time.ZoneId;
import com.djrapitops.plan.extension.table.Table;
import com.djrapitops.plan.extension.icon.Icon;
import dev.toka.rewards.core.RewardsService;
import com.djrapitops.plan.extension.icon.Color;
import com.djrapitops.plan.extension.icon.Family;
import java.util.function.Function;

/** Main owns async data loading; Plan providers never wait on storage or request another refresh. */
@PluginInfo(name="tokaRewards",iconName="gift")
public final class PlanExtension implements DataExtension,AutoCloseable {
 public record Summary(String lastDay,long streak,long total,boolean automatic){}
 private final PlanSettings settings;
 private final Function<String,String> text;
 private final LinkedHashMap<UUID,Summary> cache=new LinkedHashMap<>(16,0.75f,true);
 private volatile boolean active=true;
 private volatile Integer pending;
 private volatile RewardsService.Statistics statistics;
 private ExtensionService registered;
 public PlanExtension(PlanSettings settings,Function<String,String> text){this.settings=settings;this.text=text;}
 public boolean register(){
  if(!CapabilityService.getInstance().hasCapability("DATA_EXTENSION_BUILDER_API"))return false;
  ExtensionService service=ExtensionService.getInstance();if(service.register(this).isEmpty())return false;registered=service;return true;
 }
 public synchronized void publish(UUID id,JsonObject profile){
  if(!active)return;
  Summary value=new Summary(profile.get("lastDay").getAsString(),profile.get("streak").getAsLong(),
   profile.get("total").getAsLong(),profile.get("automatic").getAsBoolean());
  cache.put(id,value);
  while(cache.size()>settings.maxSnapshots())cache.remove(cache.keySet().iterator().next());
 }
 public void publishPending(int count){if(active && count>=0)pending=count;}
 public synchronized Summary snapshot(UUID id){
  Summary value=cache.get(id);if(!active || value==null)throw new NotReadyException();return value;
 }
 public int pendingSnapshot(){Integer value=pending;if(!active || value==null)throw new NotReadyException();return value;}
 @Override public CallEvents[] callExtensionMethodsOn(){return new CallEvents[]{CallEvents.PLAYER_JOIN,
  CallEvents.PLAYER_LEAVE,CallEvents.PLAYER_PERIODICAL,CallEvents.SERVER_PERIODICAL,CallEvents.SERVER_EXTENSION_REGISTER};}
 @DataBuilderProvider public ExtensionDataBuilder player(UUID id){
  Summary s=snapshot(id);ExtensionDataBuilder b=newExtensionDataBuilder();
  LocalDate last=s.lastDay().isEmpty()?null:LocalDate.parse(s.lastDay());
  if(settings.streak())b.addValue(Long.class,b.valueBuilder(text.apply("plan.streak")).icon("fire",Family.SOLID,Color.ORANGE).priority(100).showInPlayerTable().buildNumber(s.streak()));
  if(settings.total())b.addValue(Long.class,b.valueBuilder(text.apply("plan.total")).icon("calendar-check",Family.SOLID,Color.GREEN).priority(90).showInPlayerTable().buildNumber(s.total()));
  if(settings.lastDay()&&last!=null)b.addValue(Long.class,b.valueBuilder(text.apply("plan.lastDay")).icon("clock",Family.SOLID,Color.BLUE).priority(80)
   .format(FormatType.DATE_YEAR).buildNumber(last.atTime(12,0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()));
  if(settings.automatic())b.addValue(Boolean.class,b.valueBuilder(text.apply("plan.automatic")).icon("rotate",Family.SOLID,Color.TEAL).priority(70).buildBoolean(s.automatic()));
  return b;
 }
 public void publishStatistics(RewardsService.Statistics value){if(active)statistics=value;}
 @DataBuilderProvider public ExtensionDataBuilder server(){
  ExtensionDataBuilder b=newExtensionDataBuilder();
  if(settings.pending())b.addValue(Long.class,b.valueBuilder(text.apply("plan.pending")).icon("inbox",Family.SOLID,Color.ORANGE).priority(50).buildNumber((long)pendingSnapshot()));
  RewardsService.Statistics value=statistics;
  if(!active||value==null)return b;
  if(settings.daily()&&!value.daily().isEmpty()){
   int today=value.daily().values().iterator().next();
   b.addValue(Long.class,b.valueBuilder(text.apply("plan.today")).icon("calendar-day",Family.SOLID,Color.GREEN).priority(100).buildNumber((long)today));
   Table.Factory table=Table.builder().columnOne(text.apply("plan.column.date"),Icon.called("calendar").build())
    .columnTwo(text.apply("plan.column.count"),Icon.called("users").build());
   value.daily().forEach((date,count)->table.addRow(date.toString(),count));
   b.addTable("daily",table.build(),Color.GREEN);
  }
  if(settings.ranking()&&!value.streaks().isEmpty()){
   Table.Factory table=Table.builder().columnOne(text.apply("plan.column.player"),Icon.called("user").build())
    .columnTwo(text.apply("plan.streak"),Icon.called("fire").build()).columnThree(text.apply("plan.total"),Icon.called("calendar-check").build());
   for(var row:value.streaks())table.addRow(row.name(),row.streak(),row.total());
   b.addTable("streaks",table.build(),Color.ORANGE);
  }
  return b;
 }
 @Override public synchronized void close(){active=false;cache.clear();pending=null;statistics=null;
  if(registered!=null){registered.unregister(this);registered=null;}}
}
