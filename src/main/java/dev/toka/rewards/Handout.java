package dev.toka.rewards;

import cn.nukkit.Player;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import dev.toka.rewards.campaign.CampaignService;
import dev.toka.rewards.campaign.Catalog;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Gives the reward of an activity in one go, for a role that is clicked: no window and no message, only a result to talk about.
 * What did not fit the last time comes first; the storage keeps it, so neither a full inventory nor a restart loses anything.
 */
final class Handout {
    private static final Gson GSON = new Gson();
    private static final long PATIENCE = 30;
    private final Main plugin;
    private final Supplier<Catalog> catalog;
    private final CampaignService service;
    private final Clock clock;
    private final Set<UUID> running = ConcurrentHashMap.newKeySet();

    Handout(Main plugin, Supplier<Catalog> catalog, CampaignService service, Clock clock) {
        this.plugin = plugin;
        this.catalog = catalog;
        this.service = service;
        this.clock = clock;
    }

    /** What one click brought: rewards as they were before and after it. */
    private static final class Report {
        final String language;
        final Map<String, Long> given = new LinkedHashMap<>(), left = new LinkedHashMap<>();
        boolean full = true, review;
        int slots;

        Report(String language) { this.language = language; }

        void add(JsonObject before, JsonObject after) {
            var pack = GSON.fromJson(after.get("pack"), Catalog.Pack.class);
            for (int part = 0; part < pack.rewards().size(); part++) {
                if (!state(before, part).equals("WAIT")) continue;
                var entry = pack.rewards().get(part);
                long amount = entry.amountFor(before.get("key").getAsString() + "-" + part);
                switch (state(after, part)) {
                    case "DONE" -> given.merge(name(pack, entry), amount, Long::sum);
                    case "REVIEW" -> review = true;
                    default -> {
                        left.merge(name(pack, entry), amount, Long::sum);
                        if (!after.has("reasons") || !after.getAsJsonArray("reasons").get(part).getAsString().equals("FULL")) full = false;
                        else slots += (int) Math.ceilDiv(amount, Math.max(1, BundleDelivery.item(entry).getMaxStackSize()));
                    }
                }
            }
        }

        private static String state(JsonObject row, int part) { return row.getAsJsonArray("states").get(part).getAsString(); }

        /** A marked currency is written out later, because its name stands with the amount. */
        private String name(Catalog.Pack pack, Catalog.Entry entry) {
            if (entry.type().equals("currency")) return "\0" + entry.id();
            if (!entry.name().isEmpty()) return entry.name();
            String only = pack.name(language);
            if (pack.rewards().size() == 1 && !only.equals(pack.id())) return only;
            return BundleDelivery.item(entry).getName();
        }

        private static String list(Map<String, Long> things) {
            var out = new ArrayList<String>();
            things.forEach((name, amount) -> out.add(name.startsWith("\0") ? Payments.format(name.substring(1), amount) : amount == 1 ? name : name + " ×" + amount));
            return String.join("、", out);
        }

        boolean finished() { return left.isEmpty() && !review; }

        Map<String, String> result() {
            var out = new LinkedHashMap<String, String>();
            out.put("result", review ? "review" : left.isEmpty() ? "done" : !full ? "kept" : given.isEmpty() ? "full" : "partial");
            if (!given.isEmpty()) out.put("items", list(given));
            if (!left.isEmpty()) out.put("left", list(left));
            if (slots > 0) out.put("slots", String.valueOf(slots));
            var one = given.isEmpty() ? left : given;
            if (one.size() == 1) {
                var entry = one.entrySet().iterator().next();
                if (!entry.getKey().startsWith("\0")) out.put("item", entry.getKey());
                out.put("amount", String.valueOf(entry.getValue()));
            }
            return out;
        }
    }

    /**
     * @return the result for tokaNPC: done, used, full, partial, kept, review, unmet, closed or failed, with its values;
     *         null while the last call for this player still runs
     */
    CompletableFuture<Map<String, String>> give(Player player, String id) {
        UUID uuid = player.getUniqueId();
        if (!player.hasPermission("tokaRewards.use")) return CompletableFuture.completedFuture(Map.of("result", "closed"));
        if (!running.add(uuid)) return CompletableFuture.completedFuture(null);
        var activity = catalog.get().activities().get(id);
        boolean may = activity != null && (activity.permission().isEmpty() || player.hasPermission(activity.permission()));
        var report = new Report(plugin.getConfig().getString("language", "zh-TW"));
        return service.waiting(uuid, id).thenCompose(rows -> deliver(uuid, rows, 0, report))
                .thenCompose(ignored -> report.finished() ? fresh(uuid, id, may, report) : CompletableFuture.completedFuture(report.result()))
                .orTimeout(PATIENCE, TimeUnit.SECONDS)
                .exceptionally(failure -> {
                    warn(failure);
                    return report.given.isEmpty() ? Map.of("result", "failed") : report.result();
                })
                .whenComplete((result, failure) -> running.remove(uuid));
    }

    private CompletableFuture<Void> deliver(UUID player, List<JsonObject> rows, int index, Report report) {
        if (index == rows.size()) return CompletableFuture.completedFuture(null);
        var before = rows.get(index);
        return service.deliver(player, before.get("key").getAsString()).thenCompose(after -> {
            report.add(before, after);
            return deliver(player, rows, index + 1, report);
        });
    }

    /** A new claim. When an earlier reward was just handed over, a refusal does not matter any more. */
    private CompletableFuture<Map<String, String>> fresh(UUID player, String id, boolean may, Report report) {
        ZoneId zone = plugin.rewardsService().settings().zone();
        if (!may) return CompletableFuture.completedFuture(report.given.isEmpty() ? Map.of("result", "closed") : report.result());
        return plugin.rewardsService().profile(player).thenCompose(profile -> {
            long streak = Campaigns.currentStreak(profile, LocalDate.ofInstant(clock.instant(), zone)), total = profile.get("total").getAsLong();
            return service.take(player, id, catalog, zone, streak, total).thenCompose(taken -> {
                if (taken.row() != null) return deliver(player, List.of(taken.row()), 0, report).thenApply(ignored -> report.result());
                return CompletableFuture.completedFuture(report.given.isEmpty() ? refused(taken.refusal(), id, zone, streak) : report.result());
            });
        });
    }

    private Map<String, String> refused(CampaignService.Refusal refusal, String id, ZoneId zone, long streak) {
        var out = new LinkedHashMap<String, String>();
        out.put("result", refusal.name().toLowerCase(Locale.ROOT));
        var activity = catalog.get().activities().get(id);
        if (activity == null) return out;
        Instant now = clock.instant(), next = null;
        if (refusal == CampaignService.Refusal.CLOSED && activity.enabled() && now.isBefore(activity.start())) next = activity.start();
        if (refusal == CampaignService.Refusal.USED && activity.period().equals("daily"))
            next = LocalDate.ofInstant(now, zone).plusDays(1).atStartOfDay(zone).toInstant();
        if (next != null && !activity.ended(next)) out.put("next", next.toString());
        if (refusal == CampaignService.Refusal.UNMET) out.put("reason", streak < activity.streak()
                ? plugin.campaignText("campaign.npc.streak", activity.streak()) : plugin.campaignText("campaign.npc.checkins", activity.checkins()));
        return out;
    }

    private void warn(Throwable failure) {
        Throwable cause = failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure;
        plugin.getLogger().warning(plugin.campaignText("campaign.logFailed", cause.getClass().getSimpleName() + ": " + cause.getMessage()));
    }
}
