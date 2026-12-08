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
    private final java.util.Set<UUID> packLoaded = ConcurrentHashMap.newKeySet();
    /** a pack is downloading / loading (the choice menu waits for it, not to cover the pack screens) */
    private final java.util.Set<UUID> packPending = ConcurrentHashMap.newKeySet();
    private byte[] packHash;
    private Object papi;
    private final Data data = new Data(this);

    @Override
    public void onEnable() {
        markKey = new NamespacedKey(this, "hint");
        menuGlintKey = new NamespacedKey(this, "menu-glint");
        boolean fresh = !new File(getDataFolder(), "data.yml").isFile();
        data.load();
        // first start of the plugin: everybody who played before is an old player (not-started), not a newbie
        if (fresh) {
            int n = 0;
            for (org.bukkit.OfflinePlayer op : Bukkit.getOfflinePlayers()) {
                if (!op.hasPlayedBefore() && !op.isOnline()) continue;
                data.set(op.getUniqueId(), "name", op.getName() == null ? "?" : op.getName());
                data.set(op.getUniqueId(), "state", "not-started");
                n++;
            }
            data.save();
            getLogger().info("data.yml created: " + n + " players who played before are marked not-started");
        }
        load();
        // after load(): pack.mode (ItemsAdder copy) is read from config.yml
        preparePack();
        getServer().getScheduler().runTaskTimer(this, data::save, 200L, 200L);
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getPluginManager().registerEvents(new GuideMenu.Listen(this), this);
        getServer().getPluginManager().registerEvents(new ChoiceMenu.Listen(this), this);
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
        for (Player p : Bukkit.getOnlinePlayers()) {
            resume(p);
            // reloaded (plugman) while a player had not chosen yet: walking opens the choice again
            if (isChoosing(p)) choiceAnchor.put(p.getUniqueId(), p.getLocation());
        }
    }

    @Override
    public void onDisable() {
        // menus of this jar: closed before unload (after a plugman reload their clicks would no longer be cancelled)
        for (Player p : Bukkit.getOnlinePlayers()) {
            Object h = p.getOpenInventory().getTopInventory().getHolder();
            if (h instanceof ChoiceMenu m) {
                m.chosen = true;
                p.closeInventory();
            } else if (h instanceof GuideMenu) {
                p.closeInventory();
            }
        }
        GenMenuApi.setTutorialHook(null);
        data.save();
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

    Data data() {
        return data;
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

    private String state(UUID u) {
        return data.get(u, "state");
    }

    /** Starts (or restarts) the tutorial for a player from the first step. */
    void start(Player p) {
        Session old = sessions.remove(p.getUniqueId());
        if (old != null) old.end();
        if (steps.all.isEmpty()) return;
        UUID u = p.getUniqueId();
        data.set(u, "name", p.getName());
        data.set(u, "state", "running");
        data.set(u, "step", steps.all.get(0).id());
        data.set(u, "skipped", null);
        data.set(u, "did", null);
        data.set(u, "bought", null);
        data.set(u, "placed-protection", null);
        data.set(u, "started", stamp());
        data.set(u, "finished", null);
        Session s = new Session(this, p, 0);
        sessions.put(p.getUniqueId(), s);
        s.begin(true);
        send(p, "started");
    }

    /**
     * Owner 09/12/2026: the tutorial does not start by itself, a menu asks first (accept = tutorial + reward,
     * decline = no tutorial, no reward). The state "choosing" stays until a choice: leaving = asked again on join.
     * Not on a timer: the menu opens once the player has walked choice-move-blocks from where he joined
     * (teleports move that point), so no pack screen / join screen is covered.
     */
    void offerChoice(Player p, boolean now) {
        UUID u = p.getUniqueId();
        data.set(u, "name", p.getName());
        data.set(u, "state", "choosing");
        if (now) {
            choiceAnchor.remove(u);
            ChoiceMenu.open(this, p);
            return;
        }
        choiceAnchor.putIfAbsent(u, p.getLocation());
    }

    /** where the player joined / was teleported to; walking choice-move-blocks away from it opens the choice */
    private final Map<UUID, Location> choiceAnchor = new ConcurrentHashMap<>();
    /** players who may get the choice (new / left without choosing), until the join check ran */
    private final java.util.Set<UUID> choiceCandidates = ConcurrentHashMap.newKeySet();

    @EventHandler(ignoreCancelled = true)
    public void onChoiceMove(org.bukkit.event.player.PlayerMoveEvent event) {
        Player p = event.getPlayer();
        UUID u = p.getUniqueId();
        Location from = choiceAnchor.get(u);
        if (from == null || !event.hasChangedBlock()) return;
        Location to = event.getTo();
        if (from.getWorld() != to.getWorld()) {
            choiceAnchor.put(u, to.clone());
            return;
        }
        if (!isChoosing(p)) {
            if (!choiceCandidates.contains(u)) choiceAnchor.remove(u);
            return;
        }
        double need = Math.max(1, cfg.num("auto-start.choice-move-blocks", 6));
        if (from.distanceSquared(to) < need * need) return;
        // the pack is still downloading: wait for the next steps
        if (packPending.contains(u)) return;
        if (p.getOpenInventory().getTopInventory().getHolder() instanceof ChoiceMenu) return;
        choiceAnchor.remove(u);
        ChoiceMenu.open(this, p);
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.MONITOR)
    public void onChoiceTeleport(org.bukkit.event.player.PlayerTeleportEvent event) {
        UUID u = event.getPlayer().getUniqueId();
        if (choiceAnchor.containsKey(u)) choiceAnchor.put(u, event.getTo().clone());
    }

    boolean isChoosing(Player p) {
        return "choosing".equals(state(p.getUniqueId()));
    }

    void chooseAccept(Player p) {
        if (!isChoosing(p)) return;
        start(p);
        data.save();
    }

    void chooseDecline(Player p) {
        if (!isChoosing(p)) return;
        UUID u = p.getUniqueId();
        data.set(u, "state", "declined");
        data.set(u, "finished", stamp());
        data.save();
        send(p, "declined");
    }

    private void resume(Player p) {
        if (!"running".equals(state(p.getUniqueId()))) return;
        Steps.Step st = steps.byId(data.get(p.getUniqueId(), "step"));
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
                Title.Times.times(Duration.ofMillis(250), Duration.ofMillis(3500), Duration.ofMillis(500))));
    }

    private void finish(Session s) {
        Player p = s.player;
        // owner 27/11/2026: fireworks and a long congratulation title
        p.showTitle(Title.title(Text.color(cfg.str("finish.title", "&6&lCHÚC MỪNG!")),
                Text.color(cfg.str("finish.subtitle", "&fBắt đầu hành trình GenPvP của bạn")),
                Title.Times.times(Duration.ofMillis(400), Duration.ofMillis(6000), Duration.ofMillis(800))));
        for (int i = 0; i < Math.max(0, cfg.integer("finish.fireworks", 3)); i++) {
            int n = i;
            Bukkit.getScheduler().runTaskLater(this, () -> {
                if (!p.isOnline()) return;
                Location at = p.getLocation().add((n - 1) * 1.5, 1, (n % 2) * 1.5 - 0.75);
                at.getWorld().spawn(at, org.bukkit.entity.Firework.class, fw -> {
                    var meta = fw.getFireworkMeta();
                    meta.addEffect(org.bukkit.FireworkEffect.builder().with(org.bukkit.FireworkEffect.Type.BALL_LARGE)
                            .withColor(org.bukkit.Color.YELLOW, org.bukkit.Color.LIME, org.bukkit.Color.AQUA).withFade(org.bukkit.Color.WHITE)
                            .trail(true).flicker(true).build());
                    meta.setPower(1);
                    fw.setFireworkMeta(meta);
                    fw.getPersistentDataContainer().set(new NamespacedKey(this, "nodamage"), PersistentDataType.BYTE, (byte) 1);
                });
            }, 10L * i);
        }
        s.end();
        sessions.remove(p.getUniqueId());
        UUID u = p.getUniqueId();
        data.set(u, "state", "done");
        data.set(u, "step", null);
        data.set(u, "finished", stamp());
        data.save();
        // skipped steps = no reward (owner 27/11/2026: skip het thi tu chiu)
        if (!data.list(u, "skipped").isEmpty()) {
            send(p, "finished-skipped");
            finishChat(p);
            return;
        }
        // owner 01/12/2026: one finish reward per IP (cracked server: alts doing the tutorial for the main)
        UUID ip = ipId(p);
        if (ip != null && GenMenuApi.profile(ip, "tutorial-reward") != null) {
            send(p, "finished-ip-used");
            finishChat(p);
            return;
        }
        if (ip != null) GenMenuApi.profile(ip, "tutorial-reward", p.getName());
        double money = cfg.num("finish.money", 5000);
        if (money > 0) GenMenuApi.money().give(p, money);
        for (String c : cfg.list("finish.commands")) {
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), Text.fill(c, "player", p.getName()));
        }
        send(p, "finished", "money", com.dex.gencore.util.Numbers.grouped((long) money));
        finishChat(p);
    }

    /** The closing words (owner 27/11/2026), with the blank lines of the tutorial chat. */
    private void finishChat(Player p) {
        List<String> lines = msg.list("finished-chat");
        if (lines.isEmpty()) return;
        int pad = Math.max(0, cfg.integer("chat-padding", 3));
        for (int i = 0; i < pad; i++) p.sendMessage(net.kyori.adventure.text.Component.empty());
        for (String l : lines) p.sendMessage(Text.color(l));
        for (int i = 0; i < pad; i++) p.sendMessage(net.kyori.adventure.text.Component.empty());
    }

    /** Admin: marks the tutorial done without the reward. */
    void markDone(UUID u) {
        Session s = sessions.remove(u);
        if (s != null) s.end();
        data.set(u, "state", "done");
        data.set(u, "step", null);
        data.set(u, "finished", stamp());
    }

    /** Admin: the player does the tutorial again from the first step (now, or when he joins). Free buys stay used. */
    void again(UUID u) {
        Session s = sessions.remove(u);
        if (s != null) s.end();
        data.set(u, "state", "running");
        data.set(u, "step", steps.all.isEmpty() ? null : steps.all.get(0).id());
        data.set(u, "skipped", null);
        data.set(u, "did", null);
        data.set(u, "bought", null);
        data.set(u, "placed-protection", null);
        data.set(u, "hidden", null);
        data.set(u, "cube", null);
        data.set(u, "started", stamp());
        data.set(u, "finished", null);
        Player p = Bukkit.getPlayer(u);
        if (p != null) resume(p);
    }

    private static String stamp() {
        return java.time.LocalDateTime.now(java.time.ZoneId.of("Asia/Ho_Chi_Minh"))
                .format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm"));
    }

    void jump(Player p, Steps.Step st) {
        Session s = sessions.get(p.getUniqueId());
        if (s == null) {
            data.set(p.getUniqueId(), "state", "running");
            s = new Session(this, p, st.index());
            sessions.put(p.getUniqueId(), s);
        }
        s.index = st.index();
        s.begin(true);
    }

    /**
     * Owner 01/12/2026: a player in a clan he does not lead (joined another player's clan instead of making one, at the
     * start or after disbanding his own) skips the base chapters (other-clan.skip-chapters) and goes to the first step
     * of other-clan.to-chapter. Not counted as skipped: the finish reward stays.
     */
    boolean otherClanJump(Session s, Steps.Step cur) {
        if (!cfg.bool("other-clan.enabled", true)) return false;
        List<String> from = cfg.list("other-clan.skip-chapters");
        if (from.isEmpty()) from = List.of("first", "protect");
        Steps.Chapter ch = steps.chapters.get(cur.chapter());
        if (from.stream().noneMatch(ch.id()::equalsIgnoreCase)) return false;
        UUID u = s.id;
        UUID clan = GenMenuApi.clanOf(u);
        if (clan == null) return false;
        var info = com.dex.gencore.GenCorePlugin.instance().clans().info(clan);
        if (info == null || info.leader() == null || info.leader().equals(u)) return false;
        String to = cfg.str("other-clan.to-chapter", "gear");
        Steps.Chapter target = null;
        for (Steps.Chapter c : steps.chapters) if (c.id().equalsIgnoreCase(to)) target = c;
        if (target == null || target.index() <= ch.index()) return false;
        s.index = target.steps().get(0).index();
        send(s.player, "other-clan-skip", "chapter", Text.plain(target.name()));
        s.begin(true);
        data.save();
        return true;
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
        if (st != null) data.add(p.getUniqueId(), "skipped", st.id());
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

    /** Start of the focus overlay in a menu title: white, -8 px, then the overlay glyph, then back to the title. */
    private static final String FOCUS_START = "\u00a7f" + Glyphs.of(0xE000);
    private static final String FOCUS_END = Glyphs.of(0xE001) + "\u00a7r";

    /**
     * Lights the menu buttons the current step asks for (glint + "[Bấm vào đây]"). With {@code focus} and the
     * tutorial pack loaded (owner 27/11/2026) the menu title also carries an overlay: the whole menu darker and a
     * yellow frame on the slot to press. The menu items stay as they are.
     */
    private void highlight() {
        hintTick++;
        for (Session s : sessions.values()) {
            try {
                menuItemGlint(s);
            } catch (RuntimeException ignored) {
                // never breaks the highlight
            }
            Steps.Step st = s.step();
            var view = s.player.getOpenInventory();
            Inventory top = view.getTopInventory();
            boolean menu = top.getType() != InventoryType.CRAFTING && top.getType() != InventoryType.PLAYER;
            if (!menu) continue;
            Object holder = top.getHolder(false);
            String holderName = holder == null ? "" : holder.getClass().getSimpleName();
            List<String> names = new ArrayList<>();
            List<String> mats = new ArrayList<>();
            List<String> inv = new ArrayList<>();
            if (st != null && !s.hidden) {
                names.addAll(st.list("highlight"));
                mats.addAll(st.list("highlight-materials"));
                inv.addAll(st.list("highlight-inventory"));
                boolean guided = !names.isEmpty() || !mats.isEmpty() || !inv.isEmpty() || st.type().equals("CORE");
                // bought already (Điểm hồi sinh in the bag): no more pointing at the shop
                String unless = st.str("highlight-unless-kind", "");
                if (!unless.isEmpty() && s.countKind(unless) > 0) {
                    names.clear();
                    mats.clear();
                    guided = false;
                }
                // gear / enchant: only what is still missing
                if (st.type().equals("GEAR") || st.type().equals("ENCHANT")) {
                    mats.removeIf(m -> s.done(st, Session.group(m)));
                    inv.removeIf(m -> s.done(st, Session.group(m)));
                }
                if (holderName.equals("QuantityMenu")) {
                    // the shop's quantity menu: +1 / +10 / 64 / confirm, never the item shown in it
                    names.clear();
                    mats.clear();
                    inv.clear();
                    String button = guided ? quantityButton(s, holder) : null;
                    if (button != null) names.add("=" + button);
                } else if (holderName.equals("ConfirmMenu")) {
                    // "Bạn chắc chứ?": the yes button
                    names.clear();
                    mats.clear();
                    inv.clear();
                    if (guided && s.remaining() > 0) mats.add(cfg.str("highlight.confirm-material", "LIME_CONCRETE"));
                } else if (st.type().equals("ENCHANT")) {
                    // the item shown in the enchant menu is done, or already has the enchant (owner 30/11/2026: the
                    // level reward sword with Sharpness I, its next level costs money): point at the right one in
                    // the bag instead of its level buttons
                    String key = st.str("enchant", "sharpness");
                    for (ItemStack it : top.getContents()) {
                        if (it != null && st.list("highlight-inventory").contains(it.getType().name())
                                && (s.done(st, Session.group(it.getType().name())) || Session.level(it, key) > 0)) {
                            names.clear();
                            break;
                        }
                    }
                }
            }
            // the CURRENT title: GenCore's menu changes tab with setTitle, title() keeps the one it opened with
            String title = org.bukkit.ChatColor.stripColor(view.getTitle()).toLowerCase(Locale.ROOT);
            boolean skip = false;
            for (String t : cfg.list("highlight.skip-titles")) if (!t.isBlank() && title.contains(t.toLowerCase(Locale.ROOT))) skip = true;
            boolean inMenuOfStep = st != null && inMenu(st, title, holder);
            // owner 30/11/2026: the main menu on another tab (Thư viện shows Generators / Flint Generator / Stone
            // too): the step's items are only pointed at on the step's own tab, elsewhere only the way there
            if (st != null && holder instanceof com.dex.gencore.menu.MenuFrame && !st.list("menu-path").isEmpty() && !inMenuOfStep) {
                names.clear();
                mats.clear();
                inv.clear();
            }
            int first = skip ? -1 : light(top, names, mats, false);
            // the item to pick in the player's bag (enchant menu), shown through the pack overlay only
            int bottom = -1;
            if (!skip && first < 0 && !inv.isEmpty() && inMenuOfStep) {
                if (st.type().equals("ENCHANT")) {
                    // only an item that still needs the enchant and has none of it (its level I is free)
                    bottom = s.enchantTarget(st);
                    ItemStack worn = bottom < 0 ? s.wornTarget(st) : null;
                    if (worn != null && hintTick % 4 == 0) {
                        s.player.sendActionBar(Text.color(Text.fill(msg.str("enchant-take-off",
                                "&eCởi &f%item% &era túi đồ rồi bấm vào nó để phù phép"), "item", pretty(worn.getType().name()))));
                    }
                } else {
                    ItemStack[] bag = s.player.getInventory().getStorageContents();
                    for (int i = 0; i < bag.length && i < 36; i++) {
                        if (bag[i] != null && inv.contains(bag[i].getType().name())) {
                            bottom = i;
                            break;
                        }
                    }
                }
            }
            // the main menu (owner 29/11/2026: guide through the menu): the tab of the step, else the "Đổi menu" button
            if (!skip && first < 0 && bottom < 0 && st != null && !s.hidden && holderName.equals("MenuFrame")
                    && !st.list("menu-path").isEmpty() && !inMenuOfStep && !boughtAlready(s, st)) {
                List<String> path = new ArrayList<>(st.list("menu-path"));
                java.util.Collections.reverse(path);
                // only the tab buttons / group switch: a content item with the same name (Thư viện > Generators)
                // is not the way
                for (String n : path) {
                    first = light(top, List.of(n), List.of(), true);
                    if (first >= 0) break;
                }
                if (first < 0) first = light(top, List.of("=" + cfg.str("highlight.menu-switch", "Đổi menu")), List.of(), true);
            }
            // what to press is on another page: the page arrow
            if (!skip && first < 0 && bottom < 0 && (!names.isEmpty() || !mats.isEmpty()) && holder instanceof com.dex.gencore.gui.Gui) {
                first = light(top, List.of(cfg.str("highlight.next-page", "Trang sau")), List.of(), false);
                if (first < 0) first = light(top, List.of(cfg.str("highlight.previous-page", "Trang trước")), List.of(), false);
            }
            // the overlay in the title (pack players, chest menus of 1-6 rows)
            boolean want = (first >= 0 || bottom >= 0) && st != null && st.c().bool("focus", false)
                    && cfg.bool("highlight.focus", true) && hasPack(s.player)
                    && ((top.getType() == InventoryType.CHEST && top.getSize() % 9 == 0)
                    || (top.getType() == InventoryType.HOPPER && first >= 0));
            String cur = view.getTitle();
            String plain = cur;
            int a = cur.indexOf(FOCUS_START);
            int b = a < 0 ? -1 : cur.indexOf(FOCUS_END, a);
            if (a >= 0 && b > a) plain = cur.substring(0, a) + cur.substring(b + FOCUS_END.length());
            String next = plain;
            if (want) {
                int rows = top.getSize() / 9;
                String glyph = top.getType() == InventoryType.HOPPER ? Glyphs.of(0xE700 + first)
                        : first >= 0 ? Glyphs.of(0xE100 + (rows - 1) * 64 + first) : Glyphs.of(0xE500 + (rows - 1) * 64 + bottom);
                next = FOCUS_START + glyph + FOCUS_END + plain;
            }
            if (!next.equals(cur)) view.setTitle(next);
        }
    }

    private NamespacedKey menuGlintKey;

    /** The menu item (hotbar slot 9) glints while the step is done through the menu and no menu is open. */
    private void menuItemGlint(Session s) {
        Steps.Step st = s.step();
        var top = s.player.getOpenInventory().getTopInventory();
        // owner 30/11/2026: not while the player types in chat (clan name after "Lập bang hội": the menu closed
        // for that, pointing at the menu again was wrong)
        boolean want = st != null && !s.hidden && !st.list("menu-path").isEmpty() && !boughtAlready(s, st)
                && (top.getType() == InventoryType.CRAFTING || top.getType() == InventoryType.PLAYER)
                && !GenMenuApi.awaitingChat(s.player.getUniqueId());
        var items = GenCorePlugin.instance().items();
        ItemStack[] inv = s.player.getInventory().getContents();
        for (int i = 0; i < inv.length; i++) {
            ItemStack it = inv[i];
            if (it == null || items.kind(it) != GenItems.Kind.MENU) continue;
            ItemMeta m = it.getItemMeta();
            boolean has = m.getPersistentDataContainer().has(menuGlintKey, PersistentDataType.BYTE);
            if (want == has) continue;
            if (want) {
                m.setEnchantmentGlintOverride(true);
                m.getPersistentDataContainer().set(menuGlintKey, PersistentDataType.BYTE, (byte) 1);
            } else {
                m.setEnchantmentGlintOverride(null);
                m.getPersistentDataContainer().remove(menuGlintKey);
            }
            it.setItemMeta(m);
            s.player.getInventory().setItem(i, it);
        }
        menuHint(s, want);
    }

    private int hintTick;
    private final java.util.Set<UUID> dimmed = ConcurrentHashMap.newKeySet();

    /**
     * Owner 29/11/2026: many do not know the menu exists. While the step needs it and no menu is open: the screen is
     * dimmed down to the hotbar (title glyph of the pack), a frame + arrow sits on hotbar slot 9 (actionbar glyph, no
     * text) and the subtitle says what to do. Without the pack: only the subtitle. Not over the step's own title.
     */
    private void menuHint(Session s, boolean want) {
        Player p = s.player;
        // a step that just began shows its own title: no dim over it, and no clearing it either
        boolean recent = System.currentTimeMillis() - s.beganAt < cfg.integer("menu-hint.delay-seconds", 5) * 1000L;
        if (!want || recent) {
            if (dimmed.remove(p.getUniqueId()) && !recent) {
                p.clearTitle();
                p.sendActionBar(net.kyori.adventure.text.Component.empty());
            }
            return;
        }
        if (hintTick % 4 != 0 && dimmed.contains(p.getUniqueId())) return;
        boolean pack = hasPack(p);
        String sub = cfg.str("menu-hint.subtitle", "&fSau đó nhấn chuột phải");
        String big = cfg.str("menu-hint.title", "&eChuyển sang Ô công cụ thứ 9");
        // owner 01/12/2026: no dark layer over the screen any more (menu-hint.dim: true brings it back)
        boolean dim = pack && cfg.bool("menu-hint.dim", false);
        p.showTitle(net.kyori.adventure.title.Title.title(Text.color(dim ? dimTitle(big) : big), Text.color(sub),
                net.kyori.adventure.title.Title.Times.times(Duration.ZERO, Duration.ofMillis(2500), Duration.ofMillis(300))));
        if (pack) p.sendActionBar(Text.color("&f" + Glyphs.of(0xE800)));
        dimmed.add(p.getUniqueId());
    }

    /**
     * The dim (321 px: two halves) with a line of text centred on it: dim, back by 160 + w/2, the text, on by 160 - w/2
     * (w = estimated width of the text), so the whole is 321 px wide and both stay centred.
     */
    private static String dimTitle(String text) {
        int w = textWidth(text);
        return "&f" + Glyphs.of(0xE801) + Glyphs.of(0xE003) + Glyphs.of(0xE802) + "&r" + space(-(160 + w / 2)) + text + "&r"
                + space(160 - w / 2);
    }

    /** Spacer glyphs of the tutorial pack: U+E010+i = -(2^i) px, U+E020+i = +(2^i) px. */
    private static String space(int px) {
        StringBuilder sb = new StringBuilder();
        int base = px < 0 ? 0xE010 : 0xE020;  // old code points, see Glyphs
        int n = Math.abs(px);
        for (int i = 8; i >= 0; i--) {
            while (n >= (1 << i)) {
                sb.append(Glyphs.of(base + i));
                n -= 1 << i;
            }
        }
        return sb.toString();
    }

    /** Width of a line in Minecraft's default font (close enough for centring): bold adds 1 px a character. */
    private static int textWidth(String legacy) {
        boolean bold = false;
        int w = 0;
        for (int i = 0; i < legacy.length(); i++) {
            char c = legacy.charAt(i);
            if ((c == '&' || c == '\u00a7') && i + 1 < legacy.length()) {
                char k = Character.toLowerCase(legacy.charAt(i + 1));
                if (k == 'l') bold = true;
                else if (k == 'r' || "0123456789abcdef".indexOf(k) >= 0) bold = false;
                if (k == '#') i += 7;
                else i++;
                continue;
            }
            int cw = switch (c) {
                case ' ' -> 4;
                case 'i', '!', '.', ',', ':', ';', '|', '\'' -> 2;
                case 'l' -> 3;
                case 't', 'I', '[', ']' -> 4;
                case 'f', 'k', '<', '>', '(', ')' -> 5;
                default -> 6;
            };
            w += cw + (bold ? 1 : 0);
        }
        return w;
    }

    /**
     * The step's own menus are open: the main menu on the step's tab (by tab id: tab titles do not always say the
     * tab's name, the enchant tab's does not), its tab title (menu-path without =) or one of {@code inventory-in}.
     */
    static boolean inMenu(Steps.Step st, String title, Object holder) {
        if (holder instanceof com.dex.gencore.menu.MenuFrame f) {
            List<String> tabs = menuTabs(st);
            if (!tabs.isEmpty()) return tabs.contains(f.currentTabId());
        }
        return inMenu(st, title);
    }

    /**
     * Tab ids of the main menu that are the step's menu: {@code menu-tab} of steps.yml, else from the menu-path
     * labels (defaults in code so older steps.yml files work as they are).
     */
    static List<String> menuTabs(Steps.Step st) {
        List<String> out = new ArrayList<>(st.list("menu-tab"));
        if (!out.isEmpty()) return out;
        for (String n : st.list("menu-path")) {
            String id = DEFAULT_TABS.get((n.startsWith("=") ? n.substring(1) : n).toLowerCase(Locale.ROOT));
            if (id != null) out.add(id);
        }
        return out;
    }

    private static final java.util.Map<String, String> DEFAULT_TABS = java.util.Map.of(
            "phù phép", "enchant",
            "block thủ", "shop:protection",
            "turret & tiện ích", "shop:utility+turrets",
            "chiến đấu & công cụ", "shop:tools+combat",
            "generators", "shop:generators",
            "quà online", "playtime",
            "sự kiện", "events",
            "thành viên bang hội", "team-members");

    private static boolean inMenu(Steps.Step st, String title) {
        List<String> names = new ArrayList<>(st.list("inventory-in"));
        for (String n : st.list("menu-path")) names.add(n.startsWith("=") ? n.substring(1) : n);
        for (String n : names) if (!n.isBlank() && title.contains(n.toLowerCase(Locale.ROOT))) return true;
        return false;
    }

    /** highlight-unless-kind satisfied (Điểm hồi sinh bought): no more pointing at the shop / menu. */
    private static boolean boughtAlready(Session s, Steps.Step st) {
        String unless = st.str("highlight-unless-kind", "");
        return !unless.isEmpty() && s.countKind(unless) > 0;
    }

    /**
     * Glints the slots matching the names / materials (a name starting with = must match whole); first slot or -1.
     * {@code navOnly}: only the main menu's tab buttons and group switch.
     */
    private int light(Inventory top, List<String> names, List<String> mats, boolean navOnly) {
        if (names.isEmpty() && mats.isEmpty()) return -1;
        int first = -1;
        int exact = -1;
        for (int i = 0; i < top.getSize(); i++) {
            if (navOnly && !com.dex.gencore.menu.MenuFrame.navigationSlot(i)) continue;
            ItemStack it = top.getItem(i);
            if (it == null || it.getType().isAir() || !it.hasItemMeta()) continue;
            ItemMeta meta = it.getItemMeta();
            boolean hit = mats.contains(it.getType().name());
            boolean whole = false;
            if (!hit && meta.hasDisplayName() && meta.displayName() != null) {
                String name = PlainTextComponentSerializer.plainText().serialize(meta.displayName()).toLowerCase(Locale.ROOT).trim();
                for (String n : names) {
                    if (n.startsWith("=")) {
                        if (name.equals(n.substring(1).toLowerCase(Locale.ROOT).trim())) {
                            hit = true;
                            whole = true;
                        }
                    } else if (!n.isBlank() && name.contains(n.toLowerCase(Locale.ROOT))) {
                        hit = true;
                    }
                }
            }
            if (!hit) continue;
            if (first < 0) first = i;
            if (whole && exact < 0) exact = i;
            if (meta.getPersistentDataContainer().has(markKey, PersistentDataType.BYTE)) continue;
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
        // a whole-name match (the level button "Sharpness I") goes before a partial one (the enchant "Sharpness I - VI")
        return exact >= 0 ? exact : first;
    }

    /**
     * The button of GenShop's quantity menu to press now (owner 27/11/2026): +1 / +10 / "set 64" until the amount the
     * step still needs, then confirm. null when nothing is needed.
     */
    private String quantityButton(Session s, Object holder) {
        int need = Math.min(64, s.remaining());
        if (need <= 0) return null;
        int qty = 1;
        try {
            var f = holder.getClass().getDeclaredField("qty");
            f.setAccessible(true);
            qty = f.getInt(holder);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // older GenShop: guess 1
        }
        Cfg q = cfg.section("highlight.quantity");
        String plus1 = q == null ? "+1" : q.str("plus-1", "+1");
        if (qty == need) return q == null ? "Xác nhận" : q.str("confirm", "Xác nhận");
        if (qty > need) return need == 1 ? (q == null ? "Đặt thành 1" : q.str("set-1", "Đặt thành 1")) : (q == null ? "-1" : q.str("minus-1", "-1"));
        if (need >= 64) return q == null ? "Đặt thành 64" : q.str("set-64", "Đặt thành 64");
        if (need - qty >= 10) return q == null ? "+10" : q.str("plus-10", "+10");
        return plus1;
    }

    /** Whether the player loaded the tutorial pack (pack.mode: see {@link #packMode()}). */
    boolean hasPack(Player p) {
        if (packMode().equals("off")) return false;
        return packLoaded.contains(p.getUniqueId());
    }

    /**
     * pack.mode: send = this plugin sends gentutorial-pack.zip (pack.url); itemsadder = the pack is put into
     * ItemsAdder's contents and comes with its pack (any pack loaded counts); server = merged by hand into the server
     * pack; off. auto (default) = itemsadder when ItemsAdder is installed, else send.
     */
    String packMode() {
        String mode = cfg == null ? "auto" : cfg.str("pack.mode", "auto").toLowerCase(Locale.ROOT).trim();
        if (mode.equals("auto")) {
            return Bukkit.getPluginManager().getPlugin("ItemsAdder") != null ? "itemsadder" : "send";
        }
        return mode;
    }

    /**
     * pack.mode itemsadder: the pack (without pack.mcmeta) in plugins/ItemsAdder/contents/gentutorial/resourcepack,
     * written again only when the bundled pack changed (.gentutorial-pack.sha1): then /iazip once.
     */
    private void installIntoItemsAdder(byte[] zip) {
        if (!packMode().equals("itemsadder")) return;
        File ia = new File(getDataFolder().getParentFile(), "ItemsAdder");
        File root = new File(ia, "contents" + File.separator + "gentutorial");
        File marker = new File(root, ".gentutorial-pack.sha1");
        String hash = java.util.HexFormat.of().formatHex(packHash);
        try {
            if (marker.isFile() && java.nio.file.Files.readString(marker.toPath()).trim().equals(hash)) return;
            File rp = new File(root, "resourcepack");
            if (rp.isDirectory()) {
                try (var walk = java.nio.file.Files.walk(rp.toPath())) {
                    for (java.nio.file.Path f : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                        java.nio.file.Files.delete(f);
                    }
                }
            }
            int n = 0;
            try (var in = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(zip))) {
                for (java.util.zip.ZipEntry e; (e = in.getNextEntry()) != null; ) {
                    if (e.isDirectory() || !e.getName().startsWith("assets/")) continue;
                    File out = new File(rp, e.getName().replace('/', File.separatorChar));
                    if (!out.toPath().normalize().startsWith(rp.toPath().normalize())) continue;
                    out.getParentFile().mkdirs();
                    java.nio.file.Files.write(out.toPath(), in.readAllBytes());
                    n++;
                }
            }
            java.nio.file.Files.writeString(marker.toPath(), hash);
            getLogger().warning("Tutorial pack (" + n + " files) put into plugins/ItemsAdder/contents/gentutorial: "
                    + "run /iazip once so players get it with the ItemsAdder pack");
        } catch (java.io.IOException ex) {
            getLogger().warning("Cannot put the tutorial pack into ItemsAdder: " + ex.getMessage());
        }
    }

    /** Owner 27/11/2026: a new clan (one member, no cube) gets 1 Lõi Cube, once per player per season. */
    private void coreGifts() {
        if (!cfg.bool("core-gift", true)) return;
        GenCorePlugin core = GenCorePlugin.instance();
        if (core == null) return;
        for (Player p : Bukkit.getOnlinePlayers()) {
            UUID clan = GenMenuApi.clanOf(p.getUniqueId());
            if (clan == null || GenMenuApi.playerData(p.getUniqueId(), "tutorial-core-gift") != null) continue;
            if (GenMenuApi.clanMembers(clan).size() > 1 || core.cubes().count(clan) > 0) continue;
            GenMenuApi.playerData(p.getUniqueId(), "tutorial-core-gift", "1");
            // owner 01/12/2026 (later): every account that makes a clan gets the core, no per-IP limit
            for (ItemStack left : p.getInventory().addItem(core.items().core()).values()) {
                p.getWorld().dropItemNaturally(p.getLocation(), left);
            }
            send(p, "core-gift");
        }
    }

    /**
     * The player's IP as an id of its own (one per address) for "once per IP" rewards kept with GenCore's player data;
     * null for loopback / unknown (a proxy without IP forwarding never blocks everybody).
     */
    static UUID ipId(Player p) {
        var a = p.getAddress();
        if (a == null || a.getAddress() == null || a.getAddress().isLoopbackAddress()) return null;
        return UUID.nameUUIDFromBytes(("ip:" + a.getAddress().getHostAddress()).getBytes(java.nio.charset.StandardCharsets.UTF_8));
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
            flag = "shop." + group;
        } else if (parts[0].equals("enchant") && parts.length >= 3) {
            if (!cfg.list("free.enchant-steps").contains(step)) return false;
            if (!cfg.str("free.enchant." + group, "").equalsIgnoreCase(parts[2])) return false;
            flag = "enchant." + group;
        } else {
            return false;
        }
        if (data.list(p.getUniqueId(), "free").contains(flag)) return false;
        data.add(p.getUniqueId(), "free", flag);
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

    // ------------------------------------------------------------------ resource pack (focus overlay)

    /** Id of the tutorial pack (sent next to the server's own pack). */
    static final UUID PACK_ID = UUID.nameUUIDFromBytes("gentutorial-pack".getBytes(java.nio.charset.StandardCharsets.UTF_8));

    /** Writes the bundled pack to plugins/GenTutorial/gentutorial-pack.zip (to upload) and keeps its SHA-1. */
    private void preparePack() {
        try {
            saveResource("gentutorial-pack.zip", true);
            byte[] zip = java.nio.file.Files.readAllBytes(new File(getDataFolder(), "gentutorial-pack.zip").toPath());
            packHash = java.security.MessageDigest.getInstance("SHA-1").digest(zip);
            installIntoItemsAdder(zip);
        } catch (Exception ex) {
            getLogger().warning("Cannot prepare gentutorial-pack.zip: " + ex.getMessage());
        }
    }

    private void sendPack(Player p) {
        if (!packMode().equals("send")) return;
        String url = cfg.str("pack.url", "");
        if (url.isBlank() || packHash == null) return;
        p.addResourcePack(PACK_ID, url, packHash, Text.legacy(cfg.str("pack.prompt", "")), false);
    }

    /** The finish fireworks hurt nobody. */
    @EventHandler(ignoreCancelled = true)
    public void onFireworkHit(org.bukkit.event.entity.EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof org.bukkit.entity.Firework fw
                && fw.getPersistentDataContainer().has(new NamespacedKey(this, "nodamage"), PersistentDataType.BYTE)) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onPackStatus(org.bukkit.event.player.PlayerResourcePackStatusEvent event) {
        // itemsadder / server: the server's pack (whatever id it is sent with) carries the tutorial glyphs
        if (packMode().equals("send") && !PACK_ID.equals(event.getID())) return;
        UUID u = event.getPlayer().getUniqueId();
        switch (event.getStatus()) {
            case SUCCESSFULLY_LOADED -> {
                packLoaded.add(u);
                packPending.remove(u);
            }
            case DECLINED, FAILED_DOWNLOAD, FAILED_RELOAD, INVALID_URL, DISCARDED -> {
                packLoaded.remove(u);
                packPending.remove(u);
            }
            default -> packPending.add(u);
        }
    }

    // ------------------------------------------------------------------ events

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        // GenBots' bots: no tutorial, no pack
        if (p.hasMetadata("genbots-bot")) return;
        sendPack(p);
        // owner 27/11/2026: new = not in data.yml (not the world's playerdata, which a map change wipes)
        boolean first = !data.known(p.getUniqueId());
        // the choice menu counts the walk from here (owner 09/12/2026: no fixed delay)
        String st0 = data.get(p.getUniqueId(), "state");
        if ("choosing".equals(st0) || st0 == null || st0.equals("not-started")) {
            choiceAnchor.put(p.getUniqueId(), p.getLocation());
            choiceCandidates.add(p.getUniqueId());
        }
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (!p.isOnline() || sessions.containsKey(p.getUniqueId())) return;
            UUID u = p.getUniqueId();
            String st = state(u);
            choiceCandidates.remove(u);
            data.set(u, "name", p.getName());
            if ("running".equals(st)) {
                resume(p);
            } else if ("choosing".equals(st)) {
                // left without choosing: asked again
                offerChoice(p, false);
            } else if (st == null || st.equals("not-started")) {
                if ((first && cfg.bool("auto-start.new-players", true)) || cfg.bool("auto-start.existing-players", false)) {
                    offerChoice(p, false);
                } else if (st == null) {
                    data.set(u, "state", "not-started");
                }
            }
        }, Math.max(1, cfg.integer("auto-start.delay-seconds", 3)) * 20L);
    }

    /**
     * Owner 01/12/2026: the base map was made new, every core is gone. Players doing the tutorial between the cube
     * step and the last step that needs the base (home) go back to "Tới Cube" (a new free cube), online or not.
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onMapReset(com.dex.gencore.api.event.MapResetEvent event) {
        Steps.Step cube = null;
        int lastBase = -1;
        for (Steps.Step st : steps.all) {
            if (cube == null && st.type().equals("TELEPORT")) cube = st;
            if (st.type().equals("HOME") || st.type().equals("CORE") || st.type().equals("PLACE_GENS")) lastBase = st.index();
        }
        if (cube == null) return;
        int moved = 0;
        for (UUID u : data.players()) {
            if (!"running".equals(state(u))) continue;
            Steps.Step st = steps.byId(data.get(u, "step"));
            if (st == null || st.index() <= cube.index() || st.index() > lastBase) continue;
            data.set(u, "step", cube.id());
            data.set(u, "cube", null);
            moved++;
            Session old = sessions.remove(u);
            if (old != null) {
                old.end();
                Player p = old.player;
                if (p.isOnline()) {
                    Session s = new Session(this, p, cube.index());
                    sessions.put(u, s);
                    s.begin(true);
                }
            }
        }
        data.save();
        if (moved > 0) getLogger().info("Map reset: " + moved + " player(s) back to the tutorial step " + cube.id());
    }

    /** Owner 01/12/2026: block thủ placed by a player in the tutorial (the wall step of a clan of several). */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(org.bukkit.event.block.BlockPlaceEvent event) {
        Player p = event.getPlayer();
        if (!sessions.containsKey(p.getUniqueId())) return;
        com.dex.gencore.util.BlockPos pos = com.dex.gencore.util.BlockPos.of(event.getBlock().getLocation());
        Bukkit.getScheduler().runTask(this, () -> {
            if (com.dex.gencore.GenCorePlugin.instance().protections().at(pos) == null) return;
            UUID u = p.getUniqueId();
            String v = data.get(u, "placed-protection");
            int n;
            try {
                n = v == null ? 0 : Integer.parseInt(v);
            } catch (NumberFormatException ex) {
                n = 0;
            }
            data.set(u, "placed-protection", n + 1);
        });
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        Session s = sessions.remove(event.getPlayer().getUniqueId());
        if (s != null) s.end();
        packLoaded.remove(event.getPlayer().getUniqueId());
        packPending.remove(event.getPlayer().getUniqueId());
        choiceAnchor.remove(event.getPlayer().getUniqueId());
        choiceCandidates.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onOpen(InventoryOpenEvent event) {
        if (!(event.getPlayer() instanceof Player p)) return;
        Session s = sessions.get(p.getUniqueId());
        if (s == null) return;
        String title = org.bukkit.ChatColor.stripColor(event.getView().getTitle());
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
            // the "[Về căn cứ]" button: back to the base (owner 30/11/2026)
            case "ve", "home", "back" -> {
                if (s == null) send(p, "not-running");
                else s.goBack();
            }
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
            default -> {
                // owner 27/11/2026: one time only; finished = no more /huongdan, in progress = the menu
                String st = state(p.getUniqueId());
                if ("done".equals(st)) {
                    send(p, "already-done");
                    return true;
                }
                if (s == null) {
                    if (!"running".equals(st)) {
                        // not started / declined / not chosen yet: the choice menu (accept = reward at the end)
                        offerChoice(p, true);
                        return true;
                    }
                    resume(p);
                }
                GuideMenu.open(this, p);
            }
        }
        return true;
    }

    private boolean admin(CommandSender s, String[] a) {
        if (!s.hasPermission("gentutorial.admin")) return true;
        String sub = a.length == 0 ? "" : a[0].toLowerCase(Locale.ROOT);
        if (sub.equals("reload")) {
            // the file wins: what the owner edited by hand is read again, sessions follow it
            for (Session x : sessions.values()) x.end();
            sessions.clear();
            data.load();
            load();
            // pack.mode may have changed (e.g. to itemsadder): the pack goes into ItemsAdder now if it is not there yet
            preparePack();
            for (Player p : Bukkit.getOnlinePlayers()) resume(p);
            send(s, "reloaded");
            return true;
        }
        if (a.length < 2 || sub.isEmpty()) {
            send(s, "admin-help");
            return true;
        }
        Player online = Bukkit.getPlayerExact(a[1]);
        UUID u = online != null ? online.getUniqueId() : data.byName(a[1]);
        if (u == null) {
            send(s, "admin-bad");
            return true;
        }
        String name = online != null ? online.getName() : a[1];
        switch (sub) {
            case "info" -> {
                send(s, "admin-info", "player", name, "state", dash(data.get(u, "state")), "step", dash(data.get(u, "step")),
                        "skipped", data.list(u, "skipped").isEmpty() ? "-" : String.join(", ", data.list(u, "skipped")),
                        "started", dash(data.get(u, "started")), "finished", dash(data.get(u, "finished")));
                return true;
            }
            case "again" -> again(u);
            case "done" -> markDone(u);
            case "step" -> {
                Steps.Step st = a.length > 2 ? steps.byId(a[2]) : null;
                if (st == null || online == null) {
                    send(s, "admin-bad");
                    return true;
                }
                jump(online, st);
            }
            default -> {
                send(s, "admin-help");
                return true;
            }
        }
        send(s, "admin-done", "player", name);
        return true;
    }

    private static String dash(String v) {
        return v == null ? "-" : v;
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command command, String alias, String[] a) {
        List<String> out = new ArrayList<>();
        if (command.getName().equalsIgnoreCase("gentutorial")) {
            if (!s.hasPermission("gentutorial.admin")) return out;
            if (a.length == 1) out.addAll(List.of("reload", "info", "again", "step", "done"));
            else if (a.length == 2) for (Player p : Bukkit.getOnlinePlayers()) out.add(p.getName());
            else if (a.length == 3 && a[0].equalsIgnoreCase("step")) for (Steps.Step st : steps.all) out.add(st.id());
        } else if (a.length == 1) {
            out.addAll(List.of("skip", "off", "on", "ve"));
        }
        String last = a.length == 0 ? "" : a[a.length - 1].toLowerCase(Locale.ROOT);
        out.removeIf(x -> !x.toLowerCase(Locale.ROOT).startsWith(last));
        return out;
    }
}
