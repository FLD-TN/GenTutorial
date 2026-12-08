package com.dex.gentutorial;

import com.dex.gencore.config.Cfg;
import com.dex.gencore.util.Text;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.List;

/**
 * Owner 09/12/2026: before the tutorial starts the player has to choose: info on top, below "decline" (no reward)
 * and "accept" (tutorial + reward at the end). Closing it (Esc) opens it again until a choice is made.
 * Layout letters in gui.yml (choice.layout): I = info, N = decline, Y = accept.
 */
final class ChoiceMenu implements InventoryHolder {

    private final GenTutorialPlugin plugin;
    private final Player viewer;
    private final Inventory inv;
    private final List<Integer> yesSlots = new ArrayList<>();
    private final List<Integer> noSlots = new ArrayList<>();
    boolean chosen;

    private ChoiceMenu(GenTutorialPlugin plugin, Player viewer) {
        this.plugin = plugin;
        this.viewer = viewer;
        Cfg g = plugin.gui();
        List<String> layout = g.list("choice.layout");
        int rows = Math.max(1, Math.min(6, layout.size()));
        this.inv = Bukkit.createInventory(this, rows * 9, Text.color(g.str("choice.title", "Hướng dẫn tân thủ")));
        ItemStack filler = icon(g.str("choice.filler", "GRAY_STAINED_GLASS_PANE"), " ", List.of(), false);
        String money = com.dex.gencore.util.Numbers.grouped((long) plugin.cfg().num("finish.money", 5000));
        for (int r = 0; r < rows; r++) {
            String row = layout.get(r);
            for (int c = 0; c < 9; c++) {
                int slot = r * 9 + c;
                char ch = c < row.length() ? row.charAt(c) : '.';
                switch (ch) {
                    case 'I' -> inv.setItem(slot, button(g, "choice.info", "BOOK", money, true));
                    case 'Y' -> {
                        inv.setItem(slot, button(g, "choice.accept", "LIME_CONCRETE", money, false));
                        yesSlots.add(slot);
                    }
                    case 'N' -> {
                        inv.setItem(slot, button(g, "choice.decline", "RED_CONCRETE", money, false));
                        noSlots.add(slot);
                    }
                    default -> inv.setItem(slot, filler);
                }
            }
        }
    }

    static void open(GenTutorialPlugin plugin, Player p) {
        p.openInventory(new ChoiceMenu(plugin, p).inv);
    }

    @Override
    public Inventory getInventory() {
        return inv;
    }

    private static ItemStack button(Cfg g, String path, String defMaterial, String money, boolean glint) {
        List<String> lore = new ArrayList<>();
        for (String l : g.list(path + ".lore")) lore.add(Text.fill(l, "money", money));
        return icon(g.str(path + ".material", defMaterial), g.str(path + ".name", ""), lore, glint);
    }

    private static ItemStack icon(String material, String name, List<String> lore, boolean glint) {
        Material m = Material.matchMaterial(material);
        ItemStack it = new ItemStack(m == null ? Material.PAPER : m);
        ItemMeta meta = it.getItemMeta();
        meta.displayName(Text.color("&r" + name).decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false));
        List<net.kyori.adventure.text.Component> l = new ArrayList<>();
        for (String s : lore) l.add(Text.color("&r" + s).decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false));
        meta.lore(l);
        if (glint) meta.setEnchantmentGlintOverride(true);
        it.setItemMeta(meta);
        return it;
    }

    private void click(int slot) {
        if (yesSlots.contains(slot)) {
            chosen = true;
            viewer.closeInventory();
            plugin.chooseAccept(viewer);
        } else if (noSlots.contains(slot)) {
            chosen = true;
            viewer.closeInventory();
            plugin.chooseDecline(viewer);
        }
    }

    /** Clicks in the choice menu; Esc opens it again (a choice is required). */
    static final class Listen implements Listener {
        private final GenTutorialPlugin plugin;

        Listen(GenTutorialPlugin plugin) {
            this.plugin = plugin;
        }

        @EventHandler
        public void onClick(InventoryClickEvent event) {
            if (!(event.getInventory().getHolder() instanceof ChoiceMenu m)) return;
            event.setCancelled(true);
            if (event.getClickedInventory() == event.getInventory()) m.click(event.getRawSlot());
        }

        @EventHandler
        public void onDrag(InventoryDragEvent event) {
            if (event.getInventory().getHolder() instanceof ChoiceMenu) event.setCancelled(true);
        }

        @EventHandler
        public void onClose(InventoryCloseEvent event) {
            if (!(event.getInventory().getHolder() instanceof ChoiceMenu m) || m.chosen) return;
            if (event.getReason() != InventoryCloseEvent.Reason.PLAYER) return;
            if (!plugin.gui().bool("choice.force", true)) return;
            Player p = m.viewer;
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                if (p.isOnline() && plugin.isChoosing(p)) open(plugin, p);
            }, 2L);
        }
    }
}
