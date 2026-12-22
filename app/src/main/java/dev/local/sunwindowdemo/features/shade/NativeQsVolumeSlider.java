package dev.local.sunwindowdemo.features.shade;

import dev.local.sunwindowdemo.hook.bridge.Hooks;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.drawable.Drawable;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Handler;
import android.util.Log;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Locale;
import static dev.local.sunwindowdemo.features.shade.QsSliderPreferences.Option.*;

/** Hosts the native sliders in the compact and expanded Quick Settings layouts. */
final class NativeQsVolumeSlider {
    private static final String TAG = "PixelOSControlCenter";
    private static final String SYSUI = ShadeStore.SYSTEM_UI;
    private static final String VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION";
    private static final String STREAM_TYPE = "android.media.EXTRA_VOLUME_STREAM_TYPE";
    private static final String SLIDER_TAG = "pixelos_qs_media_volume";
    private static final int MEDIA = AudioManager.STREAM_MUSIC;

    private final Hooks module;
    private final QsSliderPreferences preferences;
    private final NativeQsAdaptiveBrightness adaptiveBrightness;
    private final ThreadLocal<Boolean> hideHeading = new ThreadLocal<>();
    private final ThreadLocal<Boolean> renderingBrightness = new ThreadLocal<>();
    private final ThreadLocal<BrightnessSlot> brightnessSlot = new ThreadLocal<>();
    private Method stateGet, stateSet, stateOf, function2Invoke, composableLambda;
    private Method drawSlider, platformColors, materialColors, startGroup, endGroup;
    private Object platformColorsOwner, materialColorsOwner;
    private Class<?> function0, function1, function2, function3, sliderState;
    private Method floatRange;
    private Constructor<?> loadedIcon;
    private Object unit, sliderModifier, dimensions, compositionState, volumeIcon, mutedIcon;
    private Object changeVolume, noOp, lastWrappedBrightness;
    private Method drawBrightness, colorResource;
    private Constructor<?> brightnessColors;
    private Field brightnessModelField;
    private Object brightnessModel, compactBrightness, volumeContent;
    private Object brightnessPalette;
    private Object lastCompactTiles, wrappedCompactTiles;
    private Object lastExpandedTiles, wrappedExpandedTiles, emptyContent;
    private Object wrappedCompactBrightness, wrappedExpandedBrightness;
    private Object compactScope, expandedScope, emptyModifier, brightnessElement, volumeElement;
    private Method drawSceneElement;
    private SliderContents compactSliders, expandedSliders;
    private int scrimColorId, revision;
    private AudioManager audio;
    private boolean installed;
    private boolean nativeBrightnessSlots;
    private String label;

    private record State(boolean enabled, int min, int max, int volume, int revision) { }
    private record SliderContents(Object scope, Object source, Object brightness, Object volume) { }
    private static final class BrightnessSlot {
        final boolean compact, volume, mediaInRow;
        final int visibility, placement;
        boolean showBrightness;

        BrightnessSlot(boolean compact, boolean volume, boolean mediaInRow, int visibility, int placement) {
            this.compact = compact;
            this.volume = volume;
            this.mediaInRow = mediaInRow;
            this.visibility = visibility;
            this.placement = placement;
        }
    }

    NativeQsVolumeSlider(Hooks module, QsSliderPreferences preferences) {
        this.module = module;
        this.preferences = preferences;
        adaptiveBrightness = new NativeQsAdaptiveBrightness(preferences);
    }

    void install(ClassLoader loader) {
        try (var group = module.group()) {
            var composer = loader.loadClass("androidx.compose.runtime.Composer");
            var modifier = loader.loadClass("androidx.compose.ui.Modifier");
            emptyModifier = modifier.getField("Companion").get(null);
            sliderModifier = loader.loadClass("androidx.compose.foundation.layout.SizeKt")
                    .getMethod("fillMaxWidth", modifier, float.class).invoke(null, emptyModifier, 1f);
            var mutableState = loader.loadClass("androidx.compose.runtime.MutableState");
            stateGet = mutableState.getMethod("getValue");
            stateSet = mutableState.getMethod("setValue", Object.class);
            stateOf = QsTargets.stateFactory(loader);
            final boolean stockAbi = stateOf.getParameterCount() == 4;
            startGroup = composer.getMethod("startReplaceGroup", int.class);
            endGroup = composer.getMethod("endReplaceGroup");
            unit = loader.loadClass("kotlin.Unit").getField("INSTANCE").get(null);
            function0 = loader.loadClass("kotlin.jvm.functions.Function0");
            function1 = loader.loadClass("kotlin.jvm.functions.Function1");
            function2 = loader.loadClass("kotlin.jvm.functions.Function2");
            function3 = loader.loadClass("kotlin.jvm.functions.Function3");
            function2Invoke = function2.getMethod("invoke", Object.class, Object.class);
            composableLambda = loader.loadClass("androidx.compose.runtime.internal.ComposableLambdaKt")
                    .getMethod("composableLambdaInstance", int.class, boolean.class, Object.class);
            var fragment = loader.loadClass(SYSUI + ".qs.composefragment.QSFragmentComposeKt");
            var layout = fragment.getDeclaredMethod("QuickSettingsLayout", function2, function2, function2,
                    boolean.class, composer, int.class);
            Method compactLayout;
            try {
                compactLayout = fragment.getDeclaredMethod("QuickQuickSettingsLayout", function2, function2,
                        boolean.class, composer, int.class);
            } catch (NoSuchMethodException withoutPairedLayout) {
                compactLayout = fragment.getDeclaredMethod("QuickQuickSettingsLayout", function2, function2, function2,
                        boolean.class, composer, int.class);
            }
            final Method pairedLayout = compactLayout;
            final boolean nativeBrightness = pairedLayout.getParameterCount() == 6;
            layout.setAccessible(true);
            pairedLayout.setAccessible(true);
            var panel = SYSUI + ".volume.panel.component.volume.";
            sliderState = loader.loadClass(panel + "slider.ui.viewmodel.SliderState");
            var slider = loader.loadClass(panel + "ui.composable.VolumeSliderKt");
            if (layout.getReturnType() != void.class || pairedLayout.getReturnType() != void.class
                    || !java.lang.reflect.Modifier.isStatic(layout.getModifiers())
                    || !java.lang.reflect.Modifier.isStatic(pairedLayout.getModifiers()))
                throw new NoSuchMethodException("QS layout slots");
            drawSlider = QsTargets.unique(slider, method -> {
                var types = method.getParameterTypes();
                return method.getName().equals("VolumeSlider") && (types.length == 14 || types.length == 15)
                        && method.getReturnType() == void.class && java.lang.reflect.Modifier.isStatic(method.getModifiers())
                        && types[0] == sliderState && types[4] == modifier && types[11] == composer;
            });
            dimensions = sliderDimensions(drawSlider.getParameterTypes()[9]);
            platformColors = colorsFactory(loader.loadClass("com.android.compose.PlatformSliderDefaults"),
                    "defaultPlatformSliderColors", composer, drawSlider.getParameterTypes()[3]);
            platformColorsOwner = colorsOwner(platformColors);
            var sliderDefaults = loader.loadClass("androidx.compose.material3.SliderDefaults");
            materialColors = colorsFactory(sliderDefaults, "colors", composer, drawSlider.getParameterTypes()[10]);
            materialColorsOwner = colorsOwner(materialColors);
            floatRange = loader.loadClass("kotlin.ranges.RangesKt").getMethod("rangeTo", float.class, float.class);
            floatRange.setAccessible(true);
            loadedIcon = loader.loadClass(SYSUI + ".common.shared.model.Icon$Loaded")
                    .getDeclaredConstructor(Drawable.class);
            loadedIcon.setAccessible(true);
            volumeContent = composableLambda.invoke(null, 0x65932104, true, kotlinFunction(function2, args -> {
                render(args[0]);
                return unit;
            }));
            captureBrightnessPalette(group, loader, composer, modifier, drawSlider.getParameterTypes()[10], stockAbi);
            installSceneElements(group, loader, composer, modifier);
            if (!nativeBrightness) {
                installCompactBrightness(group, loader, composer, modifier);
                adaptiveBrightness.install(group, loader, composer, modifier, emptyModifier, drawBrightness, () -> brightnessModel);
            }

            try {
                var text = QsTargets.unique(loader.loadClass("androidx.compose.material3.TextKt"), method -> {
                    var types = method.getParameterTypes();
                    return (stockAbi ? method.getName().equals("Text-Nvy7gAk") : method.getName().startsWith("Text-"))
                            && types.length == (stockAbi ? 18 : 17) && QsTargets.staticUi(method)
                            && types[0] == String.class && types[1] == modifier && types[stockAbi ? 14 : 13] == composer;
                });
                group.hook(text).intercept(chain ->
                        Boolean.TRUE.equals(hideHeading.get()) && SLIDER_TAG.equals(chain.getArg(0)) ? null : chain.proceed());
            } catch (ClassNotFoundException | NoSuchMethodException absent) {
                // The source implementation also accepts showLabel=false directly.
            }
            group.hook(drawSlider).intercept(chain -> {
                if (changeVolume == null || chain.getArg(1) != changeVolume) return chain.proceed();
                var previous = hideHeading.get();
                hideHeading.set(true);
                try { return chain.proceed(); }
                finally { if (previous == null) hideHeading.remove(); else hideHeading.set(previous); }
            });

            if (nativeBrightness) {
                installBrightnessSlots(group, fragment, layout, pairedLayout, composer);
                nativeBrightnessSlots = true;
            } else {
                installPairedLayouts(group, layout, pairedLayout);
            }
            group.commit();
            installed = true;
            Log.i(TAG, "Native Quick Settings volume slider registered");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            Log.i(TAG, "Native Quick Settings volume slider unavailable", error);
        }
    }

    private void installPairedLayouts(Hooks group, Method layout, Method pairedLayout) {
            group.hook(layout).intercept(chain -> {
                if (!available()) return chain.proceed();
                var args = expandedLayoutArgs(chain.getArgs().toArray(), pairedLayout);
                return chain.proceed(args);
            });
            group.hook(pairedLayout).intercept(chain -> {
                if (!available() || isSliderContent(chain.getArg(1))) return chain.proceed();
                current(); // Subscribe this composition to preference revisions, including ordering changes.
                var original = chain.getArg(0);
                if (original == wrappedCompactTiles) original = lastCompactTiles;
                final var tiles = original;
                boolean includeBrightness = QsLayoutPolicy.compactBrightness(preferences.get(BRIGHTNESS_VISIBILITY), supportsCompactBrightness());
                boolean includeVolume = QsLayoutPolicy.compactMedia(preferences.get(VOLUME_COMPACT), enabled());
                var args = chain.getArgs().toArray();
                if (!includeBrightness && !includeVolume) {
                    if (args[0] != wrappedCompactTiles) return chain.proceed();
                    args[0] = lastCompactTiles;
                    args[4] = 0;
                    return chain.proceed(args);
                }
                var sliders = bindSliders(compactSliders, compactScope, compactBrightness);
                if (tiles != lastCompactTiles || sliders != compactSliders) {
                    wrappedCompactTiles = call(composableLambda, null, 0x5e1f4c18, true,
                            kotlinFunction(function2, content -> {
                                var state = current();
                                boolean bottom = QsLayoutPolicy.bottom(preferences.get(BRIGHTNESS_BOTTOM), preferences.get(BRIGHTNESS_VISIBILITY));
                                if (bottom) call(function2Invoke, tiles, content[0], 0);
                                drawSliders(pairedLayout, content[0], sliders,
                                        preferences.get(BRIGHTNESS_VISIBILITY) == 1 && supportsCompactBrightness() && brightnessModel != null,
                                        preferences.get(VOLUME_COMPACT) != 0 && state.enabled() && state.max() > state.min());
                                if (!bottom) call(function2Invoke, tiles, content[0], 0);
                                return unit;
                            }));
                    lastCompactTiles = tiles;
                    compactSliders = sliders;
                }
                args[0] = wrappedCompactTiles;
                if (includeBrightness || includeVolume) args[2] = false;
                args[4] = 0;
                return chain.proceed(args);
            });
    }

    /** Both layouts accept their own native brightness slot and resolve its visibility during composition. */
    private void installBrightnessSlots(Hooks group, Class<?> fragment, Method expanded, Method compact,
                                        Class<?> composer) throws ReflectiveOperationException {
        var readSettings = fragment.getDeclaredMethod("rememberQsBrightnessSettings", composer, int.class);
        var settings = readSettings.getReturnType();
        var createSettings = settings.getDeclaredConstructor(boolean.class, int.class);
        var showSlider = settings.getDeclaredMethod("getShowSlider");
        var atTop = settings.getDeclaredMethod("getSliderAtTop");
        if (showSlider.getReturnType() != int.class || atTop.getReturnType() != boolean.class
                || !Modifier.isStatic(readSettings.getModifiers())
                || !module.deoptimize(expanded) || !module.deoptimize(compact))
            throw new NoSuchMethodException("Quick Settings brightness slot");
        readSettings.setAccessible(true);
        createSettings.setAccessible(true);
        showSlider.setAccessible(true);
        atTop.setAccessible(true);
        group.hook(readSettings).intercept(chain -> {
            Object original = chain.proceed();
            BrightnessSlot slot = brightnessSlot.get();
            if (slot == null) return original;
            slot.showBrightness = QsLayoutPolicy.slotBrightness(slot.visibility, slot.compact, (Integer) showSlider.invoke(original));
            boolean top = slot.visibility == 1 ? slot.placement == 0 : (Boolean) atTop.invoke(original);
            // The expanded native layout has no lower brightness slot while media shares the tile row.
            top |= !slot.compact && slot.mediaInRow;
            int show = slot.showBrightness || slot.volume ? (slot.compact ? 2 : 1) : 0;
            return createSettings.newInstance(top, show);
        });
        for (Method layout : new Method[]{compact, expanded}) {
            boolean isCompact = layout == compact;
            group.hook(layout).intercept(chain -> {
                Object original = chain.getArg(0);
                if (!available() || emptyContent != null && original == emptyContent) return chain.proceed();
                SliderContents cached = isCompact ? compactSliders : expandedSliders;
                boolean reentered = cached != null && original == (isCompact ? wrappedCompactBrightness : wrappedExpandedBrightness);
                if (reentered) original = cached.source();
                var current = current();
                boolean media = current.enabled() && current.max() > current.min()
                        && (!isCompact || QsLayoutPolicy.compactMedia(preferences.get(VOLUME_COMPACT), true));
                int visibility = preferences.get(BRIGHTNESS_VISIBILITY);
                if (!media && visibility == 0 && !reentered) return chain.proceed();
                Object[] args = chain.getArgs().toArray();
                args[5] = 0;
                if (!media && visibility == 0) {
                    args[0] = original;
                    return chain.proceed(args);
                }
                var slot = new BrightnessSlot(isCompact, media, (Boolean) chain.getArg(3),
                        visibility, preferences.get(BRIGHTNESS_BOTTOM));
                SliderContents sliders = bindSliders(cached, isCompact ? compactScope : expandedScope, original);
                args[0] = call(composableLambda, null, isCompact ? 0x3a2fbc10 : 0x3a2fbc11, true,
                        kotlinFunction(function2, render -> {
                            drawSliders(compact, render[0], sliders, slot.showBrightness, slot.volume);
                            return unit;
                        }));
                if (isCompact) {
                    compactSliders = sliders;
                    wrappedCompactBrightness = args[0];
                } else {
                    expandedSliders = sliders;
                    wrappedExpandedBrightness = args[0];
                }
                BrightnessSlot previous = brightnessSlot.get();
                brightnessSlot.set(slot);
                try { return chain.proceed(args); }
                finally {
                    if (previous == null) brightnessSlot.remove(); else brightnessSlot.set(previous);
                }
            });
        }
    }

    // Native expanded layout slots: brightness, full tile grid, media. Keep media in its native slot.
    Object[] expandedLayoutArgs(Object[] args, Method pairedLayout) throws Throwable {
        var state = current(); // Subscribe the layout itself to preference/ordering revisions.
        boolean wrappedBrightness = expandedSliders != null
                && (args[0] == lastWrappedBrightness || args[0] == emptyContent);
        Object original = wrappedBrightness ? expandedSliders.source() : args[0];
        Object tiles = args[1] == wrappedExpandedTiles ? lastExpandedTiles : args[1];
        if (QsLayoutPolicy.nativeSlots(state.enabled(), preferences.get(BRIGHTNESS_VISIBILITY),
                preferences.get(ADAPTIVE_BRIGHTNESS_SHORTCUT))) {
            if (wrappedBrightness || args[1] == wrappedExpandedTiles) {
                args[0] = original;
                args[1] = tiles;
                args[5] = 0;
            }
            return args;
        }
        var sliders = bindSliders(expandedSliders, expandedScope, original);
        boolean changed = sliders != expandedSliders;
        if (changed) {
            var body = kotlinFunction(function2, content -> {
                var current = current();
                drawSliders(pairedLayout, content[0], sliders, preferences.get(BRIGHTNESS_VISIBILITY) != 2,
                        current.enabled() && current.max() > current.min());
                return unit;
            });
            lastWrappedBrightness = call(composableLambda, null, 0x56a47e12, true, body);
            expandedSliders = sliders;
        }
        boolean bottom = QsLayoutPolicy.bottom(preferences.get(BRIGHTNESS_BOTTOM), preferences.get(BRIGHTNESS_VISIBILITY));
        if (bottom) {
            if (emptyContent == null) emptyContent = kotlinFunction(function2, content -> unit);
            if (changed || tiles != lastExpandedTiles || wrappedExpandedTiles == null) {
                // A single Column is required: the native media-in-row branch calls the tile slot inside a Box.
                wrappedExpandedTiles = call(composableLambda, null, 0x56a47e13, true,
                        kotlinFunction(function2, content -> {
                            call(pairedLayout, null, tiles, lastWrappedBrightness, false, content[0], 0);
                            return unit;
                        }));
                lastExpandedTiles = tiles;
            }
            args[0] = emptyContent;
            args[1] = wrappedExpandedTiles;
        } else {
            args[0] = lastWrappedBrightness;
            args[1] = tiles;
        }
        args[5] = 0;
        return args;
    }

    private void installSceneElements(Hooks parent, ClassLoader loader, Class<?> composer, Class<?> modifier) {
        try (var group = parent.group()) {
            var scenePackage = "com.android.compose.animation.scene.";
            var key = loader.loadClass(scenePackage + "ElementKey");
            var createKey = key.getDeclaredConstructor(String.class, Object.class,
                    loader.loadClass(scenePackage + "ElementContentPicker"), boolean.class, int.class,
                    loader.loadClass("kotlin.jvm.internal.DefaultConstructorMarker"));
            brightnessElement = createKey.newInstance("PixelOSControlsBrightnessSlider", null, null, false, 14, null);
            volumeElement = createKey.newInstance("PixelOSControlsMediaVolumeSlider", null, null, false, 14, null);
            drawSceneElement = loader.loadClass(scenePackage + "BaseContentScope")
                    .getMethod("Element", key, modifier, function3, composer, int.class);
            var scope = loader.loadClass(scenePackage + "ContentScope");
            var fragment = loader.loadClass(SYSUI + ".qs.composefragment.QSFragmentCompose");
            var compact = fragment.getDeclaredMethod("QuickQuickSettingsElement", scope, modifier, composer, int.class);
            var expanded = fragment.getDeclaredMethod("QuickSettingsElement", scope, modifier, composer, int.class);
            if (!QsTargets.staticUi(compact) || !QsTargets.staticUi(expanded))
                throw new NoSuchMethodException("Quick Settings scene elements");
            group.hook(compact).intercept(chain -> {
                compactScope = chain.getArg(0);
                return chain.proceed();
            });
            group.hook(expanded).intercept(chain -> {
                expandedScope = chain.getArg(0);
                return chain.proceed();
            });
            group.commit();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            drawSceneElement = null;
            Log.i(TAG, "Shared Quick Settings slider elements unavailable", error);
        }
    }

    private SliderContents bindSliders(SliderContents previous, Object scope, Object brightness) throws Throwable {
        if (previous != null && previous.scope() == scope && previous.source() == brightness) return previous;
        return new SliderContents(scope, brightness, sharedSlider(scope, brightnessElement, 0x262f0930, brightness),
                sharedSlider(scope, volumeElement, 0x262f0932, volumeContent));
    }

    private Object sharedSlider(Object scope, Object element, int composerKey, Object content) throws Throwable {
        if (drawSceneElement == null || scope == null || content == null) return content;
        var body = call(composableLambda, null, composerKey + 1, true,
                kotlinFunction(function3, args -> call(function2Invoke, content, args[1], 0)));
        return call(composableLambda, null, composerKey, true, kotlinFunction(function2, args -> {
            call(drawSceneElement, scope, element, emptyModifier, body, args[0], 0);
            return unit;
        }));
    }

    private boolean isSliderContent(Object content) {
        return content != null && (content == lastWrappedBrightness || content == volumeContent
                || (compactSliders != null && content == compactSliders.volume())
                || (expandedSliders != null && content == expandedSliders.volume()));
    }

    private void captureBrightnessPalette(Hooks parent, ClassLoader loader, Class<?> composer, Class<?> modifier,
                                          Class<?> colors, boolean stockAbi) {
        try (var group = parent.group()) {
            var brightness = loader.loadClass(SYSUI + ".brightness.ui.compose.BrightnessSliderKt");
            var brightnessSlider = QsTargets.brightnessSlider(brightness, modifier, composer);
            var slider = QsTargets.unique(loader.loadClass("androidx.compose.material3.SliderKt"), method -> {
                        var types = method.getParameterTypes();
                        return method.getName().equals("Slider") && types.length == (stockAbi ? 13 : 14)
                                && QsTargets.staticUi(method) && types[0] == float.class
                                && types[5] == colors && types[10] == composer;
                    });
            group.hook(slider).intercept(chain -> {
                if (Boolean.TRUE.equals(renderingBrightness.get())) brightnessPalette = chain.getArg(5);
                return chain.proceed();
            });
            group.hook(brightnessSlider).intercept(chain -> {
                var previous = renderingBrightness.get();
                renderingBrightness.set(true);
                try { return chain.proceed(); }
                finally { if (previous == null) renderingBrightness.remove(); else renderingBrightness.set(previous); }
            });
            group.commit();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            Log.i(TAG, "Native brightness slider palette unavailable", error);
        }
    }

    private void drawSliders(Method row, Object composer, SliderContents sliders, boolean showBrightness,
                             boolean showVolume) throws Throwable {
        call(startGroup, composer, 0x759d3e19);
        try {
            if (showBrightness && showVolume && preferences.get(SLIDER_LAYOUT) == 0) {
                if (row.getParameterCount() == 5) {
                    call(row, null, sliders.brightness(), sliders.volume(), true, composer, 0);
                } else {
                    if (emptyContent == null) emptyContent = kotlinFunction(function2, args -> unit);
                    BrightnessSlot previous = brightnessSlot.get();
                    brightnessSlot.remove();
                    try {
                        call(row, null, emptyContent, sliders.brightness(), sliders.volume(), true, composer, 0);
                    } finally {
                        if (previous != null) brightnessSlot.set(previous);
                    }
                }
            } else {
                if (showBrightness) call(function2Invoke, sliders.brightness(), composer, 0);
                if (showVolume) call(function2Invoke, sliders.volume(), composer, 0);
            }
        } finally { call(endGroup, composer); }
    }

    private void installCompactBrightness(Hooks parent, ClassLoader loader, Class<?> composer, Class<?> modifier) {
        try (var group = parent.group()) {
            var container = loader.loadClass(SYSUI + ".qs.ui.viewmodel.QuickSettingsContainerViewModel");
            brightnessModelField = container.getDeclaredField("brightnessSliderViewModel");
            brightnessModelField.setAccessible(true);
            var prefix = SYSUI + ".brightness.ui.compose.";
            var colors = loader.loadClass(prefix + "ContainerColors");
            brightnessColors = colors.getDeclaredConstructor(long.class, long.class);
            brightnessColors.setAccessible(true);
            var brightness = loader.loadClass(prefix + "BrightnessSliderKt");
            var dimensions = loader.loadClass(prefix + "BrightnessSliderDimensions");
            var resource = loader.loadClass("androidx.compose.ui.res.ColorResources_androidKt");
            try {
                drawBrightness = brightness.getDeclaredMethod("BrightnessSliderContainer", brightnessModelField.getType(),
                        modifier, colors, dimensions, boolean.class, composer, int.class, int.class);
            } catch (NoSuchMethodException withoutBackgroundFlag) {
                drawBrightness = brightness.getDeclaredMethod("BrightnessSliderContainer", brightnessModelField.getType(),
                        modifier, colors, dimensions, composer, int.class, int.class);
            }
            try {
                colorResource = resource.getMethod("colorResource", int.class, composer, int.class);
            } catch (NoSuchMethodException compactColor) {
                colorResource = resource.getMethod("colorResource", composer, int.class);
            }
            boolean backgroundFlag = drawBrightness.getParameterCount() == 8;
            boolean colorIdFirst = colorResource.getParameterCount() == 3;
            if (!QsTargets.staticUi(drawBrightness) || colorResource.getReturnType() != long.class
                    || !java.lang.reflect.Modifier.isStatic(colorResource.getModifiers()))
                throw new NoSuchMethodException("Quick Quick Settings brightness");
            compactBrightness = composableLambda.invoke(null, 0x5fdc6e11, true,
                    kotlinFunction(function2, args -> {
                        if (brightnessModel != null && scrimColorId != 0) {
                            var tint = colorIdFirst ? call(colorResource, null, scrimColorId, args[0], 0)
                                    : call(colorResource, null, args[0], scrimColorId);
                            var palette = brightnessColors.newInstance(0L, tint);
                            if (backgroundFlag) {
                                // As in the native QQS call, default both the dimensions and new flag.
                                call(drawBrightness, null, brightnessModel, sliderModifier, palette, null, false, args[0], 0, 24);
                            } else {
                                call(drawBrightness, null, brightnessModel, sliderModifier, palette, null, args[0], 0, 8);
                            }
                        }
                        return unit;
                    }));
            var onActivated = container.getDeclaredMethod("onActivated", loader.loadClass("kotlin.coroutines.Continuation"));
            if (onActivated.getReturnType() != Object.class || java.lang.reflect.Modifier.isStatic(onActivated.getModifiers()))
                throw new NoSuchMethodException("brightness activation");
            group.hook(onActivated).intercept(chain -> {
                var model = brightnessModelField.get(chain.getThisObject());
                if (model != null && model != brightnessModel) {
                    brightnessModel = model;
                    configurationChanged();
                }
                return chain.proceed();
            });
            group.commit();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            compactBrightness = null;
            drawBrightness = null;
            Log.i(TAG, "Compact brightness slider unavailable", error);
        }
    }

    @SuppressWarnings("DiscouragedApi")
    void initialize(Context context, boolean enabled) {
        if (!installed || available()) return;
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context unused, Intent intent) {
                if (intent.getIntExtra(STREAM_TYPE, -1) == MEDIA) refresh(enabled());
            }
        };
        boolean listening = false;
        try {
            audio = context.getSystemService(AudioManager.class);
            if (audio == null) return;
            var locale = context.getResources().getConfiguration().getLocales().get(0);
            label = Locale.CHINESE.getLanguage().equals(locale.getLanguage()) ? "媒体音量" : "Media volume";
            var resources = context.getResources();
            scrimColorId = resources.getIdentifier("shade_panel_fallback", "color", SYSUI);
            int icon = resources.getIdentifier("ic_volume_media", "drawable", SYSUI);
            int muted = resources.getIdentifier("ic_volume_media_mute", "drawable", SYSUI);
            if (icon == 0 || muted == 0) return;
            volumeIcon = loadedIcon.newInstance(context.getDrawable(icon));
            mutedIcon = loadedIcon.newInstance(context.getDrawable(muted));
            changeVolume = kotlinFunction(function1, args -> {
                var state = current();
                int step = Math.clamp(Math.round(((Number) args[0]).floatValue()), state.min(), state.max());
                if (step != audio.getStreamVolume(MEDIA)) {
                    try { audio.setStreamVolume(MEDIA, step, 0); }
                    catch (RuntimeException error) { Log.w(TAG, "Could not change media volume", error); }
                }
                refresh(state.enabled());
                return unit;
            });
            noOp = kotlinFunction(function0, args -> unit);
            compositionState = stateOf.getParameterCount() == 4
                    ? stateOf.invoke(null, readAudio(enabled), null, 2, null)
                    : stateOf.invoke(null, readAudio(enabled));
            context.registerReceiver(receiver, new IntentFilter(VOLUME_CHANGED), Context.RECEIVER_NOT_EXPORTED);
            listening = true;
            audio.registerAudioDeviceCallback(new AudioDeviceCallback() {
                @Override public void onAudioDevicesAdded(AudioDeviceInfo[] devices) { refresh(enabled()); }
                @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] devices) { refresh(enabled()); }
            }, new Handler(context.getMainLooper()));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            compositionState = null;
            if (listening) try { context.unregisterReceiver(receiver); } catch (RuntimeException ignored) {}
            Log.w(TAG, "Could not initialize native volume slider", error);
        }
    }

    boolean available() { return compositionState != null; }
    boolean enabled() { return available() && current().enabled(); }
    void setEnabled(boolean enabled) { refresh(enabled); }
    boolean supportsCompactBrightness() {
        return available() && drawSceneElement != null && compactBrightness != null && scrimColorId != 0;
    }

    boolean supportsBrightnessPlacement() { return available() && (nativeBrightnessSlots || supportsCompactBrightness()); }
    boolean supportsAdaptiveBrightness() { return available() && adaptiveBrightness.available(); }

    void configurationChanged() {
        revision++;
        refresh(enabled());
    }

    private State readAudio(boolean enabled) {
        return new State(enabled, audio.getStreamMinVolume(MEDIA), audio.getStreamMaxVolume(MEDIA),
                audio.getStreamVolume(MEDIA), revision);
    }

    private State current() {
        try { return (State) stateGet.invoke(compositionState); }
        catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
    }

    private void refresh(boolean enabled) {
        if (!available()) return;
        try { stateSet.invoke(compositionState, readAudio(enabled)); }
        catch (ReflectiveOperationException | RuntimeException error) { Log.w(TAG, "Could not refresh media volume", error); }
    }

    private void render(Object composer) throws Throwable {
        var state = current();
        if (!state.enabled() || state.max() <= state.min()) return;
        var range = call(floatRange, null, (float) state.min(), (float) state.max());
        var model = proxy(sliderState, (ignored, method, args) -> switch (method.getName()) {
            case "getValue" -> (float) state.volume();
            case "getValueRange" -> range;
            case "getStep" -> 1f;
            case "getIcon" -> state.volume() == 0 ? mutedIcon : volumeIcon;
            case "getLabel" -> SLIDER_TAG;
            case "getA11yContentDescription" -> label;
            case "getA11yClickDescription" -> null;
            case "getA11yStateDescription" -> Math.round((state.volume() - state.min()) * 100f
                    / (state.max() - state.min())) + "%";
            case "isEnabled", "isMutable" -> !audio.isVolumeFixed();
            case "getDisabledMessage", "getHapticFilter" -> null;
            default -> throw new UnsupportedOperationException(method.getName());
        });
        var fallbackColors = callColors(materialColors, materialColorsOwner, composer);
        var args = new Object[]{model, changeVolume, noOp, callColors(platformColors, platformColorsOwner, composer), sliderModifier,
                null, noOp, null, false, dimensions, brightnessPalette == null ? fallbackColors : brightnessPalette,
                composer, 0, 128};
        if (drawSlider.getParameterCount() == 15) {
            args = Arrays.copyOf(args, 15);
            args[13] = 0;
            args[14] = 128;
        }
        call(drawSlider, null, args);
    }

    private static Object sliderDimensions(Class<?> type) throws ReflectiveOperationException {
        try {
            return type.getField("Defaults").get(null);
        } catch (NoSuchFieldException kotlinCompanion) {
            Object companion = type.getField("Companion").get(null);
            Method getter = companion.getClass().getMethod("getDefaults");
            if (getter.getReturnType() != type) throw new NoSuchMethodException("Slider dimensions");
            return getter.invoke(companion);
        }
    }

    private static Method colorsFactory(Class<?> owner, String name, Class<?> composer, Class<?> result)
            throws ReflectiveOperationException {
        return QsTargets.unique(owner, method -> {
            Class<?>[] types = method.getParameterTypes();
            return method.getName().equals(name) && method.getReturnType() == result
                    && Modifier.isPublic(method.getModifiers())
                    && (Arrays.equals(types, new Class<?>[]{composer})
                        || Arrays.equals(types, new Class<?>[]{composer, int.class}));
        });
    }

    private static Object colorsOwner(Method factory) throws ReflectiveOperationException {
        return Modifier.isStatic(factory.getModifiers()) ? null : factory.getDeclaringClass().getField("INSTANCE").get(null);
    }

    private static Object callColors(Method factory, Object receiver, Object composer) throws Throwable {
        return factory.getParameterCount() == 2 ? call(factory, receiver, composer, 0) : call(factory, receiver, composer);
    }

    private interface KotlinCallback { Object invoke(Object[] args) throws Throwable; }

    private Object kotlinFunction(Class<?> type, KotlinCallback body) {
        return proxy(type, (ignored, method, args) -> body.invoke(args));
    }

    static Object proxy(Class<?> type, InvocationHandler handler) {
        return Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (instance, method, args) ->
                switch (method.getName()) {
                    case "equals" -> instance == args[0];
                    case "hashCode" -> System.identityHashCode(instance);
                    case "toString" -> type.getSimpleName();
                    default -> handler.invoke(instance, method, args);
                });
    }

    private static Object call(Method method, Object receiver, Object... args) throws Throwable {
        try { return method.invoke(receiver, args); }
        catch (InvocationTargetException error) { throw error.getCause(); }
    }
}
