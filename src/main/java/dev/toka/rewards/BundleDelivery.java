package dev.toka.rewards;

import cn.nukkit.Player;
import cn.nukkit.item.Item;
import dev.toka.rewards.campaign.*;
import java.util.*;
import java.util.concurrent.*;

final class BundleDelivery implements CampaignService.Delivery {
    private final Main plugin;
    /** Asked for, but not begun on the server thread. */
    private final Set<CompletableFuture<CampaignService.Outcome>> queued = ConcurrentHashMap.newKeySet();
    private volatile boolean stopped;
    BundleDelivery(Main plugin) { this.plugin = plugin; }

    static Item item(Catalog.Entry reward) {
        Item item = Item.fromString(reward.id());
        if (item == null || item.isNull()) throw new IllegalArgumentException("Unknown item: " + reward.id());
        item.setDamage(reward.damage()); item.setCount((int) reward.amount());
        if (!reward.nbt().isEmpty()) {
            byte[] tag = Base64.getDecoder().decode(reward.nbt());
            if (tag.length > 65536) throw new IllegalArgumentException("Item NBT too large");
            item.setCompoundTag(tag);
            if (item.getNamedTag() == null) throw new IllegalArgumentException("Invalid item NBT");
        }
        if (!reward.name().isEmpty()) item.setCustomName(reward.name());
        if (!reward.lore().isEmpty()) item.setLore(reward.lore().toArray(String[]::new));
        return item;
    }
    static Catalog.Entry capture(Item held, int count) {
        if (held == null || held.isNull() || count < 1 || count > 4096) throw new IllegalArgumentException("Hold an item; count must be 1–4096");
        Item item = held.clone(); byte[] tag = item.getCompoundTag();
        if (tag != null && tag.length > 65536) throw new IllegalArgumentException("Item NBT too large");
        String nbt = tag == null || tag.length == 0 ? "" : Base64.getEncoder().encodeToString(tag);
        String name = item.hasCustomName() ? item.getCustomName() : "";
        if (name.length() > 255 || name.chars().anyMatch(Character::isISOControl)) name = "";
        return new Catalog.Entry("item", String.valueOf(item.getId()), count, item.getDamage(), name, List.of(), nbt);
    }

    /** Plans the complete reward against a copy; nothing is dropped when space is insufficient. */
    static Map<Integer, Item> plan(Map<Integer, Item> before, int size, Item reward) {
        Map<Integer, Item> after = new LinkedHashMap<>();
        before.forEach((slot, value) -> after.put(slot, value.clone()));
        int remaining = reward.getCount();
        for (int slot = 0; slot < size && remaining > 0; slot++) {
            Item have = after.get(slot);
            if (have == null || have.isNull() || !have.equals(reward, true, true)) continue;
            int add = Math.min(remaining, Math.max(0, Math.min(have.getMaxStackSize(), reward.getMaxStackSize()) - have.getCount()));
            have.setCount(have.getCount() + add); remaining -= add;
        }
        for (int slot = 0; slot < size && remaining > 0; slot++) {
            Item have = after.get(slot);
            if (have != null && !have.isNull()) continue;
            Item stack = reward.clone(); stack.setCount(Math.min(remaining, stack.getMaxStackSize()));
            after.put(slot, stack); remaining -= stack.getCount();
        }
        return remaining == 0 ? after : null;
    }

    /** Whether the inventory holds what was planned. An empty slot is empty, whatever count the core gives its air. */
    static boolean holds(Map<Integer, Item> planned, int size, java.util.function.IntFunction<Item> actual) {
        for (int slot = 0; slot < size; slot++) {
            Item expected = planned.get(slot), found = actual.apply(slot);
            if (expected == null || expected.isNull() ? !found.isNull() : !expected.equalsExact(found)) return false;
        }
        return true;
    }

    @Override public void stop() { stopped = true; for (var one : List.copyOf(queued)) giveUp(one); }

    /** Nothing was handed over yet, so the reward simply stays. */
    private void giveUp(CompletableFuture<CampaignService.Outcome> one) { if (queued.remove(one)) one.complete(CampaignService.Outcome.WAIT); }

    @Override public CompletableFuture<CampaignService.Outcome> deliver(UUID uuid, String operation, Catalog.Entry reward) {
        var result = new CompletableFuture<CampaignService.Outcome>();
        queued.add(result);
        if (stopped || !plugin.isEnabled()) { giveUp(result); return result; }
        Runnable task = () -> {
            if (!queued.remove(result)) return;
            try {
                if (!plugin.isEnabled()) { result.complete(CampaignService.Outcome.WAIT); return; }
                Player player = plugin.getServer().getPlayer(uuid).orElse(null);
                if (player == null || !player.isOnline()) { result.complete(CampaignService.Outcome.OFFLINE); return; }
                if (!player.hasPermission("tokaRewards.use")) { result.complete(CampaignService.Outcome.NO_PERMISSION); return; }
                switch (reward.type()) {
                    case "currency" -> Payments.deposit(uuid, reward.id(), reward.amount(), "bundle:" + operation)
                            .whenComplete((paid, error) -> { if (error != null) result.completeExceptionally(error); else result.complete(Boolean.TRUE.equals(paid) ? CampaignService.Outcome.DONE : CampaignService.Outcome.ECONOMY); });
                    case "title" -> {
                        var profiles = plugin.getServer().getPluginManager().getPlugin("tokaProfiles");
                        if (profiles == null || !profiles.isEnabled()) { result.complete(CampaignService.Outcome.PROFILES); return; }
                        Object answer = profiles.getClass().getMethod("grantCollectedTitle", UUID.class, String.class, String.class).invoke(profiles, uuid, reward.id(), reward.name());
                        if (!(answer instanceof CompletionStage<?> stage)) { result.complete(CampaignService.Outcome.PROFILES); return; }
                        stage.whenComplete((done, error) -> { if (error != null) result.completeExceptionally(error); else result.complete(Boolean.TRUE.equals(done) ? CampaignService.Outcome.DONE : CampaignService.Outcome.PROFILES); });
                    }
                    case "item" -> {
                        if (!plugin.getServer().shouldSavePlayerData()) { result.complete(CampaignService.Outcome.SAVE_DISABLED); return; }
                        Item item = item(reward); item.setCount((int) reward.amountFor(operation)); var inventory = player.getInventory();
                        var after = plan(inventory.getContents(), inventory.getSize(), item);
                        if (after == null) { result.complete(CampaignService.Outcome.FULL); return; }
                        inventory.setContents(after);
                        if (!holds(after, inventory.getSize(), inventory::getItem)) { result.complete(CampaignService.Outcome.REVIEW); return; }
                        player.namedTag.putString("tokaRewardsDelivery", operation);
                        player.save(false);
                        var saved = plugin.getServer().getOfflinePlayerData(uuid, false);
                        result.complete(saved(player.namedTag, saved, operation) ? CampaignService.Outcome.DONE : CampaignService.Outcome.REVIEW);
                    }
                    default -> result.completeExceptionally(new IllegalArgumentException("Unknown reward type"));
                }
            } catch (Throwable error) { result.completeExceptionally(error); }
        };
        try { plugin.getServer().getScheduler().scheduleTask(plugin, task); }
        catch (RuntimeException refused) { giveUp(result); }
        return result;
    }
    static boolean saved(cn.nukkit.nbt.tag.CompoundTag expected, cn.nukkit.nbt.tag.CompoundTag saved, String operation) {
        return saved != null && operation.equals(saved.getString("tokaRewardsDelivery")) && expected.getList("Inventory").equals(saved.getList("Inventory"));
    }
}
