package com.dex.gentutorial;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;

import java.util.List;
import java.util.Locale;

/**
 * %gentutorial_active% (yes / no: the TAB scoreboard of the tutorial shows on yes), %gentutorial_title% (chapter),
 * %gentutorial_line_<n>% (step list, a blank line, the footer; "" past the end), %gentutorial_step% (current line).
 */
final class Papi extends PlaceholderExpansion {

    private final GenTutorialPlugin plugin;

    Papi(GenTutorialPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public String getIdentifier() {
        return "gentutorial";
    }

    @Override
    public String getAuthor() {
        return "Dex";
    }

    @Override
    public String getVersion() {
        return plugin.getPluginMeta().getVersion();
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public String onRequest(OfflinePlayer player, String params) {
        if (player == null) return "";
        Session s = plugin.sessions.get(player.getUniqueId());
        String p = params.toLowerCase(Locale.ROOT);
        if (p.equals("active")) return s != null && !s.hidden && !s.board.isEmpty() ? "yes" : "no";
        if (s == null) return "";
        if (p.equals("title")) return s.boardTitle;
        if (p.equals("step")) {
            Steps.Step st = s.step();
            return st == null ? "" : st.str("line", st.id());
        }
        if (p.startsWith("line_")) {
            try {
                int n = Integer.parseInt(p.substring(5));
                List<String> b = s.board;
                return n >= 1 && n <= b.size() ? b.get(n - 1) : "";
            } catch (NumberFormatException ex) {
                return "";
            }
        }
        return null;
    }
}
