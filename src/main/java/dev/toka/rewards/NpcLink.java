package dev.toka.rewards;

import cn.nukkit.Player;
import cn.nukkit.event.EventHandler;
import cn.nukkit.event.Listener;
import cn.nukkit.event.plugin.PluginEnableEvent;
import cn.nukkit.plugin.Plugin;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.Supplier;

/** Offers rewards to the roles of tokaNPC, reached by reflection; without tokaNPC nothing happens. */
final class NpcLink implements Listener {
    private static final String NPC = "tokaNPC", ACTIVITY = "activity";
    private static final CompletionStage<Map<String, String>> DONE = CompletableFuture.completedFuture(Map.of("result", "done"));
    private final Main plugin;
    private final Supplier<Campaigns> campaigns;

    NpcLink(Main plugin, Supplier<Campaigns> campaigns) {
        this.plugin = plugin;
        this.campaigns = campaigns;
    }

    /** tokaNPC may start after this plugin; it drops the actions itself when this one stops. */
    @EventHandler public void onPluginEnable(PluginEnableEvent event) {
        if (event.getPlugin().getName().equals(NPC)) plugin.getServer().getScheduler().scheduleTask(plugin, this::register);
    }

    void register() {
        Plugin npc = plugin.getServer().getPluginManager().getPlugin(NPC);
        if (npc == null || !npc.isEnabled()) return;
        try {
            register(Class.forName("dev.toka.npc.Main", true, npc.getClass().getClassLoader()));
        } catch (ReflectiveOperationException | LinkageError error) {
            Throwable cause = error.getCause() == null ? error : error.getCause();
            plugin.getLogger().warning(NPC + ": " + cause);
        }
    }

    void register(Class<?> api) throws ReflectiveOperationException {
        String[] activity = {ACTIVITY};
        BiPredicate<Player, Map<String, String>> open = (player, args) -> campaigns.get() != null && campaigns.get().open(player, args.get(ACTIVITY));
        offer(api, "claim", activity, open, (player, args) -> handOut(player, args.get(ACTIVITY)));
        // The other two only open a window: that is all there is to wait for.
        offer(api, "activity", activity, open, (player, args) -> {
            campaigns.get().activity(player, args.get(ACTIVITY), false);
            return DONE;
        });
        offer(api, "menu", new String[0], (player, args) -> campaigns.get() != null && player.hasPermission("tokaRewards.use"), (player, args) -> {
            campaigns.get().home(player);
            return DONE;
        });
        Function<Map<String, String>, String> known = args -> campaigns.get() == null || campaigns.get().exists(args.get(ACTIVITY)) ? null
                : plugin.campaignText("campaign.npc.unknown", args.get(ACTIVITY));
        var check = api.getMethod("registerActionCheck", Plugin.class, String.class, Function.class);
        for (String id : new String[]{"claim", "activity"}) check.invoke(null, plugin, "rewards." + id, known);
    }

    /** A role with this action is clicked even while activities are not available. */
    private CompletionStage<Map<String, String>> handOut(Player player, String activity) {
        return campaigns.get() == null ? CompletableFuture.completedFuture(Map.of("result", "failed")) : campaigns.get().handOut(player, activity);
    }

    private void offer(Class<?> api, String id, String[] required, BiPredicate<Player, Map<String, String>> available,
                       BiFunction<Player, Map<String, String>, CompletionStage<Map<String, String>>> run) throws ReflectiveOperationException {
        api.getMethod("registerAction", Plugin.class, String.class, String.class, String.class, String[].class, String[].class, BiPredicate.class, BiFunction.class)
                .invoke(null, plugin, "rewards." + id, plugin.campaignText("campaign.npc." + id + ".name"), plugin.campaignText("campaign.npc." + id + ".text"),
                        required, new String[0], available, run);
    }
}
