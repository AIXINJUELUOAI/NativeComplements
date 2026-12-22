package dev.local.sunwindowdemo.feature.runtime;

import dev.local.sunwindowdemo.contracts.GameCatalog;
import dev.local.sunwindowdemo.foundation.Operation;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Single writer publishes complete per-user sets. A failed read leaves the last snapshot intact. */
public final class GameSelections implements GameCatalog {
    private final Set<Watch> watchers = new HashSet<>();
    private Set<String> selected;

    public void publish(Set<String> packages) {
        if (packages == null || packages.equals(selected)) return;
        selected = Set.copyOf(packages);
        for (Watch watch : List.copyOf(watchers)) {
            if (!watchers.contains(watch)) continue;
            try { watch.listener.run(); }
            catch (RuntimeException | LinkageError unavailable) {
                // A broken optional consumer must not abort the publisher's own settings update.
            }
        }
    }

    @Override public Selection selectionOf(String pkg) {
        if (selected == null || pkg == null) return Selection.UNKNOWN;
        return selected.contains(pkg) ? Selection.SELECTED : Selection.EXCLUDED;
    }

    private final class Watch implements Operation {
        final Runnable listener;
        Watch(Runnable listener) { this.listener = listener; }
        @Override public void close() { watchers.remove(this); }
    }

    @Override public Operation observeChanges(Runnable listener) {
        Watch watch = new Watch(listener);
        watchers.add(watch);
        return watch;
    }
}
