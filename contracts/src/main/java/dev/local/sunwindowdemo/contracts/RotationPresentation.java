package dev.local.sunwindowdemo.contracts;

/** Synchronous main-thread presentation. The source still owns acceptance, withdrawal and expiry. */
public interface RotationPresentation {
    boolean rotationSuggestion(Runnable click, Runnable restore);
    void publishRotationSettings();
}
