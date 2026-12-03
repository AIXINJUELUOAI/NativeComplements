package dev.local.sunwindowdemo.features.bluetooth;

import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;

/** Local, model/protocol-scoped evidence. A write echo alone never establishes a mapping. */
final class AncCalibration {
    private record Proof(EarbudControl.NoiseSetting setting, boolean away) {}
    private final Map<String, Proof> candidates = new LinkedHashMap<>();
    private final Map<String, EarbudControl.NoiseSetting> verified = new LinkedHashMap<>();
    private final LinkedHashSet<String> duringWrite = new LinkedHashSet<>();
    private boolean writing;
    private boolean reliable;

    static String key(int command, byte[] payload) {
        // 0x0204 multiplexes other statuses. Only this bounded ANC envelope is eligible.
        if (command != 0x0204 || payload.length < 4 || payload.length > 7
                || payload[0] != 3 || payload[1] != 1 || payload[2] != 1) return null;
        return HexFormat.of().formatHex(payload);
    }

    synchronized EarbudControl.NoiseSetting event(int command, byte[] payload) {
        String key = key(command, payload);
        if (key == null) return null;
        if (writing) {
            if (duringWrite.size() < 65) duringWrite.add(key);
            notifyAll();
            return null;
        }
        var value = verified.get(key);
        reliable = value != null;
        return value;
    }

    synchronized boolean awaitNotification(long timeoutMillis) throws InterruptedException {
        long end = System.nanoTime() + timeoutMillis * 1_000_000L;
        while (writing && duringWrite.isEmpty()) {
            long remaining = end - System.nanoTime();
            if (remaining <= 0) return false;
            java.util.concurrent.TimeUnit.NANOSECONDS.timedWait(this, remaining);
        }
        return !duringWrite.isEmpty();
    }

    synchronized void beginWrite() { writing = true; reliable = false; duringWrite.clear(); }

    synchronized void finishWrite(EarbudControl.NoiseSetting before, EarbudControl.NoiseSetting actual,
                                  boolean confirmed) {
        writing = false;
        if (!confirmed || before == null || actual == null || Objects.equals(before, actual)) {
            duringWrite.clear();
            return;
        }
        for (var entry : new ArrayList<>(candidates.entrySet())) {
            if (!entry.getValue().setting().equals(actual)) {
                candidates.put(entry.getKey(), new Proof(entry.getValue().setting(), true));
            }
        }
        if (duringWrite.size() == 1) {
            String key = duringWrite.iterator().next();
            var old = candidates.get(key);
            var known = verified.get(key);
            if (known != null && !known.equals(actual) || old != null && !old.setting().equals(actual)) {
                // Contradictory readback invalidates this protocol mapping, including persisted entries.
                verified.clear(); candidates.clear(); reliable = false;
            } else {
                if (old != null && old.away()) verified.put(key, actual);
                if (candidates.size() < 64) candidates.put(key, new Proof(actual, false));
                reliable = verified.containsKey(key);
            }
        }
        duringWrite.clear();
    }

    synchronized boolean needsRead() { return !reliable || verified.size() < 2; }

    synchronized void disconnected() {
        reliable = false; writing = false; duringWrite.clear(); candidates.clear();
    }

    synchronized String save() {
        var rows = new ArrayList<String>();
        verified.forEach((key, value) -> rows.add(key + "=" + value.mode().name() + ":"
                + (value.strength() == null ? "" : value.strength().name())));
        return String.join(";", rows);
    }

    synchronized void restore(String text, EarbudModel model) {
        verified.clear();
        if (text == null || text.length() > 8192) return;
        try {
            for (String row : text.split(";")) {
                if (row.isEmpty()) continue;
                String[] fields = row.split("=", -1), value = fields[1].split(":", -1);
                if (fields.length != 2 || value.length != 2 || verified.size() >= 64
                        || key(0x0204, HexFormat.of().parseHex(fields[0])) == null) throw new IllegalArgumentException();
                var setting = new EarbudControl.NoiseSetting(EarbudControl.Mode.valueOf(value[0]),
                        value[1].isEmpty() ? null : EarbudControl.Strength.valueOf(value[1]));
                if (!model.supportsSetting(setting)) throw new IllegalArgumentException();
                verified.put(fields[0], setting);
            }
        } catch (RuntimeException invalid) { verified.clear(); }
        reliable = false;
    }
}
