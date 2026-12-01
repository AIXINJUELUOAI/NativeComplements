package dev.local.sunwindowdemo.features.overview;

import android.app.Application;
import android.graphics.Rect;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import io.github.libxposed.api.XposedInterface;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** Enables the launcher's own phone taskbar and adds a swipe shortcut to its drawer. */
final class RecentsDock {
    private static final String TAG = "NCOverviewTaskbar";

    static void install(XposedInterface framework, ClassLoader loader, Application app)
            throws ReflectiveOperationException {
        if (!OverviewSettings.taskbar(app)) return;

        Class<?> builder = Reflect.load("com.android.launcher3.DeviceProfile$Builder", loader);
        Class<?> configuration = Reflect.load("com.android.launcher3.deviceprofile.TaskbarConfiguration", loader);
        Field bounds = Reflect.field(builder, "mWindowBounds");
        Field external = Reflect.field(builder, "mIsExternalDisplay");
        Field gestureMode = Reflect.field(builder, "mIsGestureMode");
        Field windowManager = Reflect.field(builder, "mWMProxy");
        Method drawnInLauncher = windowManager.getType().getMethod("isTaskbarDrawnInProcess");
        Method landscape = bounds.getType().getMethod("isLandscape");
        ThreadLocal<Object> buildingProfile = new ThreadLocal<>();

        DrawerSwipe swipe = new DrawerSwipe(loader);
        var phoneLayout = new PhoneTaskbarLayout(loader);
        phoneLayout.install(framework);
        try {
            new PhoneTaskbarLaunch(loader, phoneLayout).install(framework);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            framework.log(Log.WARN, TAG, "Taskbar launch transition unavailable", e);
        }
        try {
            PhoneTaskbarPreview.install(framework, loader, phoneLayout);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            framework.log(Log.WARN, TAG, "Phone taskbar preview guard unavailable", e);
        }
        try {
            new PhoneTaskbarMotion(loader, phoneLayout).install(framework);
        } catch (ReflectiveOperationException e) {
            framework.log(Log.WARN, TAG, "Phone taskbar motion unavailable", e);
        }
        LauncherHooks.hook(swipe.dispatch, swipe);

        LauncherHooks.hook(configuration.getDeclaredConstructor(boolean.class), new LauncherHooks.Callback() {
            @Override protected void before(Call call) throws Throwable {
                Object profile = buildingProfile.get();
                if (Boolean.TRUE.equals(call.args[0]) || profile == null || external.getBoolean(profile)
                        || !Boolean.TRUE.equals(gestureMode.get(profile))) return;
                Object windowBounds = bounds.get(profile);
                if (windowBounds != null && Boolean.FALSE.equals(landscape.invoke(windowBounds))
                        && Boolean.TRUE.equals(drawnInLauncher.invoke(windowManager.get(profile)))) {
                    call.args[0] = true;
                }
            }
        });
        LauncherHooks.hook(builder.getDeclaredMethod("build"), new LauncherHooks.Callback() {
            @Override protected void before(Call call) {
                call.setObjectExtra("previousBuilder", buildingProfile.get());
                buildingProfile.set(call.thisObject);
            }

            @Override protected void after(Call call) {
                Object previous = call.getObjectExtra("previousBuilder");
                if (previous == null) buildingProfile.remove();
                else buildingProfile.set(previous);
            }
        });
        framework.log(Log.INFO, TAG, "Native overview taskbar enabled");
    }

    static final class PhoneTaskbarLayout {
        private final Field profile, primary, navigationMode, properties, phone, landscape, width;
        private final Field viewContext, evaluatorContext, evaluator, touchSize, margin, testLimit;
        private final Method iconSize, iconTouchSize, hotseatCount, capacity;
        private final Object gestureMode, compactIconSize;

        PhoneTaskbarLayout(ClassLoader loader) throws ReflectiveOperationException {
            var context = Reflect.load("com.android.launcher3.taskbar.TaskbarActivityContext", loader);
            var specs = Reflect.load("com.android.launcher3.taskbar.customization.TaskbarSpecsEvaluator", loader);
            var view = Reflect.load("com.android.launcher3.taskbar.TaskbarView", loader);
            primary = Reflect.field(context.getSuperclass(), "mIsPrimaryDisplay");
            navigationMode = Reflect.field(context, "mNavMode");
            gestureMode = Reflect.field(navigationMode.getType(), "NO_BUTTON").get(null);
            profile = Reflect.field(context, "mDeviceProfile");
            properties = Reflect.field(profile.getType(), "mDeviceProperties");
            phone = Reflect.field(properties.getType(), "isPhone");
            landscape = Reflect.field(properties.getType(), "isLandscape");
            width = Reflect.field(properties.getType(), "widthPx");
            evaluator = Reflect.field(context, "mTaskbarSpecsEvaluator");
            evaluatorContext = Reflect.field(specs, "taskbarActivityContext");
            iconSize = specs.getDeclaredMethod("getTaskbarIconSize");
            iconTouchSize = specs.getDeclaredMethod("getTaskbarIconTouchSize");
            hotseatCount = specs.getMethod("getNumShownHotseatIcons");
            var sizes = Reflect.load("com.android.launcher3.taskbar.customization.TaskbarIconSpecs", loader);
            compactIconSize = Reflect.field(sizes, "defaultPersistentIconSize").get(null);
            viewContext = Reflect.field(view, "mActivityContext");
            touchSize = Reflect.field(view, "mIconTouchSize");
            margin = Reflect.field(view, "mItemMarginLeftRight");
            testLimit = Reflect.field(view, "mMaxNumIconsLimitForTest");
            capacity = view.getDeclaredMethod("calculateMaxNumIcons");
        }

        void install(XposedInterface framework) {
            LauncherHooks.hook(iconSize, new LauncherHooks.Callback() {
                @Override protected void before(Call call) throws Throwable {
                    if (phoneProperties(evaluatorContext.get(call.thisObject)) != null) {
                        call.setResult(compactIconSize);
                    }
                }
            });
            LauncherHooks.hook(capacity, new LauncherHooks.Callback() {
                @Override protected void after(Call call) throws Throwable {
                    if (call.hasThrowable() || testLimit.getInt(call.thisObject) > 0) return;
                    Object context = viewContext.get(call.thisObject);
                    Object device = phoneProperties(context);
                    if (device == null) return;
                    int touch = touchSize.getInt(call.thisObject);
                    int gap = margin.getInt(call.thisObject);
                    int stride = touch + 2 * gap;
                    if (stride <= 0) return;

                    // The phone has no inline navigation buttons. Reserve the native All Apps
                    // and divider widths, then let the model bind as many dock slots as fit.
                    var view = (View) call.thisObject;
                    int edgePadding = Math.round(6 * view.getResources().getDisplayMetrics().density);
                    int divider = Math.max(0, touch - 2 * gap);
                    int space = width.getInt(device) - 2 * edgePadding - stride - divider;
                    int slots = 2 + Math.max(0, space / stride);
                    int wanted = 2 + (Integer) hotseatCount.invoke(evaluator.get(context));
                    int fitted = Math.min(slots, wanted);
                    if (fitted > (Integer) call.getResult()) call.setResult(fitted);
                }
            });
            framework.deoptimize(iconTouchSize);
        }

        Object phoneProperties(Object context) throws ReflectiveOperationException {
            if (!primary.getBoolean(context) || navigationMode.get(context) != gestureMode) return null;
            Object deviceProfile = profile.get(context);
            if (deviceProfile == null) return null;
            Object device = properties.get(deviceProfile);
            return phone.getBoolean(device) && !landscape.getBoolean(device) ? device : null;
        }
    }

    private static final class DrawerSwipe extends LauncherHooks.Callback {
        private final Class<?> taskbarContext;
        private final Field taskbarViewController, taskbarView, iconBounds, uiController;
        private final Method controllers, inOverview, toggleAllApps, dispatch;
        private final int[] screenLocation = new int[2];
        private WeakReference<ViewGroup> target;
        private float downX, downY;
        private long downTime;
        private boolean intercepted;

        DrawerSwipe(ClassLoader loader) throws ReflectiveOperationException {
            taskbarContext = Reflect.load("com.android.launcher3.taskbar.TaskbarActivityContext", loader);
            controllers = taskbarContext.getMethod("getControllers");
            Class<?> holder = controllers.getReturnType();
            taskbarViewController = Reflect.field(holder, "taskbarViewController");
            taskbarView = Reflect.field(taskbarViewController.getType(), "mTaskbarView");
            iconBounds = Reflect.field(taskbarView.getType(), "mIconLayoutBounds");
            uiController = Reflect.field(holder, "uiController");
            inOverview = uiController.getType().getMethod("isInOverviewUi");
            toggleAllApps = uiController.getType().getMethod("toggleAllApps", boolean.class);
            Class<?> dragLayer = Reflect.load("com.android.launcher3.taskbar.TaskbarDragLayer", loader);
            dispatch = dragLayer.getDeclaredMethod("dispatchTouchEvent", MotionEvent.class);
        }

        @Override protected void before(Call call) throws Throwable {
            if (!(call.thisObject instanceof ViewGroup root) || !taskbarContext.isInstance(root.getContext())) return;
            MotionEvent event = (MotionEvent) call.args[0];
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                target = null;
                intercepted = false;
                Object holder = controllers.invoke(root.getContext());
                if (!isInOverview(holder)) return;
                var view = (View) taskbarView.get(taskbarViewController.get(holder));
                if (view == null || !view.isShown()) return;
                view.getLocationOnScreen(screenLocation);
                Rect area = (Rect) iconBounds.get(view);
                if (!area.contains((int) (event.getRawX() - screenLocation[0]),
                        (int) (event.getRawY() - screenLocation[1]))) return;
                target = new WeakReference<>(root);
                downTime = event.getDownTime();
                downX = event.getRawX();
                downY = event.getRawY();
                return;
            }
            if (target == null || root != target.get() || event.getDownTime() != downTime) return;

            float distance = downY - event.getRawY();
            float sideways = Math.abs(event.getRawX() - downX);
            int slop = ViewConfiguration.get(root.getContext()).getScaledTouchSlop();
            if (action == MotionEvent.ACTION_MOVE && !intercepted && distance > slop && distance > sideways) {
                intercepted = true;
                MotionEvent cancel = MotionEvent.obtain(event);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                call.args[0] = cancel;
                call.setObjectExtra("cancelEvent", cancel);
                return;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
                    || action == MotionEvent.ACTION_POINTER_DOWN) {
                target = null;
                if (intercepted && action == MotionEvent.ACTION_UP
                        && distance > Math.max(slop * 2, 42 * root.getResources().getDisplayMetrics().density)
                        && distance > sideways) {
                    Object holder = controllers.invoke(root.getContext());
                    if (isInOverview(holder)) toggleAllApps.invoke(uiController.get(holder), false);
                }
            }
            if (intercepted) call.setResult(true);
        }

        @Override protected void after(Call call) {
            if (call.getObjectExtra("cancelEvent") instanceof MotionEvent event) {
                event.recycle();
                if (!call.hasThrowable()) call.setResult(true);
            }
        }

        private boolean isInOverview(Object holder) throws ReflectiveOperationException {
            Object ui = uiController.get(holder);
            return ui != null && Boolean.TRUE.equals(inOverview.invoke(ui));
        }
    }
}

