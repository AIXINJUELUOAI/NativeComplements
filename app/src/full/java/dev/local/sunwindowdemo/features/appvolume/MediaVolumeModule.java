package dev.local.sunwindowdemo.features.appvolume;

import dev.local.sunwindowdemo.hook.bridge.Hooks;
import android.content.Context;
import android.content.pm.PackageManager;
import android.app.Dialog;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.net.Uri;
import android.database.ContentObserver;
import dev.local.sunwindowdemo.core.ShadeProtocol;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** Adds application volume rails beside the native vertical volume slider. */
public final class MediaVolumeModule {
    private static final String TAG = "NcMediaVolume";
    private static boolean installed;
    private MediaPlayers players;

    private MediaVolumeModule() {}

    public static void install(Hooks module, ClassLoader loader, Consumer<String> note) {
        if (Build.VERSION.SDK_INT == 37 && !installed) new MediaVolumeModule().installHooks(module, loader, note);
    }

    public static boolean available(Context context) {
        return installed && context.checkSelfPermission("android.permission.MODIFY_AUDIO_ROUTING")
                == PackageManager.PERMISSION_GRANTED
                && MediaVolumeAccess.viewId(context, "volume_dialog") != 0
                && MediaVolumeAccess.viewId(context, "volume_dialog_main_slider_container") != 0
                && MediaVolumeAccess.viewId(context, "volume_dialog_floating_sliders_container") != 0
                && MediaVolumeAccess.viewId(context, "volume_dialog_settings") != 0;
    }

    private void installHooks(Hooks module, ClassLoader loader, Consumer<String> note) {
        try {
            installSideMixer(module, loader);
            installed = true;
            note.accept("APP_VOLUME_DIALOG_READY");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            note.accept("APP_VOLUME_DIALOG_UNAVAILABLE " + error);
            Log.w(TAG, "Side volume mixer unavailable", error);
        }
    }

    private void installSideMixer(Hooks module, ClassLoader loader) throws ReflectiveOperationException {
        var access = MediaVolumeAccess.resolve(loader);
        Class<?> rootType = Class.forName("androidx.constraintlayout.widget.ConstraintLayout", false, loader);
        Class<?> params = Class.forName("androidx.constraintlayout.widget.ConstraintLayout$LayoutParams",
                false, loader);
        var constructor = params.getConstructor(int.class, int.class);
        var bottomToBottom = params.getField("bottomToBottom");
        var endToStart = params.getField("endToStart");
        var controls = ControlAccess.resolve();

        module.hook(access.bind()).intercept(chain -> {
            Object result = chain.proceed();
            try {
                if (Looper.myLooper() == Looper.getMainLooper() && chain.getArg(1) instanceof Dialog dialog
                        && access.dialog().isInstance(dialog) && access.vertical().getBoolean(dialog)
                        && available(dialog.getContext())) {
                    Context context = dialog.getContext();
                    int rootId = MediaVolumeAccess.viewId(context, "volume_dialog");
                    int sliderId = MediaVolumeAccess.viewId(context, "volume_dialog_main_slider_container");
                    int floatingId = MediaVolumeAccess.viewId(context, "volume_dialog_floating_sliders_container");
                    View rootView = dialog.findViewById(rootId);
                    View slider = dialog.findViewById(sliderId);
                    View floating = dialog.findViewById(floatingId);
                    View control = dialog.findViewById(MediaVolumeAccess.viewId(context, "volume_dialog_settings"));
                    if (rootView instanceof ViewGroup root && rootType.isInstance(root)
                            && slider != null && slider.getParent() == root && floating != null
                            && floating.getParent() == root && control != null) {
                        var bounds = access.bounds(chain.getThisObject());
                        if (bounds == null) return result;
                        if (root.findViewWithTag(SideAppMixerView.TAG) instanceof SideAppMixerView previous) {
                            if (previous.ownsBounds(bounds)) return result;
                            if (previous.getParent() != root) return result;
                            root.removeView(previous);
                        }
                        Object visibilityInteractor = access.visibility().get(dialog);
                        Runnable userActivity = () -> {
                            try {
                                access.resetTimeout().invoke(visibilityInteractor);
                            } catch (ReflectiveOperationException | RuntimeException ignored) {
                            }
                        };
                        var mixer = new SideAppMixerView(context, getPlayers(context), userActivity);
                        var layout = (ViewGroup.MarginLayoutParams) constructor.newInstance(
                                ViewGroup.LayoutParams.WRAP_CONTENT, 0);
                        bottomToBottom.setInt(layout, sliderId);
                        layout.height = slider.getHeight() + mixer.footerHeight();
                        layout.bottomMargin = -mixer.footerHeight();
                        View.OnLayoutChangeListener resize = (v, l, t, r, b, ol, ot, or, ob) -> {
                            int height = b - t + mixer.footerHeight();
                            if (height > 0 && mixer.getLayoutParams().height != height) {
                                var current = mixer.getLayoutParams();
                                current.height = height;
                                mixer.setLayoutParams(current);
                            }
                        };
                        endToStart.setInt(layout, floatingId);
                        layout.setMarginEnd(mixer.gap());
                        // Inherit the native layout direction when SystemUI moves the panel to the other side.
                        mixer.setTouchableBounds(bounds);
                        attachControls(mixer, slider, control, resize, controls);
                        root.addView(mixer, layout);
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException error) {
                Log.w(TAG, "Could not attach application sliders beside the system slider", error);
            }
            return result;
        });
    }

    private static void attachControls(SideAppMixerView mixer, View slider, View control,
                                       View.OnLayoutChangeListener resize, ControlAccess access) {
        mixer.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            private ControlBinding binding;
            private final Runnable bind = () -> {
                if (!mixer.isAttachedToWindow()) return;
                try {
                    Object listeners = access.listeners().invoke(control);
                    var original = listeners == null ? null : (View.OnClickListener) access.click().get(listeners);
                    if (original != null) binding = bindVolumeControl(control, original, mixer::toggleExpanded);
                } catch (ReflectiveOperationException | RuntimeException error) {
                    Log.w(TAG, "Volume control binding unavailable", error);
                }
            };

            @Override public void onViewAttachedToWindow(View view) {
                slider.addOnLayoutChangeListener(resize);
                control.post(bind);
            }

            @Override public void onViewDetachedFromWindow(View view) {
                slider.removeOnLayoutChangeListener(resize);
                control.removeCallbacks(bind);
                if (binding == null) return;
                try {
                    binding.restore(control, access);
                } catch (ReflectiveOperationException | RuntimeException error) {
                    Log.w(TAG, "Volume control restoration unavailable", error);
                } finally {
                    binding = null;
                }
            }
        });
    }

    record ControlAccess(Method listeners, Field click, Field longClick) {
        static ControlAccess resolve() throws ReflectiveOperationException {
            Method getter = View.class.getDeclaredMethod("getListenerInfo");
            getter.setAccessible(true);
            var click = getter.getReturnType().getDeclaredField("mOnClickListener");
            var longClick = getter.getReturnType().getDeclaredField("mOnLongClickListener");
            click.setAccessible(true);
            longClick.setAccessible(true);
            return new ControlAccess(getter, click, longClick);
        }
    }

    record ControlBinding(View.OnClickListener original, View.OnClickListener click, View.OnLongClickListener longClick,
                          boolean clickable, boolean longClickable) {
        void restore(View control, ControlAccess access) throws ReflectiveOperationException {
            Object listeners = access.listeners().invoke(control);
            if (listeners == null) return;
            if (access.click().get(listeners) == click) {
                control.setOnClickListener(original);
                control.setClickable(clickable);
            }
            if (longClick != null && access.longClick().get(listeners) == longClick) {
                control.setOnLongClickListener(null);
                control.setLongClickable(longClickable);
            }
        }
    }

    static ControlBinding bindVolumeControl(View control, View.OnClickListener original, BooleanSupplier toggleMixer) {
        boolean clickable = control.isClickable(), longClickable = control.isLongClickable();
        View.OnClickListener click = v -> {
            if (!toggleMixer.getAsBoolean() && original != null) original.onClick(v);
        };
        control.setOnClickListener(click);
        View.OnLongClickListener longClick = null;
        if (original != null && !control.hasOnLongClickListeners()) {
            longClick = v -> {
                original.onClick(v);
                return true; // Consumed: releasing the press must not also toggle the mixer.
            };
            control.setOnLongClickListener(longClick);
        }
        return new ControlBinding(original, click, longClick, clickable, longClickable);
    }

    private MediaPlayers getPlayers(Context context) throws ReflectiveOperationException {
        if (players == null) {
            var app = context.getApplicationContext();
            var handler = new Handler(Looper.getMainLooper());
            Uri settings = ShadeProtocol.APP_VOLUME;
            var snapshot = readSettings(app, settings);
            players = new MediaPlayers(app, handler, snapshot.getBoolean("appVolume"));
            players.setShowPercentage(snapshot.getBoolean("appVolumePercentage", true));
            app.getContentResolver().registerContentObserver(settings, false, new ContentObserver(handler) {
                @Override public void onChange(boolean selfChange) {
                    var snapshot = readSettings(app, settings);
                    players.setShowPercentage(snapshot.getBoolean("appVolumePercentage", true));
                    players.setEnabled(snapshot.getBoolean("appVolume"));
                }
            });
        }
        players.probeAAudio();
        return players;
    }
    private static android.os.Bundle readSettings(Context context, Uri uri) {
        try {
            var result = context.getContentResolver().call(uri, "read", null, null);
            return result == null ? new android.os.Bundle() : result;
        } catch (RuntimeException unavailable) {
            return new android.os.Bundle();
        }
    }
}
