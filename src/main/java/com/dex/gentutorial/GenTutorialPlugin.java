package com.dex.gentutorial;

import com.dex.gencore.GenCorePlugin;
import com.dex.gencore.api.GenMenuApi;
import com.dex.gencore.config.Cfg;
import com.dex.gencore.item.GenItems;
import com.dex.gencore.util.Text;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * GenTutorial (owner 27/11/2026, after Pika's GenPvP tutorial): new players go through real first steps (clan, cube,
 * core, generators, selling, protection, gear, enchanting, rewards, warzone) with a step list on the scoreboard
 * (placeholders for TAB), a bossbar, titles, chat explanations, glowing blocks where to build and highlighted menu
 * buttons. No resource pack. Progress lives in GenCore's lifetime profile ({@code tutorial.*}).
 */
public final class GenTutorialPlugin extends JavaPlugin implements Listener {

    private volatile Cfg cfg;
    private volatile Cfg msg;
    private volatile Cfg gui;
    private volatile Steps steps;
    final Map<UUID, Session> sessions = new ConcurrentHashMap<>();
    private final List<Location> mapGens = new ArrayList<>();
    private NamespacedKey markKey;
    private Object papi;

    @Override
    public void onEnable() {
        markKey = new NamespacedKey(this, "hint");
        load();
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getPluginManager().registerEvents(new GuideMenu.Listen(this), this);
        getServer().getScheduler().runTaskTimer(this, this::tick, 20L, 10L);
        getServer().getScheduler().runTaskTimer(this, this::highlight, 20L, 5L);
        getServer().getScheduler().runTaskTimer(this, this::coreGifts, 40L, 40L);
        GenMenuApi.setTutorialHook(new GenMenuApi.TutorialHook() {
            @Override
            public boolean free(Player p, String what) {
                return GenTutorialPlugin.this.free(p, what);
            }

            @Override
            public void event(Player p, String what) {
                Session s = sessions.get(p.getUniqueId());
                if (s != null) s.onEvent(what);
            }
        });
        if (getServer().getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            try {
                Papi hook = new Papi(this);
                if (hook.register()) papi = hook;
            } catch (Throwable t) {
                getLogger().warning("Could not register PlaceholderAPI expansion: " + t.getMessage());
            }
        }
        for (Player p : Bukkit.getOnlinePlayers()) resume(p);
    }

    @Override
    public void onDisable() {
        GenMenuApi.setTutorialHook(null);
        for (Session s : sessions.values()) s.end();
        sessions.clear();
        if (papi != null) {
            try {
                ((Papi) papi).unregister();
            } catch (Throwable ignored) {
                // gone
            }
        }
    }

    void load() {
        cfg = Cfg.load(this, "config.yml");
        msg = Cfg.load(this, "messages.yml");
        gui = Cfg.load(this, "gui.yml");
        steps = new Steps(Cfg.load(this, "steps.yml"), getLogger());
        loadMapGens();
    }

    Cfg cfg() {
        return cfg;
    }

    Cfg msg() {
        return msg;
    }

    Cfg gui() {
        return gui;
    }

    Steps steps() {
        return steps;
    }

    void send(CommandSender to, String key, Object... ph) {
        String prefix = msg.str("prefix", "");
        for (String line : msg.list(key)) if (!line.isEmpty()) to.sendMessage(Text.color(prefix + Text.fill(line, ph)));
    }

    // ------------------------------------------------------------------ progress

    private static String state(UUID u) {
        return GenMenuApi.profile(u, "tutorial.state");
    }

    /** Starts (or restarts) the tutorial for a player from the first step. */
    void start(Player p) {
        Session old = sessions.remove(p.getUniqueId());
        if (old != null) old.end();
        if (steps.all.isEmpty()) return;
        GenMenuApi.profile(p.getUniqueId(), "tutorial.state", "running");
        Session s = new Session(this, p, 0);
        sessions.put(p.getUniqueId(), s);
        s.begin(true);
        send(p, "started");
    }

    private void resume(Player p) {
        if (!"running".equals(state(p.getUniqueId()))) return;
        Steps.Step st = steps.byId(GenMenuApi.profile(p.getUniqueId(), "tutorial.step"));
        Session s = new Session(this, p, st == null ? 0 : st.index());
        sessions.put(p.getUniqueId(), s);
        s.begin(true);
    }

    /** The step is done: next one, chapter title, or the end. */
    void advance(Session s) {
        Steps.Step done = s.step();
        if (done == null) return;
        Steps.Chapter ch = steps.chapters.get(done.chapter());
        boolean lastOfChapter = ch.steps().get(ch.steps().size() - 1).index() == done.index();
        s.index++;
        Player p = s.player;
        p.playSound(p.getLocation(), org.bukkit.Sound.ENTITY_PLAYER_LEVELUP, 0.6f, 1.6f);
        if (s.index >= steps.all.size()) {
            title(p, ch.doneTitle(), ch.doneSubtitle());
            finish(s);
            return;
        }
        s.begin(!lastOfChapter && done.str("done-title", "").isEmpty());
        if (lastOfChapter) {
            title(p, ch.doneTitle(), ch.doneSubtitle());
            // the next chapter's first step after the chapter title
            Bukkit.getScheduler().runTaskLater(this, () -> {
                if (sessions.get(p.getUniqueId()) == s && p.isOnline()) s.reshow();
            }, 60L);
        } else if (!done.str("done-title", "").isEmpty()) {
            title(p, done.str("done-title", ""), done.str("done-subtitle", ""));
            Bukkit.getScheduler().runTaskLater(this, () -> {
                if (sessions.get(p.getUniqueId()) == s && p.isOnline()) s.reshow();
            }, 50L);
        }
    }

    private static void title(Player p, String title, String sub) {
        if (title == null || title.isEmpty()) return;
        p.showTitle(Title.title(Text.color(title), Text.color(sub == null ? "" : sub),
                Title.Times.times(Duration.ofMillis(250), Duration.ofMillis(2500), Duration.ofMillis(500))));
    }

    private void finish(Session s) {
        Player p = s.player;
        s.end();
        sessions.remove(p.getUniqueId());
        GenMenuApi.profile(p.getUniqueId(), "tutorial.state", "done");
        GenMenuApi.profile(p.getUniqueId(), "tutorial.step", null);
        double money = cfg.num("finish.money", 5000);
        if (money > 0) GenMenuApi.money().give(p, money);
        for (String c : cfg.list("finish.commands")) {
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), Text.fill(c, "player", p.getName()));
        }
        send(p, "finished", "money", com.dex.gencore.util.Numbers.grouped((long) money));
    }

    /** Admin: marks the tutorial done without the reward. */
    void markDone(UUID u) {
        Session s = sessions.remove(u);
        if (s != null) s.end();
        GenMenuApi.profile(u, "tutorial.state", "done");
        GenMenuApi.profile(u, "tutorial.step", null);
    }

    void reset(UUID u) {
        Session s = sessions.remove(u);
        if (s != null) s.end();
        for (String k : List.of("tutorial.state", "tutorial.step", "tutorial.hidden", "tutorial.cube")) GenMenuApi.profile(u, k, null);
    }

    void jump(Player p, Steps.Step st) {
        Session s = sessions.get(p.getUniqueId());
        if (s == null) {
            GenMenuApi.profile(p.getUniqueId(), "tutorial.state", "running");
            s = new Session(this, p, st.index());
            sessions.put(p.getUniqueId(), s);
        }
        s.index = st.index();
        s.begin(true);
    }

    void skip(Player p) {
        Session s = sessions.get(p.getUniqueId());
        if (s == null) {
            send(p, "not-running");
            return;
        }
        long now = System.currentTimeMillis();
        if (now - s.skipConfirmAt > 10_000) {
            s.skipConfirmAt = now;
            send(p, "skip-confirm");
            return;
        }
        s.skipConfirmAt = 0;
        Steps.Step st = s.step();
        send(p, "skipped", "step", st == null ? "-" : Text.plain(st.str("line", st.id())));
        advance(s);
    }

    // ------------------------------------------------------------------ ticks

    private void tick() {
        for (Session s : List.copyOf(sessions.values())) {
            if (!s.player.isOnline()) {
                s.end();
                sessions.remove(s.id);
                continue;
            }
            try {
                s.tick();
            } catch (RuntimeException ex) {
                getLogger().warning("Tutorial tick of " + s.player.getName() + ": " + ex);
            }
        }
    }

    /** Lights the menu buttons the current step asks for (glint + "[Bấm vào đây]"). */
    private void highlight() {
        for (Session s : sessions.values()) {
            if (s.hidden) continue;
            Steps.Step st = s.step();
            if (st == null) continue;
            List<String> names = st.list("highlight");
            List<String> mats = st.list("highlight-materials");
            if (names.isEmpty() && mats.isEmpty()) continue;
            var view = s.player.getOpenInventory();
            Inventory top = view.getTopInventory();
            if (top.getType() == InventoryType.CRAFTING || top.getType() == InventoryType.PLAYER) continue;
            String title = PlainTextComponentSerializer.plainText().serialize(view.title()).toLowerCase(Locale.ROOT);
            boolean skip = false;
            for (String t : cfg.list("highlight.skip-titles")) if (!t.isBlank() && title.contains(t.toLowerCase(Locale.ROOT))) skip = true;
            if (skip) continue;
            for (int i = 0; i < top.getSize(); i++) {
                ItemStack it = top.getItem(i);
                if (it == null || it.getType().isAir() || !it.hasItemMeta()) continue;
                ItemMeta meta = it.getItemMeta();
                if (meta.getPersistentDataContainer().has(markKey, PersistentDataType.BYTE)) continue;
                boolean hit = mats.contains(it.getType().name());
                if (!hit && meta.hasDisplayName() && meta.displayName() != null) {
                    String name = PlainTextComponentSerializer.plainText().serialize(meta.displayName()).toLowerCase(Locale.ROOT);
                    for (String n : names) if (!n.isBlank() && name.contains(n.toLowerCase(Locale.ROOT))) hit = true;
                }
                if (!hit) continue;
                ItemStack lit = it.clone();
                ItemMeta m = lit.getItemMeta();
                m.setEnchantmentGlintOverride(true);
                List<net.kyori.adventure.text.Component> lore = m.lore() == null ? new ArrayList<>() : new ArrayList<>(m.lore());
                lore.add(net.kyori.adventure.text.Component.empty());
                lore.add(Text.color(cfg.str("highlight.lore", "&e&l[Bấm vào đây]")));
                m.lore(lore);
                m.getPersistentDataContainer().set(markKey, PersistentDataType.BYTE, (byte) 1);
                lit.setItemMeta(m);
                top.setItem(i, lit);
            }
        }
    }

    /** Owner 27/11/2026: a new clan (one member, no cube) gets 1 Lõi Core, once per player per season. */
    private void coreGifts() {
        if (!cfg.bool("core-gift", true)) return;
        GenCorePlugin core = GenCorePlugin.instance();
        if (core == null) return;
        for (Player p : Bukkit.getOnlinePlayers()) {
            UUID clan = GenMenuApi.clanOf(p.getUniqueId());
            if (clan == null || GenMenuApi.playerData(p.getUniqueId(), "tutorial-core-gift") != null) continue;
            if (GenMenuApi.clanMembers(clan).size() > 1 || core.cubes().count(clan) > 0) continue;
            GenMenuApi.playerData(p.getUniqueId(), "tutorial-core-gift", "1");
            for (ItemStack left : p.getInventory().addItem(core.items().core()).values()) {
                p.getWorld().dropItemNaturally(p.getLocation(), left);
            }
            send(p, "core-gift");
        }
    }

    // ------------------------------------------------------------------ free buys (GenShop / GenEnchant ask)

    private boolean free(Player p, String what) {
        Session s = sessions.get(p.getUniqueId());
        if (s == null || s.step() == null) return false;
        String step = s.step().id();
        String[] parts = what.split(":");
        if (parts.length < 2) return false;
        String mat = parts[1].toUpperCase(Locale.ROOT);
        String group = mat.contains("_") ? mat.substring(mat.lastIndexOf('_') + 1) : mat;
        String flag;
        if (parts[0].equals("shop")) {
            if (!cfg.list("free.shop-steps").contains(step) || !cfg.list("free.shop").contains(mat)) return false;
            flag = "tutorial.free.shop." + group;
        } else if (parts[0].equals("enchant") && parts.length >= 3) {
            if (!cfg.list("free.enchant-steps").contains(step)) return false;
            if (!cfg.str("free.enchant." + group, "").equalsIgnoreCase(parts[2])) return false;
            flag = "tutorial.free.enchant." + group;
        } else {
            return false;
        }
        if (GenMenuApi.profile(p.getUniqueId(), flag) != null) return false;
        GenMenuApi.profile(p.getUniqueId(), flag, "1");
        send(p, "free-used", "item", pretty(mat) + (parts.length >= 3 ? " - " + pretty(parts[2]) : ""));
        return true;
    }

    private static String pretty(String id) {
        StringBuilder sb = new StringBuilder();
        for (String w : id.toLowerCase(Locale.ROOT).split("_")) {
            if (w.isEmpty()) continue;
            if (!sb.isEmpty()) sb.append(' ');
            sb.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ warzone generators (GenEvents)

    private void loadMapGens() {
        mapGens.clear();
        File dir = new File(getDataFolder().getParentFile(), "GenEvents");
        for (String f : List.of("mapgens.yml", "config.yml")) {
            File file = new File(dir, f);
            if (!file.isFile()) continue;
            ConfigurationSection sec = YamlConfiguration.loadConfiguration(file).getConfigurationSection("map-gens");
            if (sec == null) continue;
            for (String id : sec.getKeys(false)) {
                ConfigurationSection g = sec.getConfigurationSection(id);
                if (g == null) continue;
                World w = Bukkit.getWorld(g.getString("world", ""));
                if (w != null) mapGens.add(new Location(w, g.getDouble("x"), g.getDouble("y"), g.getDouble("z")));
            }
        }
    }

    Location nearestMapGen(Location from) {
        Location best = null;
        double bd = Double.MAX_VALUE;
        for (Location l : mapGens) {
            if (!l.getWorld().equals(from.getWorld())) continue;
            double d = l.distanceSquared(from);
            if (d < bd) {
                bd = d;
                best = l;
            }
        }
        return best;
    }

    // ------------------------------------------------------------------ events

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        boolean first = !p.hasPlayedBefore();
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (!p.isOnline() || sessions.containsKey(p.getUniqueId())) return;
            String st = state(p.getUniqueId());
            if ("running".equals(st)) {
                resume(p);
            } else if (st == null && ((first && cfg.bool("auto-start.new-players", true))
                    || cfg.bool("auto-start.existing-players", false))) {
                start(p);
            }
        }, Math.max(1, cfg.integer("auto-start.delay-seconds", 3)) * 20L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        Session s = sessions.remove(event.getPlayer().getUniqueId());
        if (s != null) s.end();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onOpen(InventoryOpenEvent event) {
        if (!(event.getPlayer() instanceof Player p)) return;
        Session s = sessions.get(p.getUniqueId());
        if (s == null) return;
        String title = PlainTextComponentSerializer.plainText().serialize(event.getView().title());
        s.onMenuOpened(title, event.getInventory().getHolder());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        Session s = sessions.get(event.getPlayer().getUniqueId());
        if (s == null) return;
        String line = event.getMessage().startsWith("/") ? event.getMessage().substring(1) : event.getMessage();
        s.onCommand(line);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDrop(PlayerDropItemEvent event) {
        Session s = sessions.get(event.getPlayer().getUniqueId());
        if (s != null) s.onDropped();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        if (!(event.getEntity() instanceof Player p)) return;
        Session s = sessions.get(p.getUniqueId());
        if (s == null || !s.inWarzone()) return;
        ItemStack it = event.getItem().getItemStack();
        if (GenCorePlugin.instance().items().kind(it) == GenItems.Kind.DROP) s.onWarzonePickup(it.getAmount());
    }

    // ------------------------------------------------------------------ commands

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] a) {
        if (command.getName().equalsIgnoreCase("gentutorial")) return admin(sender, a);
        if (!(sender instanceof Player p)) return true;
        String sub = a.length == 0 ? "" : a[0].toLowerCase(Locale.ROOT);
        Session s = sessions.get(p.getUniqueId());
        switch (sub) {
            case "skip" -> skip(p);
            case "off" -> {
                if (s == null) send(p, "not-running");
                else {
                    s.setHidden(true);
                    send(p, "hidden");
                }
            }
            case "on" -> {
                if (s == null) send(p, "not-running");
                else {
                    s.setHidden(false);
                    send(p, "shown");
                }
            }
            case "again" -> {
                send(p, "again");
                start(p);
            }
            default -> {
                if (s == null && state(p.getUniqueId()) == null) start(p);
                GuideMenu.open(this, p);
            }
        }
        return true;
    }

    private boolean admin(CommandSender s, String[] a) {
        if (!s.hasPermission("gentutorial.admin")) return true;
        String sub = a.length == 0 ? "" : a[0].toLowerCase(Locale.ROOT);
        if (sub.equals("reload")) {
            load();
            send(s, "reloaded");
            return true;
        }
        if (a.length < 2 || sub.isEmpty()) {
            send(s, "admin-help");
            return true;
        }
        Player t = Bukkit.getPlayerExact(a[1]);
        if (t == null) {
            send(s, "admin-bad");
            return true;
        }
        switch (sub) {
            case "start" -> start(t);
            case "reset" -> reset(t.getUniqueId());
            case "done" -> markDone(t.getUniqueId());
            case "step" -> {
                Steps.Step st = a.length > 2 ? steps.byId(a[2]) : null;
                if (st == null) {
                    send(s, "admin-bad");
                    return true;
                }
                jump(t, st);
            }
            default -> {
                send(s, "admin-help");
                return true;
            }
        }
        send(s, "admin-done", "player", t.getName());
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command command, String alias, String[] a) {
        List<String> out = new ArrayList<>();
        if (command.getName().equalsIgnoreCase("gentutorial")) {
            if (!s.hasPermission("gentutorial.admin")) return out;
            if (a.length == 1) out.addAll(List.of("reload", "start", "reset", "step", "done"));
            else if (a.length == 2) for (Player p : Bukkit.getOnlinePlayers()) out.add(p.getName());
            else if (a.length == 3 && a[0].equalsIgnoreCase("step")) for (Steps.Step st : steps.all) out.add(st.id());
        } else if (a.length == 1) {
            out.addAll(List.of("skip", "off", "on", "again"));
        }
        String last = a.length == 0 ? "" : a[a.length - 1].toLowerCase(Locale.ROOT);
        out.removeIf(x -> !x.toLowerCase(Locale.ROOT).startsWith(last));
        return out;
    }
}
