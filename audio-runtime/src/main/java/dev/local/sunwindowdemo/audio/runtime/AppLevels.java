package dev.local.sunwindowdemo.audio.runtime;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/** One verified SystemUI owner, confined to the audio worker. Clear before changing owner. */
public final class AppLevels {
    private record Rule(String packageName, int level) {}
    private final Map<Integer, Rule> rules = new HashMap<>();

    public boolean accepts(int uid, int level) {
        return level >= 0 && level <= 100 && (rules.size() < 512 || rules.containsKey(uid));
    }

    public void update(int uid, String pkg, int level) {
        if (!accepts(uid, level)) throw new IllegalArgumentException("Volume rule");
        if (level == 100) rules.remove(uid);
        else rules.put(uid, new Rule(Objects.requireNonNull(pkg), level));
    }

    public String packageName(int uid) {
        Rule rule = rules.get(uid);
        return rule == null ? null : rule.packageName;
    }
    public float gain(int uid) {
        Rule rule = rules.get(uid);
        return rule == null ? 1f : rule.level / 100f;
    }
    public void clear() { rules.clear(); }
    public boolean isEmpty() { return rules.isEmpty(); }
}
