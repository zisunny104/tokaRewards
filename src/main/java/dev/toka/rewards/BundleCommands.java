package dev.toka.rewards;

import cn.nukkit.Player;
import cn.nukkit.command.data.*;
import dev.toka.rewards.campaign.Catalog;
import java.util.*;
import java.util.function.BiFunction;

final class BundleCommands {
    private BundleCommands() {}
    static CommandDataVersions prepare(Player player, CommandDataVersions data, Catalog catalog, BiFunction<String,Object[],String> text) {
        if (data == null) return null;
        boolean use = player.hasPermission("tokaRewards.use"), admin = player.hasPermission("tokaRewards.admin");
        Set<String> words = new LinkedHashSet<>(); words.add("help");
        if (use) words.addAll(List.of("menu", "status", "claim", "auto"));
        if (admin) words.addAll(List.of("admin", "retry", "reload", "grant", "sponsor", "plan"));
        if (catalog != null) {
            if (use) words.addAll(List.of("history", "checkins", "activities", "activity", "inbox", "claimpack"));
            if (admin) words.addAll(List.of("packgrant", "packitem", "review"));
        }
        for (CommandData version : data.versions) {
            Map<String, CommandOverload> fresh = new LinkedHashMap<>();
            version.overloads.forEach((key, overload) -> {
                var parameters = overload.input.parameters;
                if (parameters.length == 0 || parameters[0].enumData == null) return;
                var permitted = parameters[0].enumData.getValues().stream().filter(words::contains).toList();
                if (permitted.isEmpty()) return;
                var copy = new CommandOverload(); copy.input.parameters = parameters.clone();
                copy.input.parameters[0] = choices(parameters[0].name, permitted, parameters[0].optional); fresh.put(key, copy);
            });
            add(fresh, choices(text.apply("campaign.action", new Object[0]), List.copyOf(words), true));
            if (catalog != null && use) {
                var ids = catalog.activities().values().stream().filter(a -> a.enabled() && (a.permission().isEmpty() || player.hasPermission(a.permission())))
                        .map(Catalog.Activity::id).sorted().toList();
                if (!ids.isEmpty()) add(fresh, action("activity"), choices("ID", ids, false));
                add(fresh, action("activity"), string("ID")); add(fresh, action("claimpack"), string("ID"));
            }
            if (catalog != null && admin) {
                var allPacks=catalog.packs().keySet().stream().sorted().toList();
                var packs = catalog.packs().values().stream().filter(pack->!pack.rewards().isEmpty()).map(Catalog.Pack::id).sorted().toList();
                add(fresh, action("packgrant"), string("UUID"), packs.isEmpty() ? string("ID") : choices("ID", packs, false), string(text.apply("campaign.operation", new Object[0])));
                add(fresh, action("review"), CommandParameter.newType("UUID", true, CommandParamType.STRING));
                add(fresh, action("packitem"), string("ID"), CommandParameter.newType(text.apply("campaign.itemCount", new Object[0]), true, CommandParamType.INT));
                if (!allPacks.isEmpty()) add(fresh, action("packitem"), choices("ID", allPacks, false), CommandParameter.newType(text.apply("campaign.itemCount", new Object[0]), true, CommandParamType.INT));
            }
            version.overloads = fresh;
        }
        return data;
    }
    private static CommandParameter choices(String name, List<String> values, boolean optional) {
        String key = UUID.nameUUIDFromBytes(String.join("\0", values).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        return CommandParameter.newEnum(name, optional, new CommandEnum("TokaReward_" + key, values));
    }
    private static CommandParameter action(String value) { return choices("action", List.of(value), false); }
    private static CommandParameter string(String name) { return CommandParameter.newType(name, false, CommandParamType.STRING); }
    private static void add(Map<String, CommandOverload> map, CommandParameter... parameters) {
        var overload = new CommandOverload(); overload.input.parameters = parameters; map.put("bundle" + map.size(), overload);
    }
}
