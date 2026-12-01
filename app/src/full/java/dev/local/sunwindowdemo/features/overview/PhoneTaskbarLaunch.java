package dev.local.sunwindowdemo.features.overview;

import android.animation.ValueAnimator;
import android.graphics.Rect;
import android.util.Log;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import io.github.libxposed.api.XposedInterface;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;

/** Single-app launch from the portrait phone taskbar or its All Apps overlay, Launcher 907. */
final class PhoneTaskbarLaunch {
    private static final String TAG = "NCTaskbarLaunch";
    private final RecentsDock.PhoneTaskbarLayout layout;
    private final Field holder, ui, uiHolder, uiState, drawer, vc, row, stash, flags, stashAlpha, value;
    private final Field owner, interactor, pair, items, rv, key, id;
    private final Class<?> desktopCard;
    private final Method click, clickListener, appInfoClick, resolved, inOverview, desktop, desktopTasks,
            split, cardById, visible, expand, open, gesture, recentsTaskbarInteractor;
    private final Class<?> recentsActivity;
    private final Field appInfoTarget, interactorUi, activityTaskbarContext;
    private Exit active;

    PhoneTaskbarLaunch(ClassLoader cl, RecentsDock.PhoneTaskbarLayout layout) throws ReflectiveOperationException {
        this.layout = layout;
        String prefix = "com.android.launcher3.taskbar.";
        var ctx = Reflect.load(prefix + "TaskbarActivityContext", cl);
        // This is the result consumer of findLastActiveTasksAndRunCallback in the exact 907 APK.
        var callback = Reflect.load(ctx.getName() + "$$ExternalSyntheticLambda29", cl);
        owner = Reflect.field(callback, "a"); interactor = Reflect.field(callback, "b");
        pair = Reflect.field(callback, "c"); items = Reflect.field(callback, "e");
        rv = Reflect.field(interactor.getType(), "recentsView");
        var recents = rv.getType();
        var task = Reflect.load("com.android.systemui.shared.recents.model.Task", cl);
        key = Reflect.field(task, "key"); id = Reflect.field(key.getType(), "id");
        var item = Reflect.load("com.android.launcher3.model.data.ItemInfo", cl);
        holder = Reflect.field(ctx, "mControllers");
        ui = Reflect.field(holder.getType(), "uiController");
        uiHolder = Reflect.field(ui.getType(), "mControllers");
        vc = Reflect.field(holder.getType(), "taskbarViewController"); row = Reflect.field(vc.getType(), "mTaskbarView");
        stash = Reflect.field(holder.getType(), "taskbarStashController");
        flags = Reflect.field(stash.getType(), "mState"); stashAlpha = Reflect.field(stash.getType(), "mIconAlphaForStash");
        value = Reflect.field(stashAlpha.getType(), "mValue");
        uiState = Reflect.field(ctx, "mTaskbarUiState"); drawer = Reflect.field(uiState.getType(), "isTaskbarAllAppsOpen");
        click = ctx.getDeclaredMethod("launchFromTaskbar", interactor.getType(), View.class, List.class);
        clickListener = Reflect.load(ctx.getName() + "$$ExternalSyntheticLambda0", cl).getMethod("onClick", View.class);
        var appInfoClass = Reflect.load("com.android.launcher3.popup.SystemShortcut$AppInfo", cl);
        appInfoClick = appInfoClass.getDeclaredMethod("onClick", View.class);
        appInfoTarget = Reflect.field(appInfoClass.getSuperclass(), "mTarget");
        recentsActivity = Reflect.load("com.android.quickstep.RecentsActivity", cl);
        recentsTaskbarInteractor = recentsActivity.getMethod("getTaskbarInteractor");
        interactorUi = Reflect.field(Reflect.load(prefix + "TaskbarInteractor", cl), "taskbarUIController");
        activityTaskbarContext = Reflect.field(holder.getType(), "taskbarActivityContext");
        resolved = callback.getDeclaredMethod("accept", Object.class);
        desktop = ctx.getMethod("isInDesktopMode"); desktopTasks = ctx.getMethod("isTaskbarShowingDesktopTasks");
        inOverview = ui.getType().getDeclaredMethod("isInOverviewUi"); inOverview.setAccessible(true);
        split = recents.getMethod("isSplitSelectionActive"); cardById = recents.getMethod("getTaskViewByTaskId", int.class);
        var card = cardById.getReturnType(); visible = recents.getMethod("isTaskViewVisible", card);
        desktopCard = Reflect.load("com.android.quickstep.views.DesktopTaskView", cl);
        expand = card.getMethod("launchWithAnimation"); open = ctx.getMethod("startItemInfoActivity", task, item);
        gesture = recents.getMethod("onGestureAnimationStart", Reflect.load("com.android.wm.shell.shared.GroupedTaskInfo", cl));
    }

    private boolean supported(Object ctx) throws ReflectiveOperationException {
        return Reflect.onUiThread() && layout.phoneProperties(ctx) != null && !Boolean.TRUE.equals(desktop.invoke(ctx))
                && !Boolean.TRUE.equals(desktopTasks.invoke(ctx));
    }

    void install(XposedInterface api) {
        LauncherHooks.hook(click, new LauncherHooks.Callback() {
            @Override protected void before(Call c) throws Throwable {
                Object ctx = c.thisObject, bridge = c.args[0];
                if (!(c.args[2] instanceof List<?> list) || list.size() != 1 || !supported(ctx)) return;
                Object h = holder.get(ctx);
                if (h == null || !(Boolean.TRUE.equals(inOverview.invoke(ui.get(h))) || drawer.getBoolean(uiState.get(ctx)))) return;
                Object recents = bridge != null ? rv.get(bridge) : null;
                if (recents != null && Boolean.TRUE.equals(split.invoke(recents))) return;
                startExit(ctx);
            }
        });
        api.hook(resolved).intercept(chain -> {
            Object callback = chain.getThisObject(), ctx = owner.get(callback);
            if (pair.getBoolean(callback) || !supported(ctx) || !(items.get(callback) instanceof List<?> list)
                    || list.size() != 1 || !(chain.getArg(0) instanceof Object[] found) || found.length != 1)
                return chain.proceed();
            Object recents = rv.get(interactor.get(callback));
            if (recents == null || Boolean.TRUE.equals(split.invoke(recents))) return chain.proceed();
            Object task = found[0];
            if (task == null) return chain.proceed(); // Pixel has only the ordinary launch in this case.
            int taskId = id.getInt(key.get(task));
            View card = (View) cardById.invoke(recents, taskId);
            boolean useCard = card != null && !desktopCard.isInstance(card) && card.isShown()
                    && card.getWindowVisibility() == View.VISIBLE && card.getGlobalVisibleRect(new Rect())
                    && Boolean.TRUE.equals(visible.invoke(recents, card));
            // 907 queues a card launch AND falls through to startItemInfoActivity. Like crDroid,
            // consume the resolved result exactly once. The enclosing click still closes the
            // drawer/folder and applies the launcher's own stash policy and click logging.
            try {
                if (useCard) expand.invoke(card);
                else open.invoke(ctx, task, list.get(0));
            } catch (InvocationTargetException error) {
                if (active != null) active.finish();
                Log.w(TAG, "Task launch did not complete", error.getCause()); // do not issue a second launch
            }
            return null;
        });
        LauncherHooks.hook(gesture, new LauncherHooks.Callback() {
            @Override protected void before(Call c) { if (Reflect.onUiThread() && active != null) active.finish(); }
        });
        api.deoptimize(clickListener);
        api.log(Log.INFO, TAG, "Single-task card routing and launch fade ready");
    }

    private boolean startExit(Object context) throws ReflectiveOperationException {
        if (!supported(context)) return false;
        Object controllers = holder.get(context);
        if (controllers == null) return false;
        View icons = (View) row.get(vc.get(controllers));
        if (icons == null || !icons.isAttachedToWindow()) return false;
        if (active != null) active.finish();
        active = new Exit(icons, stash.get(controllers));
        active.begin();
        return true;
    }

    // Taskbar is a separate navigation window. Fade its icons only, never reorder that
    // window, hide the gesture handle, or rewrite the native stash flags / touch regions.
    private final class Exit implements View.OnAttachStateChangeListener, Runnable {
        final View icons;
        final Object controller;
        final ValueAnimator fade;
        final float initial;
        float last;
        final Runnable timeout = this::finish;
        Exit(View icons, Object controller) {
            this.icons = icons; this.controller = controller;
            initial = last = icons.getTransitionAlpha();
            fade = ValueAnimator.ofFloat(initial, 0f);
        }
        void begin() {
            icons.addOnAttachStateChangeListener(this);
            fade.setDuration(100); fade.setInterpolator(new DecelerateInterpolator());
            fade.addUpdateListener(a -> {
                if (active != this) return;
                if (icons.getTransitionAlpha() != last) { finish(); return; }
                last = (float) a.getAnimatedValue(); icons.setTransitionAlpha(last);
            });
            fade.start();
            icons.postOnAnimation(this);
            // Also release on a refused/canceled launch for which the system never stashes.
            icons.postDelayed(timeout, (long) Math.max(1000, 1000 * ValueAnimator.getDurationScale()));
        }
        @Override public void run() {
            if (active != this) return;
            try {
                Object alpha = stashAlpha.get(controller);
                if (alpha != null && (flags.getLong(controller) & 1L) != 0 && value.getFloat(alpha) <= 0f) {
                    finish(); return;
                }
            } catch (ReflectiveOperationException e) { finish(); return; }
            icons.postOnAnimation(this);
        }
        void finish() {
            if (active != this) return;
            active = null; fade.cancel();
            icons.removeCallbacks(this); icons.removeCallbacks(timeout); icons.removeOnAttachStateChangeListener(this);
            if (icons.getTransitionAlpha() == last) icons.setTransitionAlpha(initial);
        }
        @Override public void onViewAttachedToWindow(View v) {}
        @Override public void onViewDetachedFromWindow(View v) { finish(); }
    }
}
