package dev.toka.rewards;

import cn.nukkit.Player;
import cn.nukkit.command.CommandSender;
import cn.nukkit.form.element.*;
import cn.nukkit.form.response.*;
import cn.nukkit.form.window.*;
import com.google.gson.*;
import dev.toka.rewards.campaign.*;
import dev.toka.storage.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;

final class Campaigns implements AutoCloseable {
    private final Main plugin;
    private final CatalogStore catalog;
    private final CampaignService service;
    private record Button(String label, String icon, Runnable action) {
        Button(String label, Runnable action) { this(label,"textures/items/book_written",action); }
    }
    Campaigns(Main plugin) throws Exception {
        this.plugin = plugin;
        plugin.saveResource("packs.yml", false); plugin.saveResource("activities.yml", false);
        catalog = new CatalogStore(plugin.getDataFolder().toPath(), next -> next.packs().values().forEach(pack -> pack.rewards().stream()
                .filter(entry -> entry.type().equals("item")).forEach(BundleDelivery::item)));
        Backend backend = Backend.valueOf(plugin.getConfig().getString("storage.backend").toUpperCase(Locale.ROOT));
        service = new CampaignService(DocumentStore.open(new StoreConfig(backend,
                plugin.getDataFolder().toPath().resolve("storage").resolve(backend.name().toLowerCase(Locale.ROOT)).resolve("campaigns"), 1)), Clock.systemUTC(), new BundleDelivery(plugin),error -> plugin.getLogger().warning(t("logFailed",error.getMessage())));
    }
    private String t(String key, Object... args) { return plugin.campaignText("campaign." + key, args); }
    private String language() { return plugin.getConfig().getString("language", "zh-TW"); }
    private boolean allowed(CommandSender sender, boolean admin) {
        if (sender.hasPermission(admin ? "tokaRewards.admin" : "tokaRewards.use")) return true;
        sender.sendMessage(t("denied")); return false;
    }
    private boolean allowed(Player player, boolean admin) { return player.isOnline() && allowed((CommandSender) player, admin); }
    private void later(Runnable action) { if (plugin.isEnabled()) plugin.getServer().getScheduler().scheduleTask(plugin, () -> { if (plugin.isEnabled()) action.run(); }); }
    private void fail(CommandSender sender, Throwable error) { sender.sendMessage(t("failed")); plugin.getLogger().warning(t("logFailed", error.getClass().getSimpleName() + ": " + error.getMessage())); }
    private <T> void finish(Player player, boolean admin, CompletableFuture<T> future, Consumer<T> done) {
        future.whenComplete((value, error) -> later(() -> { if (!allowed(player, admin)) return; if (error != null) fail(player, error); else done.accept(value); }));
    }
    /** The same for work somebody waits for: the result is false when it failed or the player left. */
    private <T> void finish(Player player, CompletableFuture<T> future, CompletableFuture<Boolean> result, Consumer<T> done) {
        future.whenComplete((value, error) -> later(() -> {
            if (!allowed(player, false)) result.complete(false);
            else if (error != null) { fail(player, error); result.complete(false); }
            else done.accept(value);
        }));
    }
    private Button b(String key, Runnable action) {
        String icon = switch(key) {
            case "back", "previous" -> "textures/ui/arrow_left";
            case "next" -> "textures/ui/arrow_right";
            case "remove", "close", "cancel" -> "textures/ui/cancel";
            case "capture", "add", "create", "createPack" -> "textures/ui/color_plus";
            case "titles" -> "textures/items/name_tag";
            case "grant", "claim", "daily" -> "textures/items/gold_ingot";
            case "packs", "inbox" -> "textures/blocks/chest_front";
            default -> "textures/ui/settings_glyph_color_2x";
        };
        return new Button(t(key),icon,action);
    }
    private void menu(Player player, boolean admin, String title, String body, List<Button> buttons) {
        if (!allowed(player, admin)) return;
        var window = new FormWindowSimple(title, body);
        buttons.forEach(button -> window.addButton(button.icon()==null ? new ElementButton(button.label()) : new ElementButton(button.label(),new ElementButtonImageData("path",button.icon()))));
        plugin.bundleWindows().show(player, window, event -> {
            if (!allowed(player, admin) || event.wasClosed() || !(event.getResponse() instanceof FormResponseSimple response)) return;
            int choice = response.getClickedButtonId();
            if (choice >= 0 && choice < buttons.size()) buttons.get(choice).action().run();
        });
    }
    private void page(Player player, boolean admin, String title, String body, List<Button> entries, int page, Runnable back) {
        int pages = Math.max(1, (entries.size() + 7) / 8), current = Math.max(0, Math.min(page, pages - 1));
        List<Button> buttons = new ArrayList<>(); buttons.add(b("back", back));
        buttons.addAll(entries.subList(current * 8, Math.min(entries.size(), (current + 1) * 8)));
        if (current > 0) buttons.add(b("previous", () -> page(player, admin, title, body, entries, current - 1, back)));
        if (current + 1 < pages) buttons.add(b("next", () -> page(player, admin, title, body, entries, current + 1, back)));
        menu(player, admin, title + " (" + (current + 1) + "/" + pages + ")", body, buttons);
    }
    private void confirm(Player player, boolean admin, String body, Runnable yes, Runnable no) {
        if (!allowed(player, admin)) return;
        var window = new FormWindowModal(t("confirm"), body, t("accept"), t("cancel"));
        plugin.bundleWindows().show(player, window, event -> {
            if (!allowed(player, admin)) return;
            if (!event.wasClosed() && event.getResponse() instanceof FormResponseModal response && response.getClickedButtonId() == 0) yes.run(); else no.run();
        });
    }
    private void custom(Player player, boolean admin, FormWindowCustom window, Consumer<FormResponseCustom> answer, Runnable back) {
        if (!allowed(player, admin)) return;
        plugin.bundleWindows().show(player, window, event -> {
            if (!allowed(player, admin)) return;
            if (event.wasClosed() || !(event.getResponse() instanceof FormResponseCustom response)) back.run(); else answer.accept(response);
        });
    }
    void home(Player player) {
        if (!allowed(player, false)) return;
        List<Button> buttons = new ArrayList<>();
            buttons.add(b("daily", () -> plugin.getServer().dispatchCommand(player, "reward status")));
            buttons.add(b("activities", () -> activities(player, false)));
            buttons.add(b("inbox", () -> inbox(player, player.getUniqueId(), false, false)));
            buttons.add(b("rewardHistory", () -> inbox(player, player.getUniqueId(), false, true)));
            buttons.add(b("checkinHistory", () -> checkins(player, YearMonth.now(plugin.rewardsService().settings().zone()), 0)));
            var profiles = plugin.getServer().getPluginManager().getPlugin("tokaProfiles");
            if (profiles != null && profiles.isEnabled() && player.hasPermission("tokaProfiles.self") && player.hasPermission("tokaProfiles.title.collection"))
                buttons.add(b("titles", () -> plugin.getServer().dispatchCommand(player, "profile collection")));
        if (player.hasPermission("tokaRewards.admin")) buttons.add(b("management", () -> plugin.bundleWindows().admin(player)));
        buttons.add(b("close", () -> {})); menu(player, false, t("title"), "", buttons);
    }
    private void checkins(Player player, YearMonth month, int requestedPage) {
        if (!allowed(player, false)) return;
        finish(player, false, plugin.rewardsService().checkins(player.getUniqueId(), month), rows -> {
            int pages = Math.max(1, (rows.size() + 7) / 8), current = Math.max(0, Math.min(requestedPage, pages - 1));
            List<Button> buttons = new ArrayList<>();
            buttons.add(b("back", () -> home(player)));
            if (month.isAfter(YearMonth.of(1970, 1)))
                buttons.add(new Button(t("previous") + " " + month.minusMonths(1), "textures/ui/arrow_left", () -> checkins(player, month.minusMonths(1), 0)));
            if (month.isBefore(YearMonth.now(plugin.rewardsService().settings().zone())))
                buttons.add(new Button(t("next") + " " + month.plusMonths(1), "textures/ui/arrow_right", () -> checkins(player, month.plusMonths(1), 0)));
            for (var row : rows.subList(current * 8, Math.min(rows.size(), (current + 1) * 8))) {
                String state = t("state." + (row.state().equals("PAID") ? "DONE" : "WAIT"));
                buttons.add(new Button(row.date() + "\n" + row.amount() + " " + row.currency() + " · " + state,
                        "textures/items/book_written", () -> checkins(player, month, current)));
            }
            if (current > 0) buttons.add(b("previous", () -> checkins(player, month, current - 1)));
            if (current + 1 < pages) buttons.add(b("next", () -> checkins(player, month, current + 1)));
            menu(player, false, t("checkinHistory") + " " + month + " " + (current + 1) + "/" + pages,
                    rows.isEmpty() ? t("empty") : "", buttons);
        });
    }
    private String summary(Catalog.Pack pack) {
        StringJoiner lines = new StringJoiner("\n");
        for (var reward : pack.rewards()) lines.add(entryLabel(reward));
        return lines.toString();
    }
    private boolean may(Player player, Catalog.Activity activity) { return activity.permission().isEmpty() || player.hasPermission(activity.permission()); }
    private void activities(Player player, boolean admin) {
        if (!allowed(player, admin)) return;
        List<Button> entries = new ArrayList<>();
        catalog.catalog().activities().values().stream().sorted(Comparator.comparing(Catalog.Activity::id))
                .filter(activity -> admin || (activity.enabled() && may(player, activity)))
                .forEach(activity -> entries.add(new Button(activity.name(language()) + " [" + activity.id() + "]", () -> activity(player, activity.id(), admin))));
        page(player, admin, t(admin ? "manageActivities" : "activities"), entries.isEmpty() ? t("empty") : "", entries, 0, () -> { if (admin) admin(player); else home(player); });
    }
    /** Whether the activity can be claimed from now, leaving out how often and the check-ins: those need the storage. */
    boolean open(Player player, String id) {
        var activity = catalog.catalog().activities().get(id);
        return player.hasPermission("tokaRewards.use") && activity != null && may(player, activity) && activity.active(Instant.now());
    }
    boolean exists(String id) { return catalog.catalog().activities().containsKey(id); }
    void activity(Player player, String id, boolean admin) {
        if (!allowed(player, admin)) return;
        var activity = catalog.catalog().activities().get(id);
        if (activity == null || (!admin && (!activity.enabled() || !may(player, activity)))) { player.sendMessage(t("unavailable")); activities(player, admin); return; }
        if (!admin) {
            var progress = plugin.rewardsService().profile(player.getUniqueId()).thenCombine(service.used(player.getUniqueId(), activity, plugin.rewardsService().settings().zone()),
                    (profile, count) -> Map.entry(profile, count));
            finish(player, false, progress, result -> {
                if (!Objects.equals(catalog.catalog().activities().get(id), activity) || !may(player, activity)) { player.sendMessage(t("changed")); return; }
                renderActivity(player, activity, false, result.getValue(), currentStreak(result.getKey()), result.getKey().get("total").getAsLong());
            });
            return;
        }
        renderActivity(player, activity, true, 0, 0, 0);
    }
    private void renderActivity(Player player, Catalog.Activity activity, boolean admin, int used, long streak, long total) {
        String id = activity.id();
        var pack = catalog.catalog().packs().get(activity.pack());
        String body = t("activityBody", activity.id(), activity.start(), activity.end() == null ? t("noEnd") : activity.end(), t("period." + activity.period()), activity.limit(), activity.streak(), activity.checkins()) + "\n\n" + t("packCount",pack.rewards().size());
        String activityState=!activity.enabled()?"disabled":Instant.now().isBefore(activity.start())?"notStarted":activity.ended(Instant.now())?"ended":"open";
        body+="\n"+t("activityState."+activityState);
        List<Button> buttons = new ArrayList<>(); buttons.add(b("back", () -> activities(player, admin)));
        buttons.add(b("preview",()->previewPack(player,pack,admin,()->activity(player,id,admin))));
        if (admin) {
            buttons.add(b("edit", () -> editActivity(player, activity)));
            buttons.add(b("remove", () -> confirm(player,true,t("removeActivity"),()->finish(player,true,service.work(()->{catalog.removeActivity(activity);return null;}),done->{plugin.getLogger().info(t("auditRemove",player.getName(),id));plugin.refreshBundleCommands();activities(player,true);}),()->activity(player,id,true))));
        }
        else if (activity.active(Instant.now()) && used < activity.limit() && streak >= activity.streak() && total >= activity.checkins()) buttons.add(b("claim", () -> claim(player, id)));
        else if(activity.active(Instant.now())) body += "\n" + t("requirements");
        if (!admin) body += "\n\n" + t("progress", used, activity.limit(), streak, total);
        menu(player, admin, activity.name(language()), body, buttons);
    }
    private void previewPack(Player player,Catalog.Pack pack,boolean admin,Runnable back){
        List<Button> entries=new ArrayList<>();
        for(var reward:pack.rewards())entries.add(new Button(entryLabel(reward),entryIcon(reward),()->menu(player,admin,t("entries"),entryLabel(reward),List.of(b("back",()->previewPack(player,pack,admin,back))))));
        page(player,admin,pack.name(language()),t("packCount",pack.rewards().size()),entries,0,back);
    }
    /**
     * Asks for confirmation and gives the reward; says why when it cannot be claimed.
     *
     * @return true once the claim is recorded, also when a part of it waits in the inbox; false when it was refused or failed;
     *         null when the player did not confirm
     */
    CompletableFuture<Boolean> claim(Player player, String id) {
        var claimed = new CompletableFuture<Boolean>();
        if (!allowed(player, false)) { claimed.complete(false); return claimed; }
        if (!open(player, id)) { player.sendMessage(t("unavailable")); claimed.complete(false); return claimed; }
        var activity = catalog.catalog().activities().get(id);
        var progress = plugin.rewardsService().profile(player.getUniqueId()).thenCombine(service.used(player.getUniqueId(), activity, plugin.rewardsService().settings().zone()), Map::entry);
        finish(player, progress, claimed, result -> {
            if (!Objects.equals(activity, catalog.catalog().activities().get(id))) { player.sendMessage(t("changed")); claimed.complete(false); return; }
            var profile = result.getKey();
            if (result.getValue() >= activity.limit() || currentStreak(profile) < activity.streak() || profile.get("total").getAsLong() < activity.checkins()) { player.sendMessage(t("requirements")); claimed.complete(false); return; }
            var reviewedPack = catalog.catalog().packs().get(activity.pack());
            confirm(player, false, summary(reviewedPack), () -> {
                var current = catalog.catalog().activities().get(id);
                if (!Objects.equals(activity, current) || !Objects.equals(reviewedPack, catalog.catalog().packs().get(activity.pack())) || !may(player, activity)) { player.sendMessage(t("changed")); claimed.complete(false); return; }
                finish(player, service.claim(player.getUniqueId(), id, catalog::catalog, plugin.rewardsService().settings().zone(), currentStreak(profile), profile.get("total").getAsLong()), claimed,
                        key -> deliver(player, key, claimed));
            }, () -> { claimed.complete(null); activity(player, id, false); });
        });
        return claimed;
    }
    private void deliver(Player player, String key) { deliver(player, key, new CompletableFuture<>()); }
    private void deliver(Player player, String key, CompletableFuture<Boolean> delivered) {
        if (!allowed(player, false)) { delivered.complete(false); return; }
        finish(player, service.deliver(player.getUniqueId(), key), delivered, row -> {
            boolean pending = false, review = false;
            for (var state : row.getAsJsonArray("states")) { pending |= state.getAsString().equals("WAIT"); review |= state.getAsString().equals("REVIEW"); }
            player.sendMessage(t(review ? "reviewNeeded" : pending ? "pending" : "done")); delivered.complete(true); inbox(player, player.getUniqueId(), false, false);
        });
    }
    private void inbox(Player player, UUID target, boolean admin, boolean history) {
        inbox(player,target,admin,history,0);
    }
    private void inbox(Player player,UUID target,boolean admin,boolean history,int page) {
        if (!allowed(player, admin)) return;
        finish(player, admin, service.page(target,history,page,8), result -> {
            List<Button> entries = new ArrayList<>();entries.add(b("back",()->{if(admin)admin(player);else home(player);}));
            entries.add(b(history?"pendingOnly":"history",()->inbox(player,target,admin,!history)));
            for (var row : result.rows()) {
                var pack = new Gson().fromJson(row.get("pack"), Catalog.Pack.class);
                String key = row.get("key").getAsString();
                entries.add(new Button(pack.name(language()) + "\n" + row.get("created").getAsString(), () -> reward(player, target, key, admin)));
            }
            if(result.page()>0)entries.add(b("previous",()->inbox(player,target,admin,history,result.page()-1)));
            if(result.page()+1<result.pages())entries.add(b("next",()->inbox(player,target,admin,history,result.page()+1)));
            menu(player,admin,t(admin?"review":"inbox")+" "+(result.page()+1)+"/"+result.pages(),result.total()==0?t("empty"):t("inboxHint"),entries);
        });
    }
    private void reward(Player player, UUID target, String key, boolean admin) {
        finish(player, admin, service.reward(target,key), row -> {
            var pack = new Gson().fromJson(row.get("pack"), Catalog.Pack.class);
            List<Button> buttons = new ArrayList<>(); int done=0,waiting=0,review=0;
            for (int i = 0; i < pack.rewards().size(); i++) {
                String state = row.getAsJsonArray("states").get(i).getAsString(); var entry = pack.rewards().get(i); final int part = i;
                if(state.equals("DONE"))done++;else if(state.equals("REVIEW"))review++;else waiting++;
                buttons.add(new Button(entryLabel(entry)+"\n"+t("state."+state),entryIcon(entry),()->component(player,target,key,row,pack,part,admin)));
            }
            if (!admin && waiting>0) buttons.add(0,b("claimPending", () -> deliver(player, key)));
            page(player,admin,pack.name(language()),t("deliverySummary",done,waiting,review),buttons,0,()->inbox(player,target,admin,false));
        });
    }
    private String reason(JsonObject row,int part) {
        if(!row.has("reasons") || row.getAsJsonArray("reasons").size()<=part)return "";
        String value=row.getAsJsonArray("reasons").get(part).getAsString();return value.isEmpty()?"":t("reason."+value);
    }
    private void component(Player player,UUID target,String key,JsonObject row,Catalog.Pack pack,int part,boolean admin) {
        var entry=pack.rewards().get(part);String state=row.getAsJsonArray("states").get(part).getAsString();
        String body=entryLabel(entry)+"\n"+t("state."+state);String reason=reason(row,part);if(!reason.isEmpty())body+="\n"+reason;
        if(entry.type().equals("item"))try{var item=BundleDelivery.item(entry);if(item.hasCompoundTag())body+="\n"+t("enchantments",item.getNamedTag().getList("ench").size());}catch(RuntimeException ignored){}
        List<Button> buttons=new ArrayList<>();buttons.add(b("back",()->reward(player,target,key,admin)));
        if(!admin && state.equals("WAIT"))buttons.add(b("claimPending",()->deliver(player,key)));
        if(admin && state.equals("REVIEW"))buttons.add(b("review",()->resolve(player,target,key,part)));
        menu(player,admin,t("entries"),body,buttons);
    }
    private void resolve(Player player, UUID target, String key, int part) {
        menu(player, true, t("review"), t("reviewHint"), List.of(b("back", () -> reward(player, target, key, true)),
                b("markDelivered", () -> resolveConfirm(player, target, key, part, true)), b("returnPending", () -> resolveConfirm(player, target, key, part, false))));
    }
    private void resolveConfirm(Player player, UUID target, String key, int part, boolean delivered) {
        confirm(player, true, t(delivered ? "markDelivered" : "returnPending") + "\n" + key + " #" + (part + 1), () ->
                finish(player, true, service.resolve(target, key, part, delivered), done -> {
                    plugin.getLogger().info(t("auditReview", player.getName(), target, key, part + 1, delivered)); reward(player, target, key, true);
                }), () -> resolve(player, target, key, part));
    }
    void admin(Player player) {
        menu(player, true, t("admin"), "", List.of(b("manageActivities", () -> activities(player, true)), b("create", () -> editActivity(player, null)),
                b("packs", () -> packs(player)), b("capture", () -> captureForm(player)), b("grant", () -> grantForm(player)), b("review", () -> reviewForm(player)), b("back", () -> plugin.bundleWindows().admin(player))));
    }
    private void captureForm(Player player) {
        if (!allowed(player, true)) return;
        var held = player.getInventory().getItemInHand().clone();
        if (held.isNull()) { player.sendMessage(t("holdItem")); return; }
        var form = new FormWindowCustom(t("capture"));
        form.addElement(new ElementLabel(t("capturePreview", displayName(held.getName()), held.getId(), held.getDamage())));
        form.addElement(new ElementInput(t("pack"), ""));
        form.addElement(new ElementInput(t("newPackName"), "", displayName(held.getName())));
        form.addElement(new ElementInput(t("itemCount"), "1", String.valueOf(held.getCount())));
        custom(player, true, form, response -> {
            try { capture(player, held, Catalog.id(input(response, 1)), Integer.parseInt(input(response, 3)), input(response, 2)); }
            catch (RuntimeException error) { player.sendMessage(t("invalid")); captureForm(player); }
        }, () -> admin(player));
    }
    private void capture(Player player, cn.nukkit.item.Item held, String id, int count, String name) {
        if (!allowed(player, true)) return;
        var reward = BundleDelivery.capture(held, count); var expected = catalog.catalog().packs().get(id);
        String packName = name.isBlank() ? id : name;
        confirm(player, true, t("capturePreview", displayName(held.getName()), held.getId(), held.getDamage()) + "\n" + id + " × " + count, () ->
                finish(player, true, service.work(() -> { catalog.appendItem(id, expected, reward, packName); return null; }), done -> {
                    player.sendMessage(t("captured", id)); plugin.getLogger().info(t("auditCapture", player.getName(), id, reward.id(), count)); plugin.refreshBundleCommands(); packs(player);
                }), () -> admin(player));
    }
    private void packs(Player player) {
        List<Button> entries = new ArrayList<>();
        entries.add(b("createPack",()->createPackForm(player)));
        catalog.catalog().packs().values().stream().sorted(Comparator.comparing(Catalog.Pack::id)).forEach(pack -> entries.add(new Button(pack.name(language()) + " [" + pack.id() + "]","textures/blocks/chest_front", () -> pack(player,pack.id()))));
        page(player, true, t("packs"), t("packsHint"), entries, 0, () -> admin(player));
    }
    private void createPackForm(Player player) {
        var form=new FormWindowCustom(t("createPack"));form.addElement(new ElementInput(t("pack"),""));form.addElement(new ElementInput(t("nameZh"),""));form.addElement(new ElementInput(t("nameEn"),""));
        custom(player,true,form,response->{
            try {
                String id=Catalog.id(input(response,0));var names=Map.of("zh-TW",input(response,1),"en-US",input(response,2));
                confirm(player,true,id+"\n"+t("createPack"),()->finish(player,true,service.work(()->{catalog.createPack(id,names);return null;}),done->{plugin.getLogger().info(t("auditPack",player.getName(),id));plugin.refreshBundleCommands();pack(player,id);}),()->createPackForm(player));
            } catch(RuntimeException error){player.sendMessage(t("invalid"));createPackForm(player);}
        },()->packs(player));
    }
    private void pack(Player player,String id) {
        if(!allowed(player,true))return;var pack=catalog.catalog().packs().get(id);if(pack==null){packs(player);return;}
        List<Button> buttons=new ArrayList<>();buttons.add(b("back",()->packs(player)));buttons.add(b("entries",()->entries(player,id)));buttons.add(b("add",()->addEntry(player,id)));
        if(!pack.rewards().isEmpty())buttons.add(b("grant",()->grantForm(player)));
        boolean used=catalog.catalog().activities().values().stream().anyMatch(a->a.pack().equals(id));
        if(!used)buttons.add(b("remove",()->confirm(player,true,t("removePack"),()->finish(player,true,service.work(()->{catalog.removePack(pack);return null;}),done->{plugin.getLogger().info(t("auditRemove",player.getName(),id));plugin.refreshBundleCommands();packs(player);}),()->pack(player,id))));
        menu(player,true,pack.name(language()),(pack.rewards().isEmpty()?t("emptyPack"):t("packCount",pack.rewards().size()))+"\n"+t("packEditHint")+(used?"\n"+t("packInUse"):""),buttons);
    }
    private String entryLabel(Catalog.Entry entry) {
        String name=entry.name();
        if(name.isEmpty() && entry.type().equals("item"))try{name=BundleDelivery.item(entry).getName();}catch(RuntimeException ignored){}
        return t("type."+entry.type())+" "+(name.isEmpty()?entry.id():displayName(name)+" ["+entry.id()+"]")+(entry.type().equals("title")?"":" × "+entry.quantity());
    }
    static String displayName(String value) {
        String name=value.replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]","");
        return name.codePointCount(0,name.length())>80?name.substring(0,name.offsetByCodePoints(0,80))+"…":name;
    }
    private String entryIcon(Catalog.Entry entry) {return switch(entry.type()){case "currency"->"textures/items/gold_ingot";case "title"->"textures/items/name_tag";default->"textures/blocks/chest_front";};}
    private void entries(Player player,String id) {
        if(!allowed(player,true))return;var pack=catalog.catalog().packs().get(id);if(pack==null){packs(player);return;}
        List<Button> buttons=new ArrayList<>();buttons.add(b("add",()->addEntry(player,id)));
        for(int i=0;i<pack.rewards().size();i++){int index=i;var entry=pack.rewards().get(i);buttons.add(new Button((i+1)+". "+entryLabel(entry),entryIcon(entry),()->entry(player,pack,index)));}
        page(player,true,t("entries"),t("packEditHint"),buttons,0,()->pack(player,id));
    }
    private void entry(Player player,Catalog.Pack expected,int index) {
        if(!allowed(player,true))return;
        if(!Objects.equals(catalog.catalog().packs().get(expected.id()),expected)){player.sendMessage(t("changed"));entries(player,expected.id());return;}
        var entry=expected.rewards().get(index);List<Button> buttons=new ArrayList<>();buttons.add(b("back",()->entries(player,expected.id())));
        if(!entry.type().equals("title"))buttons.add(b("quantity",()->quantity(player,expected,index)));
        buttons.add(b("remove",()->confirm(player,true,t("removeEntry")+"\n"+entryLabel(entry),()->finish(player,true,service.work(()->{catalog.updateEntry(expected.id(),expected,index,null);return null;}),done->{plugin.getLogger().info(t("auditEntry",player.getName(),expected.id(),index+1));entries(player,expected.id());}),()->entry(player,expected,index))));
        menu(player,true,t("entries"),entryLabel(entry),buttons);
    }
    private void quantity(Player player,Catalog.Pack expected,int index) {
        var entry=expected.rewards().get(index);var form=new FormWindowCustom(t("quantity"));form.addElement(new ElementInput(t(entry.type().equals("item")?"itemRange":"amount"),"",entry.quantity()));
        custom(player,true,form,response->{
            try{long[] range=entry.type().equals("item")?Catalog.range(input(response,0)):new long[]{Long.parseLong(input(response,0)),0};long count=range[0],max=range[1];if(count<1)throw new IllegalArgumentException();
                confirm(player,true,entryLabel(entry)+"\n→ "+(max>0?count+"-"+max:String.valueOf(count)),()->finish(player,true,service.work(()->{catalog.updateEntry(expected.id(),expected,index,count,max);return null;}),done->{plugin.getLogger().info(t("auditEntry",player.getName(),expected.id(),index+1));entries(player,expected.id());}),()->quantity(player,expected,index));
            }catch(RuntimeException error){player.sendMessage(t("invalid"));quantity(player,expected,index);}
        },()->entry(player,expected,index));
    }
    private void addEntry(Player player,String id) {
        menu(player,true,t("add"),"",List.of(b("back",()->pack(player,id)),b("capture",()->captureForPack(player,id)),
                new Button(t("type.currency"),"textures/items/gold_ingot",()->simpleEntry(player,id,"currency")),new Button(t("type.title"),"textures/items/name_tag",()->simpleEntry(player,id,"title"))));
    }
    private void captureForPack(Player player,String id) {
        if(!allowed(player,true))return;var held=player.getInventory().getItemInHand().clone();if(held.isNull()){player.sendMessage(t("holdItem"));return;}
        var form=new FormWindowCustom(t("capture"));form.addElement(new ElementLabel(t("capturePreview",displayName(held.getName()),held.getId(),held.getDamage())));form.addElement(new ElementInput(t("itemCount"),"",String.valueOf(held.getCount())));
        custom(player,true,form,response->{try{capture(player,held,id,Integer.parseInt(input(response,1)),id);}catch(RuntimeException error){player.sendMessage(t("invalid"));captureForPack(player,id);}},()->pack(player,id));
    }
    private void simpleEntry(Player player,String id,String type) {
        if(!allowed(player,true))return;var expected=catalog.catalog().packs().get(id);if(expected==null){packs(player);return;}
        var form=new FormWindowCustom(t("type."+type));form.addElement(new ElementInput(t(type.equals("currency")?"currency":"titleId"),""));form.addElement(new ElementInput(t(type.equals("currency")?"amount":"titleText"),""));
        custom(player,true,form,response->{try{
            var entry=type.equals("currency")?new Catalog.Entry(type,input(response,0),Long.parseLong(input(response,1)),0,"",List.of()):new Catalog.Entry(type,Catalog.id(input(response,0)),1,0,input(response,1),List.of());
            confirm(player,true,entryLabel(entry),()->finish(player,true,service.work(()->{catalog.append(id,expected,entry,id);return null;}),done->{plugin.getLogger().info(t("auditEntry",player.getName(),id,expected.rewards().size()+1));entries(player,id);}),()->simpleEntry(player,id,type));
        }catch(RuntimeException error){player.sendMessage(t("invalid"));simpleEntry(player,id,type);}},()->addEntry(player,id));
    }
    private static String input(FormResponseCustom response, int index) { String value = response.getInputResponse(index); return value == null ? "" : value.trim(); }
    private void grantForm(Player player) {
        var packs = catalog.catalog().packs().values().stream().filter(pack->!pack.rewards().isEmpty()).sorted(Comparator.comparing(Catalog.Pack::id)).toList();
        if (packs.isEmpty()) { player.sendMessage(t("empty")); return; }
        var form = new FormWindowCustom(t("grant"));
        form.addElement(new ElementInput(t("player"), ""));
        form.addElement(new ElementDropdown(t("pack"), packs.stream().map(Catalog.Pack::id).toList()));
        form.addElement(new ElementInput(t("operation"), "", UUID.randomUUID().toString()));
        custom(player, true, form, response -> {
            UUID target = plugin.uuidOf(input(response, 0));
            try { target = UUID.fromString(input(response, 0)); } catch (IllegalArgumentException ignored) {}
            if (target == null) { player.sendMessage(t("invalid")); grantForm(player); return; }
            var pack = packs.get(response.getDropdownResponse(1).getElementID()); String operation = input(response, 2); final UUID id = target;
            confirm(player, true, id + "\n" + summary(pack), () -> grant(player, id, pack, operation), () -> grantForm(player));
        }, () -> admin(player));
    }
    private void grant(CommandSender sender, UUID target, Catalog.Pack pack, String operation) {
        if (!allowed(sender, true)) return;
        if (!pack.equals(catalog.catalog().packs().get(pack.id()))) { sender.sendMessage(t("changed")); return; }
        service.grant(target, pack, operation).whenComplete((key, error) -> later(() -> {
            if (!allowed(sender, true)) return;
            if (error != null) fail(sender, error); else {
                sender.sendMessage(t("granted", target, key)); plugin.getLogger().info(t("auditGrant", sender.getName(), target, pack.id(), operation));
                var online = plugin.getServer().getPlayer(target); online.ifPresent(p -> p.sendMessage(t("received")));
            }
        }));
    }
    private void reviewForm(Player player) {
        var form = new FormWindowCustom(t("review")); form.addElement(new ElementInput(t("player"), ""));
        custom(player, true, form, response -> {
            UUID target = plugin.uuidOf(input(response, 0)); try { target = UUID.fromString(input(response, 0)); } catch (IllegalArgumentException ignored) {}
            if (target == null) { player.sendMessage(t("invalid")); return; } inbox(player, target, true, true);
        }, () -> admin(player));
    }
    private void editActivity(Player player, Catalog.Activity expected) {
        var packIds = catalog.catalog().packs().keySet().stream().sorted().toList();
        if (packIds.isEmpty()) { player.sendMessage(t("empty")); return; }
        var form = new FormWindowCustom(t(expected == null ? "create" : "edit"));
        form.addElement(new ElementInput(t("id"), "", expected == null ? "" : expected.id()));
        form.addElement(new ElementInput(t("nameZh"), "", expected == null ? "" : expected.names().getOrDefault("zh-TW", expected.id())));
        form.addElement(new ElementInput(t("nameEn"), "", expected == null ? "" : expected.names().getOrDefault("en-US", expected.id())));
        form.addElement(new ElementDropdown(t("pack"), packIds, expected == null ? 0 : Math.max(0, packIds.indexOf(expected.pack()))));
        form.addElement(new ElementToggle(t("enabled"), expected != null && expected.enabled()));
        form.addElement(new ElementInput(t("start"), "2027-01-01T00:00:00Z", expected == null ? Instant.now().toString() : expected.start().toString()));
        form.addElement(new ElementInput(t("end"), "2027-02-01T00:00:00Z", expected == null ? Instant.now().plusSeconds(604800).toString() : expected.end() == null ? "" : expected.end().toString()));
        form.addElement(new ElementDropdown(t("periodLabel"), List.of(t("period.once"), t("period.daily")), expected != null && expected.period().equals("daily") ? 1 : 0));
        form.addElement(new ElementInput(t("limit"), "1", expected == null ? "1" : String.valueOf(expected.limit())));
        form.addElement(new ElementInput(t("permission"), "", expected == null ? "" : expected.permission()));
        form.addElement(new ElementInput(t("streak"), "0", expected == null ? "0" : String.valueOf(expected.streak())));
        form.addElement(new ElementInput(t("checkins"), "0", expected == null ? "0" : String.valueOf(expected.checkins())));
        submitActivity(player, expected, form, packIds);
    }
    private void submitActivity(Player player, Catalog.Activity expected, FormWindowCustom form, List<String> packIds) {
        var shown = new FormWindowCustom(form.getTitle()); form.getElements().forEach(shown::addElement);
        custom(player, true, shown, response -> {
            try {
                for (int i = 0; i < form.getElements().size(); i++) {
                    var element = form.getElements().get(i);
                    if (element instanceof ElementInput input) input.setDefaultText(input(response, i));
                    else if (element instanceof ElementDropdown dropdown) dropdown.setDefaultOptionIndex(response.getDropdownResponse(i).getElementID());
                    else if (element instanceof ElementToggle toggle) toggle.setDefaultValue(response.getToggleResponse(i));
                }
                String id = Catalog.id(input(response, 0));
                if (expected != null && !id.equals(expected.id())) throw new IllegalArgumentException("Cannot rename activity ID");
                Map<String, Object> value = new LinkedHashMap<>(); value.put("names", Map.of("zh-TW", input(response, 1), "en-US", input(response, 2)));
                value.put("pack", packIds.get(response.getDropdownResponse(3).getElementID())); value.put("enabled", response.getToggleResponse(4));
                value.put("start", input(response, 5)); value.put("end", input(response, 6)); value.put("period", response.getDropdownResponse(7).getElementID() == 1 ? "daily" : "once");
                value.put("limit", input(response, 8)); value.put("permission", input(response, 9)); value.put("required-streak", input(response, 10)); value.put("required-checkins", input(response, 11));
                confirm(player, true, id + "\n" + t("saveConfirm"), () -> service.work(() -> { catalog.save(id, expected, value); return null; }).whenComplete((done, error) -> later(() -> {
                    if (!allowed(player, true)) return;
                    if (error != null) { fail(player, error); submitActivity(player, expected, form, packIds); return; }
                    player.sendMessage(t("saved")); plugin.getLogger().info(t("auditActivity", player.getName(), id)); plugin.refreshBundleCommands(); activities(player, true);
                })), () -> submitActivity(player, expected, form, packIds));
            } catch (RuntimeException error) { player.sendMessage(t("invalid")); submitActivity(player, expected, form, packIds); }
        }, () -> activities(player, true));
    }
    boolean command(CommandSender sender, String[] args) {

        if (args.length == 0) return false;
        String action = args[0].toLowerCase(Locale.ROOT);
        if (!Set.of("menu", "history", "checkins", "activities", "activity", "inbox", "claimpack", "packgrant", "packitem", "review").contains(action)) return false;
        boolean admin = Set.of("packgrant", "packitem", "review").contains(action);
        if (!allowed(sender, admin)) return true;
        try {
            if (action.equals("packgrant") && args.length == 4) {
                var pack = catalog.catalog().packs().get(args[2]); if (pack == null) throw new IllegalArgumentException("Unknown pack");
                grant(sender, UUID.fromString(args[1]), pack, args[3]); return true;
            }
            if (!(sender instanceof Player player)) { sender.sendMessage(t("syntax")); return true; }
            if (action.equals("packitem")) {
                if (args.length < 2 || args.length > 3) throw new IllegalArgumentException();
                var held = player.getInventory().getItemInHand().clone();
                if (held.isNull()) { player.sendMessage(t("holdItem")); return true; }
                capture(player, held, Catalog.id(args[1]), args.length == 3 ? Integer.parseInt(args[2]) : held.getCount(), held.getName()); return true;
            }
            switch (action) {
                case "menu" -> { if (args.length != 1) throw new IllegalArgumentException(); home(player); }
                case "history" -> { if (args.length != 1) throw new IllegalArgumentException(); inbox(player, player.getUniqueId(), false, true); }
                case "checkins" -> { if (args.length != 1) throw new IllegalArgumentException(); checkins(player, YearMonth.now(plugin.rewardsService().settings().zone()), 0); }
                case "activities" -> activities(player, false);
                case "activity" -> { if (args.length != 2) throw new IllegalArgumentException(); activity(player, args[1], false); }
                case "inbox" -> inbox(player, player.getUniqueId(), false, false);
                case "claimpack" -> { if (args.length != 2) throw new IllegalArgumentException(); deliver(player, args[1]); }

                case "review" -> { if (args.length == 2) inbox(player, UUID.fromString(args[1]), true, true); else reviewForm(player); }
                default -> sender.sendMessage(t("syntax"));
            }
        } catch (RuntimeException error) { sender.sendMessage(t("syntax")); }
        return true;
    }
    Catalog catalog() { return catalog.catalog(); }
    CompletableFuture<String> grantPack(UUID player, String packId, String operation) {
        var pack = catalog.catalog().packs().get(packId);
        if (pack == null) return CompletableFuture.failedFuture(new IllegalArgumentException("Unknown pack"));
        return service.grant(player, pack, operation);
    }
    private long currentStreak(JsonObject profile) {
        return currentStreak(profile, LocalDate.now(plugin.rewardsService().settings().zone()));
    }
    static long currentStreak(JsonObject profile, LocalDate today) {
        String date = profile.get("lastDay").getAsString();
        return date.equals(today.toString()) || date.equals(today.minusDays(1).toString()) ? profile.get("streak").getAsLong() : 0;
    }
    void notifyPending(Player player) {
        if (!allowed(player, false)) return;
        finish(player, false, service.pendingCount(player.getUniqueId()), count -> {
            if (count>0) player.sendMessage(t("received"));
        });
    }
    void help(CommandSender sender) {
        if (sender.hasPermission("tokaRewards.use")) sender.sendMessage(t("helpPlayer"));
    }
    void reload() { catalog.reload(); }
    @Override public void close() throws Exception { service.close(); }
}
