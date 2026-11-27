package com.dex.gentutorial;

import com.dex.gencore.config.Cfg;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.logging.Logger;

/** steps.yml: the chapters and their steps, in order (one flat list, each step knows its chapter). */
final class Steps {

    record Chapter(int index, String id, String name, String doneTitle, String doneSubtitle, List<Step> steps) {
    }

    record Step(int index, String id, int chapter, String type, int amount, Cfg c) {

        String str(String key, String def) {
            return c.str(key, def);
        }

        List<String> list(String key) {
            return c.list(key);
        }
    }

    final List<Chapter> chapters;
    final List<Step> all;

    Steps(Cfg cfg, Logger log) {
        List<Chapter> chs = new ArrayList<>();
        List<Step> flat = new ArrayList<>();
        for (String chId : cfg.keys("chapters")) {
            Cfg ch = cfg.section("chapters." + chId);
            if (ch == null) continue;
            List<Step> steps = new ArrayList<>();
            int chIndex = chs.size();
            for (String sid : ch.list("steps")) {
                Cfg s = cfg.section("steps." + sid);
                if (s == null) {
                    log.warning("[steps.yml] chapter " + chId + ": no step '" + sid + "'");
                    continue;
                }
                Step st = new Step(flat.size(), sid, chIndex, s.str("type", "COMMAND").toUpperCase(Locale.ROOT),
                        Math.max(1, s.integer("amount", 1)), s);
                steps.add(st);
                flat.add(st);
            }
            if (steps.isEmpty()) continue;
            chs.add(new Chapter(chIndex, chId, ch.str("name", chId), ch.str("done-title", ""), ch.str("done-subtitle", ""),
                    Collections.unmodifiableList(steps)));
        }
        chapters = Collections.unmodifiableList(chs);
        all = Collections.unmodifiableList(flat);
    }

    Step byId(String id) {
        if (id == null) return null;
        for (Step s : all) if (s.id().equalsIgnoreCase(id)) return s;
        return null;
    }
}
