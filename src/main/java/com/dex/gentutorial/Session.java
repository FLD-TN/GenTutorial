package com.dex.gentutorial;

import com.dex.gencore.GenCorePlugin;
import com.dex.gencore.api.GenMenuApi;
import com.dex.gencore.item.GenItems;
import com.dex.gencore.util.BlockPos;
import com.dex.gencore.util.CubePos;
import com.dex.gencore.util.Text;
import com.dex.gencore.world.Cubes;
import com.dex.gencore.world.Generators;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.World;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * One player going through the tutorial: the step he is on, what it waits for (polled every half second, or flagged
 * by events), and what he sees (bossbar, scoreboard lines through placeholders, titles, chat, world hints).
 */
final class Session {

    private final GenTutorialPlugin plugin;
    final Player player;
    final UUID id;
    int index;
    boolean hidden;
    private final Visuals visuals;
    private final BossBar bar = BossBar.bossBar(net.kyori.adventure.text.Component.empty(), 0f, BossBar.Color.GREEN,
            BossBar.Overlay.PROGRESS);
    private boolean barShown;

    // per step
    private boolean flag;
    private int counter;
    /** Groups bought (GEAR) or enchanted (ENCHANT) during this step, from GenShop / GenEnchant signals. */
    final java.util.Set<String> groups = new java.util.HashSet<>();
    private int lastDrops = -1;
    private long droppedAt;
    /** Drops sold (GenCore stat) when the step began: any way of selling counts (hand, /sell, auto-sell, piles). */
    private double soldAtBegin;
    private Map<BlockPos, String> genTypes = new HashMap<>();
    private int finderTicks;
    private long nextFindAt;
    long skipConfirmAt;
    /** Away from the base during a base step: when the "[Về căn cứ]" line was last sent, and whether he was away. */
    private long awayNoticeAt;
    private boolean wasAway;
    private long backAt;
    /** When the current step began (the menu hint waits until its title is over). */
    long beganAt;
    private int tick;

    /** Board lines for the placeholders (read from any thread). */
    volatile List<String> board = List.of();
    volatile String boardTitle = "";

    Session(GenTutorialPlugin plugin, Player player, int index) {
        this.plugin = plugin;
        this.player = player;
        this.id = player.getUniqueId();
        this.index = index;
        this.visuals = new Visuals(plugin, player);
        this.hidden = "true".equals(plugin.data().get(id, "hidden"));
    }

    Steps.Step step() {
        List<Steps.Step> all = plugin.steps().all;
        return index >= 0 && index < all.size() ? all.get(index) : null;
    }

    // ------------------------------------------------------------------ lifecycle

    /** Shows the step: title, chat lines, resets what it counts. */
    void begin(boolean announce) {
        Steps.Step s = step();
        if (s == null) return;
        flag = false;
        counter = 0;
        groups.clear();
        lastDrops = count(GenItems.Kind.DROP);
        droppedAt = 0;
        soldAtBegin = sold();
        genTypes = gens();
        finderTicks = 0;
        nextFindAt = 0;
        plugin.data().set(id, "step", s.id());
        beganAt = System.currentTimeMillis();
        if (!announce) return;
        player.showTitle(Title.title(Text.color(plugin.msg().str("step-title", "&a&lHƯỚNG DẪN")),
                Text.color(fill(s, s.str("subtitle", ""))),
                Title.Times.times(Duration.ofMillis(250), Duration.ofMillis(4500), Duration.ofMillis(500))));
        // blank lines around the explanation so it stands apart from players' chat (owner 27/11/2026)
        List<String> chat = new ArrayList<>(s.list("chat"));
        // what to do now, with the command (owner 27/11/2026: the title / bossbar may be missed)
        String hint = s.str("hint", "");
        if (!hint.isEmpty()) chat.add(Text.fill(plugin.msg().str("chat-hint", "&e&lCẦN LÀM &7| &f%hint%"), "hint", hint));
        if (!chat.isEmpty()) {
            int pad = Math.max(0, plugin.cfg().integer("chat-padding", 3));
            for (int i = 0; i < pad; i++) player.sendMessage(net.kyori.adventure.text.Component.empty());
            for (String line : chat) player.sendMessage(Text.color(line));
            for (int i = 0; i < pad; i++) player.sendMessage(net.kyori.adventure.text.Component.empty());
        }
        player.playSound(player.getLocation(), org.bukkit.Sound.BLOCK_NOTE_BLOCK_PLING, 0.7f, 1.4f);
    }

    void end() {
        visuals.clear();
        if (barShown) player.hideBossBar(bar);
        barShown = false;
    }

    void setHidden(boolean h) {
        hidden = h;
        plugin.data().set(id, "hidden", h ? Boolean.TRUE : null);
        if (h) {
            visuals.clear();
            if (barShown) player.hideBossBar(bar);
            barShown = false;
        }
    }

    void onEvent(String what) {
        Steps.Step s = step();
        if (s == null) return;
        if (s.type().equals("EVENT") && what.startsWith(s.str("event", "-"))) flag = true;
        // owner 30/11/2026: things done before their step count when the step comes (upgraded a generator early)
        if (what.equals("gen-upgrade")) plugin.data().add(id, "did", "gen-upgrade");
        String[] p = what.split(":");
        if (p.length < 2) return;
        // owner 01/12/2026: block thủ / generators bought in the shop while on their "buy" step (any kind; what was
        // given or held before does not count: the player must learn to buy them). item-buy:<KIND>:<n>
        if (p[0].equals("item-buy") && p.length >= 3) {
            if (s.type().equals("ITEMS") && kind(s.str("kind", "GENERATOR")).name().equals(p[1])) {
                int n;
                try {
                    n = Integer.parseInt(p[2]);
                } catch (NumberFormatException ex) {
                    n = 0;
                }
                plugin.data().set(id, "bought." + s.id(), bought(s) + n);
            }
            return;
        }
        String group = group(p[1]);
        // owner 27/11/2026: count what is bought / enchanted during the tutorial (any step: an enchant done early
        // counts later), never what the inventory already held (kits, OP)
        if (p[0].equals("shop-buy") && GEAR.contains(group)) plugin.data().add(id, "did", "buy:" + group);
        if (p[0].equals("enchant") && p.length >= 3) plugin.data().add(id, "did", "enchant:" + group + ":" + p[2].toLowerCase(Locale.ROOT));
    }

    private boolean sethomeTold;

    private static boolean sethomeStep(Steps.Step s) {
        for (String c : s.list("commands")) if (c.toLowerCase(Locale.ROOT).contains("sethome")) return true;
        return false;
    }

    /** Block thủ this player placed during the tutorial (counted by the plugin on every place). */
    int placedProtections() {
        String v = plugin.data().get(id, "placed-protection");
        try {
            return v == null ? 0 : Integer.parseInt(v);
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    /** Block thủ bought in the shop while on this step (must-buy). */
    int bought(Steps.Step s) {
        String v = plugin.data().get(id, "bought." + s.id());
        try {
            return v == null ? 0 : Integer.parseInt(v);
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    /** Whether a group was bought (GEAR) / enchanted with the step's enchant (ENCHANT) during the tutorial. */
    boolean done(Steps.Step s, String group) {
        List<String> did = plugin.data().list(id, "did");
        if (s.type().equals("GEAR")) return did.contains("buy:" + group);
        if (s.type().equals("ENCHANT")) {
            String key = s.str("enchant", "sharpness").toLowerCase(Locale.ROOT);
            return did.contains("enchant:" + group + ":" + key) || alreadyEnchanted(group, key);
        }
        return false;
    }

    /**
     * Owner 30/11/2026: the player's items of a group (sword, helmet...) all carry the step's enchant already (the
     * level 1 reward Wooden Sword has Sharpness I): nothing is left to enchant for free, the group counts as done.
     * One item of the group without it (the sword bought in the tutorial) = still to do, on that item.
     */
    private boolean alreadyEnchanted(String group, String key) {
        boolean with = false;
        for (ItemStack it : player.getInventory().getContents()) {
            if (it == null || it.getType().isAir() || !group(it.getType().name()).equals(group)) continue;
            if (!enchantable(it)) continue;
            if (level(it, key) > 0) with = true;
            else return false;
        }
        return with;
    }

    /** Not a GenCore item (generators, bombs...): those never take enchants, generator pickaxes do. */
    private static boolean enchantable(ItemStack it) {
        GenItems.Kind k = GenCorePlugin.instance().items().kind(it);
        return k == null || k == GenItems.Kind.PICKAXE;
    }

    /** Level of a vanilla enchant (by key, e.g. sharpness) on an item, 0 when none. */
    static int level(ItemStack it, String key) {
        if (it == null) return 0;
        Enchantment e = Registry.ENCHANTMENT.get(NamespacedKey.minecraft(key.toLowerCase(Locale.ROOT)));
        return e == null ? 0 : it.getEnchantmentLevel(e);
    }

    /**
     * ENCHANT: the bag slot (0-35) to pick in the enchant menu: an item of the step that still needs the enchant
     * and does not have it yet (level I is the free one), -1 when none. Never an item already enchanted with it.
     */
    int enchantTarget(Steps.Step s) {
        String key = s.str("enchant", "sharpness");
        List<String> mats = s.list("highlight-inventory");
        ItemStack[] bag = player.getInventory().getStorageContents();
        for (int i = 0; i < bag.length && i < 36; i++) {
            ItemStack it = bag[i];
            if (it == null || !mats.contains(it.getType().name()) || !enchantable(it)) continue;
            if (done(s, group(it.getType().name()))) continue;
            if (level(it, key) == 0) return i;
        }
        return -1;
    }

    /** ENCHANT: a group still to do has no item at all in the bag or worn. */
    private boolean missingItem(Steps.Step s) {
        for (String g : groupOf(s)) {
            if (done(s, g)) continue;
            boolean has = false;
            for (ItemStack it : player.getInventory().getContents()) {
                if (it != null && group(it.getType().name()).equals(g) && enchantable(it)) has = true;
            }
            if (!has) return true;
        }
        return false;
    }

    /** ENCHANT: a worn armour piece that still needs the enchant (the enchant menu only takes items from the bag). */
    ItemStack wornTarget(Steps.Step s) {
        String key = s.str("enchant", "sharpness");
        List<String> mats = s.list("highlight-inventory");
        for (ItemStack it : player.getInventory().getArmorContents()) {
            if (it == null || !mats.contains(it.getType().name()) || done(s, group(it.getType().name()))) continue;
            if (level(it, key) == 0) return it;
        }
        return null;
    }

    static final List<String> GEAR = List.of("SWORD", "PICKAXE", "HELMET", "CHESTPLATE", "LEGGINGS", "BOOTS");
    static final List<String> ARMOR = List.of("HELMET", "CHESTPLATE", "LEGGINGS", "BOOTS");

    static String group(String material) {
        String m = material.toUpperCase(Locale.ROOT);
        return m.contains("_") ? m.substring(m.lastIndexOf('_') + 1) : m;
    }

    private static List<String> groupOf(Steps.Step s) {
        String g = s.str("group", "SWORD").toUpperCase(Locale.ROOT);
        return g.equals("ARMOR") ? ARMOR : List.of(g);
    }

    /** How many more the player still has to buy in this step (quantity menu guidance). */
    int remaining() {
        Steps.Step s = step();
        if (s == null) return 0;
        return switch (s.type()) {
            case "ITEMS" -> {
                int[] p = progress(s);
                yield Math.max(0, p[1] - p[0]);
            }
            case "BEACON" -> count(GenItems.Kind.BEACON_PERSONAL) > 0 || GenCorePlugin.instance().beacons().personal(id) != null ? 0 : 1;
            default -> 1;
        };
    }

    int countKind(String kind) {
        try {
            return count(GenItems.Kind.valueOf(kind.toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException ex) {
            return 0;
        }
    }

    void onMenuOpened(String title, Object holder) {
        Steps.Step s = step();
        if (s == null) return;
        String t = title.toLowerCase(Locale.ROOT);
        switch (s.type()) {
            case "GEN_MENU" -> {
                if (holder instanceof com.dex.gencore.gui.GenMenu) flag = true;
            }
            case "OPEN_MENU", "COMMAND" -> {
                // the main menu on the step's tab (its title does not always name the tab)
                if (holder instanceof com.dex.gencore.menu.MenuFrame f
                        && GenTutorialPlugin.menuTabs(s).contains(f.currentTabId())) flag = true;
                for (String m : s.list("menus")) if (!m.isBlank() && t.contains(m.toLowerCase(Locale.ROOT))) flag = true;
            }
            default -> {
            }
        }
    }

    void onCommand(String line) {
        Steps.Step s = step();
        if (s == null || !s.type().equals("COMMAND")) return;
        String l = line.toLowerCase(Locale.ROOT).trim();
        for (String c : s.list("commands")) {
            String cc = c.toLowerCase(Locale.ROOT).trim();
            if (!l.equals(cc) && !l.startsWith(cc + " ")) continue;
            // owner 27/11/2026: /clan sethome on the marked spot of the base
            BlockPos spot = s.c().bool("stand-spot", false) ? standSpot() : null;
            if (spot != null && (!spot.world().equals(player.getWorld().getName())
                    || spot.center().distanceSquared(player.getLocation().add(0, 0.5, 0)) > 2.6)) {
                plugin.send(player, "stand-not-here");
                return;
            }
            flag = true;
        }
    }

    /** Where to stand for /clan sethome (layout.home-offset from the core). */
    BlockPos standSpot() {
        BlockPos core = corePos();
        if (core == null) return null;
        List<String> o = plugin.cfg().list("layout.home-offset");
        try {
            return core.offset(Integer.parseInt(o.get(0).trim()), Integer.parseInt(o.get(1).trim()), Integer.parseInt(o.get(2).trim()));
        } catch (RuntimeException ex) {
            return core.offset(-1, 0, -1);
        }
    }

    void onDropped() {
        droppedAt = System.currentTimeMillis();
    }

    void onWarzonePickup(int amount) {
        Steps.Step s = step();
        if (s != null && s.type().equals("WARZONE_DROPS")) counter += amount;
    }

    /** Re-shows title, chat and hints (menu click on the current chapter). */
    void reshow() {
        begin(true);
    }

    // ------------------------------------------------------------------ tick (every 10 ticks)

    void tick() {
        Steps.Step s = step();
        if (s == null) return;
        // owner 01/12/2026: in another player's clan during the base chapters: straight to the gear chapter
        if (plugin.otherClanJump(this, s)) return;
        tick++;
        int[] p = progress(s);
        boolean done = p[0] >= p[1];
        if (done) {
            plugin.advance(this);
            return;
        }
        if ((s.type().equals("OPEN_MENU") || s.type().equals("COMMAND")) && !flag) {
            var top = player.getOpenInventory().getTopInventory();
            if (top.getType() != org.bukkit.event.inventory.InventoryType.CRAFTING) {
                // the current title (tabs of GenCore's menu change it with setTitle)
                onMenuOpened(org.bukkit.ChatColor.stripColor(player.getOpenInventory().getTitle()), top.getHolder(false));
            }
        }
        updateBoard(s, p);
        if (hidden) return;
        String text = fill(s, s.str("bossbar", s.str("line", s.id())))
                .replace("%progress%", progressText(p))
                .replace("%direction%", s.type().equals("WARZONE_DROPS") ? direction() : "");
        // left / kicked from the clan after the clan step: say what to do instead of the step's text
        // enchant step with nothing of the kind left in the bag (sold, lost on death): buy one again
        if (s.type().equals("ENCHANT") && missingItem(s)) {
            text = plugin.msg().str("enchant-no-item", "Trong túi không còn món cần phù phép: mua lại ở &eMenu &7(ô số 9) &f> &cChiến Đấu &f> &#FF5555Chiến đấu & công cụ");
        }
        // the core step without a Lõi Cube (joined a clan of several, no gift): where to buy one
        if (s.type().equals("CORE") && count(GenItems.Kind.CORE) == 0) {
            text = plugin.msg().str("core-buy", "Bạn chưa có &bLõi Cube&f: mua ở &eMenu &7(ô số 9) &f> &6Cửa Hàng");
        }
        if (CLAN_STEPS.contains(s.type()) && GenMenuApi.clanOf(id) == null) {
            text = plugin.msg().str("need-clan", "&cBạn không còn trong Bang hội&f: lập hoặc vào bang &7(/clan) &fđể tiếp tục");
        } else if (away(s)) {
            // owner 30/11/2026: killed or teleported away while the step needs the base: the way back
            text = plugin.msg().str("away", "&eBạn đang ở xa căn cứ&f: bấm &a[Về căn cứ] &ftrong chat hoặc gõ &a/huongdan ve");
            long now = System.currentTimeMillis();
            // owner 01/12/2026: the chat line at most every away.repeat-seconds (2 minutes)
            if (now - awayNoticeAt > plugin.cfg().integer("away.repeat-seconds", 120) * 1000L) {
                awayNoticeAt = now;
                sendBackLine();
            }
            wasAway = true;
        } else {
            wasAway = false;
        }
        bar.name(Text.color(Text.fill(plugin.msg().str("bossbar", "&a&lHƯỚNG DẪN &7| &f%text%"), "text", text)));
        bar.progress(Math.max(0f, Math.min(1f, index / (float) Math.max(1, plugin.steps().all.size()))));
        if (!barShown) {
            player.showBossBar(bar);
            barShown = true;
        }
        if (tick % 2 == 0) hints(s);
        if (s.type().equals("WARZONE_DROPS")) guide();
    }

    /** Warzone: a big arrow on the actionbar (pack) and a dotted trail towards the nearest map generator. */
    private void guide() {
        Location t = plugin.nearestMapGen(player.getLocation());
        if (t == null) return;
        Location from = player.getLocation();
        double dx = t.getX() - from.getX();
        double dz = t.getZ() - from.getZ();
        double dist = Math.sqrt(dx * dx + dz * dz);
        String arrow = plugin.hasPack(player) ? Glyphs.of(0xE300 + sector(t)) : ARROWS[sector(t)];
        player.sendActionBar(Text.color(Text.fill(plugin.cfg().str("warzone-guide.actionbar",
                "&f%arrow% &e%blocks% block &7- &aGenerators gần nhất"), "arrow", arrow, "blocks", (int) Math.round(dist))));
        if (dist < 2 || !plugin.cfg().bool("warzone-guide.trail", true)) return;
        org.bukkit.util.Vector dir = new org.bukkit.util.Vector(dx, t.getY() - from.getY(), dz).normalize();
        Location p = from.clone().add(0, 1.1, 0);
        org.bukkit.Particle.DustOptions dust = new org.bukkit.Particle.DustOptions(org.bukkit.Color.fromRGB(85, 255, 85), 1.3f);
        for (int i = 1; i <= Math.min(10, (int) dist); i++) {
            player.spawnParticle(org.bukkit.Particle.DUST, p.clone().add(dir.clone().multiply(i)), 1, 0, 0, 0, 0, dust);
        }
    }

    private static final String[] ARROWS = {"↑", "↗", "→", "↘", "↓", "↙", "←", "↖"};

    private int sector(Location t) {
        Location from = player.getLocation();
        double targetYaw = Math.toDegrees(Math.atan2(-(t.getX() - from.getX()), t.getZ() - from.getZ()));
        double diff = ((targetYaw - from.getYaw()) % 360 + 540) % 360 - 180;
        int sector = (int) Math.round(diff / 45.0);
        return ((sector % 8) + 8) % 8;
    }

    private String progressText(int[] p) {
        return Text.fill(plugin.msg().str("progress", "&a%done%&7/&a%need%"), "done", Math.min(p[0], p[1]), "need", p[1]);
    }

    private String fill(Steps.Step s, String text) {
        return text == null ? "" : text;
    }

    private void updateBoard(Steps.Step cur, int[] p) {
        Steps.Chapter ch = plugin.steps().chapters.get(cur.chapter());
        var b = plugin.msg();
        List<String> out = new ArrayList<>();
        for (Steps.Step s : ch.steps()) {
            String line = s.str("line", s.id());
            if (s.index() < cur.index()) {
                out.add(Text.fill(b.str("board.done", "&a✔ &7%plain%"), "plain", Text.plain(line)));
            } else if (s.index() == cur.index()) {
                String prog = s.amount() > 1 ? Text.fill(b.str("board.current-progress", "&7(%done%/%need%)"),
                        "done", Math.min(p[0], p[1]), "need", p[1]) : "";
                out.add(Text.fill(b.str("board.current", "&e> &f%text% %progress%"), "text", line, "progress", prog).trim());
            } else {
                out.add(Text.fill(b.str("board.pending", "&8- &7%plain%"), "plain", Text.plain(line)));
            }
        }
        out.add("");
        out.add(b.str("board.footer", "&7/huongdan skip &8- &7/huongdan off"));
        board = List.copyOf(out);
        boardTitle = ch.name();
    }

    // ------------------------------------------------------------------ progress of the step: {done, need}

    private int[] progress(Steps.Step s) {
        GenCorePlugin core = GenCorePlugin.instance();
        UUID clan = GenMenuApi.clanOf(id);
        int need = s.amount();
        return switch (s.type()) {
            case "CLAN" -> new int[]{clan != null ? 1 : 0, 1};
            case "TELEPORT" -> new int[]{teleport(clan) ? 1 : 0, 1};
            case "CORE" -> new int[]{clan != null && core.cubes().count(clan) > 0 ? 1 : 0, 1};
            case "ITEMS" -> {
                GenItems.Kind kind = kind(s.str("kind", "GENERATOR"));
                // owner 01/12/2026: block thủ / generators must be bought in the shop during this step, any kind
                // (must-buy, on by default)
                if ((kind == GenItems.Kind.PROTECTION || kind == GenItems.Kind.GENERATOR) && s.c().bool("must-buy", true)) {
                    yield new int[]{bought(s), need};
                }
                // item-id: only that generator / block counts (owner 27/11/2026: the Clay generator of the starter
                // kit is no Flint generator)
                // owner 01/12/2026: block thủ of any kind counts (a player who bought another block is not stuck);
                // item-id there only says which one to show. item-id-strict: true = only that one (generators: on)
                String only = s.c().bool("item-id-strict", kind != GenItems.Kind.PROTECTION) ? s.str("item-id", "") : "";
                int placed = 0;
                CubePos cube = cube();
                if (cube != null && kind == GenItems.Kind.GENERATOR) {
                    for (Generators.Placed g : core.gens().in(cube)) if (only.isEmpty() || g.type().equalsIgnoreCase(only)) placed++;
                }
                if (cube != null && kind == GenItems.Kind.PROTECTION) {
                    placed = core.protections().countIn(cube, b -> only.isEmpty() || b.type().equalsIgnoreCase(only));
                }
                yield new int[]{count(kind, only) + placed, need};
            }
            case "PLACE_GENS" -> {
                // owner 01/12/2026: only generators this player placed (joined a clan whose base already has some)
                yield new int[]{core.gens().countOwnedBy(id), need};
            }
            case "PICKUP" -> {
                // auto-sell sells a pile instead of picking it up: a sale counts as picked up too
                int n = count(GenItems.Kind.DROP);
                boolean got = n > lastDrops || sold() > soldAtBegin;
                if (n < lastDrops) lastDrops = n;
                yield new int[]{got ? 1 : 0, 1};
            }
            case "SELL" -> {
                // owner 30/11/2026: any sale since the step began (right click, /sell, /sell all, auto-sell); with
                // auto-sell on there is nothing to sell by hand, the step is done
                boolean auto = core.selling() != null && core.selling().auto(player);
                yield new int[]{auto || sold() > soldAtBegin ? 1 : 0, 1};
            }
            case "GEN_UPGRADE" -> {
                BlockPos up = upgraded();
                if (up != null) {
                    visuals.panel(up.block().getLocation(), Text.fill(plugin.msg().list("overview"), "player", player.getName()),
                            plugin.cfg().integer("visuals.overview-seconds", 30));
                    yield new int[]{1, 1};
                }
                // upgraded earlier in the tutorial (before this step): no second paid upgrade needed
                yield new int[]{plugin.data().list(id, "did").contains("gen-upgrade") ? 1 : 0, 1};
            }
            case "WALL" -> {
                // owner 29/11/2026: block thủ anywhere in the cube counts (the outlined spots are only a suggestion)
                // owner 01/12/2026: in a clan of several, only the block thủ this player placed (the base of a clan he
                // joined may already have walls); alone, every block thủ of the cube is his
                if (clan != null && core.clans().members(clan).size() > 1) {
                    yield new int[]{placedProtections(), need};
                }
                CubePos cube = cube();
                yield new int[]{cube == null ? 0 : core.protections().countIn(cube, b -> true), need};
            }
            case "BEACON" -> new int[]{core.beacons().personal(id) != null ? 1 : 0, 1};
            case "GEAR" -> new int[]{gear(), need};
            case "ENCHANT" -> enchanted(s);
            case "WORLD" -> new int[]{inWarzone() ? 1 : 0, 1};
            case "WARZONE_DROPS" -> new int[]{counter, need};
            case "SPAWN" -> new int[]{GenMenuApi.inSpawn(player.getLocation()) ? 1 : 0, 1};
            case "HOME" -> new int[]{clan != null && clan.equals(GenMenuApi.cubeOwner(player.getLocation())) ? 1 : 0, 1};
            case "EVENT" -> new int[]{flag || doneBefore(s) ? 1 : 0, 1};
            // owner 01/12/2026: /clan sethome of a member without the right to set the home (joined another clan):
            // the step is not his to do, it is skipped (told once)
            case "COMMAND" -> {
                if (sethomeStep(s) && clan != null && !core.clans().can(id, "SET_HOME")) {
                    if (!sethomeTold) {
                        sethomeTold = true;
                        plugin.send(player, "sethome-no-permission");
                    }
                    yield new int[]{1, 1};
                }
                yield new int[]{flag ? 1 : 0, 1};
            }
            default -> new int[]{flag ? 1 : 0, 1}; // OPEN_MENU, GEN_MENU, COMMAND
        };
    }

    /**
     * EVENT steps: done already before the step (owner 30/11/2026: the 1 minute online reward claimed while walking
     * around, the tutorial must not wait for it forever). {@code done-if-placeholder}: a PlaceholderAPI number above 0
     * counts as done; playtime-claim defaults to %genplaytime_claimed%.
     */
    private boolean doneBefore(Steps.Step s) {
        String def = s.str("event", "").startsWith("playtime-claim") ? "%genplaytime_claimed%" : "";
        String ph = s.str("done-if-placeholder", def);
        if (ph.isBlank() || !Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) return false;
        try {
            String v = me.clip.placeholderapi.PlaceholderAPI.setPlaceholders(player, ph).trim();
            return Double.parseDouble(v.replace(",", ".")) > 0;
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    /** Steps done at the base (placing, picking up, building): away from it the way back is shown. */
    private static final List<String> BASE_STEPS = List.of("PLACE_GENS", "PICKUP", "GEN_MENU", "GEN_UPGRADE",
            "WALL", "BEACON");

    /**
     * Owner 01/12/2026: only once the core is placed, and only when the step needs the base: farther than away.blocks
     * (32) from every core of the clan, in another world (warp) or after a death. Before the core nothing is shown.
     */
    boolean away(Steps.Step s) {
        boolean base = BASE_STEPS.contains(s.type())
                || (s.type().equals("COMMAND") && s.list("commands").stream().anyMatch(c -> c.toLowerCase(Locale.ROOT).contains("sethome")));
        if (!base) return false;
        UUID clan = GenMenuApi.clanOf(id);
        if (clan == null) return false;
        Location at = player.getLocation();
        if (clan.equals(GenMenuApi.cubeOwner(at))) return false;
        double far = plugin.cfg().num("away.blocks", 32);
        List<BlockPos> cores = GenMenuApi.clanCores(clan);
        if (cores.isEmpty()) return false;
        for (BlockPos c : cores) {
            if (c.world().equals(at.getWorld().getName()) && c.center().distanceSquared(at) <= far * far) return false;
        }
        return true;
    }

    /** Where the player was sent for his cube (before the core), null when none saved. */
    private Location savedCubeSpot() {
        String saved = plugin.data().get(id, "cube");
        if (saved == null) return null;
        String[] p = saved.split(";");
        if (p.length < 5) return null;
        World w = Bukkit.getWorld(p[0]);
        if (w == null) return null;
        try {
            CubePos c = new CubePos(p[0], Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3]));
            return new Location(w, c.minX() + 8.5, Integer.parseInt(p[4]), c.minZ() + 11.5, 180f, 20f);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    /** Chat line with a button that runs /huongdan ve. */
    private void sendBackLine() {
        net.kyori.adventure.text.Component button = Text.color(plugin.msg().str("away-button", "&a&l[Về căn cứ]"))
                .clickEvent(net.kyori.adventure.text.event.ClickEvent.runCommand("/huongdan ve"))
                .hoverEvent(net.kyori.adventure.text.event.HoverEvent.showText(Text.color(
                        plugin.msg().str("away-hover", "&fBấm để về căn cứ của bạn"))));
        player.sendMessage(Text.color(plugin.msg().str("away-chat",
                "&e&lHƯỚNG DẪN &7| &fBạn đang ở xa căn cứ. Bấm nút này &a→ ")).append(button)
                .append(Text.color(plugin.msg().str("away-chat-after", " &fhoặc dùng lệnh &a/huongdan ve"))));
    }

    /**
     * /huongdan ve (owner 01/12/2026, no clan home needed): with a core, next to the clan's first core; before it, the
     * place he was sent to after making the clan (another cube without a core when someone took that one).
     */
    void goBack() {
        if (GenMenuApi.inCombat(player)) {
            plugin.send(player, "back-combat", "seconds", GenMenuApi.combatSecondsLeft(player));
            return;
        }
        UUID clan = GenMenuApi.clanOf(id);
        if (clan == null) {
            plugin.send(player, "back-no-clan");
            return;
        }
        long now = System.currentTimeMillis();
        if (now - backAt < 10_000) {
            plugin.send(player, "back-wait", "seconds", (10_000 - (now - backAt) + 999) / 1000);
            return;
        }
        backAt = now;
        List<BlockPos> cores = GenMenuApi.clanCores(clan);
        if (!cores.isEmpty()) {
            Location near = nearCore(cores.get(0));
            if (near == null) {
                plugin.send(player, "back-no-spot");
                return;
            }
            player.teleport(near);
            plugin.send(player, "back-done");
            return;
        }
        Location spot = savedCubeSpot();
        if (spot != null && GenMenuApi.cubeOwner(spot) == null) {
            player.teleport(spot);
            plugin.send(player, "back-done");
            return;
        }
        // the cube he was given is taken: another free one
        plugin.data().set(id, "cube", null);
        for (int i = 0; i < 200; i++) {
            CubeFinder.Found f = CubeFinder.tryOne();
            if (f == null) continue;
            CubePos c = f.cube();
            World w = Bukkit.getWorld(c.world());
            if (w == null) continue;
            plugin.data().set(id, "cube", key(c) + ";" + f.floorY());
            player.teleport(new Location(w, c.minX() + 8.5, f.floorY(), c.minZ() + 11.5, 180f, 20f));
            plugin.send(player, "cube-found");
            return;
        }
        plugin.send(player, "cube-none");
    }

    /** A free spot to stand right next to the core (rings 1-3 around it, a few heights), else on top of it. */
    private static Location nearCore(BlockPos core) {
        World w = Bukkit.getWorld(core.world());
        if (w == null) return null;
        for (int r = 1; r <= 3; r++) {
            for (int dy = 0; dy <= 2; dy++) {
                for (int dx = -r; dx <= r; dx++) {
                    for (int dz = -r; dz <= r; dz++) {
                        if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                        int x = core.x() + dx;
                        int y = core.y() + dy;
                        int z = core.z() + dz;
                        if (standable(w, x, y, z)) {
                            Location l = new Location(w, x + 0.5, y, z + 0.5);
                            l.setDirection(new org.bukkit.util.Vector(core.x() + 0.5 - l.getX(), 0, core.z() + 0.5 - l.getZ()));
                            return l;
                        }
                    }
                }
            }
        }
        return standable(w, core.x(), core.y() + 1, core.z()) ? new Location(w, core.x() + 0.5, core.y() + 1, core.z() + 0.5) : null;
    }

    private static boolean standable(World w, int x, int y, int z) {
        if (y - 1 < w.getMinHeight() || y + 1 >= w.getMaxHeight()) return false;
        var feet = w.getBlockAt(x, y, z);
        var head = w.getBlockAt(x, y + 1, z);
        var ground = w.getBlockAt(x, y - 1, z);
        return feet.isPassable() && !feet.isLiquid() && head.isPassable() && !head.isLiquid() && ground.getType().isSolid()
                && ground.getType() != Material.MAGMA_BLOCK && feet.getType() != Material.LAVA && feet.getType() != Material.FIRE;
    }

    /** Drops this player sold so far (GenCore stat, every way of selling). */
    private double sold() {
        try {
            return GenMenuApi.stat(id, "drops-sold");
        } catch (RuntimeException ex) {
            return 0;
        }
    }

    /** Steps that only make sense in a clan with a cube: a player who left his clan is told so, not left guessing. */
    private static final List<String> CLAN_STEPS = List.of("TELEPORT", "CORE", "ITEMS", "PLACE_GENS", "PICKUP",
            "GEN_MENU", "GEN_UPGRADE", "WALL", "BEACON", "HOME");

    boolean inWarzone() {
        return plugin.cfg().list("warzone-worlds").contains(player.getWorld().getName());
    }

    private static GenItems.Kind kind(String k) {
        try {
            return GenItems.Kind.valueOf(k.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return GenItems.Kind.GENERATOR;
        }
    }

    private int count(GenItems.Kind kind, String only) {
        if (only == null || only.isEmpty()) return count(kind);
        GenItems items = GenCorePlugin.instance().items();
        int n = 0;
        for (ItemStack it : player.getInventory().getContents()) {
            if (it != null && items.kind(it) == kind && only.equalsIgnoreCase(items.id(it))) n += it.getAmount();
        }
        return n;
    }

    private int count(GenItems.Kind kind) {
        GenItems items = GenCorePlugin.instance().items();
        int n = 0;
        for (ItemStack it : player.getInventory().getContents()) if (it != null && items.kind(it) == kind) n += it.getAmount();
        return n;
    }

    /** Material groups held or worn: sword, pickaxe, helmet, chestplate, leggings, boots. */
    private int gear() {
        int n = 0;
        for (String g : GEAR) if (done(step(), g)) n++;
        return n;
    }

    private int[] enchanted(Steps.Step s) {
        int n = 0;
        for (String g : groupOf(s)) if (done(s, g)) n++;
        return new int[]{n, groupOf(s).size()};
    }

    // ------------------------------------------------------------------ base positions

    /** The cube the tutorial builds in: the clan's cube this player was sent to, else the clan's first cube. */
    CubePos cube() {
        Cubes.Claim c = claim();
        return c == null ? null : c.cube();
    }

    private Cubes.Claim claim() {
        UUID clan = GenMenuApi.clanOf(id);
        if (clan == null) return null;
        List<Cubes.Claim> claims = GenCorePlugin.instance().cubes().of(clan);
        if (claims.isEmpty()) return null;
        String saved = plugin.data().get(id, "cube");
        if (saved != null) {
            for (Cubes.Claim c : claims) if (key(c.cube()).equals(saved.substring(0, Math.max(0, saved.lastIndexOf(';'))))) return c;
        }
        CubePos here = CubePos.of(player.getLocation());
        for (Cubes.Claim c : claims) if (c.cube().equals(here)) return c;
        return claims.get(0);
    }

    private static String key(CubePos c) {
        return c.world() + ";" + c.x() + ";" + c.y() + ";" + c.z();
    }

    /** Where the core goes: the middle of the cube he was sent to. */
    private BlockPos coreSpot() {
        String saved = plugin.data().get(id, "cube");
        if (saved == null) return null;
        String[] p = saved.split(";");
        if (p.length < 5) return null;
        try {
            CubePos c = new CubePos(p[0], Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3]));
            return new BlockPos(c.world(), c.minX() + 8, Integer.parseInt(p[4]), c.minZ() + 8);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private BlockPos corePos() {
        Cubes.Claim c = claim();
        return c == null ? null : c.core();
    }

    List<BlockPos> genSpots() {
        BlockPos core = corePos();
        List<BlockPos> out = new ArrayList<>();
        if (core == null) return out;
        int r = plugin.cfg().integer("layout.generator-ring", 2);
        for (int dx : new int[]{-r, 0, r}) for (int dz : new int[]{-r, 0, r}) if (dx != 0 || dz != 0) out.add(core.offset(dx, 0, dz));
        return out;
    }

    List<BlockPos> wallSpots() {
        BlockPos core = corePos();
        List<BlockPos> out = new ArrayList<>();
        if (core == null) return out;
        int r = plugin.cfg().integer("layout.wall-ring", 3);
        int h = plugin.cfg().integer("layout.wall-height", 2);
        for (int y = 0; y < h; y++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) == r) out.add(core.offset(dx, y, dz));
                }
            }
        }
        return out;
    }

    private BlockPos beaconSpot() {
        BlockPos core = corePos();
        if (core == null) return null;
        List<String> o = plugin.cfg().list("layout.beacon-offset");
        try {
            return core.offset(Integer.parseInt(o.get(0).trim()), Integer.parseInt(o.get(1).trim()), Integer.parseInt(o.get(2).trim()));
        } catch (RuntimeException ex) {
            return core.offset(1, 0, 1);
        }
    }

    private Map<BlockPos, String> gens() {
        Map<BlockPos, String> out = new HashMap<>();
        UUID clan = GenMenuApi.clanOf(id);
        if (clan == null) return out;
        GenCorePlugin core = GenCorePlugin.instance();
        for (Cubes.Claim c : core.cubes().of(clan)) {
            for (Generators.Placed g : core.gens().in(c.cube())) out.put(g.pos(), g.type());
        }
        return out;
    }

    /** A generator of the clan whose type changed since the step began (upgraded). */
    private BlockPos upgraded() {
        Map<BlockPos, String> now = gens();
        for (Map.Entry<BlockPos, String> e : now.entrySet()) {
            String before = genTypes.get(e.getKey());
            if (before != null && !before.equals(e.getValue())) return e.getKey();
        }
        // new generators placed meanwhile are not upgrades
        for (Map.Entry<BlockPos, String> e : now.entrySet()) genTypes.putIfAbsent(e.getKey(), e.getValue());
        return null;
    }

    // ------------------------------------------------------------------ teleport to a free cube

    private boolean teleport(UUID clan) {
        GenCorePlugin core = GenCorePlugin.instance();
        if (clan == null) return false;
        if (core.cubes().count(clan) > 0) return true;
        if (System.currentTimeMillis() < nextFindAt) return false;
        int tries = Math.max(1, plugin.cfg().integer("cube-finder.attempts-per-tick", 25));
        for (int i = 0; i < tries; i++) {
            CubeFinder.Found f = CubeFinder.tryOne();
            if (f == null) continue;
            CubePos c = f.cube();
            World w = Bukkit.getWorld(c.world());
            if (w == null) continue;
            plugin.data().set(id, "cube", key(c) + ";" + f.floorY());
            Location to = new Location(w, c.minX() + 8.5, f.floorY(), c.minZ() + 11.5, 180f, 20f);
            player.teleport(to);
            plugin.send(player, "cube-found");
            return true;
        }
        if (++finderTicks >= plugin.cfg().integer("cube-finder.max-ticks", 40)) {
            finderTicks = 0;
            nextFindAt = System.currentTimeMillis() + 10_000;
            plugin.send(player, "cube-none");
        }
        return false;
    }

    // ------------------------------------------------------------------ world hints

    private void hints(Steps.Step s) {
        GenCorePlugin core = GenCorePlugin.instance();
        visuals.begin();
        String place = plugin.cfg().str("visuals.place-text", "&e&lĐẶT Ở ĐÂY");
        String pointer = plugin.cfg().str("visuals.place-pointer", "&7▼");
        if (!pointer.isEmpty()) place = place + "\n" + pointer;
        double scale = plugin.cfg().num("visuals.place-text-scale", 2.2);
        switch (s.type()) {
            case "CORE" -> {
                BlockPos spot = coreSpot();
                if (spot != null && spot.block() != null && spot.block().getType().isAir()) {
                    visuals.ghost("core", spot.block().getLocation(), core.settings().coreMaterial());
                    visuals.text("core-text", spot.block().getLocation(), plugin.cfg().num("visuals.place-text-height", 1.15), place, scale);
                }
            }
            case "PLACE_GENS" -> {
                Material m = core.types().generators().isEmpty() ? Material.COBBLESTONE : core.types().generators().get(0).block();
                boolean first = true;
                for (BlockPos b : genSpots()) {
                    if (core.gens().at(b) != null || b.block() == null || !b.block().getType().isAir()) continue;
                    visuals.ghost("gen" + b.text(), b.block().getLocation(), m);
                    if (first) visuals.text("gen-text", b.block().getLocation(), plugin.cfg().num("visuals.place-text-height", 1.15), place, scale);
                    first = false;
                }
            }
            case "WALL" -> {
                Material m = Material.matchMaterial(plugin.cfg().str("layout.wall-block", "STONE"));
                boolean first = true;
                for (BlockPos b : wallSpots()) {
                    if (core.protections().at(b) != null || b.block() == null || !b.block().getType().isAir()) continue;
                    visuals.ghost("wall" + b.text(), b.block().getLocation(), m);
                    if (first) visuals.text("wall-text", b.block().getLocation(), plugin.cfg().num("visuals.place-text-height", 1.15), place, scale);
                    first = false;
                }
            }
            case "BEACON" -> {
                BlockPos b = beaconSpot();
                if (b != null && b.block() != null && b.block().getType().isAir()) {
                    visuals.ghost("beacon", b.block().getLocation(), core.settings().personalBeaconMaterial());
                    visuals.text("beacon-text", b.block().getLocation(), plugin.cfg().num("visuals.place-text-height", 1.15), place, scale);
                }
            }
            case "PICKUP" -> {
                Entity pile = nearestPile();
                if (pile != null) visuals.arrow("pile", pile.getLocation().getBlock().getLocation(), 1.6);
            }
            case "GEN_MENU" -> {
                // owner 29/11/2026: "right click here" over the generator, its outline lit
                BlockPos g = nearestGen();
                if (g != null && g.block() != null) {
                    visuals.outline("gen-outline", g.block().getLocation());
                    visuals.text("gen-click", g.block().getLocation(), plugin.cfg().num("visuals.place-text-height", 1.15),
                            plugin.cfg().str("visuals.click-text", "&e&lCHUỘT PHẢI VÀO ĐÂY") + "\n"
                                    + plugin.cfg().str("visuals.place-pointer", "&7▼"), plugin.cfg().num("visuals.place-text-scale", 2.2));
                }
            }
            case "GEN_UPGRADE" -> {
                BlockPos g = nearestGen();
                if (g != null && g.block() != null) {
                    visuals.outline("gen-outline", g.block().getLocation());
                    visuals.arrow("gen", g.block().getLocation(), 1.4);
                }
            }
            case "WARZONE_DROPS" -> {
                Location t = plugin.nearestMapGen(player.getLocation());
                if (t != null) {
                    visuals.arrow("mapgen", t.getBlock().getLocation(), plugin.cfg().num("warzone-guide.arrow-height", 4.0),
                            plugin.cfg().num("warzone-guide.arrow-scale", 10.0));
                }
            }
            case "COMMAND" -> {
                BlockPos spot = s.c().bool("stand-spot", false) ? standSpot() : null;
                if (spot != null && spot.block() != null) {
                    visuals.ghost("stand", spot.block().getLocation(), Material.GLASS);
                    visuals.text("stand-text", spot.block().getLocation(), plugin.cfg().num("visuals.place-text-height", 1.15),
                            plugin.cfg().str("visuals.stand-text", "&e&lĐỨNG Ở ĐÂY") + "\n" + plugin.cfg().str("visuals.place-pointer", "&7▼"),
                            plugin.cfg().num("visuals.place-text-scale", 2.2));
                }
            }
            default -> {
            }
        }
        visuals.end();
    }

    private Entity nearestPile() {
        CubePos cube = cube();
        if (cube == null) return null;
        var gs = GenCorePlugin.instance().genService();
        Entity best = null;
        double bd = Double.MAX_VALUE;
        for (Entity e : player.getNearbyEntities(24, 24, 24)) {
            if (!gs.isPileEntity(e)) continue;
            double d = e.getLocation().distanceSquared(player.getLocation());
            if (d < bd) {
                bd = d;
                best = e;
            }
        }
        return best;
    }

    private BlockPos nearestGen() {
        BlockPos best = null;
        double bd = Double.MAX_VALUE;
        for (BlockPos b : gens().keySet()) {
            if (!b.world().equals(player.getWorld().getName())) continue;
            double d = b.center().distanceSquared(player.getLocation());
            if (d < bd) {
                bd = d;
                best = b;
            }
        }
        return best;
    }

    /** "↖ 11 block" towards the nearest map generator. */
    private String direction() {
        Location t = plugin.nearestMapGen(player.getLocation());
        if (t == null) return "";
        Location from = player.getLocation();
        double dx = t.getX() - from.getX();
        double dz = t.getZ() - from.getZ();
        double targetYaw = Math.toDegrees(Math.atan2(-dx, dz));
        double diff = ((targetYaw - from.getYaw()) % 360 + 540) % 360 - 180;
        String[] arrows = {"↑", "↗", "→", "↘", "↓", "↙", "←", "↖"};
        int sector = (int) Math.round(diff / 45.0);
        sector = ((sector % 8) + 8) % 8;
        int blocks = (int) Math.round(Math.sqrt(dx * dx + dz * dz));
        return Text.fill(plugin.msg().str("direction", "&e%arrow% &f%blocks% block"), "arrow", arrows[sector], "blocks", blocks);
    }
}
