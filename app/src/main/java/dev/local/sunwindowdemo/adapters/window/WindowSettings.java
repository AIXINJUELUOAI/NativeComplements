package dev.local.sunwindowdemo;

import android.content.SharedPreferences;
import android.os.Bundle;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** Read-only SystemUI view. A SharedPreferences commit can change memory before it succeeds. */
final class WindowSettings implements SharedPreferences {
    // Only worker threads enter this lock, including during SystemUI host replacement.
    private static final Object WRITE = new Object();
    private static SharedPreferences damaged;
    private final SharedPreferences disk;
    private volatile Map<String, ?> values = Map.of("enabled", false);

    WindowSettings(SharedPreferences disk) { this.disk = disk; }

    private static Map<String, ?> snapshot(Map<String, ?> source) {
        if (!(source.get("enabled") instanceof Boolean)) return null;
        var copy = new HashMap<String, Object>();
        source.forEach((key, value) -> {
            if (value instanceof Set<?> set) {
                if (set.stream().anyMatch(item -> !(item instanceof String)))
                    throw new IllegalArgumentException("invalid preference set");
                copy.put(key, Set.copyOf(set));
            } else copy.put(key, value);
        });
        return Map.copyOf(copy);
    }

    Map<String, ?> cached() {
        synchronized (WRITE) {
            if (disk == damaged) return null;
            try { return snapshot(disk.getAll()); }
            catch (RuntimeException unavailable) { return null; }
        }
    }

    Map<String, ?> save(Bundle source, BooleanSupplier current) {
        if (!(source.get("enabled") instanceof Boolean)) throw new IllegalArgumentException("incomplete settings");
        synchronized (WRITE) {
            if (!current.getAsBoolean()) return null;
            var previous = disk.getAll();
            boolean saved = false;
            try {
                ConfigProvider.copy(source, disk);
                var result = snapshot(disk.getAll());
                if (result == null) throw new IllegalStateException("incomplete cache");
                if (!current.getAsBoolean()) return null;
                saved = true;
                if (disk == damaged) damaged = null;
                return result;
            } finally {
                if (!saved) restore(previous);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private void restore(Map<String, ?> previous) {
        try {
            var edit = disk.edit().clear();
            previous.forEach((key, value) -> {
                if (value instanceof Boolean v) edit.putBoolean(key, v);
                else if (value instanceof Integer v) edit.putInt(key, v);
                else if (value instanceof String v) edit.putString(key, v);
                else if (value instanceof Long v) edit.putLong(key, v);
                else if (value instanceof Float v) edit.putFloat(key, v);
                else if (value instanceof Set<?> v) edit.putStringSet(key, (Set<String>) v);
            });
            edit.commit();
            // Even a failed disk write may restore the previous in-process map.
            if (!previous.equals(disk.getAll())) damaged = disk;
        } catch (RuntimeException | LinkageError failure) {
            damaged = disk;
        }
    }

    /** Main thread, after the read or save was confirmed for the current host. */
    void publish(Map<String, ?> snapshot) { values = snapshot; }

    @Override public Map<String, ?> getAll() { return values; }
    @Override public boolean contains(String key) { return values.containsKey(key); }
    @Override public boolean getBoolean(String key, boolean def) { return values.get(key) instanceof Boolean v ? v : def; }
    @Override public int getInt(String key, int def) { return values.get(key) instanceof Integer v ? v : def; }
    @Override public long getLong(String key, long def) { return values.get(key) instanceof Long v ? v : def; }
    @Override public float getFloat(String key, float def) { return values.get(key) instanceof Float v ? v : def; }
    @Override public String getString(String key, String def) { return values.get(key) instanceof String v ? v : def; }
    @SuppressWarnings("unchecked")
    @Override public Set<String> getStringSet(String key, Set<String> def) {
        return values.get(key) instanceof Set<?> set ? (Set<String>) set : def;
    }
    @Override public Editor edit() { throw new UnsupportedOperationException("read-only host settings"); }
    @Override public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {
        throw new UnsupportedOperationException("settings are published by SystemUiHost");
    }
    @Override public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {}
}
