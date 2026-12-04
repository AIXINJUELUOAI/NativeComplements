package dev.local.sunwindowdemo.features.navbar;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.graphics.Point;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.provider.Settings;
import android.view.Display;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** Let the IME's native controller remove its frame, caption inset and touch region together. */
final class NavbarImeHost {
    private final XposedModule module;
    private final Class<?> lock;
    private final Field context, userId, currentUser, binding, logicalWidth, logicalHeight;
    private final Method flags, notifyFlags, displayId, displayInfo;
    private final Constructor<?> newDisplayInfo;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile Session session;
    private volatile boolean hide;
    private boolean connected, enabled;
    private int navigationMode = -1;
    private Context app;
    private Handler reader;
    private String lastState;
    private record Session(Object service, Object user) {}

    NavbarImeHost(XposedModule module, Class<?> service, Class<?> user, Class<?> lock) throws ReflectiveOperationException {
        this.module = module;
        this.lock = lock;
        context = field(service, "mContext", Context.class);
        Class<?> info = Class.forName("android.view.DisplayInfo");
        newDisplayInfo = info.getDeclaredConstructor(); newDisplayInfo.setAccessible(true);
        displayInfo = Display.class.getDeclaredMethod("getDisplayInfo", info); displayInfo.setAccessible(true);
        if (displayInfo.getReturnType() != boolean.class) throw new NoSuchMethodException("Display info");
        logicalWidth = field(info, "logicalWidth", int.class);
        logicalHeight = field(info, "logicalHeight", int.class);
        currentUser = field(service, "mCurrentImeUserId", int.class);
        userId = field(user, "mUserId", int.class);
        binding = user.getDeclaredField("mBindingController"); binding.setAccessible(true);
        displayId = binding.getType().getDeclaredMethod("getCurDisplayId"); displayId.setAccessible(true);
        if (displayId.getReturnType() != int.class) throw new NoSuchMethodException("IME display");
        flags = service.getDeclaredMethod("getInputMethodNavButtonFlagsLocked", user); flags.setAccessible(true);
        notifyFlags = service.getDeclaredMethod("sendOnNavButtonFlagsChangedLocked", user); notifyFlags.setAccessible(true);
        if (flags.getReturnType() != int.class || notifyFlags.getReturnType() != void.class)
            throw new NoSuchMethodException("IME navigation flags");
    }

    static void install(XposedModule module, ClassLoader loader) {
        try {
            Class<?> service = Class.forName("com.android.server.inputmethod.InputMethodManagerService", false, loader);
            Class<?> user = Class.forName("com.android.server.inputmethod.UserData", false, loader);
            var host = new NavbarImeHost(module, service, user,
                Class.forName("com.android.server.inputmethod.ImfLock", false, loader));
            // These three native entry points may inline the small flags getter.
            Method attach = service.getDeclaredMethod("attachNewInputLocked", int.class, boolean.class, int.class);
            Method initialize = service.getDeclaredMethod("initializeImeLocked",
                Class.forName("com.android.server.inputmethod.IInputMethodInvoker", false, loader), android.os.IBinder.class, int.class);
            for (Method caller : new Method[]{attach, initialize, host.notifyFlags})
                if (!module.deoptimize(caller)) throw new IllegalStateException("IME caller deoptimize");
            module.hook(host.flags).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                int nativeFlags = (Integer) chain.proceed();
                try {
                    Object owner = chain.getThisObject(), data = chain.getArg(0);
                    if (!Thread.holdsLock(host.lock) || host.userId.getInt(data) != 0
                            || host.currentUser.getInt(owner) != 0) return nativeFlags;
                    Session previous = host.session;
                    if (previous == null || previous.service != owner || previous.user != data) {
                        host.session = new Session(owner, data);
                        host.main.post(host::connect);
                    }
                    return filteredFlags(nativeFlags, host.hide, host.userId.getInt(data),
                        (Integer) host.displayId.invoke(host.binding.get(data)));
                } catch (ReflectiveOperationException | RuntimeException failure) {
                    return nativeFlags;
                }
            });
            NavbarHost.log(module, "IME_NAV_READY", null);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            NavbarHost.log(module, "IME_NAV_UNAVAILABLE", failure);
        }
    }

    static int filteredFlags(int nativeFlags, boolean hide, int user, int display) {
        // Only remove DRAW_NAV_BAR and SHOW_SWITCHER; preserve enablement and future native bits.
        return hide && user == 0 && display == Display.DEFAULT_DISPLAY ? nativeFlags & ~3 : nativeFlags;
    }

    static boolean shouldHide(boolean enabled, int navigationMode, int width, int height) {
        return enabled && navigationMode == 2 && height > 0 && width > height;
    }

    private void connect() {
        if (connected) return;
        try {
            app = (Context) context.get(session.service);
            DisplayManager displays = app.getSystemService(DisplayManager.class);
            if (displays == null) return;
            HandlerThread thread = new HandlerThread("NativeImeNavbarConfig"); thread.start();
            reader = new Handler(thread.getLooper());
            ContentObserver settingsObserver = new ContentObserver(reader) {
                @Override public void onChange(boolean self) { reader.removeCallbacks(read); reader.post(read); }
            };
            app.getContentResolver().registerContentObserver(NavbarProvider.URI, true, settingsObserver);
            app.getContentResolver().registerContentObserver(Settings.Secure.getUriFor("navigation_mode"), false, settingsObserver);
            displays.registerDisplayListener(new DisplayManager.DisplayListener() {
                public void onDisplayAdded(int id) { if (id == 0) refresh(); }
                public void onDisplayRemoved(int id) { if (id == 0) refresh(); }
                public void onDisplayChanged(int id) { if (id == 0) refresh(); }
            }, main);
            app.registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent i) { refresh(); }
            }, new IntentFilter(Intent.ACTION_CONFIGURATION_CHANGED), null, main);
            connected = true;
            reader.post(read);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            hide = false;
            NavbarHost.log(module, "IME_NAV_CONNECT_UNAVAILABLE", failure);
        }
    }

    private final Runnable read = this::readSettings;

    private void readSettings() {
        boolean next = false;
        int mode = -1;
        try {
            mode = readNavigationMode(app);
            var result = app.getContentResolver().call(NavbarProvider.URI, "system", null, null);
            next = result != null && result.getBoolean("enabled");
        } catch (RuntimeException failure) {
            NavbarHost.log(module, "IME_NAV_CONFIG_UNAVAILABLE", failure);
            reader.removeCallbacks(this.read);
            reader.postDelayed(this.read, 10_000);
        }
        boolean value = next;
        int nextMode = mode;
        main.post(() -> {
            if (enabled != value) NavbarHost.log(module, "IME_NAV_CONFIG enabled=" + value, null);
            enabled = value; navigationMode = nextMode; refresh();
        });
    }

    static int readNavigationMode(Context context) {
        // SystemUI publishes the active mode here; system-server Resources may retain the base value.
        return Settings.Secure.getInt(context.getContentResolver(), "navigation_mode", -1);
    }

    Point displaySize(Display display) throws ReflectiveOperationException {
        if (display == null) return new Point();
        Object info = newDisplayInfo.newInstance();
        return Boolean.TRUE.equals(displayInfo.invoke(display, info))
            ? new Point(logicalWidth.getInt(info), logicalHeight.getInt(info)) : new Point();
    }

    private void refresh() {
        boolean next = false;
        try {
            // A system Context's Display can report stale Configuration.maxBounds after rotation.
            // Read the display service's current logical geometry instead of that resource projection.
            Point size = displaySize(app.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY));
            next = shouldHide(enabled, navigationMode, size.x, size.y);
            String state = "enabled=" + enabled + " mode=" + navigationMode + " size=" + size.x + "x" + size.y;
            if (!state.equals(lastState)) { lastState = state; NavbarHost.log(module, "IME_NAV_STATE " + state, null); }
        } catch (ReflectiveOperationException | RuntimeException failure) {
            NavbarHost.log(module, "IME_NAV_GEOMETRY_UNAVAILABLE", failure);
        }
        if (hide == next) return;
        hide = next;
        publish();
    }

    private final Runnable retry = this::publish;

    private void publish() {
        main.removeCallbacks(retry);
        Session current = session;
        try {
            // Never query providers, displays or window manager while holding ImfLock.
            synchronized (lock) {
                if (current != null && currentUser.getInt(current.service) == 0 && userId.getInt(current.user) == 0)
                    notifyFlags.invoke(current.service, current.user);
            }
            NavbarHost.log(module, "IME_NAV_LANDSCAPE hidden=" + hide, null);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            NavbarHost.log(module, "IME_NAV_REFRESH_UNAVAILABLE", failure);
            main.postDelayed(retry, 5_000);
        }
    }

    private static Field field(Class<?> owner, String name, Class<?> type) throws ReflectiveOperationException {
        Field result = owner.getDeclaredField(name); result.setAccessible(true);
        if (result.getType() != type) throw new NoSuchFieldException(name);
        return result;
    }
}
