package com.dex.gentutorial;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * data.yml (owner 27/11/2026): one entry per player who joined since GenTutorial was installed, readable and editable
 * by hand (edit, then /gentutorial reload). No entry = never joined. state: running (doing it, step = current step),
 * done (finished), not-started (played before the plugin, never started). skipped = steps skipped with /huongdan skip.
 */
final class Data {

    private final GenTutorialPlugin plugin;
    private final File file;
    private YamlConfiguration yaml = new YamlConfiguration();
    private boolean dirty;

    Data(GenTutorialPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "data.yml");
    }

    void load() {
        yaml = file.isFile() ? YamlConfiguration.loadConfiguration(file) : new YamlConfiguration();
        yaml.options().setHeader(List.of(
                "GenTutorial - data.yml: tiến độ hướng dẫn của từng người (uuid). Sửa tay xong gõ /gentutorial reload.",
                "Không có trong file = chưa vào server lần nào (từ khi cài GenTutorial).",
                "state: running = đang học (step = bước đang làm) | done = đã xong | not-started = người cũ, chưa học",
                "skipped: các bước đã bỏ qua bằng /huongdan skip | free: món miễn phí đã nhận (shop.SWORD, enchant.SWORD...)",
                "hidden: true = đang tắt bảng hướng dẫn (/huongdan off) | started / finished: thời điểm bắt đầu / xong"));
        dirty = false;
    }

    void save() {
        if (!dirty) return;
        try {
            yaml.save(file);
            dirty = false;
        } catch (IOException ex) {
            plugin.getLogger().warning("Cannot save data.yml: " + ex.getMessage());
        }
    }

    boolean known(UUID u) {
        return yaml.isConfigurationSection("players." + u);
    }

    String get(UUID u, String key) {
        Object v = yaml.get("players." + u + "." + key);
        return v == null ? null : String.valueOf(v);
    }

    void set(UUID u, String key, Object value) {
        yaml.set("players." + u + "." + key, value);
        dirty = true;
    }

    List<String> list(UUID u, String key) {
        return new ArrayList<>(yaml.getStringList("players." + u + "." + key));
    }

    void add(UUID u, String key, String value) {
        List<String> l = list(u, key);
        if (l.contains(value)) return;
        l.add(value);
        set(u, key, l);
    }

    /** Every player in the file. */
    List<UUID> players() {
        List<UUID> out = new ArrayList<>();
        ConfigurationSection s = yaml.getConfigurationSection("players");
        if (s == null) return out;
        for (String k : s.getKeys(false)) {
            try {
                out.add(UUID.fromString(k));
            } catch (IllegalArgumentException ignored) {
                // not a player
            }
        }
        return out;
    }

    /** uuid of a player by the name saved in the file (offline players), null when none. */
    UUID byName(String name) {
        ConfigurationSection s = yaml.getConfigurationSection("players");
        if (s == null) return null;
        for (String k : s.getKeys(false)) {
            if (name.equalsIgnoreCase(s.getString(k + ".name", ""))) {
                try {
                    return UUID.fromString(k);
                } catch (IllegalArgumentException ignored) {
                    return null;
                }
            }
        }
        return null;
    }
}
