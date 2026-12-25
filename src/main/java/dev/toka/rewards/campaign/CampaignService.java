package dev.toka.rewards.campaign;

import com.google.gson.*;
import dev.toka.storage.DocumentStore;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.function.Consumer;
import java.nio.charset.StandardCharsets;

/** Durable entitlements. Each component has its own delivery state. */
public final class CampaignService implements AutoCloseable {
    public enum Outcome { DONE, WAIT, REVIEW, FULL, OFFLINE, NO_PERMISSION, ECONOMY, PROFILES, SAVE_DISABLED }
    public interface Delivery {
        CompletableFuture<Outcome> deliver(UUID player, String operation, Catalog.Entry entry);
        /** The service closes: what did not start yet ends with WAIT, now and from here on. */
        default void stop() {}
    }
    /** Why there is nothing new to take: not open, already taken, check-ins missing, or the last one waits for an administrator. */
    public enum Refusal { CLOSED, USED, UNMET, REVIEW }
    /** @param row the new reward with its key, or null; then refusal says why */
    public record Taken(JsonObject row, Refusal refusal) {}
    public record InboxPage(List<JsonObject> rows,int page,int pages,int total) {}
    private static final Gson GSON = new Gson();
    private final DocumentStore store;
    private final Clock clock;
    private final Delivery delivery;
    private final Consumer<Throwable> errors;
    private final ThreadPoolExecutor worker;
    private final Set<String> active = ConcurrentHashMap.newKeySet();
    /** Items whose stored state is REVIEW until their delivery ends. */
    private final AtomicInteger uncertain = new AtomicInteger();
    private volatile boolean closing;
    public CampaignService(DocumentStore store, Clock clock, Delivery delivery) {
        this(store,clock,delivery,ignored -> {});
    }
    public CampaignService(DocumentStore store, Clock clock, Delivery delivery, Consumer<Throwable> errors) {
        this.store = store; this.clock = clock; this.delivery = delivery; this.errors=errors;
        worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(256), job -> { Thread t = new Thread(job, "tokaRewards-campaigns"); t.setDaemon(true); return t; }, new ThreadPoolExecutor.AbortPolicy());
    }
    public <T> CompletableFuture<T> work(Callable<T> job) {
        var result = new CompletableFuture<T>();
        try { worker.execute(() -> { try { result.complete(job.call()); } catch (Throwable error) { result.completeExceptionally(error); } }); }
        catch (RejectedExecutionException error) { result.completeExceptionally(error); }
        return result;
    }
    private JsonObject index(UUID player) throws Exception {
        var index=store.load("player-"+player).orElseGet(()->{var row=new JsonObject();row.add("claims",new JsonArray());row.add("pending",new JsonArray());return row;});
        if(!index.has("pending")){
            var pending=new JsonArray();for(var id:index.getAsJsonArray("claims")){var row=load(player,id.getAsString());if(!complete(row))pending.add(id.getAsString());}
            index.add("pending",pending);store.save("player-"+player,index);
        }
        return index;
    }
    private JsonObject load(UUID player,String key) throws Exception {
        var row=store.load(key).orElseThrow();
        if(!row.get("player").getAsString().equals(player.toString()))throw new IllegalArgumentException("Not reward owner");
        return row;
    }
    private boolean complete(JsonObject row){for(var state:row.getAsJsonArray("states"))if(!state.getAsString().equals("DONE"))return false;return true;}
    private void commit(UUID player,String key,JsonObject row)throws Exception{
        if(!complete(row)){store.save(key,row);return;}
        var index=index(player);var ids=new JsonArray();for(var id:index.getAsJsonArray("pending"))if(!id.getAsString().equals(key))ids.add(id);
        index.add("pending",ids);store.saveAll(Map.of(key,row,"player-"+player,index));
    }
    public CompletableFuture<InboxPage> page(UUID player,boolean history,int page,int perPage){
        return work(()->{
            int per=Math.max(1,Math.min(8,perPage));var ids=index(player).getAsJsonArray(history?"claims":"pending");
            int pages=Math.max(1,(ids.size()+per-1)/per),current=Math.max(0,Math.min(page,pages-1));List<JsonObject> rows=new ArrayList<>();
            for(int offset=current*per;offset<Math.min(ids.size(),(current+1)*per);offset++){
                String key=ids.get(ids.size()-1-offset).getAsString();var stored=load(player,key);var row=new JsonObject();
                for(String field:List.of("player","created","source","states"))row.add(field,stored.get(field).deepCopy());
                var pack=new JsonObject();pack.add("id",stored.getAsJsonObject("pack").get("id").deepCopy());pack.add("names",stored.getAsJsonObject("pack").get("names").deepCopy());pack.add("rewards",new JsonArray());
                row.add("pack",pack);row.addProperty("key",key);rows.add(row);
            }
            return new InboxPage(List.copyOf(rows),current,pages,ids.size());
        });
    }
    public CompletableFuture<JsonObject> reward(UUID player,String key){return work(()->{var row=load(player,key).deepCopy();row.addProperty("key",key);return row;});}
    public CompletableFuture<Integer> pendingCount(UUID player){return work(()->index(player).getAsJsonArray("pending").size());}
    /** The rewards a player can still take; one that waits for an administrator is not among them. */
    public CompletableFuture<Integer> claimableCount(UUID player){return work(()->{
        int count=0;for(var id:index(player).getAsJsonArray("pending"))if(load(player,id.getAsString()).getAsJsonArray("states").contains(new JsonPrimitive("WAIT")))count++;
        return count;
    });}
    public CompletableFuture<Integer> used(UUID player, Catalog.Activity activity, ZoneId zone) {
        return work(() -> store.load("limit-" + player + "-" + activity.id() + "-" + activity.bucket(clock.instant(), zone))
                .map(row -> row.get("count").getAsInt()).orElse(0));
    }
    private JsonObject make(UUID player, Catalog.Pack pack, String source) {
        var row = new JsonObject(); row.addProperty("player", player.toString()); row.addProperty("source", source);
        row.addProperty("created", clock.instant().toString()); row.add("pack", GSON.toJsonTree(pack));
        JsonArray states = new JsonArray(); pack.rewards().forEach(e -> states.add("WAIT")); row.add("states", states); return row;
    }
    private void saveNew(UUID player, String key, JsonObject claim, Map<String, JsonObject> extra) throws Exception {
        var index = index(player); var ids = index.getAsJsonArray("claims");
        if (ids.size() >= 10000) throw new IllegalStateException("Reward history limit reached");
        ids.add(key);index.getAsJsonArray("pending").add(key); var batch = new LinkedHashMap<>(extra); batch.put(key, claim); batch.put("player-" + player, index); store.saveAll(batch);
    }
    public CompletableFuture<String> grant(UUID player, Catalog.Pack pack, String operation) {
        if (pack == null || pack.rewards().isEmpty()) return CompletableFuture.failedFuture(new IllegalArgumentException("Empty reward pack"));
        if (operation == null || !operation.matches("[a-zA-Z0-9_-]{1,120}")) return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid operation"));
        return work(() -> {
            String key = "claim-" + UUID.nameUUIDFromBytes((player + ":manual:" + operation).getBytes(StandardCharsets.UTF_8));
            var old = store.load(key);
            if (old.isPresent()) {
                if (!old.get().get("pack").equals(GSON.toJsonTree(pack))) throw new IllegalArgumentException("Operation reused with different pack");
                return key;
            }
            saveNew(player, key, make(player, pack, "manual:" + operation), Map.of()); return key;
        });
    }
    public CompletableFuture<String> claim(UUID player, String activityId, Supplier<Catalog> current, ZoneId zone, long streak, long checkins) {
        Catalog expected = current.get();
        return work(() -> {
            var catalog = current.get(); var activity = catalog.activities().get(activityId);
            if (activity == null || !Objects.equals(activity, expected.activities().get(activityId))
                    || !Objects.equals(catalog.packs().get(activity.pack()), expected.packs().get(activity.pack()))) throw new IllegalStateException("Activity changed");
            var taken = takeNow(player, catalog, activity, zone, streak, checkins);
            if (taken.row() == null) throw new IllegalStateException("Not claimable: " + taken.refusal());
            return taken.row().get("key").getAsString();
        });
    }
    /** Takes the reward of an activity as it is set up now; two calls at once cannot both take the last one. */
    public CompletableFuture<Taken> take(UUID player, String activityId, Supplier<Catalog> current, ZoneId zone, long streak, long checkins) {
        return work(() -> { var catalog = current.get(); return takeNow(player, catalog, catalog.activities().get(activityId), zone, streak, checkins); });
    }
    private Taken takeNow(UUID player, Catalog catalog, Catalog.Activity activity, ZoneId zone, long streak, long checkins) throws Exception {
            Instant now = clock.instant();
            if (activity == null || !activity.active(now)) return new Taken(null, Refusal.CLOSED);
            String counterKey = "limit-" + player + "-" + activity.id() + "-" + activity.bucket(now, zone);
            var counter = store.load(counterKey).orElseGet(JsonObject::new);
            int count = counter.has("count") ? counter.get("count").getAsInt() : 0;
            if (count >= activity.limit()) {
                for (var row : pending(player, activity.id(), "REVIEW"))
                    if (activity.bucket(Instant.parse(row.get("created").getAsString()), zone).equals(activity.bucket(now, zone))) return new Taken(null, Refusal.REVIEW);
                return new Taken(null, Refusal.USED);
            }
            if (streak < activity.streak() || checkins < activity.checkins()) return new Taken(null, Refusal.UNMET);
            counter.addProperty("count", count + 1);
            String key = "claim-" + UUID.randomUUID(); var row = make(player, catalog.packs().get(activity.pack()), activity.id());
            saveNew(player, key, row, Map.of(counterKey, counter));
            var copy = row.deepCopy(); copy.addProperty("key", key); return new Taken(copy, null);
    }
    /** What a player took from an activity but did not get yet, the oldest first, with their keys. */
    public CompletableFuture<List<JsonObject>> waiting(UUID player, String activityId) { return work(() -> pending(player, activityId, "WAIT")); }
    private List<JsonObject> pending(UUID player, String activityId, String state) throws Exception {
        var out = new ArrayList<JsonObject>();
        for (var id : index(player).getAsJsonArray("pending")) {
            var row = load(player, id.getAsString());
            if (!row.get("source").getAsString().equals(activityId) || !row.getAsJsonArray("states").contains(new JsonPrimitive(state))) continue;
            var copy = row.deepCopy(); copy.addProperty("key", id.getAsString()); out.add(copy);
        }
        return out;
    }
    public CompletableFuture<JsonObject> deliver(UUID player, String key) {
        var answer = new CompletableFuture<JsonObject>();
        work(() -> {
            var row = store.load(key).orElseThrow();
            if (!row.get("player").getAsString().equals(player.toString())) throw new IllegalArgumentException("Not reward owner");
            if(complete(row)){answer.complete(row.deepCopy());return null;}
            if (!active.add(key)) throw new IllegalStateException("Delivery already running");
            step(player, key, row, 0, answer); return null;
        }).whenComplete((ignored, error) -> { if (error != null) answer.completeExceptionally(error); });
        return answer;
    }
    private void step(UUID player, String key, JsonObject row, int from, CompletableFuture<JsonObject> answer) throws Exception {
        var states = row.getAsJsonArray("states"); var pack = GSON.fromJson(row.get("pack"), Catalog.Pack.class);
        var reasons = reasons(row);
        int next = from;
        while (next < states.size() && !states.get(next).getAsString().equals("WAIT")) next++;
        if (next == states.size()) { active.remove(key); answer.complete(row.deepCopy()); return; }
        final int part = next; var entry = pack.rewards().get(part);
        boolean item = entry.type().equals("item");
        // Counted before closing is read, so close() either sees it or it does not start.
        if (item) uncertain.incrementAndGet();
        if (closing) {
            if (item) uncertain.decrementAndGet();
            active.remove(key); answer.complete(row.deepCopy()); return;
        }
        if (item) {
            states.set(part, new JsonPrimitive("REVIEW"));
            reasons.set(part,new JsonPrimitive("VERIFY"));
            try { store.save(key, row); } catch (Exception error) { uncertain.decrementAndGet(); active.remove(key); throw error; }
        }
        CompletableFuture<Outcome> future;
        try { future = delivery.deliver(player, key + "-" + part, entry); }
        catch (Throwable error) { future = CompletableFuture.failedFuture(error); }
        future.whenComplete((outcome, failure) -> work(() -> {
            if (failure != null) {
                // Item delivery may have changed inventory. Leave it for explicit administrator review.
                if (!item) states.set(part, new JsonPrimitive("WAIT"));
                reasons.set(part,new JsonPrimitive("ERROR"));
                errors.accept(failure); commit(player,key,row); step(player,key,row,part+1,answer); return null;
            }
            states.set(part, new JsonPrimitive(outcome==Outcome.DONE?"DONE":outcome==Outcome.REVIEW?"REVIEW":"WAIT"));
            reasons.set(part,new JsonPrimitive(outcome==Outcome.DONE?"":outcome==Outcome.REVIEW?"VERIFY":outcome==Outcome.WAIT?"UNKNOWN":outcome.name()));
            commit(player,key,row);
            step(player, key, row, part + 1, answer); return null;
        }).whenComplete((ignored, error) -> { if (item) uncertain.decrementAndGet(); if (error != null) { active.remove(key); answer.completeExceptionally(error); } }));
    }
    public CompletableFuture<Void> resolve(UUID player, String key, int part, boolean delivered) {
        return work(() -> {
            if (active.contains(key)) throw new IllegalStateException("Delivery active");
            var row = store.load(key).orElseThrow();
            if (!row.get("player").getAsString().equals(player.toString())) throw new IllegalArgumentException("Owner mismatch");
            var states = row.getAsJsonArray("states");
            if (part < 0 || part >= states.size() || !states.get(part).getAsString().equals("REVIEW")) throw new IllegalArgumentException("Not awaiting review");
            states.set(part, new JsonPrimitive(delivered ? "DONE" : "WAIT")); reasons(row).set(part,new JsonPrimitive(delivered?"":"RETRY")); commit(player,key,row); return null;
        });
    }
    private JsonArray reasons(JsonObject row) {
        if(!row.has("reasons"))row.add("reasons",new JsonArray());var values=row.getAsJsonArray("reasons");
        while(values.size()<row.getAsJsonArray("states").size())values.add("");return values;
    }
    /** An item on its way goes back to WAIT first; otherwise a reload or restart would leave it for an administrator. */
    @Override public void close() throws Exception {
        closing = true; delivery.stop();
        for (long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10); uncertain.get() > 0 && System.nanoTime() < end; ) Thread.sleep(2);
        worker.shutdown(); if (!worker.awaitTermination(30, TimeUnit.SECONDS)) throw new IllegalStateException("Campaign writer still running"); store.close();
    }
}
