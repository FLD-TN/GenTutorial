package com.dex.gentutorial;

import com.dex.gencore.util.Text;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The world hints of one player (owner 27/11/2026, Pika "PLACE HERE"): glowing ghost blocks, floating text and a
 * bobbing arrow. Display entities only he sees, never saved; kept by key so a refresh only adds / removes what changed.
 */
final class Visuals {

    private final GenTutorialPlugin plugin;
    private final Player viewer;
    private final Map<String, Entity> shown = new HashMap<>();
    private final Set<String> wanted = new HashSet<>();
    private boolean bobUp;

    Visuals(GenTutorialPlugin plugin, Player viewer) {
        this.plugin = plugin;
        this.viewer = viewer;
    }

    /** Starts a refresh: everything not asked for again before {@link #end()} goes. */
    void begin() {
        wanted.clear();
        bobUp = !bobUp;
    }

    void end() {
        for (Iterator<Map.Entry<String, Entity>> it = shown.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, Entity> e = it.next();
            if (!wanted.contains(e.getKey()) || !e.getValue().isValid()) {
                e.getValue().remove();
                it.remove();
            }
        }
    }

    void clear() {
        for (Entity e : shown.values()) e.remove();
        shown.clear();
        wanted.clear();
    }

    private <T extends Entity> T keep(String key, Class<T> type, Location at, java.util.function.Consumer<T> setup) {
        wanted.add(key);
        Entity old = shown.get(key);
        if (type.isInstance(old) && old.isValid() && old.getWorld().equals(at.getWorld())) {
            if (old.getLocation().distanceSquared(at) > 0.0001) old.teleport(at);
            return type.cast(old);
        }
        if (old != null) old.remove();
        T e = at.getWorld().spawn(at, type, d -> {
            d.setPersistent(false);
            d.setVisibleByDefault(false);
            setup.accept(d);
        });
        viewer.showEntity(plugin, e);
        shown.put(key, e);
        return e;
    }

    /** A glowing copy of the block to place at this block position. */
    void ghost(String key, Location block, Material material) {
        // pack players (owner 27/11/2026): a see-through box with a thin outline (item model gentutorial:outline)
        if (plugin.hasPack(viewer) && !plugin.cfg().str("visuals.outline-model", "gentutorial:outline").isBlank()) {
            NamespacedKey model = NamespacedKey.fromString(plugin.cfg().str("visuals.outline-model", "gentutorial:outline"));
            float s = (float) plugin.cfg().num("visuals.outline-scale", 1.002);
            keep(key, ItemDisplay.class, block.clone().add(0.5, 0.5, 0.5), d -> {
                ItemStack it = new ItemStack(Material.PAPER);
                ItemMeta meta = it.getItemMeta();
                meta.setItemModel(model);
                it.setItemMeta(meta);
                d.setItemStack(it);
                d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
                d.setBrightness(new Display.Brightness(15, 15));
                d.setViewRange(2f);
                d.setTransformation(new Transformation(new Vector3f(), new Quaternionf(), new Vector3f(s, s, s), new Quaternionf()));
            });
            return;
        }
        // owner 27/11/2026: not the real block (looks already placed) but a see-through block with a glowing outline
        Material see = Material.matchMaterial(plugin.cfg().str("visuals.ghost-block", "GLASS"));
        if (see != null && see.isBlock()) material = see;
        if (material == null || !material.isBlock()) material = Material.GLASS;
        Material m = material;
        float s = (float) plugin.cfg().num("visuals.ghost-scale", 0.98);
        float off = (1 - s) / 2;
        keep(key, BlockDisplay.class, block.clone(), d -> {
            d.setBlock(m.createBlockData());
            d.setGlowing(true);
            d.setGlowColorOverride(color());
            d.setBrightness(new Display.Brightness(15, 15));
            d.setViewRange(2f);
            d.setTransformation(new Transformation(new Vector3f(off, off, off), new Quaternionf(), new Vector3f(s, s, s),
                    new Quaternionf()));
        });
    }

    /** The outline of a block that is there (a generator): pack box slightly bigger, else glowing glass. */
    void outline(String key, Location block) {
        if (plugin.hasPack(viewer) && !plugin.cfg().str("visuals.outline-model", "gentutorial:outline").isBlank()) {
            NamespacedKey model = NamespacedKey.fromString(plugin.cfg().str("visuals.outline-model", "gentutorial:outline"));
            keep(key, ItemDisplay.class, block.clone().add(0.5, 0.5, 0.5), d -> {
                ItemStack it = new ItemStack(Material.PAPER);
                ItemMeta meta = it.getItemMeta();
                meta.setItemModel(model);
                it.setItemMeta(meta);
                d.setItemStack(it);
                d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
                d.setBrightness(new Display.Brightness(15, 15));
                d.setViewRange(2f);
                d.setTransformation(new Transformation(new Vector3f(), new Quaternionf(), new Vector3f(1.03f, 1.03f, 1.03f),
                        new Quaternionf()));
            });
            return;
        }
        keep(key, BlockDisplay.class, block.clone(), d -> {
            d.setBlock(Material.GLASS.createBlockData());
            d.setGlowing(true);
            d.setGlowColorOverride(color());
            d.setViewRange(2f);
            d.setTransformation(new Transformation(new Vector3f(-0.015f, -0.015f, -0.015f), new Quaternionf(),
                    new Vector3f(1.03f, 1.03f, 1.03f), new Quaternionf()));
        });
    }

    /** Floating text centred above a block position. */
    void text(String key, Location block, double height, String text, double scale) {
        Location at = block.clone().add(0.5, height, 0.5);
        TextDisplay d = keep(key, TextDisplay.class, at, t -> {
            t.setBillboard(Display.Billboard.CENTER);
            t.setSeeThrough(true);
            t.setShadowed(true);
            t.setDefaultBackground(false);
            t.setBackgroundColor(Color.fromARGB(0, 0, 0, 0));
            t.setViewRange(3f);
            float f = (float) scale;
            t.setTransformation(new Transformation(new Vector3f(), new Quaternionf(), new Vector3f(f, f, f), new Quaternionf()));
        });
        d.text(Text.color(text));
    }

    /** A big arrow bobbing above a block position. */
    void arrow(String key, Location block, double height) {
        arrow(key, block, height, plugin.cfg().num("visuals.arrow-scale", 3.0));
    }

    void arrow(String key, Location block, double height, double scale) {
        Location at = block.clone().add(0.5, height, 0.5);
        float f = (float) scale;
        TextDisplay d = keep(key, TextDisplay.class, at, t -> {
            t.setBillboard(Display.Billboard.CENTER);
            t.setSeeThrough(true);
            t.setShadowed(true);
            t.setDefaultBackground(false);
            t.setBackgroundColor(Color.fromARGB(0, 0, 0, 0));
            t.setViewRange(4f);
            t.text(Text.color(plugin.cfg().str("visuals.arrow-text", "&a&l▼")));
        });
        d.setInterpolationDelay(0);
        d.setInterpolationDuration(10);
        d.setTransformation(new Transformation(new Vector3f(0, bobUp ? 0.35f : 0f, 0), new Quaternionf(),
                new Vector3f(f, f, f), new Quaternionf()));
    }

    /** A dark panel of lines (generator overview), removed after {@code seconds}. Not part of the refresh set. */
    void panel(Location block, List<String> lines, int seconds) {
        Location at = block.clone().add(0.5, 2.6, 0.5);
        TextDisplay d = at.getWorld().spawn(at, TextDisplay.class, t -> {
            t.setPersistent(false);
            t.setVisibleByDefault(false);
            t.setBillboard(Display.Billboard.CENTER);
            t.setShadowed(true);
            t.setLineWidth(400);
            t.setBackgroundColor(Color.fromARGB(150, 40, 0, 0));
            t.setViewRange(3f);
            t.text(Text.color(String.join("\n", lines)));
        });
        viewer.showEntity(plugin, d);
        plugin.getServer().getScheduler().runTaskLater(plugin, d::remove, Math.max(1, seconds) * 20L);
    }

    private Color color() {
        String hex = plugin.cfg().str("visuals.glow-color", "#55FF55").replace("#", "");
        try {
            return Color.fromRGB(Integer.parseInt(hex, 16));
        } catch (NumberFormatException ex) {
            return Color.LIME;
        }
    }
}
