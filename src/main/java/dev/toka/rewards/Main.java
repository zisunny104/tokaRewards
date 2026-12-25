package dev.toka.rewards;

import java.nio.file.StandardCopyOption;
import java.nio.file.Path;
import java.nio.file.Files;
import java.io.IOException;
import cn.nukkit.Player;
import cn.nukkit.command.*;
import cn.nukkit.command.data.CommandParameter;
import cn.nukkit.command.data.CommandParamType;
import cn.nukkit.event.*;
import cn.nukkit.event.player.*;
import cn.nukkit.event.plugin.*;
import cn.nukkit.plugin.Plugin;
import cn.nukkit.plugin.PluginBase;
import com.google.gson.*;
import dev.toka.i18n.Messages;
import dev.toka.rewards.core.*;
import dev.toka.storage.*;

import java.time.Clock;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

public final class Main extends PluginBase implements Listener {
    private Messages messages;
    private RewardsService service;
    private VoteClient votes;
    private Backend backend;
    private Object plan;
    private dev.toka.rewards.plan.PlanControl planControl;
    private cn.nukkit.scheduler.TaskHandler retryTask, planTask;
    /** The retry runs every minute: a payment that keeps failing for the same reason is logged once, not once per retry. */
    private final WarnOnce warned = new WarnOnce();
    private Windows windows;
    private Campaigns campaigns;
    boolean campaignsAvailable() { return campaigns != null; }
    public CompletableFuture<String> grantPack(UUID player,String packId,String operation) {
        return campaigns==null?CompletableFuture.failedFuture(new IllegalStateException("Campaigns unavailable")):campaigns.grantPack(player,packId,operation);
    }
    Windows bundleWindows() { return windows; }
    RewardsService rewardsService() { return service; }
    String campaignText(String key,Object...args) { return text(key,args); }
    void openCampaignAdmin(Player player) { if(campaigns!=null)campaigns.admin(player);else player.sendMessage(text("campaign.unavailable")); }
    private void initCampaigns() {
        try { campaigns=new Campaigns(this); refreshBundleCommands(); }
        catch(Exception|LinkageError error){getLogger().error(text("campaign.logFailed",error.getMessage()),error);}
    }
    void refreshBundleCommands() { for(var player:getServer().getOnlinePlayers().values())player.sendCommandData(); }

    /** import-totals.json in the data folder is applied once, then renamed; see {@link RewardsService#addTotals}. */
    private void addTotalsFile() {
        Path file = getDataFolder().toPath().resolve("import-totals.json");
        if (!Files.exists(file)) return;
        try {
            service.addTotals(Files.readString(file)).thenAccept(changed -> {
                getLogger().info(text("log.totalsAdded", changed));
                try { Files.move(file, file.resolveSibling("import-totals.done.json"), StandardCopyOption.REPLACE_EXISTING); }
                catch (IOException error) { getLogger().warning(text("log.failed", error.getClass().getSimpleName())); }
            });
        } catch (IOException error) { getLogger().warning(text("log.failed", error.getClass().getSimpleName())); }
    }

    @Override public void onEnable() {
        saveDefaultConfig();
        messages = new Messages(getClass().getClassLoader(), getDataFolder().toPath(), getConfig().getString("language"), getLogger()::warning);
        registerCommand("reward", "tokaRewards.use;tokaRewards.admin", messages.text("registration.reward.description"), messages.text("registration.reward.usage"), "rewards");
        suggest("reward",
                new CommandParameter[]{CommandParameter.newEnum("動作", unique(new String[]{"help"})), CommandParameter.newType("頁碼", true, CommandParamType.INT)},
                new CommandParameter[]{CommandParameter.newEnum("動作", unique(new String[]{"help","menu","history","checkins","claim","status","auto","reload","retry","grant","sponsor","admin","plan"}))},
                new CommandParameter[]{CommandParameter.newEnum("動作", unique(new String[]{"sponsor"})), CommandParameter.newType("玩家", CommandParamType.STRING), CommandParameter.newType("金額", CommandParamType.INT), CommandParameter.newType("說明", true, CommandParamType.RAWTEXT)},
                new CommandParameter[]{CommandParameter.newEnum("動作", unique(new String[]{"auto"})), CommandParameter.newEnum("自動領取", unique(new String[]{"on","off"}))},
                new CommandParameter[]{CommandParameter.newEnum("動作", unique(new String[]{"grant"})), CommandParameter.newType("玩家UUID", CommandParamType.STRING), CommandParameter.newType("命名空間", CommandParamType.STRING), CommandParameter.newType("操作", CommandParamType.STRING), CommandParameter.newType("貨幣", CommandParamType.STRING), CommandParameter.newType("金額", CommandParamType.INT)},
                new CommandParameter[]{CommandParameter.newEnum("動作", unique(new String[]{"plan"})), CommandParameter.newEnum("Plan動作", unique(new String[]{"status"}))},
                new CommandParameter[]{CommandParameter.newEnum("動作", unique(new String[]{"plan"})), CommandParameter.newEnum("Plan動作", unique(new String[]{"mode"})), CommandParameter.newEnum("模式", unique(new String[]{"auto","enable","disable"}))},
                new CommandParameter[]{CommandParameter.newEnum("動作", unique(new String[]{"plan"})), CommandParameter.newEnum("Plan動作", unique(new String[]{"fields"})), CommandParameter.newType("欄位", CommandParamType.RAWTEXT)});
        try {
            backend = Backend.valueOf(getConfig().getString("storage.backend").toUpperCase(Locale.ROOT));
            RewardSettings settings = RewardSettings.parse(getConfig().getAll());
            votes = new VoteClient(VoteClient.Settings.parse(getConfig().getAll()), Clock.systemUTC());
            service = new RewardsService(DocumentStore.open(new StoreConfig(backend,
                    getDataFolder().toPath().resolve("storage").resolve(backend.name().toLowerCase(Locale.ROOT)), 1)),
                    settings, Clock.systemUTC(), Payments::deposit, error -> { if (warned.first(error.getClass().getName() + ":" + error.getMessage())) getLogger().error(text("log.failed", error.getClass().getSimpleName()), error); });
            addTotalsFile();
            getServer().getPluginManager().registerEvents(this, this);
            planControl = new dev.toka.rewards.plan.PlanControl(this, () -> { closePlan(); attachPlan(); },
                    () -> Set.of("streak","total","last-day","automatic","pending","daily","ranking"),
                    (key,args) -> text(key,args), "reward");
            windows = new Windows(this);
            initCampaigns();
            var npcs = new NpcLink(this, () -> campaigns);
            npcs.register();
            getServer().getPluginManager().registerEvents(npcs, this);
            ore = new Ore(this);
            ore.load();
            getServer().getPluginManager().registerEvents(ore, this);
            scheduleTasks();
            attachPlan();
            getLogger().info(text("log.ready", backend.name().toLowerCase(Locale.ROOT)));
        } catch (Exception | LinkageError error) {
            getLogger().error(messages == null ? "獎勵系統設定或儲存載入失敗。" : text("log.failed", error.getClass().getSimpleName()), error);
            getServer().getPluginManager().disablePlugin(this);
        }
    }

    private void suggest(String name, CommandParameter[]... forms) {
        Command registered = (Command) getCommand(name);
        if (registered == null) return;
        // Built aside and swapped in whole: the network thread encodes the command list at any moment, and a half-built map would leave enum references dangling.
        var rebuiltParams = new java.util.HashMap<String, cn.nukkit.command.data.CommandParameter[]>();
        for (int i = 0; i < forms.length; i++) rebuiltParams.put("choice" + i, forms[i]);
        registered.setCommandParameters(rebuiltParams);
    }
    private int seconds(String key) {
        int value = getConfig().getInt(key);
        if (value < 1 || value > 3600) throw new IllegalArgumentException(key); return value;
    }
    private Ore ore;
    private cn.nukkit.scheduler.TaskHandler oreTask;

    private void scheduleTasks() {
        int retry=seconds("maintenance.retry-seconds"),refresh=seconds("plan.refresh-seconds");
        if(oreTask!=null)oreTask.cancel();
        int payEvery=Math.max(2,Math.min(120,getConfig().getInt("ore.pay-seconds",10)));
        oreTask=getServer().getScheduler().scheduleDelayedRepeatingTask(this,()->ore.pay(),payEvery*20,payEvery*20);
        if(retryTask!=null)retryTask.cancel();if(planTask!=null)planTask.cancel();
        retryTask=getServer().getScheduler().scheduleDelayedRepeatingTask(this,()->service.retryPending(),retry*20,retry*20);
        planTask=getServer().getScheduler().scheduleDelayedRepeatingTask(this,this::publishPlan,refresh*20,refresh*20);
    }
    @Override public void onDisable() {
        if (ore != null) ore.pay();
        closePlan(); if (windows != null) windows.clear();
        if (campaigns != null) try { campaigns.close(); } catch(Exception error){getLogger().error(text("campaign.logFailed",error.getMessage()),error);}
        if (votes != null) votes.close();
        if (service != null) try { service.close(); } catch (Exception error) { getLogger().error(text("log.failed", error.getClass().getSimpleName()), error); }
    }
    public RewardsService service() { return service; }
    String voteUrl() { return votes.url(); }
    boolean voteEnabled() { return votes.enabled(); }
    void claimFor(Player player) { claim(player); }
    void lookupVote(Player player, java.util.function.Consumer<VoteClient.Snapshot> done) {
        votes.lookup(player.getName()).thenAccept(snapshot -> main(() -> { if (player.isOnline()) done.accept(snapshot); }));
    }
    void setAutomatic(Player player, boolean on) {
        if (!player.hasPermission("tokaRewards.use")) { send(player, "err.permission"); return; }
        service.automatic(player.getUniqueId(), on).whenComplete((ignored, error) -> main(() -> {
            if (error != null) send(player, "err.failed");
            else send(player, "msg.automatic", text("status." + (on ? "on" : "off")));
        }));
    }
    /** An online player, a UUID text, or a player the server knows from its files; null when none fits. */
    UUID uuidOf(String name) {
        try {
            Player online = getServer().getPlayerExact(name);
            if (online != null) return online.getUniqueId();
            if (name.matches("[0-9a-fA-F-]{36}")) return UUID.fromString(name);
            return getServer().getOfflinePlayer(name).getUniqueId();
        } catch (RuntimeException unknown) { return null; }
    }
    /** The currency codes of tokaEconomy, or none when it is not there (the window then asks for a code). */
    List<String> currencies() {
        try {
            @SuppressWarnings("unchecked") List<String> codes = (List<String>) Class.forName("dev.toka.economy.Economy").getMethod("currencies").invoke(null);
            return codes;
        } catch (ReflectiveOperationException | LinkageError unavailable) { return List.of(); }
    }
    public CompletableFuture<RewardsService.Result> grant(UUID uuid, String namespace, String operation, String currency, long amount) {
        return service.grant(uuid, namespace, operation, currency, amount);
    }
    private String text(String key, Object... args) { return messages.text(key, args); }
    public dev.toka.i18n.Messages messages() { return messages; }
    /**
     * /reward sponsor &lt;player&gt; &lt;amount&gt; [text]: the reward for a donation, given once now. The donation is also written in the
     * player's note in tokaProfiles ({@code donation amount= id= reward=}), which is the record of who gave what.
     */
    private void sponsor(CommandSender sender, String[] args) {
        UUID uuid; long donated;
        try {
            Player online = getServer().getPlayerExact(args[1]);
            uuid = online != null ? online.getUniqueId() : args[1].matches("[0-9a-fA-F-]{36}") ? UUID.fromString(args[1]) : getServer().getOfflinePlayer(args[1]).getUniqueId();
            donated = Long.parseLong(args[2]);
            if (donated < 1 || donated > 100_000_000L) throw new NumberFormatException();
        } catch (RuntimeException bad) { send(sender, "sponsor.usage"); return; }
        String currency = getConfig().getString("sponsor.currency", "coin");
        long reward = (long) Math.floor(donated * getConfig().getDouble("sponsor.per-unit", 1));
        if (reward < 1) { send(sender, "sponsor.usage"); return; }
        java.time.LocalDateTime now = java.time.LocalDateTime.now();
        String id = donationId();
        String said = args.length > 3 ? String.join(" ", java.util.Arrays.copyOfRange(args, 3, args.length)) : "";
        String line = "donation amount=" + donated + " id=" + id + " reward=" + currency + ":" + reward + " date=" + now.format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd")) + (said.isBlank() ? "" : " # " + said);
        service.grant(uuid, "sponsor", id, currency, reward).whenComplete((result, error) -> {
            if (error != null) { error(sender, error); return; }
            recordDonation(uuid, line);
            main(() -> {
                send(sender, "sponsor.done", getServer().getOfflinePlayer(uuid).getName(), donated, reward, result.status());
                Player online = getServer().getOnlinePlayers().get(uuid);
                if (online != null) online.sendMessage(text("sponsor.paid", reward));
            });
        });
    }

    /** A random key such as K7QM-2XPD-9TWA: nobody can guess one, and one is never given twice. */
    private static String donationId() {
        String letters = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
        var random = new java.security.SecureRandom();
        var out = new StringBuilder();
        for (int i = 0; i < 12; i++) { if (i > 0 && i % 4 == 0) out.append('-'); out.append(letters.charAt(random.nextInt(letters.length()))); }
        return out.toString();
    }

    private void recordDonation(UUID uuid, String line) {
        Plugin profiles = getServer().getPluginManager().getPlugin("tokaProfiles");
        if (profiles == null || !profiles.isEnabled()) { getLogger().warning(text("sponsor.noRecord", line)); return; }
        try { profiles.getClass().getMethod("appendNote", UUID.class, String.class).invoke(null, uuid, line); }
        catch (ReflectiveOperationException | LinkageError unavailable) { getLogger().warning(text("sponsor.noRecord", line)); }
    }
    private void main(Runnable task) {
        if (isEnabled()) getServer().getScheduler().scheduleTask(this, () -> { if (isEnabled()) task.run(); });
    }
    private void send(CommandSender sender, String key, Object... args) { sender.sendMessage(text(key, args)); }
    private void error(CommandSender sender, Throwable error) {
        main(() -> { send(sender,"err.failed"); getLogger().error(text("log.failed", error.getClass().getSimpleName()), error); });
    }

    @EventHandler public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if(campaigns!=null && player.hasPermission("tokaRewards.use"))campaigns.notifyPending(player);
        service.profile(player.getUniqueId()).whenComplete((profile, error) -> main(() -> {
            if (!player.isOnline() || error != null || !service.settings().dailyEnabled()) return;
            publish(player.getUniqueId(), profile);
            // already checked in today: nothing to offer, so no window and no message
            if (profile.get("lastDay").getAsString().equals(java.time.LocalDate.now(service.settings().zone()).toString())) return;
            if (profile.get("automatic").getAsBoolean()) claim(player);
            else if (service.settings().showOnJoin()) show(player, profile);
        }));
    }
    @EventHandler public void onQuit(PlayerQuitEvent event) { windows.forget(event.getPlayer().getUniqueId()); }
    @EventHandler public void onForm(PlayerFormRespondedEvent event) { windows.handle(event); }
    private void show(Player player, JsonObject profile) { windows.open(player, profile); }
    /** "Processing" goes on the top bar of tokaDisplay (the way the countdowns do) so it does not fill the chat; without it the action bar is used. */
    private void processingBar(Player player) {
        var display = getServer().getPluginManager().getPlugin("tokaDisplay");
        if (display != null && display.isEnabled()) {
            try {
                Class.forName("dev.toka.display.Main", true, display.getClass().getClassLoader())
                        .getMethod("flash", Player.class, String.class, int.class, float.class, String.class).invoke(null, player, text("bar.processing"), 3, 1f, "YELLOW");
                return;
            } catch (ReflectiveOperationException | LinkageError older) { /* action bar below */ }
        }
        player.sendActionBar(text("bar.processing"));
    }
    private void claim(Player player) {
        if (!player.hasPermission("tokaRewards.use")) { send(player,"err.permission"); return; }
        UUID uuid = player.getUniqueId(); String name = player.getName();
        processingBar(player);
        votes.lookup(name).thenCompose(vote -> {
                    // with claiming on, only a vote that has not been claimed earns the bonus, and it is claimed once the reward is paid
                    boolean claiming = votes.claimEnabled() && service.settings().voteMultiplier().signum() > 0;
                    boolean bonus = vote.available() && (!claiming || vote.unclaimed());
                    return service.daily(uuid,name,bonus?vote.votes():-1).thenApply(result -> {
                        if (claiming && vote.available() && vote.unclaimed() && "PAID".equals(result.status())) votes.claim(name);
                        return result;
                    });
                })
                .whenComplete((result,error) -> main(() -> {
                    if (error != null) { getLogger().error(text("log.failed", error.getClass().getSimpleName()), error); if(player.isOnline())send(player,"err.failed"); return; }
                    if(player.isOnline()) send(player,"msg."+result.status(), result.amount()+" "+service.settings().currency(),result.streak());
                    publishPlanPlayer(uuid);
                }));
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (service == null) { send(sender,"err.failed"); return true; }
        if(planControl!=null && planControl.command(sender,args,"tokaRewards.admin"))return true;
        if (args.length == 0) {
            send(sender,"entry.description");
            if (sender instanceof Player && sender.hasPermission("tokaRewards.use")) send(sender,"entry.menu");
            send(sender,"entry.help");
            if (sender instanceof Player && sender.hasPermission("tokaRewards.admin")) send(sender,"help.menu");
            return true;
        }
        if (args[0].equalsIgnoreCase("menu") && campaigns==null) {
            if (args.length != 1) { send(sender,"err.syntax"); return true; }
            if (!sender.hasPermission("tokaRewards.use")) send(sender,"err.permission");
            else if (sender instanceof Player) return onCommand(sender, command, label, new String[]{"status"});
            else send(sender,"err.player");
            return true;
        }
        if(campaigns!=null && campaigns.command(sender,args))return true;
        String action = args.length == 0 ? "status" : args[0].toLowerCase(Locale.ROOT);
        boolean admin = sender.hasPermission("tokaRewards.admin"), use = sender.hasPermission("tokaRewards.use");
        if (action.equals("help") && args.length <= 2) {
            List<String> lines = new ArrayList<>();
            if (use && sender instanceof Player) {
                lines.add(text("entry.menu"));
                if (campaigns != null) { lines.add(text("campaign.helpPlayer")); lines.add(text("entry.history")); lines.add(text("entry.checkins")); }
                for (String key : List.of("claim","status","auto")) lines.add(text("help."+key));
            }
            if (admin) for (String key : List.of("menu","sponsor","retry","reload","grant","plan")) lines.add(text("help."+key));
            var page = dev.toka.i18n.Pager.of(lines, 6, dev.toka.i18n.Pager.parse(args.length > 1 ? args[1] : null, 1));
            send(sender,"help.title");
            page.lines().forEach(sender::sendMessage);
            send(sender,"entry.page",page.page(),page.pages());
            return true;
        }
        if (Set.of("reload","retry","grant","sponsor","admin").contains(action)) {
            if (!admin) { send(sender,"err.permission"); return true; }
            if (action.equals("reload") && args.length == 1) {
                try { reloadSettings(); send(sender,"msg.reloaded"); } catch(Exception error) { send(sender,"err.failed"); getLogger().error(text("log.config", error.getClass().getSimpleName()), error); }
            } else if (action.equals("admin") && args.length == 1) {
                if (sender instanceof Player player) windows.admin(player); else send(sender,"err.player");
            } else if (action.equals("retry") && args.length == 1) {
                service.retryPending().whenComplete((count,error)-> { if(error!=null)error(sender,error);else main(()->send(sender,"msg.retry",count)); });
            } else if (action.equals("sponsor") && args.length >= 3) {
                sponsor(sender, args);
            } else if (action.equals("grant") && args.length == 6) {
                try {
                    UUID uuid = UUID.fromString(args[1]); long amount = new java.math.BigDecimal(args[5]).longValueExact();
                    grant(uuid,args[2],args[3],args[4],amount).whenComplete((result,error)-> {
                        if(error!=null)error(sender,error);else main(()->send(sender,"msg.grant",result.status(),result.id(),result.amount()));
                    });
                } catch(Exception error) { send(sender,"err.syntax"); }
            } else send(sender,"err.syntax");
            return true;
        }

        if (!use) { send(sender,"err.permission"); return true; }
        if (!(sender instanceof Player player)) { send(sender,"err.player"); return true; }
        switch(action) {
            case "claim" -> { if(args.length==1)claim(player);else send(player,"err.syntax"); }
            case "status" -> {
                if(args.length>1) { send(player,"err.syntax"); break; }
                service.profile(player.getUniqueId()).whenComplete((profile,error)->main(()-> {
                    if(error!=null)send(player,"err.failed");else { send(player,"msg.status",profile.get("lastDay").getAsString(),profile.get("streak").getAsInt(),profile.get("total").getAsLong()); show(player,profile); }
                }));
            }
            case "auto" -> {
                if(args.length!=2||!Set.of("on","off").contains(args[1])) { send(player,"err.syntax"); break; }
                service.automatic(player.getUniqueId(),args[1].equals("on")).whenComplete((ignored,error)->main(()-> {
                    if(error!=null)send(player,"err.failed");else send(player,"msg.automatic",text("status."+args[1]));
                }));
            }
            default -> send(player,"err.syntax");
        }
        return true;
    }

    /** Main-thread configuration reload; invalid input leaves live settings intact. Backend changes require migration. */
    public void reloadSettings() {
        reloadConfig();
        warned.clear();
        RewardSettings next = RewardSettings.parse(getConfig().getAll());
        seconds("maintenance.retry-seconds");seconds("plan.refresh-seconds");
        dev.toka.rewards.plan.PlanControl.parse(getConfig().getAll(),Set.of("streak","total","last-day","automatic","pending","daily","ranking"));
        if (Backend.valueOf(getConfig().getString("storage.backend").toUpperCase(Locale.ROOT)) != backend) throw new IllegalArgumentException(text("err.backend"));
        VoteClient replacement = new VoteClient(VoteClient.Settings.parse(getConfig().getAll()),Clock.systemUTC());
        votes.close(); votes = replacement; service.settings(next);
        if(campaigns!=null)campaigns.reload();else initCampaigns();
        ore.load();
        messages = new Messages(getClass().getClassLoader(),getDataFolder().toPath(),getConfig().getString("language"),getLogger()::warning);
        refreshBundleCommands();
        closePlan(); attachPlan();
        scheduleTasks();
    }
    @EventHandler public void onPluginEnable(PluginEnableEvent event) {
        if (event.getPlugin().getName().equals("Plan")) attachPlan();
        if (event.getPlugin().getName().equals("tokaEconomy")) service.retryPending();
    }
    @EventHandler public void onPluginDisable(PluginDisableEvent event) { if(event.getPlugin().getName().equals("Plan"))closePlan(); }
    private void attachPlan() {
        if(plan!=null||planControl==null||!planControl.shouldRegister())return;
        try {
            Class<?> settings=Class.forName("dev.toka.rewards.plan.PlanSettings");
            Object parsed=settings.getMethod("parse",Map.class).invoke(null,getConfig().getAll());
            Class<?> extension=Class.forName("dev.toka.rewards.plan.PlanExtension");
            Object candidate=extension.getConstructor(settings,Function.class).newInstance(parsed,(Function<String,String>)key->text(key));
            if(Boolean.TRUE.equals(extension.getMethod("register").invoke(candidate))) { plan=candidate; planControl.registered(true); publishPlan(); getLogger().info(text("plan.ready")); }
            else ((AutoCloseable)candidate).close();
        } catch(Exception|LinkageError error) { getLogger().warning(text("plan.unsupported")); }
    }
    private void closePlan() {
        Object previous=plan;plan=null;
        if(planControl!=null)planControl.registered(false);
        if(previous instanceof AutoCloseable closeable)try{closeable.close();}catch(Exception|LinkageError ignored){}
    }
    private void publishPlan() {
        Object target=plan;if(target==null)return;
        for(Player player:getServer().getOnlinePlayers().values())publishPlanPlayer(player.getUniqueId());
        service.statistics(14,10).thenAccept(value->{try{target.getClass().getMethod("publishStatistics",dev.toka.rewards.core.RewardsService.Statistics.class).invoke(target,value);}catch(Exception ignored){}});
        service.pendingCount().thenAccept(count->{try{target.getClass().getMethod("publishPending",int.class).invoke(target,count);}catch(Exception ignored){}});
    }
    private void publishPlanPlayer(UUID uuid) { service.profile(uuid).thenAccept(profile->publish(uuid,profile)); }
    private void publish(UUID uuid,JsonObject profile) {
        Object target=plan;if(target==null)return;
        try{target.getClass().getMethod("publish",UUID.class,JsonObject.class).invoke(target,uuid,profile);}catch(Exception ignored){}
    }
    public String planStatusJson(){return planControl.statusJson();}
    public boolean configurePlan(String mode,String[] fields){return planControl.configure(mode,fields);}

    /** Commands are registered here, not in plugin.yml, so that their texts come from the language files. */
    private void registerCommand(String name, String permission, String description, String usage, String... aliases) {
        if (getCommand(name) != null) return;
        var command = new cn.nukkit.command.PluginCommand<Main>(name, this) {
            @Override public cn.nukkit.command.data.CommandDataVersions generateCustomCommandData(Player player) {
                return BundleCommands.prepare(player,super.generateCustomCommandData(player),campaigns==null?null:campaigns.catalog(),Main.this::campaignText);
            }
        };
        command.setDescription(description);
        command.setUsage(usage);
        if (permission != null) command.setPermission(permission);
        if (aliases.length > 0) command.setAliases(aliases);
        getServer().getCommandMap().register(getDescription().getName(), command);
    }

    /** The client merges enums by name, so the name is made from the values. */
    private static cn.nukkit.command.data.CommandEnum unique(String... values) {
        return new cn.nukkit.command.data.CommandEnum("toka_" + String.join("_", values), values);
    }
}
