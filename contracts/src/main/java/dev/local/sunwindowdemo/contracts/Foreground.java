package dev.local.sunwindowdemo.contracts;

/** The focused app may be a floating window above the fullscreen app. */
public record Foreground(String fullscreenApp, boolean fullscreen, String focusedApp,
                         boolean systemOverlay, boolean screenshotOverlay, boolean keyboard,
                         boolean screenshotVisible, boolean panel, boolean waiting, int imeTop) {}
