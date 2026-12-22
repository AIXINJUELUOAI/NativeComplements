package dev.local.sunwindowdemo.features.background;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Message;
import android.os.Process;
import android.util.SparseArray;
import dev.local.sunwindowdemo.core.LauncherTargets;
import dev.local.sunwindowdemo.hook.bridge.Hooks;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import static dev.local.sunwindowdemo.features.background.BackgroundHost.*;

/** Correlates native task removal without changing launcher IPC. */
final class StartupLifecycleAccess {
    private final BackgroundHost host;
    private final Method forceStop, baseIntent, isCallerRecents, rawTasks;
    private final Field supervisorService, recentsService, wmLock, amLock, taskUser, taskUid, taskId, realActivity;
    private volatile Field amInternal;
    private static final ThreadLocal<Removal> removal = new ThreadLocal<>();
    private final ThreadLocal<RemovedCard> removingCard = new ThreadLocal<>();
    private final ThreadLocal<ServiceCleanup> taskCleanup = new ThreadLocal<>();
    private final Cards cards = new Cards();
    private final Map<Intent, ServiceCleanup> queuedCleanup = Collections.synchronizedMap(new WeakHashMap<>());
    private record Removal(StartupControl.User caller, int taskId, int uid, int pid,
                           ArrayList<StartupControl.Dismissal> confirmed) {}
    private record RemovedCard(Removal request, Object task, StartupControl.Identity app) {}
    private record ServiceCleanup(Object am, ComponentName component, StartupControl.Identity app) {}

    record TaskRemoval(Method byId, Method resolved) {
        static TaskRemoval resolve(Class<?> atm, Class<?> task) throws NoSuchMethodException {
            Method byId;
            try {
                byId = method(atm, "removeTask", boolean.class, int.class, String.class, int.class, int.class);
            } catch (NoSuchMethodException legacy) {
                return new TaskRemoval(method(atm, "removeTask", boolean.class, int.class, String.class),
                        method(atm, "removeTask", void.class, task, String.class));
            }
            return new TaskRemoval(byId, method(atm, "removeTask", void.class, task, String.class, int.class, int.class));
        }

        boolean matchesCaller(Hooks.Chain chain, int uid, int pid) {
            if (!("remove-by-pid#" + pid).equals(chain.getArg(1))) return false;
            return resolved.getParameterCount() == 2
                    || ((Integer) chain.getArg(2) == uid && (Integer) chain.getArg(3) == pid);
        }
    }

    /** IDs can be reused even for the same UID. A late callback can only consume the original Task. */
    static final class Cards {
        private record Card(WeakReference<Object> task, int uid) {}
        private final SparseArray<Card> current = new SparseArray<>();

        synchronized void added(int id, Object task, int uid) {
            current.put(id, new Card(new WeakReference<>(task), uid));
        }

        synchronized void ownerChanged(int id, Object task, int uid) {
            int previous = owner(id, task);
            if (previous >= 0 && previous != uid) added(id, task, uid);
        }

        synchronized int owner(int id, Object task) {
            var card = current.get(id);
            return card != null && card.task.get() == task ? card.uid : -1;
        }

        synchronized int removed(int id, Object task) {
            int uid = owner(id, task);
            if (uid >= 0) current.remove(id);
            return uid;
        }

        synchronized void clear() { current.clear(); }
        synchronized void clearUser(int user) {
            for (int i = current.size() - 1; i >= 0; i--) {
                if (StartupUserAccess.userId(current.valueAt(i).uid) == user) current.removeAt(i);
            }
        }
    }

    static boolean removingFromRecents() { return removal.get() != null; }

    private StartupLifecycleAccess(ClassLoader loader, BackgroundHost host) throws ReflectiveOperationException {
        this.host = host;
        var atm = target(loader, "wm.ActivityTaskManagerService");
        var supervisor = target(loader, "wm.ActivityTaskSupervisor");
        var task = target(loader, "wm.Task");
        var am = target(loader, "am.ActivityManagerService");
        supervisorService = field(supervisor, "mService", atm);
        wmLock = field(atm, "mGlobalLock", target(loader, "wm.WindowManagerGlobalLock"));
        amLock = field(am, "mGlobalLock", target(loader, "am.ActivityManagerGlobalLock"));
        taskUser = field(task, "mUserId", int.class);
        taskUid = field(task, "effectiveUid", int.class);
        taskId = field(task, "mTaskId", int.class);
        realActivity = field(task, "realActivity", ComponentName.class);
        baseIntent = method(task, "getBaseIntent", Intent.class);
        var recent = target(loader, "wm.RecentTasks");
        recentsService = field(recent, "mService", atm);
        rawTasks = method(recent, "getRawTasks", ArrayList.class);
        isCallerRecents = method(atm, "isCallerRecents", boolean.class, int.class);
        forceStop = method(am, "forceStopPackage", void.class, String.class, int.class, int.class, String.class);
    }

    static void install(Hooks module, ClassLoader loader, BackgroundHost host)
            throws ReflectiveOperationException {
        var access = new StartupLifecycleAccess(loader, host);
        var atm = target(loader, "wm.ActivityTaskManagerService");
        var supervisor = target(loader, "wm.ActivityTaskSupervisor");
        var task = target(loader, "wm.Task");
        var remove = method(atm, "removeTask", boolean.class, int.class);
        var removalTarget = TaskRemoval.resolve(atm, task);
        var clear = method(atm, "removeAllVisibleRecentTasks", void.class);
        var supervisorRemove = method(supervisor, "removeTask", void.class, task, boolean.class, boolean.class,
                String.class, int.class, int.class, String.class);
        var removalCleanup = method(supervisor, "cleanUpRemovedTask", void.class, task, boolean.class, boolean.class);
        var recent = access.rawTasks.getDeclaringClass();
        var onRecentAdded = method(recent, "notifyTaskAdded", void.class, task);
        var onRecentListRemoved = method(recent, "notifyTaskRemoved", void.class, task, boolean.class, boolean.class, task);
        var restore = restoreTarget(recent, target(loader, "wm.TaskPersister$RecentTaskFiles"));
        var reset = method(recent, "onSystemReadyLocked", void.class);
        var setIntent = method(task, "setIntent", void.class, Intent.class, ActivityInfo.class);
        for (Method caller : new Method[]{remove, removalTarget.byId(), clear, supervisorRemove, removalCleanup,
                method(recent, "removeAllVisibleTasks", void.class, int.class),
                method(recent, "trimInactiveRecentTasks", void.class), method(recent, "removeForAddTask", int.class, task),
                method(recent, "remove", void.class, task), method(recent, "add", void.class, task),
                method(task, "setIntent", void.class, target(loader, "wm.ActivityRecord"), Intent.class, ActivityInfo.class)}) {
            if (!module.deoptimize(caller)) throw new IllegalStateException("task cleanup caller: " + caller.getName());
        }
        // A release can inline this overload. The resolved four-argument notification is the event.
        try {
            if (!module.deoptimize(method(recent, "notifyTaskRemoved", void.class, task, boolean.class, boolean.class))) {
                throw new IllegalStateException("recents notification dispatch");
            }
        } catch (NoSuchMethodException inlined) { /* The native callers above still reach the event. */ }
        if ("restoreRecentTasks".equals(restore.getName())
                && !module.deoptimize(method(recent, "loadRecentTasksIfNeeded", void.class, int.class))) {
            throw new IllegalStateException("recents restore dispatch");
        }
        try (var group = module.group()) {
            hook(group, remove, chain -> {
                int id = (Integer) chain.getArg(0);
                return id >= 0 ? access.remove(chain, id) : chain.proceed();
            });
            hook(group, clear, chain -> access.remove(chain, -1));
            hook(group, removalTarget.resolved(), chain -> access.removeResolvedTask(chain, removalTarget));
            hook(group, onRecentAdded, chain -> {
                Object card = chain.getArg(0);
                if (access.taskUser.getInt(card) == StartupUserAccess.userId(access.taskUid.getInt(card))) {
                    access.cards.added(access.taskId.getInt(card), card, access.taskUid.getInt(card));
                }
                return chain.proceed();
            });
            hook(group, onRecentListRemoved, access::cardRemoved);
            hook(group, restore, chain -> {
                Object result = chain.proceed();
                access.restoreCards(chain.getThisObject(), (Integer) chain.getArg(0));
                return result;
            });
            hook(group, reset, chain -> {
                Object result = chain.proceed();
                access.cards.clear();
                host.startup.control.recentsRebuilt();
                return result;
            });
            hook(group, setIntent, chain -> {
                Object result = chain.proceed();
                Object card = chain.getThisObject();
                if (access.taskUser.getInt(card) == StartupUserAccess.userId(access.taskUid.getInt(card))) {
                    access.cards.ownerChanged(access.taskId.getInt(card), card, access.taskUid.getInt(card));
                }
                return result;
            });
            hook(group, removalCleanup, access::cleanTask);
            group.commit();
        }
        host.installPath(StartupControl.Path.RECENTS_SERVICES, "STARTUP_RECENTS_SERVICES",
                () -> access.installServiceCleanup(module, loader, atm));
    }

    static Method restoreTarget(Class<?> recent, Class<?> files) throws NoSuchMethodException {
        try {
            return method(recent, "restoreRecentTasks", void.class, int.class, android.util.SparseBooleanArray.class, files);
        } catch (NoSuchMethodException legacy) {
            return method(recent, "restoreRecentTasksLocked", void.class, int.class, android.util.SparseBooleanArray.class, files);
        }
    }

    static Method serviceCleanupTarget(Class<?> active) throws NoSuchMethodException {
        try {
            return method(active, "cleanUpServicesLocked", void.class, int.class, ComponentName.class, Intent.class);
        } catch (NoSuchMethodException legacy) {
            return method(active, "cleanUpServices", void.class, int.class, ComponentName.class, Intent.class);
        }
    }

    private void installServiceCleanup(Hooks module, ClassLoader loader, Class<?> atm) throws ReflectiveOperationException {
        var local = field(atm, "mAmInternal", type(loader, "android.app.ActivityManagerInternal"));
        var serviceCleanup = serviceCleanupTarget(target(loader, "am.ActiveServices"));
        var dispatch = method(target(loader, "am.ActivityManagerService$LocalService"), "cleanUpServices",
                void.class, int.class, ComponentName.class, Intent.class);
        var message = method(type(loader, "com.android.internal.util.function.pooled.PooledLambda"), "obtainMessage",
                Message.class, type(loader, "com.android.internal.util.function.QuadConsumer"),
                Object.class, Object.class, Object.class, Object.class);
        if (!module.deoptimize(dispatch)) throw new IllegalStateException("recents service cleanup dispatch");
        try (var group = module.group()) {
            hook(group, message, this::rememberServiceCleanup);
            hook(group, serviceCleanup, this::cleanServices);
            group.commit();
        }
        amInternal = local;
    }

    private Object remove(Hooks.Chain chain, int taskId) throws Throwable {
        int uid = Binder.getCallingUid(), pid = Binder.getCallingPid();
        int userId = StartupUserAccess.userId(uid);
        var user = host.startup.user(userId);
        Context context = host.startup.userContext(userId);
        if (!host.startupLive() || user == null || context == null || pid <= 1 || pid == Process.myPid()
                || Thread.holdsLock(wmLock.get(chain.getThisObject()))
                || !Boolean.TRUE.equals(isCallerRecents.invoke(chain.getThisObject(), uid))) return chain.proceed();
        // HOME may have resolved differently at boot. Check the actual caller and current HOME
        // before the native call takes WM's lock, using the system's own package visibility.
        long identity = Binder.clearCallingIdentity();
        boolean verified;
        try {
            String home = LauncherTargets.home(context);
            verified = home != null && context.getPackageManager().getPackageUid(home, 0) == uid;
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) { verified = false; }
        finally { Binder.restoreCallingIdentity(identity); }
        if (!verified) return chain.proceed();
        var current = new Removal(user, taskId, uid, pid, new ArrayList<>());
        Removal previous = removal.get();
        try {
            Object result;
            removal.set(current);
            try { result = chain.proceed(); }
            finally { if (previous == null) removal.remove(); else removal.set(previous); }
            // The native operation has released WM. Never take the AM lock from a recents callback.
            if (taskId < 0 || Boolean.TRUE.equals(result)) {
                for (var pending : current.confirmed) terminate(pending);
            }
            return result;
        } finally {
            for (var pending : current.confirmed) host.startup.control.discardDismissal(pending);
        }
    }

    private Object removeResolvedTask(Hooks.Chain chain, TaskRemoval target) throws Throwable {
        Removal request = removal.get();
        Object task = chain.getArg(0);
        if (request == null || request.taskId < 0 || request.taskId != taskId.getInt(task)
                || !target.matchesCaller(chain, request.uid(), request.pid())
                || !Thread.holdsLock(wmLock.get(chain.getThisObject()))) return chain.proceed();
        // Capture ownership before Android finishes activities or detaches the task.
        return withRemovedCard(chain, trackedCard(request, task, request.taskId));
    }

    private void restoreCards(Object recents, int user) throws ReflectiveOperationException {
        // QPR2 restores from disk outside WM and returns after releasing the lock. Read back the
        // actual live list under WM's lock; never move native disk I/O under that lock.
        synchronized (wmLock.get(recentsService.get(recents))) {
            cards.clearUser(user);
            for (Object task : (ArrayList<?>) rawTasks.invoke(recents)) {
                int uid = taskUid.getInt(task);
                if (taskUser.getInt(task) == user && StartupUserAccess.userId(uid) == user) cards.added(taskId.getInt(task), task, uid);
            }
            var scope = host.startup.user(user);
            if (scope != null) host.startup.control.recentsRebuilt(scope);
        }
    }

    private Object cardRemoved(Hooks.Chain chain) throws Throwable {
        Object task = chain.getArg(0);
        int id = taskId.getInt(task);
        Removal request = removal.get();
        boolean trimmed = (Boolean) chain.getArg(1), kill = (Boolean) chain.getArg(2);
        boolean clearCard = request != null && request.taskId < 0 && trimmed && kill && chain.getArg(3) == null;
        RemovedCard card = clearCard ? trackedCard(request, task, id) : removingCard.get();
        boolean userRemoved = clearCard || card != null && card.request == request && card.task == task
                && request.taskId == id && !trimmed && !kill && chain.getArg(3) == null;
        // The list has already removed the entry. Native callbacks can recursively remove the
        // same Task while detaching it; let the outer event consume the entry first.
        int owner = cards.removed(id, task);
        if (userRemoved && card != null && owner == card.app.uid()) {
            var pending = host.startup.control.cardDismissed(card.app);
            if (pending != null) request.confirmed.add(pending);
        }
        return clearCard ? withRemovedCard(chain, card) : chain.proceed();
    }

    private RemovedCard trackedCard(Removal request, Object task, int id) throws ReflectiveOperationException {
        var app = taskOwner(task);
        return app != null && host.startup.ownsRecent(request.caller, app.user()) && cards.owner(id, task) == app.uid()
                ? new RemovedCard(request, task, app) : null;
    }

    private Object withRemovedCard(Hooks.Chain chain, RemovedCard card) throws Throwable {
        var previous = removingCard.get();
        removingCard.set(card);
        try { return chain.proceed(); }
        finally { if (previous == null) removingCard.remove(); else removingCard.set(previous); }
    }

    private Object cleanTask(Hooks.Chain chain) throws Throwable {
        if (!host.startupLive()) return chain.proceed();
        Object task = chain.getArg(0);
        Object atm = supervisorService.get(chain.getThisObject());
        if (!Thread.holdsLock(wmLock.get(atm))) return chain.proceed();
        var card = removingCard.get();
        boolean kill = (Boolean) chain.getArg(1), removeFromRecents = (Boolean) chain.getArg(2);
        boolean userRemoved = card != null && card.request == removal.get() && card.task == task
                && kill && (card.request.taskId >= 0) == removeFromRecents;
        var app = userRemoved ? card.app : taskOwner(task);
        if (app == null) return chain.proceed();
        StartupControl.TaskRemoval decision = host.startup.control.removal(app, userRemoved);
        if (decision == StartupControl.TaskRemoval.NATIVE) return chain.proceed();
        var args = new Object[]{task, false, removeFromRecents};
        if (decision == StartupControl.TaskRemoval.STOP_PACKAGE) return chain.proceed(args);
        var local = amInternal;
        var base = (Intent) baseIntent.invoke(task);
        if (local == null || base == null || base.getComponent() == null || !app.pkg().equals(base.getComponent().getPackageName()))
            return chain.proceed(args);
        var previous = taskCleanup.get();
        taskCleanup.set(new ServiceCleanup(local.get(atm), base.getComponent(), app));
        try { return chain.proceed(args); }
        finally { if (previous == null) taskCleanup.remove(); else taskCleanup.set(previous); }
    }

    private StartupControl.Identity taskOwner(Object task) throws ReflectiveOperationException {
        int uid = taskUid.getInt(task);
        int user = taskUser.getInt(task);
        if (user != StartupUserAccess.userId(uid)) return null;
        var actual = (ComponentName) realActivity.get(task);
        var base = (Intent) baseIntent.invoke(task);
        var component = base == null ? null : base.getComponent();
        if (component == null || actual == null || !component.getPackageName().equals(actual.getPackageName()))
            return null;
        return host.startup.control.identity(uid, component.getPackageName());
    }

    private void terminate(StartupControl.Dismissal pending) {
        var app = pending.app();
        var manager = host.manager();
        Context context = host.startup.userContext(app.user().id());
        if (manager == null || context == null || !app.user().equals(host.startup.user(app.user().id()))) return;
        long caller = Binder.clearCallingIdentity();
        try {
            var info = context.getPackageManager().getPackageInfo(app.pkg(), PackageManager.MATCH_DIRECT_BOOT_AWARE
                    | PackageManager.MATCH_DIRECT_BOOT_UNAWARE);
            if (!BackgroundStore.startupEligible(info) || app.uid() != info.applicationInfo.uid
                    || app.installed() != info.firstInstallTime) return;
            StartupExecution.StopReceipt receipt;
            synchronized (amLock.get(manager)) {
                if (!app.user().equals(host.startup.user(app.user().id()))) return;
                receipt = StartupExecution.stopAfterRemoval(host.startup.control, pending, target -> stopPackage(manager, target));
            }
            if (receipt != StartupExecution.StopReceipt.NOT_ISSUED)
                host.worker.post(() -> host.launchEvent("STARTUP_RECENTS_STOP_" + receipt + " uid=" + app.uid()));
        } catch (ReflectiveOperationException | PackageManager.NameNotFoundException | RuntimeException error) {
            host.unavailable("STARTUP_RECENTS_STOP", error);
        } finally {
            Binder.restoreCallingIdentity(caller);
        }
    }

    private StartupExecution.StopReceipt stopPackage(Object manager, StartupControl.Identity target) {
        try {
            StartupStopAccess.dismiss(target, forceStop, manager);
            return StartupExecution.StopReceipt.NATIVE_RETURNED;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            host.unavailable("STARTUP_RECENTS_STOP", failure);
            return StartupExecution.StopReceipt.OUTCOME_UNKNOWN;
        }
    }

    private Object rememberServiceCleanup(Hooks.Chain chain) throws Throwable {
        Object result = chain.proceed();
        ServiceCleanup token = taskCleanup.get();
        if (token != null && token.am == chain.getArg(1) && Integer.valueOf(token.app.user().id()).equals(chain.getArg(2))
                && token.component.equals(chain.getArg(3)) && chain.getArg(4) instanceof Intent copy
                && token.component.equals(copy.getComponent())) {
            // Android passes this exact copy to ActivityManagerInternal.cleanUpServices on its handler.
            queuedCleanup.put(copy, token);
        }
        return result;
    }

    private Object cleanServices(Hooks.Chain chain) throws Throwable {
        var token = queuedCleanup.remove(chain.getArg(2));
        if (token != null && !StartupStopAccess.stopping() && (Integer) chain.getArg(0) == token.app.user().id()
                && token.component.equals(chain.getArg(1)) && host.startup.control.retain(token.app, null)) return null;
        return chain.proceed();
    }

}
