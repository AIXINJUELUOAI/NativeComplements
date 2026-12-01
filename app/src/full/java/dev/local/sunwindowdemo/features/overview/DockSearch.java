package dev.local.sunwindowdemo.features.overview;

import android.app.Application;
import android.content.Context;
import android.content.res.Resources;
import android.graphics.Rect;
import android.util.Log;
import android.view.View;
import io.github.libxposed.api.XposedInterface;
import java.lang.reflect.Field;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/** Pixel Launcher 907's portrait phone hotseat. Never changes the icon row or drawer search alpha. */
final class DockSearch {
    private static final String L = "com.android.launcher3.";
    private final Class<?> dp, hp, props;
    private final Field hotseat, properties, phone, landscape, inline, bar, height, shadow;

    private DockSearch(ClassLoader loader) throws ReflectiveOperationException {
        dp = Reflect.load(L + "DeviceProfile", loader);
        hotseat = Reflect.field(dp, "mHotseatProfile");
        hp = hotseat.getType();
        properties = Reflect.field(dp, "mDeviceProperties");
        props = properties.getType();
        phone = Reflect.field(props, "isPhone");
        landscape = Reflect.field(props, "isLandscape");
        inline = Reflect.field(hp, "isQsbInline");
        bar = Reflect.field(hp, "barSizePx");
        height = Reflect.field(hp, "qsbHeight");
        shadow = Reflect.field(hp, "qsbShadowHeight");
    }

    static void install(XposedInterface api, ClassLoader loader, Application app) throws ReflectiveOperationException {
        var mode = OverviewSettings.dockSearch(app);
        if (mode == OverviewSettings.SearchMode.DEFAULT) return;
        var hooks = new DockSearch(loader);
        if (mode == OverviewSettings.SearchMode.HIDDEN) hooks.hide(api, loader, app);
        else hooks.placeAbove();
        api.log(Log.INFO, "NCDockSearch", "Dock search mode: " + mode);
    }

    private boolean portraitPhone(Object p) throws IllegalAccessException {
        return phone.getBoolean(p) && !landscape.getBoolean(p);
    }

    private void hide(XposedInterface api, ClassLoader loader, Context app) throws ReflectiveOperationException {
        var factory = Reflect.load(hp.getName() + "$Factory", loader);
        var workspace = Reflect.field(dp, "mWorkspaceProfile").getType();
        var create = factory.getDeclaredMethod("createHotseatProfile",
                Reflect.load(L + "deviceprofile.HotseatProfileInitialValues", loader), workspace, boolean.class,
                Reflect.load(L + "InvariantDeviceProfile", loader), Reflect.load(L + "InvariantDeviceProfile$DisplayOptionSpec", loader),
                props, int.class, boolean.class);
        var visualHeight = Reflect.field(hp, "qsbVisualHeight");
        var space = Reflect.field(hp, "qsbSpace");
        var seat = Reflect.load(L + "Hotseat", loader);
        var qsb = Reflect.field(seat, "mQsb");
        var activity = Reflect.field(Reflect.load(L + "CellLayout", loader), "mActivity");
        var getDp = activity.getType().getMethod("getDeviceProfile");
        var insets = seat.getDeclaredMethod("setInsets", Rect.class);
        var alpha = seat.getDeclaredMethod("setQsbAlpha", float.class, int.class);
        Set<Object> hidden = Collections.newSetFromMap(new WeakHashMap<>());

        // Workspace chooses its row and icon sizes *before* createHotseatProfile. Match
        // PLE's zero qsb_widget_height input at that earlier stage, not by translating views.
        ThreadLocal<Boolean> building = hookProfileSearchHeight(api, loader, app);
        // The final dock also drops the remaining search-to-icon spacing. Do not change its
        // width or bottom margin, or deduct the original resource height for a second time.
        LauncherHooks.hook(create, new LauncherHooks.Callback() {
            @Override protected void after(Call call) throws Throwable {
                Object h = call.getResult();
                if (h == null || !Boolean.TRUE.equals(building.get()) || !portraitPhone(call.args[5])
                        || Boolean.TRUE.equals(call.args[2]) || inline.getBoolean(h)) return;
                bar.setInt(h, Math.max(0, bar.getInt(h) - visualHeight.getInt(h) - space.getInt(h)));
                visualHeight.setInt(h, 0);
                space.setInt(h, 0);
                height.setInt(h, 0);
            }
        });
        LauncherHooks.hook(insets, new LauncherHooks.Callback() {
            @Override protected void after(Call call) throws Throwable {
                if (call.hasThrowable()) return;
                Object profile = getDp.invoke(activity.get(call.thisObject));
                Object h = hotseat.get(profile);
                if (portraitPhone(properties.get(profile)) && !inline.getBoolean(h) && height.getInt(h) == 0) {
                    hidden.add(call.thisObject);
                    ((View) qsb.get(call.thisObject)).setVisibility(View.GONE);
                } else hidden.remove(call.thisObject);
            }
        });
        LauncherHooks.hook(alpha, new LauncherHooks.Callback() {
            @Override protected void after(Call call) throws Throwable {
                if (!call.hasThrowable() && hidden.contains(call.thisObject)) {
                    View v = (View) qsb.get(call.thisObject);
                    if (v.getVisibility() != View.GONE) v.setVisibility(View.GONE);
                }
            }
        });
    }

    @SuppressWarnings("DiscouragedApi")
    private ThreadLocal<Boolean> hookProfileSearchHeight(XposedInterface api, ClassLoader loader, Context app)
            throws ReflectiveOperationException {
        String launcherPackage = app.getPackageName();
        int id = app.getResources().getIdentifier("qsb_widget_height", "dimen", launcherPackage);
        if (id == 0) throw new IllegalStateException("Missing launcher qsb_widget_height");
        var builder = Reflect.load(L + "DeviceProfile$Builder", loader);
        var build = builder.getDeclaredMethod("build");
        var bounds = Reflect.field(builder, "mWindowBounds");
        var info = Reflect.field(builder, "mInfo");
        var external = Reflect.field(builder, "mIsExternalDisplay");
        var inv = Reflect.field(builder, "mInv");
        var fixedLandscape = Reflect.field(inv.getType(), "isFixedLandscape");
        var isLandscape = bounds.getType().getMethod("isLandscape");
        var large = info.getType().getMethod("isLargeScreen", bounds.getType());
        var size = Resources.class.getMethod("getDimensionPixelSize", int.class);
        ThreadLocal<Boolean> building = new ThreadLocal<>();
        // Other profiles can be built on this same thread (including nested calls). Do not
        // base eligibility on the current screen orientation or globally override drawer resources.
        api.hook(build).intercept(chain -> {
            Boolean previous = building.get();
            try {
                Object b = chain.getThisObject(), w = bounds.get(b);
                boolean eligible = w != null && !external.getBoolean(b) && !fixedLandscape.getBoolean(inv.get(b))
                        && Boolean.FALSE.equals(isLandscape.invoke(w)) && Boolean.FALSE.equals(large.invoke(info.get(b), w));
                building.set(eligible);
                return chain.proceed();
            } finally {
                if (previous == null) building.remove();
                else building.set(previous);
            }
        });
        api.hook(size).intercept(chain -> {
            if ((int) chain.getArg(0) == id && Boolean.TRUE.equals(building.get())
                    && launcherPackage.equals(((Resources) chain.getThisObject()).getResourcePackageName(id))) return 0;
            return chain.proceed();
        });
        // ART may have inlined Resources.getDimensionPixelSize into the profile builder.
        api.deoptimize(build);
        return building;
    }

    private void placeAbove() throws ReflectiveOperationException {
        var configuration = Reflect.field(props, "taskbarConfiguration");
        var taskbar = Reflect.field(configuration.getType(), "isTaskbarPresent");
        var workspace = Reflect.field(dp, "mWorkspaceProfile");
        var icon = Reflect.field(workspace.getType(), "iconSizePx");
        var cell = Reflect.field(hp, "cellHeightPx");
        var margin = Reflect.field(hp, "barBottomSpacePx");
        var padding = dp.getDeclaredMethod("getHotseatLayoutPadding", Context.class);
        var offset = dp.getDeclaredMethod("getQsbOffsetY");
        // With a taskbar 907 already puts the QSB above the icon row. For ordinary phone
        // profiles use that same vertical geometry, preserving the launcher's horizontal metrics.
        class Above extends LauncherHooks.Callback {
            @Override protected void after(Call call) throws Throwable {
                if (call.hasThrowable()) return;
                Object p = properties.get(call.thisObject), h = hotseat.get(call.thisObject);
                if (!portraitPhone(p) || inline.getBoolean(h) || taskbar.getBoolean(configuration.get(p))
                        || height.getInt(h) <= 0) return;
                if (call.getResult() instanceof Rect r) {
                    int cellHeight = cell.getInt(h);
                    int bottom = margin.getInt(h) - Math.abs(cellHeight - icon.getInt(workspace.get(call.thisObject))) / 2;
                    call.setResult(new Rect(r.left, bar.getInt(h) - cellHeight - bottom, r.right, bottom));
                } else call.setResult(bar.getInt(h) - height.getInt(h) + shadow.getInt(h));
            }
        }
        LauncherHooks.hook(padding, new Above());
        LauncherHooks.hook(offset, new Above());
    }
}
