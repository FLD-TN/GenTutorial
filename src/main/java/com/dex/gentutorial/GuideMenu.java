package com.dex.gentutorial;

import com.dex.gencore.api.GenMenuApi;
import com.dex.gencore.config.Cfg;
import com.dex.gencore.util.Text;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * /huongdan (Pika "Your Guide"): the progress book on top, one paper per chapter (its steps with ✔ / > / -, state),
 * clicking the chapter being done shows its hints again. Layout letters in gui.yml.
 */
final class GuideMenu implements InventoryHolder {

    private final GenTutorialPlugin plugin;
    private final Player viewer;
    private final Inventory inv;
    private final Map<Integer, Integer> chapterAt = new HashMap<>();
    private int closeSlot = -1;

    private GuideMenu(GenTutorialPlugin plugin, Player viewer) {
        this.plugin = plugin;
        this.viewer = viewer;
        Cfg g = plugin.gui();
        List<String> layout = g.list("guide.layout");
        int rows = Math.max(1, Math.min(6, layout.size()));
        this.inv = Bukkit.createInventory(this, rows * 9, Text.color(g.str("guide.title", "Hướng dẫn của bạn")));
        draw(layout, rows);
    }

    static void open(GenTutorialPlugin plugin, Player p) {
        p.openInventory(new GuideMenu(plugin, p).inv);
    }

    @Override
    public Inventory getInventory() {
        return inv;
    }

    private void draw(List<String> layout, int rows) {
        Cfg g = plugin.gui();
        Steps steps = plugin.steps();
        Session s = plugin.sessions.get(viewer.getUniqueId());
        boolean allDone = s == null && "done".equals(GenMenuApi.profile(viewer.getUniqueId(), "tutorial.state"));
        int curIndex = s == null ? (allDone ? steps.all.size() : 0) : s.index;
        Steps.Step cur = curIndex < steps.all.size() ? steps.all.get(curIndex) : null;
        int curChapter = cur == null ? steps.chapters.size() : cur.chapter();
        ItemStack filler = icon(Material.matchMaterial(g.str("guide.filler", "GRAY_STAINED_GLASS_PANE")), " ", List.of());
        int chapter = 0;
        for (int r = 0; r < rows; r++) {
            String row = layout.get(r);
            for (int c = 0; c < 9; c++) {
                int slot = r * 9 + c;
                char ch = c < row.length() ? row.charAt(c) : '.';
                switch (ch) {
                    case 'B' -> inv.setItem(slot, book(g, curChapter, cur));
                    case 'X' -> {
                        inv.setItem(slot, icon(Material.matchMaterial(g.str("guide.close.material", "BARRIER")),
                                g.str("guide.close.name", "&#FF8A8AĐóng"), List.of()));
                        closeSlot = slot;
                    }
                    case 'C' -> {
                        if (chapter < steps.chapters.size()) {
                            inv.setItem(slot, chapterItem(g, steps.chapters.get(chapter), curChapter, cur));
                            chapterAt.put(slot, chapter);
                            chapter++;
                        } else {
                            inv.setItem(slot, filler);
                        }
                    }
                    default -> inv.setItem(slot, filler);
                }
            }
        }
    }

    private ItemStack book(Cfg g, int curChapter, Steps.Step cur) {
        Steps steps = plugin.steps();
        int total = steps.chapters.size();
        int len = Math.max(5, g.integer("guide.book.bar-length", 20));
        int filled = total == 0 ? len : Math.round(len * (curChapter / (float) total));
        String bar = g.str("guide.book.bar-done", "&a|").repeat(Math.max(0, filled))
                + g.str("guide.book.bar-left", "&7|").repeat(Math.max(0, len - filled));
        List<String> lore = new ArrayList<>();
        for (String line : g.list("guide.book.lore")) {
            if (cur == null && (line.contains("%chapter%") || line.contains("%current%"))) continue;
            lore.add(Text.fill(line, "bar", bar, "done", curChapter, "total", total,
                    "chapter", cur == null ? "" : steps.chapters.get(cur.chapter()).name(),
                    "current", cur == null ? "" : "&e> &f" + cur.str("line", cur.id())));
        }
        if (cur == null) lore.add(g.str("guide.book.all-done", "&a✔ Đã hoàn thành"));
        return icon(Material.matchMaterial(g.str("guide.book.material", "BOOK")),
                g.str("guide.book.name", "&#FFD24CHướng dẫn của bạn"), lore);
    }

    private ItemStack chapterItem(Cfg g, Steps.Chapter ch, int curChapter, Steps.Step cur) {
        List<String> lore = new ArrayList<>();
        String state = ch.index() < curChapter ? g.str("guide.chapter.state-done", "&a✔ Đã xong")
                : ch.index() == curChapter ? g.str("guide.chapter.state-current", "&e> Đang làm")
                : g.str("guide.chapter.state-pending", "&7- Chưa tới");
        lore.add(state);
        lore.add("");
        for (Steps.Step st : ch.steps()) {
            String line = st.str("line", st.id());
            if (cur == null || st.index() < cur.index()) lore.add("&a✔ &7" + Text.plain(line));
            else if (st.index() == cur.index()) lore.add("&e> &f" + line);
            else lore.add("&8- &7" + Text.plain(line));
        }
        if (ch.index() > curChapter && ch.index() > 0) {
            lore.add("");
            lore.add(Text.fill(g.str("guide.chapter.pending-note", "&7Bắt đầu sau chương %prev%"),
                    "prev", Text.plain(plugin.steps().chapters.get(ch.index() - 1).name())));
        }
        if (ch.index() == curChapter && cur != null) {
            lore.add("");
            lore.add(g.str("guide.chapter.click-current", "&8[&#7CFC9AChuột trái để xem lại chỉ dẫn&8]"));
        }
        Material m = Material.matchMaterial(ch.index() == curChapter ? g.str("guide.chapter.material-current", "MAP")
                : g.str("guide.chapter.material", "PAPER"));
        ItemStack it = icon(m, Text.fill(g.str("guide.chapter.name", "%chapter%"), "chapter", ch.name()), lore);
        if (ch.index() == curChapter) {
            ItemMeta meta = it.getItemMeta();
            meta.setEnchantmentGlintOverride(true);
            it.setItemMeta(meta);
        }
        return it;
    }

    private static ItemStack icon(Material m, String name, List<String> lore) {
        ItemStack it = new ItemStack(m == null ? Material.PAPER : m);
        ItemMeta meta = it.getItemMeta();
        meta.displayName(Text.color("&r" + name).decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false));
        List<net.kyori.adventure.text.Component> l = new ArrayList<>();
        for (String s : lore) l.add(Text.color("&r" + s).decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false));
        meta.lore(l);
        it.setItemMeta(meta);
        return it;
    }

    private void click(int slot) {
        if (slot == closeSlot) {
            viewer.closeInventory();
            return;
        }
        Integer ch = chapterAt.get(slot);
        if (ch == null) return;
        Session s = plugin.sessions.get(viewer.getUniqueId());
        if (s == null || s.step() == null || s.step().chapter() != ch) return;
        viewer.closeInventory();
        s.reshow();
    }

    /** Clicks in the guide menu. */
    static final class Listen implements Listener {
        private final GenTutorialPlugin plugin;

        Listen(GenTutorialPlugin plugin) {
            this.plugin = plugin;
        }

        @EventHandler
        public void onClick(InventoryClickEvent event) {
            if (!(event.getInventory().getHolder() instanceof GuideMenu m)) return;
            event.setCancelled(true);
            if (event.getClickedInventory() == event.getInventory()) m.click(event.getRawSlot());
        }

        @EventHandler
        public void onDrag(InventoryDragEvent event) {
            if (event.getInventory().getHolder() instanceof GuideMenu) event.setCancelled(true);
        }
    }
}
