package dev.toka.rewards.campaign;

import com.google.gson.*;
import dev.toka.storage.DocumentStore;
import org.junit.Test;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class CampaignPagingTest {
    @Test public void aPageOfTenThousandRecordsLoadsOnlyEightRewardsAndDoesNotRetainItemPayloads() throws Exception {
        UUID player=UUID.randomUUID();Map<String,JsonObject> records=new HashMap<>();var index=new JsonObject();var all=new JsonArray();var pending=new JsonArray();
        var pack=new JsonObject();pack.addProperty("id","pack");var names=new JsonObject();names.addProperty("en-US","Pack");pack.add("names",names);
        var rewards=new JsonArray();var item=new JsonObject();item.addProperty("nbt","large-payload");rewards.add(item);pack.add("rewards",rewards);
        for(int i=0;i<10000;i++){
            String key="claim-"+i;all.add(key);if(i>=9995)pending.add(key);var row=new JsonObject();row.addProperty("player",player.toString());row.addProperty("source","event");row.addProperty("created","2027-01-01T00:00:00Z");row.add("pack",pack);
            var states=new JsonArray();states.add(i>=9995?"WAIT":"DONE");row.add("states",states);records.put(key,row);
        }
        index.add("claims",all);index.add("pending",pending);records.put("player-"+player,index);
        DocumentStore store=mock(DocumentStore.class);var reads=new AtomicInteger();when(store.load(anyString())).thenAnswer(c->{reads.incrementAndGet();return Optional.ofNullable(records.get(c.getArgument(0))).map(JsonObject::deepCopy);});
        try(var service=new CampaignService(store,Clock.systemUTC(),(id,op,entry)->CompletableFuture.completedFuture(CampaignService.Outcome.DONE))){
            var page=service.page(player,true,4,8).get(5,TimeUnit.SECONDS);assertEquals(8,page.rows().size());assertEquals(10000,page.total());assertEquals(9,reads.get());
            assertFalse(page.rows().toString().contains("large-payload"));
            reads.set(0);var waiting=service.page(player,false,0,8).get(5,TimeUnit.SECONDS);assertEquals(5,waiting.total());assertEquals(6,reads.get());
            reads.set(0);assertEquals(5,(int)service.pendingCount(player).get(5,TimeUnit.SECONDS));assertEquals(1,reads.get());
        }
    }
}
