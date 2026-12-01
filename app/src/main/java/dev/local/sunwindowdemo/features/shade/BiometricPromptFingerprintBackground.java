package dev.local.sunwindowdemo.features.shade;

import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.widget.ImageView;
import io.github.libxposed.api.XposedInterface;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import java.util.function.DoubleSupplier;
import org.json.JSONObject;

/** Scales only the circle layers of the native fingerprint authentication animation. */
final class BiometricPromptFingerprintBackground {
    record Spec(float width, float height, Set<Long> backgrounds) {}
    private record Binding(WeakReference<View> view, float centerX, float centerY) {}
    private final DoubleSupplier scale;
    private final Map<View, Spec> targets = Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<Object, Spec> compositions = Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<Object, Binding> transforms = Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<Drawable, Boolean> originalClipping = Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<Integer, Spec> resources = new HashMap<>();
    private Class<?> promptType;
    private Method setClipping;
    private Field drawableClip, composition, bounds, compositionLayer, layers, model, layerId, transform;

    BiometricPromptFingerprintBackground(DoubleSupplier scale) { this.scale = scale; }

    void install(XposedInterface module, ClassLoader loader, Consumer<String> note) {
        var hooks = new ArrayList<XposedInterface.HookHandle>();
        try {
            promptType = loader.loadClass(ShadeStore.SYSTEM_UI + ".biometrics.BiometricPromptLottieViewWrapper");
            var animation = loader.loadClass("com.airbnb.lottie.LottieAnimationView");
            var drawable = loader.loadClass("com.airbnb.lottie.LottieDrawable");
            var base = loader.loadClass("com.airbnb.lottie.model.layer.BaseLayer");
            var setAnimation = animation.getMethod("setAnimation", int.class);
            var setComposition = animation.getMethod("setComposition", loader.loadClass("com.airbnb.lottie.LottieComposition"));
            var draw = drawable.getMethod("draw", Canvas.class);
            setClipping = animation.getMethod("setClipToCompositionBounds", boolean.class);
            drawableClip = field(drawable, "clipToCompositionBounds");
            composition = field(drawable, "composition");
            bounds = field(composition.getType(), "bounds");
            compositionLayer = field(drawable, "compositionLayer");
            layers = field(compositionLayer.getType(), "layers");
            model = field(base, "layerModel");
            layerId = field(model.getType(), "layerId");
            transform = field(base, "transform");
            var matrix = transform.getType().getMethod("getMatrix");
            if (!ImageView.class.isAssignableFrom(promptType) || !animation.isAssignableFrom(promptType)
                    || bounds.getType() != Rect.class || layerId.getType() != long.class || matrix.getReturnType() != Matrix.class)
                throw new NoSuchMethodException("fingerprint circle animation");

            hooks.add(module.hook(setAnimation).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                if (owned(chain.getThisObject())) {
                    var view = (ImageView) chain.getThisObject();
                    restoreClipping(view);
                    var spec = read(view, (int) chain.getArg(0));
                    if (spec == null) targets.remove(view); else targets.put(view, spec);
                    view.invalidate();
                }
                return chain.proceed();
            }));
            hooks.add(module.hook(setComposition).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                var spec = targets.get(chain.getThisObject());
                if (spec != null && chain.getArg(0) != null) compositions.put(chain.getArg(0), spec);
                return chain.proceed();
            }));
            hooks.add(module.hook(draw).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                var image = (Drawable) chain.getThisObject();
                if (image.getCallback() instanceof ImageView view && targets.containsKey(view)) {
                    var nativeComposition = composition.get(image);
                    var spec = compositions.get(nativeComposition);
                    var root = compositionLayer.get(image);
                    if (spec != null && root != null) {
                        // Native Lottie parses coordinates in density-scaled composition space.
                        var frame = (Rect) bounds.get(nativeComposition);
                        if (frame == null || frame.isEmpty()) return chain.proceed();
                        for (var layer : (List<?>) layers.get(root)) {
                            if (spec.backgrounds().contains(layerId.getLong(model.get(layer))))
                                transforms.put(transform.get(layer), new Binding(new WeakReference<>(view), frame.exactCenterX(), frame.exactCenterY()));
                        }
                        if (scale.getAsDouble() > 1) {
                            originalClipping.putIfAbsent(image, drawableClip.getBoolean(image));
                            setClipping.invoke(view, false);
                        } else restoreClipping(view);
                    }
                }
                return chain.proceed();
            }));
            hooks.add(module.hook(matrix).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                var result = chain.proceed();
                var binding = transforms.get(chain.getThisObject());
                var view = binding == null ? null : binding.view().get();
                double factor = scale.getAsDouble();
                if (view == null || !targets.containsKey(view) || factor == 1 || !(result instanceof Matrix original)) return result;
                // Alter the native background transform, preserving animated colors, opacity and foreground paths.
                // The same transform serves rendering and software-renderer bounds calculation.
                var scaled = new Matrix(original);
                scaled.postScale((float) factor, (float) factor, binding.centerX(), binding.centerY());
                return scaled;
            }));
            note.accept("BIOMETRIC_FINGERPRINT_BACKGROUND_READY");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            for (var hook : hooks) if (hook != null) try { hook.unhook(); } catch (RuntimeException ignored) {}
            targets.clear(); transforms.clear(); compositions.clear();
            note.accept("BIOMETRIC_FINGERPRINT_BACKGROUND_UNAVAILABLE " + unavailable.getClass().getSimpleName());
        }
    }

    private boolean owned(Object candidate) {
        if (promptType == null || !promptType.isInstance(candidate)) return false;
        var view = (View) candidate;
        int id = view.getResources().getIdentifier("biometric_icon", "id", ShadeStore.SYSTEM_UI);
        return id != 0 && view.getId() == id;
    }

    private Spec read(View view, int resource) {
        if (resources.containsKey(resource)) return resources.get(resource);
        Spec spec = null;
        try {
            var res = view.getResources();
            if (ShadeStore.SYSTEM_UI.equals(res.getResourcePackageName(resource))
                    && res.getResourceEntryName(resource).startsWith("fingerprint_dialogue_")) {
                try (var input = res.openRawResource(resource)) {
                    byte[] raw = input.readNBytes(512 * 1024 + 1);
                    if (raw.length <= 512 * 1024) spec = parse(new String(raw, StandardCharsets.UTF_8));
                }
            }
        } catch (java.io.IOException | RuntimeException ignored) {}
        resources.put(resource, spec);
        return spec;
    }

    static Spec parse(String json) {
        try {
            var root = new JSONObject(json);
            float width = (float) root.getDouble("w"), height = (float) root.getDouble("h");
            if (!(width > 0 && width <= 256 && width == height)) return null;
            var backgrounds = new HashSet<Long>();
            var layers = root.getJSONArray("layers");
            for (int i = 0; i < layers.length(); i++) {
                var layer = layers.getJSONObject(i);
                String name = layer.optString("nm");
                if (!Set.of(".primary", ".red200", ".green200").contains(name)) continue;
                var shapes = layer.optJSONArray("shapes");
                boolean circle = false, otherGroup = false;
                if (shapes != null) for (int j = 0; j < shapes.length(); j++) {
                    var shape = shapes.getJSONObject(j);
                    if (!"gr".equals(shape.optString("ty"))) continue;
                    if ("Group 2".equals(shape.optString("nm"))) circle = true; else otherGroup = true;
                }
                if (circle && !otherGroup) backgrounds.add(layer.getLong("ind"));
            }
            return backgrounds.isEmpty() ? null : new Spec(width, height, Set.copyOf(backgrounds));
        } catch (org.json.JSONException | RuntimeException invalid) { return null; }
    }

    boolean requiresUnclip(View view) { return scale.getAsDouble() > 1 && targets.containsKey(view); }

    void refresh() {
        List<View> views;
        synchronized (targets) { views = new ArrayList<>(targets.keySet()); }
        for (var view : views) {
            if (scale.getAsDouble() <= 1 && view instanceof ImageView image) try { restoreClipping(image); }
            catch (ReflectiveOperationException ignored) {}
            view.invalidate();
        }
    }

    private void restoreClipping(ImageView view) throws ReflectiveOperationException {
        var drawable = view.getDrawable();
        var original = originalClipping.remove(drawable);
        if (original != null) setClipping.invoke(view, original);
    }

    private static Field field(Class<?> owner, String name) throws NoSuchFieldException {
        var field = owner.getDeclaredField(name); field.setAccessible(true); return field;
    }
}
