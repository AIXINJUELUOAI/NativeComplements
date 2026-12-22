package dev.local.sunwindowdemo.feature.runtime;

import dev.local.sunwindowdemo.contracts.Foreground;

/** Synchronous eligibility over host facts. Each consumer keeps its own enablement. */
public final class CompanionRuntime {
    private CompanionRuntime() {}

    public static boolean suspendBarrage(Foreground facts) {
        return suspendBarrage(facts.systemOverlay(), facts.screenshotOverlay(), facts.keyboard(), facts.panel(), facts.waiting());
    }
    public static boolean suspendBarrage(boolean overlay, boolean screenshot, boolean keyboard, boolean panel, boolean waiting) {
        return keyboard || panel || waiting || overlay && !screenshot;
    }
    public static boolean suspendGame(Foreground facts) {
        return suspendBarrage(facts) || facts.screenshotVisible();
    }
    public static boolean suspendSuggestions(Foreground facts) {
        return facts.screenshotVisible() || facts.systemOverlay() || facts.panel() || facts.waiting();
    }
    public static boolean gameCandidate(boolean enabled, boolean selected, boolean fullscreen) {
        return enabled && selected && fullscreen;
    }
    public static boolean gaming(boolean enabled, boolean selected, boolean fullscreen, boolean interactive, boolean locked) {
        return gameCandidate(enabled, selected, fullscreen) && interactive && !locked;
    }
}
