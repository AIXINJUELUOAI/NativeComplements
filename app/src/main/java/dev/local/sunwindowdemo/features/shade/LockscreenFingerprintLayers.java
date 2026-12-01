package dev.local.sunwindowdemo.features.shade;

import android.graphics.RenderNode;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.FrameLayout;
import android.view.Gravity;
import io.github.libxposed.api.XposedInterface;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Consumer;

/** Controls the native device-entry images and their background protection. */
public final class LockscreenFingerprintLayers {
    private static final LockscreenFingerprintLayers INSTANCE = new LockscreenFingerprintLayers();
    private static final String TAG = "PixelOSFingerprintLayers";
    private static final float FINGERPRINT_Z = 100f;
    static final int DEFAULT_SIZE = 100;
    static final int MIN_SIZE = 50;
    static final int MAX_SIZE = 200;

    private record EntryStyle(int foregroundAlpha, int backgroundAlpha, float z, boolean clipChildren, boolean overlappingRendering,
                              FrameLayout.LayoutParams backgroundLayout) {}

    private final Map<ViewGroup, EntryStyle> entries = new WeakHashMap<>();
    private int entryId, alternateEntryId, backgroundId, foregroundId;
    private Field renderNodeField;
    private Method setProtectionSuppressed;
    private Object protectionSuppressed;
    private boolean available, hideBackground, hideForeground;
    private volatile int size = DEFAULT_SIZE;
    private final BiometricPromptFingerprintBackground prompt = new BiometricPromptFingerprintBackground(() -> size / 100d);

    private LockscreenFingerprintLayers() {}

    public static void install(XposedInterface module, ClassLoader loader, Consumer<String> note) {
        if (Build.VERSION.SDK_INT == 37) INSTANCE.installHooks(module, loader, note);
    }

    private void installHooks(XposedInterface module, ClassLoader loader, Consumer<String> note) {
        if (available) return;
        try {
            var entry = Class.forName(ShadeStore.SYSTEM_UI + ".keyguard.ui.view.DeviceEntryIconView", false, loader);
            if (!ViewGroup.class.isAssignableFrom(entry)) throw new NoSuchMethodException("device entry view");
            installSizeHook(module);
            for (var constructor : entry.getDeclaredConstructors()) {
                module.hook(constructor).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                    var result = chain.proceed();
                    trackEntry((ViewGroup) chain.getThisObject());
                    return result;
                });
            }
            installProtection(module, loader);
            prompt.install(module, loader, note);
            available = true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            note.accept("UDFPS_APPEARANCE_UNAVAILABLE " + error.getClass().getSimpleName());
        }
    }

    @android.annotation.SuppressLint("BlockedPrivateApi")
    private void installSizeHook(XposedInterface module) {
        try {
            var renderNode = View.class.getDeclaredField("mRenderNode");
            renderNode.setAccessible(true);
            var properties = View.class.getDeclaredMethod("setDisplayListProperties", RenderNode.class);
            var record = View.class.getDeclaredMethod("updateDisplayListIfDirty");
            var clipChildren = ViewGroup.class.getDeclaredMethod("setClipChildren", boolean.class);
            module.deoptimize(record);
            module.hook(properties).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                // View resets clipToBounds from its parent whenever a press/animation re-records it.
                if (chain.getThisObject() instanceof View view && requiresUnclip(view))
                    ((RenderNode) chain.getArg(0)).setClipToBounds(false);
                return result;
            });
            module.hook(clipChildren).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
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
            renderNodeField = renderNode;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            Log.i(TAG, "Fingerprint visual scaling unavailable", error);
        }
    }

    @SuppressWarnings("DiscouragedApi")
    private void trackEntry(ViewGroup entry) {
        if (entryId == 0 || foregroundId == 0 || backgroundId == 0) {
            var resources = entry.getResources();
            entryId = resources.getIdentifier("device_entry_icon_view", "id", ShadeStore.SYSTEM_UI);
            alternateEntryId = resources.getIdentifier("alternate_bouncer_udfps_icon_view", "id", ShadeStore.SYSTEM_UI);
            foregroundId = resources.getIdentifier("device_entry_icon_fg", "id", ShadeStore.SYSTEM_UI);
            backgroundId = resources.getIdentifier("device_entry_icon_bg", "id", ShadeStore.SYSTEM_UI);
            if (entryId == 0 || foregroundId == 0 || backgroundId == 0) return;
        }
        ImageView foreground = entry.findViewById(foregroundId);
        ImageView background = entry.findViewById(backgroundId);
        if (foreground == null || background == null || entries.containsKey(entry)
                || !(background.getLayoutParams() instanceof FrameLayout.LayoutParams layout)) return;

        var stock = new EntryStyle(foreground.getImageAlpha(), background.getImageAlpha(), entry.getZ(), entry.getClipChildren(), entry.getHasOverlappingRendering(),
                new FrameLayout.LayoutParams(layout));
        entries.put(entry, stock);
        entry.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) {
                raiseEntry(view);
                if (size != DEFAULT_SIZE) applySize(entry, stock);
            }

            @Override public void onViewDetachedFromWindow(View view) { }
        });
        entry.addOnLayoutChangeListener((view, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            raiseEntry(view);
            if (size != DEFAULT_SIZE && (r - l != oldR - oldL || b - t != oldB - oldT)) applySize(entry, stock);
        });
        if (hideBackground || hideForeground) apply(entry, stock);
        else if (size != DEFAULT_SIZE) applySize(entry, stock);
    }

    private void raiseEntry(View entry) {
        if (hideBackground || hideForeground) entry.setZ(FINGERPRINT_Z);
    }

    private void apply(ViewGroup entry, EntryStyle stock) {
        ImageView foreground = entry.findViewById(foregroundId);
        ImageView background = entry.findViewById(backgroundId);
        if (foreground == null || background == null) return;
        foreground.setImageAlpha(hideForeground ? 0 : stock.foregroundAlpha());
        background.setImageAlpha(hideBackground || hideForeground ? 0 : stock.backgroundAlpha());
        entry.setZ(hideBackground || hideForeground ? FINGERPRINT_Z : stock.z());
        applySize(entry, stock);
    }

    private void applySize(ViewGroup entry, EntryStyle stock) {
        if (!sizeAvailable() || (entry.getId() != entryId
                && (alternateEntryId == 0 || entry.getId() != alternateEntryId))) return;
        var background = (ImageView) entry.findViewById(backgroundId);
        var layout = new FrameLayout.LayoutParams(stock.backgroundLayout());
        if (!hideBackground && !hideForeground && size != DEFAULT_SIZE && entry.getWidth() > 0 && entry.getHeight() > 0) {
            layout.width = Math.max(1, Math.round(entry.getWidth() * size / 100f));
            layout.height = Math.max(1, Math.round(entry.getHeight() * size / 100f));
            layout.gravity = Gravity.CENTER;
        }
        var current = (FrameLayout.LayoutParams) background.getLayoutParams();
        if (current.width != layout.width || current.height != layout.height || current.gravity != layout.gravity)
            background.setLayoutParams(layout);
        boolean enlarged = enlarged();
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

    private void installProtection(XposedInterface module, ClassLoader loader) {
        try {
            var model = loader.loadClass(ShadeStore.SYSTEM_UI + ".keyguard.ui.viewmodel.DeviceEntryIconViewModel");
            var backgroundProtection = model.getDeclaredField("useBackgroundProtection");
            backgroundProtection.setAccessible(true);
            var flowPackage = "kotlinx.coroutines.flow.";
            var flow = loader.loadClass(flowPackage + "Flow");
            var flowApi = loader.loadClass(flowPackage + "FlowKt");
            var stateFlow = loader.loadClass(flowPackage + "StateFlow");
            var scopeType = loader.loadClass("kotlinx.coroutines.CoroutineScope");
            var transformType = loader.loadClass("kotlin.jvm.functions.Function4");
            // This build keeps the three-flow overload, so use a constant flow for its third input.
            var combine = flowApi.getMethod("combine", flow, flow, flow, transformType);
            var constant = flowApi.getMethod("flowOf", Object.class).invoke(null, Boolean.TRUE);
            var sharing = loader.loadClass(flowPackage + "SharingStarted");
            var eagerField = loader.loadClass(flowPackage + "SharingStarted$Companion").getDeclaredField("Eagerly");
            eagerField.setAccessible(true);
            var eager = eagerField.get(null);
            var stateIn = flowApi.getMethod("stateIn", flow, scopeType, sharing, Object.class);
            var value = stateFlow.getMethod("getValue");
            var mutable = loader.loadClass(flowPackage + "StateFlowKt").getMethod("MutableStateFlow", Object.class);
            var suppressed = mutable.invoke(null, hideBackground && !hideForeground);
            var writeSuppressed = suppressed.getClass().getMethod("setValue", Object.class);
            var transform = Proxy.newProxyInstance(loader, new Class<?>[] {transformType}, (instance, method, args) ->
                    switch (method.getName()) {
                        case "invoke" -> Boolean.TRUE.equals(args[0]) && !Boolean.TRUE.equals(args[1]);
                        case "equals" -> instance == args[0];
                        case "hashCode" -> System.identityHashCode(instance);
                        case "toString" -> "Fingerprint background protection";
                        default -> throw new UnsupportedOperationException(method.getName());
                    });

            var constructor = Arrays.stream(model.getDeclaredConstructors()).filter(candidate ->
                    Arrays.asList(candidate.getParameterTypes()).contains(scopeType)).findFirst()
                    .orElseThrow(NoSuchMethodException::new);
            int scopeIndex = Arrays.asList(constructor.getParameterTypes()).indexOf(scopeType);
            module.hook(constructor).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                var result = chain.proceed();
                var instance = chain.getThisObject();
                var stock = backgroundProtection.get(instance);
                boolean initial = Boolean.TRUE.equals(value.invoke(stock)) && !(hideBackground && !hideForeground);
                var adjusted = combine.invoke(null, stock, suppressed, constant, transform);
                backgroundProtection.set(instance, stateIn.invoke(null, adjusted, chain.getArg(scopeIndex), eager, initial));
                return result;
            });
            protectionSuppressed = suppressed;
            setProtectionSuppressed = writeSuppressed;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            Log.i(TAG, "Fingerprint background protection unavailable", error);
        }
    }

    private boolean sizeAvailable() { return available && renderNodeField != null; }
    private boolean enlarged() { return !hideBackground && !hideForeground && size > DEFAULT_SIZE; }
    private boolean requiresUnclip(View view) {
        return (enlarged() && view instanceof ViewGroup entry && entries.containsKey(entry)) || prompt.requiresUnclip(view);
    }

    static void update(Bundle config, boolean pixelOs) {
        INSTANCE.applySettings(config, pixelOs);
    }

    private void applySettings(Bundle config, boolean pixelOs) {
        if (!available) return;
        boolean nextBackground = pixelOs && config != null && config.getBoolean("hideUdfpsBackground");
        boolean nextForeground = pixelOs && config != null && config.getBoolean("hideUdfpsForeground");
        int nextSize = pixelOs && config != null && sizeAvailable()
                ? Math.clamp(config.getInt("udfpsSize", DEFAULT_SIZE), MIN_SIZE, MAX_SIZE) : DEFAULT_SIZE;
        boolean visibilityChanged = nextBackground != hideBackground || nextForeground != hideForeground;
        boolean sizeChanged = nextSize != size;
        if (!visibilityChanged && !sizeChanged) return;
        hideBackground = nextBackground;
        hideForeground = nextForeground;
        size = nextSize;
        if (sizeChanged) prompt.refresh();
        if (visibilityChanged) {
            entries.forEach(this::apply);
            if (setProtectionSuppressed != null) {
                try { setProtectionSuppressed.invoke(protectionSuppressed, hideBackground && !hideForeground); }
                catch (ReflectiveOperationException error) { Log.w(TAG, "Could not update background protection", error); }
            }
        } else {
            entries.forEach(this::applySize);
        }
    }
}
