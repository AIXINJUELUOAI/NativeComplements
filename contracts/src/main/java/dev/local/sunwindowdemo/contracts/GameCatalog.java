package dev.local.sunwindowdemo.contracts;

import dev.local.sunwindowdemo.foundation.Operation;

/** Bound to the host user and serial UI thread. Selection is independent of the panel switch. */
public interface GameCatalog {
    enum Selection { UNKNOWN, SELECTED, EXCLUDED }
    Selection selectionOf(String packageName);
    Operation observeChanges(Runnable listener);
}
