package dev.local.sunwindowdemo.features.shade;

import dev.local.sunwindowdemo.hook.bridge.Hooks;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.RenderNode;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.FrameLayout;
import android.view.Gravity;
import java.lang.reflect.Field;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Consumer;

/** Controls the native device-entry images and their background protection. */
public final class LockscreenFingerprintLayers {
    private static final LockscreenFingerprintLayers INSTANCE = new LockscreenFingerprintLayers();
    private static final String TAG = "PixelOSFingerprintLayers";
    static final int DEFAULT_SIZE = 100;
    static final int MIN_SIZE = 50;
    static final int MAX_SIZE = 200;

    private record EntryStyle(int foregroundAlpha, int backgroundAlpha, boolean clipChildren, boolean overlappingRendering,
                              FrameLayout.LayoutParams backgroundLayout) {}

    private final Map<ViewGroup, EntryStyle> entries = new WeakHashMap<>();
    private final Set<ViewGroup> styled = Collections.newSetFromMap(new WeakHashMap<>());
    private int entryId, alternateEntryId, backgroundId, foregroundId;
    private Field renderNodeField;
    private boolean available, hideBackground, hideForeground;
    private volatile int size = DEFAULT_SIZE;
    private final BiometricPromptFingerprintBackground prompt = new BiometricPromptFingerprintBackground(() -> size / 100d);

    private LockscreenFingerprintLayers() {}

    public static void install(Hooks module, ClassLoader loader, Consumer<String> note) {
        if (Build.VERSION.SDK_INT == 37) INSTANCE.installHooks(module, loader, note);
    }

    private void installHooks(Hooks module, ClassLoader loader, Consumer<String> note) {
        if (available) return;
        try (var group = module.group()) {
            var entry = Class.forName(ShadeStore.SYSTEM_UI + ".keyguard.ui.view.DeviceEntryIconView", false, loader);
            if (!FrameLayout.class.isAssignableFrom(entry) || entry.getDeclaredField("iconView").getType() != ImageView.class
                    || entry.getDeclaredField("bgView").getType() != ImageView.class)
                throw new NoSuchFieldException("device entry image layers");
            var logger = loader.loadClass(ShadeStore.SYSTEM_UI + ".log.TouchHandlingViewLogger");
            java.lang.reflect.Constructor<?> constructor;
            try {
                constructor = entry.getDeclaredConstructor(Context.class, android.util.AttributeSet.class, int.class, logger);
            } catch (NoSuchMethodException compact) {
                constructor = entry.getDeclaredConstructor(Context.class, logger);
            }
            group.hook(constructor).intercept(chain -> {
                var result = chain.proceed();
                trackEntry((ViewGroup) chain.getThisObject());
                return result;
            });
            group.hook(ImageView.class.getMethod("setImageState", int[].class, boolean.class)).intercept(chain -> {
                Object result = chain.proceed();
                var icon = (ImageView) chain.getThisObject();
                if (icon.getId() == foregroundId && icon.getParent() instanceof ViewGroup owner) {
                    var stock = entries.get(owner);
                    if (stock != null) apply(owner, stock);
                }
                return result;
            });
            // Skipping this one background draw also covers its native blur drawable. The native
            // visibility Flow and alpha animations keep running for both fingerprint and lock icons.
            group.hook(View.class.getMethod("draw", Canvas.class)).intercept(chain -> {
                var layer = (View) chain.getThisObject();
                if ((hideBackground || hideForeground) && layer.getId() == backgroundId
                        && layer.getParent() instanceof ViewGroup owner && entries.containsKey(owner)
                        && isFingerprint(owner)) return null;
                return chain.proceed();
            });
            installSizeHook(group);
            group.commit();
            available = true;
            prompt.install(module, loader, note);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            note.accept("UDFPS_APPEARANCE_UNAVAILABLE " + error.getClass().getSimpleName());
        }
    }

    @android.annotation.SuppressLint("BlockedPrivateApi")
    private void installSizeHook(Hooks module) {
        try (var group = module.group()) {
            var renderNode = View.class.getDeclaredField("mRenderNode");
            renderNode.setAccessible(true);
            var properties = View.class.getDeclaredMethod("setDisplayListProperties", RenderNode.class);
            var record = View.class.getDeclaredMethod("updateDisplayListIfDirty");
            var clipChildren = ViewGroup.class.getDeclaredMethod("setClipChildren", boolean.class);
            if (!module.deoptimize(record)) throw new IllegalStateException("fingerprint display list");
            group.hook(properties).intercept(chain -> {
                Object result = chain.proceed();
                // View resets clipToBounds from its parent whenever a press/animation re-records it.
                if (chain.getThisObject() instanceof View view && requiresUnclip(view))
                    ((RenderNode) chain.getArg(0)).setClipToBounds(false);
                return result;
            });
            group.hook(clipChildren).intercept(chain -> {
                Object result = chain.proceed();
                // Parent clipping changes write child RenderNodes directly, without re-recording them.
                if (size > DEFAULT_SIZE && Boolean.TRUE.equals(chain.getArg(0))) {
                    var parent = (ViewGroup) chain.getThisObject();
                    for (int i = 0; i < parent.getChildCount(); i++) {
                        var child = parent.getChildAt(i);
                        if (requiresUnclip(child) && renderNode.get(child) instanceof RenderNode node) node.setClipToBounds(false);
                    }
                }
                return result;
            });
            group.commit();
            renderNodeField = renderNode;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            Log.i(TAG, "Fingerprint visual scaling unavailable", error);
        }
    }

    @SuppressWarnings("DiscouragedApi")
    private void trackEntry(ViewGroup entry) {
        if (!resolveIds(entry.getContext())) return;
        ImageView foreground = entry.findViewById(foregroundId);
        ImageView background = entry.findViewById(backgroundId);
        if (foreground == null || background == null || entries.containsKey(entry)
                || !(background.getLayoutParams() instanceof FrameLayout.LayoutParams layout)) return;

        var stock = new EntryStyle(foreground.getImageAlpha(), background.getImageAlpha(), entry.getClipChildren(), entry.getHasOverlappingRendering(),
                new FrameLayout.LayoutParams(layout));
        entries.put(entry, stock);
        entry.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) {
                apply(entry, stock);
            }

            @Override public void onViewDetachedFromWindow(View view) {
                if (styled.remove(entry)) drawStyle(entry, stock, false);
            }
        });
        entry.addOnLayoutChangeListener((view, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            if (r - l != oldR - oldL || b - t != oldB - oldT) apply(entry, stock);
        });
        apply(entry, stock);
    }

    private boolean resolveIds(Context context) {
        if (entryId == 0 || foregroundId == 0 || backgroundId == 0) {
            var resources = context.getResources();
            entryId = resources.getIdentifier("device_entry_icon_view", "id", ShadeStore.SYSTEM_UI);
            alternateEntryId = resources.getIdentifier("alternate_bouncer_udfps_icon_view", "id", ShadeStore.SYSTEM_UI);
            foregroundId = resources.getIdentifier("device_entry_icon_fg", "id", ShadeStore.SYSTEM_UI);
            backgroundId = resources.getIdentifier("device_entry_icon_bg", "id", ShadeStore.SYSTEM_UI);
        }
        return entryId != 0 && foregroundId != 0 && backgroundId != 0;
    }

    private boolean isFingerprint(ViewGroup entry) {
        if (entry.getId() != entryId && (alternateEntryId == 0 || entry.getId() != alternateEntryId)) return false;
        var foreground = entry.findViewById(foregroundId);
        if (!(foreground instanceof ImageView)) return false;
        // DeviceEntryIconView.getIconState() uses state_middle for FINGERPRINT, for both lockscreen and AOD.
        for (int state : foreground.getDrawableState()) {
            if (state == android.R.attr.state_middle) return true;
        }
        return false;
    }

    private void apply(ViewGroup entry, EntryStyle stock) {
        boolean effect = isFingerprint(entry) && (hideForeground || hideBackground || sizeAvailable() && size != DEFAULT_SIZE);
        if (effect) styled.add(entry);
        else if (!styled.remove(entry)) return;
        drawStyle(entry, stock, effect);
    }

    private void drawStyle(ViewGroup entry, EntryStyle stock, boolean effect) {
        ImageView foreground = entry.findViewById(foregroundId);
        ImageView background = entry.findViewById(backgroundId);
        if (foreground == null || background == null) return;
        boolean hidden = effect && (hideBackground || hideForeground);
        foreground.setImageAlpha(effect && hideForeground ? 0 : stock.foregroundAlpha());
        background.setImageAlpha(hidden ? 0 : stock.backgroundAlpha());
        background.invalidate();
        applySize(entry, stock, effect && !hidden);
    }

    private void applySize(ViewGroup entry, EntryStyle stock, boolean scale) {
        if (!sizeAvailable()) return;
        var background = (ImageView) entry.findViewById(backgroundId);
        var layout = new FrameLayout.LayoutParams(stock.backgroundLayout());
        if (scale && size != DEFAULT_SIZE && entry.getWidth() > 0 && entry.getHeight() > 0) {
            layout.width = Math.max(1, Math.round(entry.getWidth() * size / 100f));
            layout.height = Math.max(1, Math.round(entry.getHeight() * size / 100f));
            layout.gravity = Gravity.CENTER;
        }
        var current = (FrameLayout.LayoutParams) background.getLayoutParams();
        if (current.width != layout.width || current.height != layout.height || current.gravity != layout.gravity)
            background.setLayoutParams(layout);
        boolean enlarged = scale && size > DEFAULT_SIZE;
        entry.setClipChildren(!enlarged && stock.clipChildren());
        // Translucent group alpha otherwise creates a bounds-sized offscreen layer, even with clipChildren=false.
        // Keep the native fade, but let its enlarged background draw beyond this sensor-sized container.
        entry.forceHasOverlappingRendering(!enlarged && stock.overlappingRendering());
        // The keyguard parent clips this view's render node. Leave its other children alone.
        if (entry.getParent() instanceof ViewGroup parent) {
            try {
                if (renderNodeField.get(entry) instanceof RenderNode node
                        && node.setClipToBounds(!enlarged && parent.getClipChildren())) entry.invalidate();
            } catch (IllegalAccessException error) {
                Log.w(TAG, "Could not update fingerprint clipping", error);
            }
        }
        background.invalidate();
        entry.invalidate();
    }

    private boolean sizeAvailable() { return available && renderNodeField != null; }
    private boolean requiresUnclip(View view) {
        return (!hideBackground && !hideForeground && size > DEFAULT_SIZE && styled.contains(view)
                && view instanceof ViewGroup entry && isFingerprint(entry)) || prompt.requiresUnclip(view);
    }

    static int support(Context context) {
        if (!INSTANCE.available || !INSTANCE.resolveIds(context) || !hasUdfps(context)) return 0;
        return ShadeHostStatus.FINGERPRINT | (INSTANCE.sizeAvailable() ? ShadeHostStatus.FINGERPRINT_SIZE : 0);
    }

    @android.annotation.SuppressLint("BlockedPrivateApi")
    private static boolean hasUdfps(Context context) {
        var manager = context.getSystemService("fingerprint");
        if (manager == null) return false;
        try {
            var sensors = (List<?>) manager.getClass().getMethod("getSensorPropertiesInternal").invoke(manager);
            if (sensors != null) for (Object sensor : sensors) {
                if (Boolean.TRUE.equals(sensor.getClass().getMethod("isAnyUdfpsType").invoke(sensor))) return true;
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return false;
        }
        return false;
    }

    static void update(Context context, Bundle config) {
        INSTANCE.applySettings(config, config != null && support(context) != 0);
    }

    private void applySettings(Bundle config, boolean supported) {
        if (!available) return;
        boolean nextBackground = supported && config != null && config.getBoolean("hideUdfpsBackground");
        boolean nextForeground = supported && config != null && config.getBoolean("hideUdfpsForeground");
        int nextSize = supported && config != null && sizeAvailable()
                ? Math.clamp(config.getInt("udfpsSize", DEFAULT_SIZE), MIN_SIZE, MAX_SIZE) : DEFAULT_SIZE;
        boolean visibilityChanged = nextBackground != hideBackground || nextForeground != hideForeground;
        boolean sizeChanged = nextSize != size;
        if (!visibilityChanged && !sizeChanged) return;
        hideBackground = nextBackground;
        hideForeground = nextForeground;
        size = nextSize;
        if (sizeChanged) prompt.refresh();
        entries.forEach(this::apply);
    }
}
