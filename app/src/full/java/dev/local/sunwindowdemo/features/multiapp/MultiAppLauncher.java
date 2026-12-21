package dev.local.sunwindowdemo.features.multiapp;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.LauncherApps;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.UserHandle;
import android.os.UserManager;
import android.view.View;
import dev.local.sunwindowdemo.core.LauncherTargets;
import dev.local.sunwindowdemo.core.ReflectiveAccess;
import dev.local.sunwindowdemo.foundation.Operation;
import dev.local.sunwindowdemo.hook.bridge.Hooks;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Only the actual Launcher3 HOME gets a view of managed clone entries. */
public final class MultiAppLauncher {
    private static final String PREFIX = "com.android.launcher3.";
    private static MultiAppLauncher installed;

    private record Key(String pkg, UserHandle user) {}
    private record Item(MultiAppControl.Install install, int number) {}
    private record Badge(Object bitmap, int number) {}
    private record ViewState(Map<Key, Item> items, Set<UserHandle> profiles, boolean numbered) {
        private static final ViewState EMPTY = new ViewState(Map.of(), Set.of(), false);
    }

    private final Consumer<String> note;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable reload = this::read;
    private final ThreadLocal<Badge> binding = new ThreadLocal<>();
    private final Field itemUser;
    private final Method component, launcherState, model, callbacks, packageChanged;
    private volatile ViewState state = ViewState.EMPTY;
    private Context context;
    private Operation watching;
    private int generation;

    public static void install(Hooks hooks, ClassLoader loader, Consumer<String> note) {
        try {
            var launcher = new MultiAppLauncher(loader, note);
            launcher.installDrawer(hooks, loader);
            installed = launcher;
            launcher.installBadge(hooks, loader);
            launcher.installEmptyProfiles(hooks, loader);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            note.accept("MULTIAPP_DRAWER " + unavailable.getClass().getSimpleName());
        }
    }

    public static void connect(Context context) {
        var launcher = installed;
        if (launcher != null && LauncherTargets.LINEAGE.equals(context.getPackageName())) launcher.attach(context);
    }

    private MultiAppLauncher(ClassLoader loader, Consumer<String> note) throws ReflectiveOperationException {
        this.note = note;
        var item = type(loader, "model.data.ItemInfo");
        itemUser = ReflectiveAccess.field(item, "user");
        component = ReflectiveAccess.method(item, "getTargetComponent");
        var appState = type(loader, "LauncherAppState");
        launcherState = ReflectiveAccess.method(appState, "getInstance", Context.class);
        model = ReflectiveAccess.method(appState, "getModel");
        callbacks = ReflectiveAccess.method(model.getReturnType(), "newModelCallbacks");
        packageChanged = ReflectiveAccess.method(callbacks.getReturnType(), "onPackageChanged", String.class, UserHandle.class);
        if (itemUser.getType() != UserHandle.class || component.getReturnType() != ComponentName.class
                || launcherState.getReturnType() != appState || packageChanged.getReturnType() != void.class) {
            throw new NoSuchMethodException("Launcher3 item or model ABI");
        }
    }

    private void installDrawer(Hooks hooks, ClassLoader loader) throws ReflectiveOperationException {
        var holder = type(loader, "allapps.ActivityAllAppsContainerView$AdapterHolder");
        var setup = ReflectiveAccess.method(holder, "setup", View.class, Predicate.class);
        var page = ReflectiveAccess.field(holder, "mType");
        if (setup.getReturnType() != void.class || page.getType() != int.class) {
            throw new NoSuchMethodException("Launcher3 personal drawer");
        }
        hooks.hook(setup).intercept(chain -> {
            // MAIN is 0 in this Launcher3 adapter; work, private and search retain their matchers.
            if (page.getInt(chain.getThisObject()) != 0 || !(chain.getArg(1) instanceof Predicate<?> original)) {
                return chain.proceed();
            }
            @SuppressWarnings("unchecked") var nativeMatch = (Predicate<Object>) original;
            Predicate<Object> visible = item -> nativeMatch.test(item) || matching(item) != null;
            return chain.proceed(new Object[]{chain.getArg(0), visible});
        });
    }

    private void installBadge(Hooks hooks, ClassLoader loader) {
        try (var group = hooks.group()) {
            var row = type(loader, "model.data.ItemInfoWithIcon");
            var info = type(loader, "icons.BitmapInfo");
            var bitmap = ReflectiveAccess.field(row, "bitmap");
            var custom = ReflectiveAccess.field(info, "badgeInfo");
            var newIcon = ReflectiveAccess.method(row, "newIcon", Context.class, int.class);
            var badge = ReflectiveAccess.method(info, "getBadgeDrawable", Context.class, int.class);
            var badgeType = ReflectiveAccess.method(info, "getBadgeType");
            if (bitmap.getType() != info || custom.getType() != info || badge.getReturnType() != Drawable.class
                    || !badgeType.getReturnType().isEnum()) throw new NoSuchMethodException("Launcher3 clone badge");
            var iconFactory = ReflectiveAccess.method(info, "newIcon", Context.class, int.class, type(loader, "icons.IconShape"));
            hooks.deoptimize(iconFactory);
            group.hook(newIcon).intercept(chain -> {
                var item = state.numbered() ? matching(chain.getThisObject()) : null;
                var previous = binding.get();
                try {
                    if (item == null) binding.remove();
                    else binding.set(new Badge(bitmap.get(chain.getThisObject()), item.number()));
                    return chain.proceed();
                } finally {
                    if (previous == null) binding.remove();
                    else binding.set(previous);
                }
            });
            group.hook(badge).intercept(chain -> {
                var nativeBadge = chain.proceed();
                var request = binding.get();
                Object bitmapInfo = chain.getThisObject();
                if (nativeBadge == null || request == null || request.bitmap() != bitmapInfo || custom.get(bitmapInfo) != null
                        || !(badgeType.invoke(bitmapInfo) instanceof Enum<?> type) || !"CLONE".equals(type.name())) {
                    return nativeBadge;
                }
                var resources = ((Context) chain.getArg(0)).getResources();
                int background = resources.getColor(android.R.color.system_accent1_700, null);
                return new MultiAppBadge(request.number(), background, Color.WHITE);
            });
            group.commit();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            note.accept("MULTIAPP_BADGE " + unavailable.getClass().getSimpleName());
        }
    }

    private void installEmptyProfiles(Hooks hooks, ClassLoader loader) {
        try (var group = hooks.group()) {
            var load = ReflectiveAccess.method(type(loader, "model.LoaderTask"), "loadAllApps");
            var cached = ReflectiveAccess.method(type(loader, "pm.UserManagerState"), "getAllCachedInfos");
            var icon = ReflectiveAccess.method(type(loader, "pm.UserCache$CachedUserInfo"), "getIconInfo");
            var user = ReflectiveAccess.field(icon.getReturnType(), "user");
            if (cached.getReturnType() != Collection.class || user.getType() != UserHandle.class) {
                throw new NoSuchMethodException("Launcher3 profile cache");
            }
            hooks.deoptimize(load);
            var loading = new ThreadLocal<Boolean>();
            group.hook(load).intercept(chain -> {
                loading.set(true);
                try { return chain.proceed(); }
                finally { loading.remove(); }
            });
            group.hook(cached).intercept(chain -> {
                var result = chain.proceed();
                var owned = state.profiles();
                if (loading.get() == null || owned.isEmpty() || context == null
                        || !(result instanceof Collection<?> profiles)) return result;
                var launcher = context.getSystemService(LauncherApps.class);
                if (launcher == null) return result;
                try {
                    var available = new ArrayList<>(profiles.size());
                    for (var entry : profiles) {
                        var handle = (UserHandle) user.get(icon.invoke(entry));
                        // Empty clone slots must not short-circuit LoaderTask's scan of later users.
                        if (!owned.contains(handle) || !launcher.getActivityList(null, handle).isEmpty()) available.add(entry);
                    }
                    return available;
                } catch (ReflectiveOperationException | RuntimeException unavailable) {
                    return result;
                }
            });
            group.commit();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            note.accept("MULTIAPP_EMPTY_PROFILES " + unavailable.getClass().getSimpleName());
        }
    }

    private Item matching(Object row) {
        if (state.items().isEmpty()) return null;
        try {
            if (component.invoke(row) instanceof ComponentName name && itemUser.get(row) instanceof UserHandle user) {
                return state.items().get(new Key(name.getPackageName(), user));
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // Keep the original matcher and icon when Launcher no longer supplies this item shape.
        }
        return null;
    }

    private void attach(Context base) {
        if (watching == null) {
            context = base.getApplicationContext();
            watching = MultiAppWatch.connect(context, this::refresh, user -> {
                if (Process.myUserHandle().equals(user)) return;
                var previous = state;
                var items = new HashMap<>(previous.items());
                items.keySet().removeIf(key -> user == null || user.equals(key.user()));
                var profiles = new HashSet<>(previous.profiles());
                if (user == null) profiles.clear();
                else profiles.remove(user);
                // Native events invalidate the affected identities immediately. The async read may
                // re-admit them only after the host has checked installation and user serials.
                set(new ViewState(Map.copyOf(items), Set.copyOf(profiles), previous.numbered()));
                refresh();
            });
        }
        refresh();
    }

    private void refresh() {
        generation++;
        main.removeCallbacks(reload);
        main.postDelayed(reload, 120);
    }

    private void read() {
        if (!LauncherTargets.LINEAGE.equals(LauncherTargets.home(context))) {
            set(ViewState.EMPTY);
            return;
        }
        int requested = generation;
        MultiAppChannel.desktop(context, result -> {
            if (requested == generation) set(verified(result.snapshot()));
        });
    }

    private ViewState verified(MultiAppControl.Snapshot snapshot) {
        if (snapshot == null) return ViewState.EMPTY;
        var users = context.getSystemService(UserManager.class);
        if (users == null) return ViewState.EMPTY;
        try {
            var accessible = users.getUserProfiles();
            var profiles = new HashMap<Long, UserHandle>();
            var ready = new HashSet<Long>();
            for (var profile : snapshot.profiles()) {
                var user = MultiAppPlatform.handle(profile.user());
                if (profile.owned() && !Process.myUserHandle().equals(user) && accessible.contains(user)
                        && users.getSerialNumberForUser(user) == profile.serial()) {
                    profiles.put(profile.serial(), user);
                    if (profile.ready()) ready.add(profile.serial());
                }
            }
            var items = new HashMap<Key, Item>();
            for (var instance : snapshot.instances()) {
                var install = instance.install();
                var user = profiles.get(install.serial());
                if (user != null && ready.contains(install.serial()) && instance.managed()
                        && user.equals(UserHandle.getUserHandleForUid(install.uid()))) {
                    items.put(new Key(install.pkg(), user), new Item(install, instance.number()));
                }
            }
            return new ViewState(Map.copyOf(items), Set.copyOf(profiles.values()), snapshot.numbered());
        } catch (RuntimeException unavailable) {
            return ViewState.EMPTY;
        }
    }

    private void set(ViewState next) {
        var previous = state;
        if (next.equals(previous)) return;
        state = next;
        var changed = new HashSet<>(previous.items().keySet());
        changed.addAll(next.items().keySet());
        if (previous.numbered() == next.numbered()) {
            changed.removeIf(key -> Objects.equals(previous.items().get(key), next.items().get(key)));
        }
        if (changed.isEmpty()) return;
        try {
            var launcher = launcherState.invoke(null, context);
            var commands = callbacks.invoke(model.invoke(launcher));
            // Launcher enqueues and rebinds these exact per-user entries on its model worker.
            for (var key : changed) packageChanged.invoke(commands, key.pkg(), key.user());
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            note.accept("MULTIAPP_LAUNCHER_REFRESH " + unavailable.getClass().getSimpleName());
        }
    }

    private static Class<?> type(ClassLoader loader, String name) throws ClassNotFoundException {
        return Class.forName(PREFIX + name, false, loader);
    }
}
