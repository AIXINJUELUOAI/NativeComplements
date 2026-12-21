package dev.local.sunwindowdemo.features.background;

import android.app.job.JobInfo;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.os.Handler;
import android.os.IBinder;
import android.os.IInterface;
import android.os.PersistableBundle;
import android.os.Process;
import android.os.SystemClock;
import android.util.ArraySet;
import dev.local.sunwindowdemo.hook.bridge.Hooks;
import dev.local.sunwindowdemo.features.background.StartupControl.Path;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import static dev.local.sunwindowdemo.features.background.BackgroundHost.*;

/** Schedules original JobScheduler and AlarmManager records through their native owners. */
final class StartupScheduleAccess {
    // Android 17 inlines these JobSchedulerService messages and Alarm policy slots.
    private static final int MSG_CHECK_INDIVIDUAL_JOB = 0;
    private static final int EXEMPTED_INDEX = 6;
    private static final int APP_STANDBY_POLICY_INDEX = 1;
    private static final int DEVICE_IDLE_POLICY_INDEX = 2;
    private static final int BATTERY_SAVER_POLICY_INDEX = 3;
    record AlarmSource(int schedulerUid, int creatorUid, String creatorPackage) {
        boolean matches(int uid, Object pkg) { return creatorUid == uid && creatorPackage.equals(pkg); }
    }
    private static final ThreadLocal<AlarmSource> alarmDispatch = new ThreadLocal<>();

    private StartupScheduleAccess() {}

    static AlarmSource alarmSource() { return alarmDispatch.get(); }

    private record JobOwner(Method job, Method uid, Method sourceUid, Method source, Method userInitiated, Field process) {
        private JobTarget target(BackgroundHost host, Object record) throws ReflectiveOperationException {
            var jobInfo = (JobInfo) job.invoke(record);
            int owner = (Integer) uid.invoke(record), sourceOwner = (Integer) sourceUid.invoke(record);
            String pkg = (String) source.invoke(record);
            ComponentName component = jobInfo.getService();
            var app = host.startup.control.identity(sourceOwner, pkg);
            if (app == null || component == null) return null;
            if (owner == sourceOwner && component.getPackageName().equals(pkg)) {
                return new JobTarget(app, component.flattenToString(), (String) process.get(record),
                        (Boolean) userInitiated.invoke(record) ? StartupControl.Origin.ACTIVE_SESSION
                                : StartupControl.Origin.SELF_START, "JOB");
            }
            if (owner != Process.SYSTEM_UID || !"android".equals(component.getPackageName())
                    || !"com.android.server.content.SyncJobService".equals(component.getClassName())) return null;
            // SyncManager is the scheduler and executor; the system job is attributed to the real adapter.
            PersistableBundle data = jobInfo.getExtras();
            if (data == null || !data.getBoolean("SyncManagerJob")
                    || data.getInt("owningUid", -1) != sourceOwner || !pkg.equals(data.getString("owningPackage"))
                    || data.getInt("userId", -1) != app.user().id()) return null;
            int reason = data.getInt("reason", 0);
            String route = BackgroundBindAccess.automaticSyncRoute(reason, data.getInt("source", -1),
                    data.getInt("sourcePeriodicId", -1), data.getInt("syncExemptionFlag", 2));
            var origin = route == null ? StartupControl.Origin.ACTIVE_SESSION
                    : Process.isApplicationUid(reason) && reason != sourceOwner
                        ? StartupControl.Origin.ASSOCIATED_WAKE : StartupControl.Origin.SELF_START;
            return new JobTarget(app, null, null, origin, route == null ? "SYNC" : route);
        }
    }

    private record JobTarget(StartupControl.Identity app, String component, String process, StartupControl.Origin origin, String route) {
        boolean blocked(BackgroundHost host) {
            return host.startup.control.launch(Path.JOB_ADMISSION, app, component, process, origin) == StartupControl.Mode.DENY;
        }
        boolean allowed(BackgroundHost host) {
            return host.startup.control.protect(app, component, process);
        }
    }

    private static JobOwner jobOwner(Class<?> job) throws ReflectiveOperationException {
        return new JobOwner(method(job, "getJob", JobInfo.class), method(job, "getUid", int.class),
                method(job, "getSourceUid", int.class), method(job, "getSourcePackageName", String.class),
                method(job, "shouldTreatAsUserInitiatedJob", boolean.class), field(job, "serviceProcessName", String.class));
    }

    static void installJobAdmission(Hooks module, ClassLoader loader, BackgroundHost host)
            throws ReflectiveOperationException {
        var scheduler = target(loader, "job.JobSchedulerService");
        var job = target(loader, "job.controllers.JobStatus");
        var jobOwner = jobOwner(job);
        var execution = target(loader, "job.JobServiceContext");
        var lock = field(execution, "mLock", Object.class);
        var execute = method(execution, "executeRunnableJob", boolean.class, job, int.class);
        var ready = method(scheduler, "isReadyToBeExecutedLocked", boolean.class, job, boolean.class);
        var concurrency = target(loader, "job.JobConcurrencyManager");
        var start = method(concurrency, "startJobLocked", void.class, execution, job, int.class);
        if (!module.deoptimize(method(scheduler, "isReadyToBeExecutedLocked", boolean.class, job))
                || !module.deoptimize(start)) throw new IllegalStateException("job admission dispatch");
        // A refused record can be assessed again by several controllers. Report it once
        // while refused; the decision still runs on every native evaluation.
        var refused = java.util.Collections.newSetFromMap(new WeakHashMap<Object, Boolean>());
        try (var group = module.group()) {
            hook(group, ready, chain -> {
                Object result = chain.proceed();
                if (!Boolean.TRUE.equals(result) || !Boolean.TRUE.equals(chain.getArg(1)) || !host.startupLive()) return result;
                var record = chain.getArg(0);
                var target = jobOwner.target(host, record);
                if (target == null || !target.blocked(host)) {
                    refused.remove(record);
                    return result;
                }
                if (refused.add(record)) recordJobRejection(host, target);
                return false;
            });
            hook(group, execute, chain -> {
                if (!host.startupLive() || !Thread.holdsLock(lock.get(chain.getThisObject()))) return chain.proceed();
                var target = jobOwner.target(host, chain.getArg(0));
                if (target == null || !target.blocked(host)) return chain.proceed();
                if (refused.add(chain.getArg(0))) recordJobRejection(host, target);
                return false;
            });
            group.commit();
        }
        host.launchEvent("JOB_ADMISSION_READY");
    }

    private static void recordJobRejection(BackgroundHost host, JobTarget target) {
        try {
            var app = target.app;
            host.recordLaunch(target.route, "BLOCKED_OFF", app.uid(), app.pkg(), app.uid(), target.component, target.process, -1);
        } catch (RuntimeException ignored) { /* Diagnostic only. */ }
    }

    static Consumer<Set<Integer>> installJobs(Hooks module, ClassLoader loader, BackgroundHost host)
            throws ReflectiveOperationException {
        Class<?> scheduler = target(loader, "job.JobSchedulerService");
        Class<?> job = target(loader, "job.controllers.JobStatus");
        Field lock = field(scheduler, "mLock", Object.class);
        Field quota = field(job, "mReadyWithinQuota", boolean.class);
        Field dozing = field(job, "mReadyNotDozing", boolean.class);
        Method onStart = method(scheduler, "onStart", void.class);
        Method read = method(job, "isReady", boolean.class, int.class);
        Method readCurrent = method(job, "isReady", boolean.class);
        var jobOwner = jobOwner(job);
        Class<?> store = target(loader, "job.JobStore");
        Field jobs = field(scheduler, "mJobs", store);
        Method byUid = method(store, "forEachJobForSourceUid", void.class, int.class, Consumer.class);
        Field handler = field(scheduler, "mHandler", target(loader, "job.JobSchedulerService$JobHandler"));
        Method track = method(scheduler, "startTrackingJobLocked", void.class, job, job);
        Method controller = method(scheduler, "onControllerStateChanged", void.class, ArraySet.class);
        Method runNow = method(scheduler, "onRunJobNow", void.class, job);
        Method ready = method(scheduler, "isReadyToBeExecutedLocked", boolean.class, job, boolean.class);
        Method bucket = method(job, "getEffectiveStandbyBucket", int.class);
        Method canRunInDoze = method(job, "canRunInDoze", boolean.class);
        var quotaController = target(loader, "job.controllers.QuotaController");
        Field quotaOwner = field(scheduler, "mQuotaController", quotaController);
        Method withinQuota = method(quotaController, "isWithinQuotaLocked", boolean.class, job);
        Method withinEjQuota = method(quotaController, "isWithinEJQuotaLocked", boolean.class, job);
        Method executionQuota = method(quotaController, "getMaxJobExecutionTimeMsLocked", long.class, job);
        Method refreshQuota = method(quotaController, "maybeUpdateConstraintForPkgLocked", ArraySet.class,
                long.class, int.class, String.class);
        var bgController = target(loader, "job.controllers.BackgroundJobsController");
        Field controllers = field(scheduler, "mControllers", List.class);
        Method refreshBackground = method(bgController, "updateSingleJobRestrictionLocked", boolean.class, job, long.class, int.class);
        var tracker = target(loader, "AppStateTrackerImpl");
        Method restrictJobs = method(tracker, "areJobsRestricted", boolean.class, int.class, String.class, boolean.class);
        Method allowOp = method(tracker, "isRunAnyInBackgroundAppOpsAllowed", boolean.class, int.class, String.class);
        var backgroundCheck = new ThreadLocal<JobTarget>();
        Class<?> execution = target(loader, "job.JobServiceContext");
        Method execute = method(execution, "executeRunnableJob", boolean.class, job, int.class);
        Method started = method(execution, "handleStartedLocked", void.class, boolean.class);
        Method cancel = method(execution, "cancelExecutingJobLocked", void.class, int.class, int.class, String.class);
        Field running = field(execution, "mRunningJob", job);
        var owner = new AtomicReference<Object>();
        // Native JobStatus is the dispatch key, including namespace, job id and replacement.
        var projected = new WeakHashMap<Object, JobTarget>(); // scheduler lock
        var concurrency = target(loader, "job.JobConcurrencyManager");
        Method overtime = method(concurrency, "stopOvertimeJobsLocked", void.class, int.class, int.class, String.class);
        Method shouldStop = method(concurrency, "shouldStopRunningJobLocked", String.class, execution);
        var evaluatingPowerStop = new ThreadLocal<Boolean>();
        for (Method caller : new Method[]{readCurrent, read, ready, track, refreshBackground,
                overtime, method(concurrency, "stopUnexemptedJobsForDoze", void.class),
                concurrency.getDeclaredMethod("startJobLocked", execution, job, int.class),
                method(concurrency, "stopNonReadyActiveJobsLocked", void.class)}) {
            if (!module.deoptimize(caller)) throw new IllegalStateException("JobScheduler caller: " + caller.getName());
        }
        Consumer<Object> request = record -> {
            Object service = owner.get();
            if (service == null || !host.startupLive() || record == null) return;
            try {
                JobTarget target = jobOwner.target(host, record);
                Handler queue = (Handler) handler.get(service);
                if (target != null && target.allowed(host) && !queue.hasMessages(MSG_CHECK_INDIVIDUAL_JOB, record)
                        && (Boolean) readCurrent.invoke(record)) runNow.invoke(service, record);
            } catch (ReflectiveOperationException | RuntimeException error) { host.unavailable("STARTUP_JOB_REQUEST", error); }
        };
        try (var group = module.group()) {
            hook(group, onStart, chain -> {
                owner.set(chain.getThisObject());
                return chain.proceed();
            });
            hook(group, refreshBackground, chain -> {
                var target = host.startupLive() ? jobOwner.target(host, chain.getArg(0)) : null;
                var previous = backgroundCheck.get();
                backgroundCheck.set(target);
                try { return chain.proceed(); }
                finally { if (previous == null) backgroundCheck.remove(); else backgroundCheck.set(previous); }
            });
            for (var query : new Method[]{restrictJobs, allowOp}) {
                hook(group, query, chain -> {
                    var target = backgroundCheck.get();
                    if (target != null && target.app.uid() == (Integer) chain.getArg(0)
                            && target.app.pkg().equals(chain.getArg(1)) && target.allowed(host)) {
                        // BackgroundJobsController still checks both packages' native stopped state.
                        return query == allowOp;
                    }
                    return chain.proceed();
                });
            }
            hook(group, bucket, chain -> {
                var target = host.startupLive() ? jobOwner.target(host, chain.getThisObject()) : null;
                return target != null && target.allowed(host) ? EXEMPTED_INDEX : chain.proceed();
            });
            hook(group, canRunInDoze, chain -> {
                var target = host.startupLive() ? jobOwner.target(host, chain.getThisObject()) : null;
                return target != null && target.allowed(host) ? true : chain.proceed();
            });
            hook(group, overtime, chain -> {
                var previous = evaluatingPowerStop.get();
                evaluatingPowerStop.set(powerStop(chain.getArg(2)));
                try { return chain.proceed(); }
                finally { if (previous == null) evaluatingPowerStop.remove(); else evaluatingPowerStop.set(previous); }
            });
            hook(group, cancel, chain -> {
                if (Boolean.TRUE.equals(evaluatingPowerStop.get()) && host.startupLive()) {
                    var record = running.get(chain.getThisObject());
                    var target = record == null ? null : jobOwner.target(host, record);
                    if (target != null && target.allowed(host)) return null;
                }
                return chain.proceed();
            });
            hook(group, shouldStop, chain -> {
                Object result = chain.proceed();
                if (!powerStop(result) || !host.startupLive()) return result;
                var record = running.get(chain.getArg(0));
                var target = record == null ? null : jobOwner.target(host, record);
                return target != null && target.allowed(host) ? null : result;
            });
            for (var quotaMethod : new Method[]{withinQuota, withinEjQuota}) {
                hook(group, quotaMethod, chain -> {
                    var target = host.startupLive() ? jobOwner.target(host, chain.getArg(0)) : null;
                    return target != null && target.allowed(host) ? true : chain.proceed();
                });
            }
            hook(group, executionQuota, chain -> {
                var target = host.startupLive() ? jobOwner.target(host, chain.getArg(0)) : null;
                // The scheduler's execution watchdog and application constraints remain independent.
                return target != null && target.allowed(host) ? Long.MAX_VALUE : chain.proceed();
            });
            hook(group, read, chain -> {
                Object service = owner.get();
                if (service == null || !host.startupLive() || !Thread.holdsLock(lock.get(service))) return chain.proceed();
                Object record = chain.getThisObject();
                JobTarget target = jobOwner.target(host, record);
                if (target == null) return chain.proceed();
                if (!target.allowed(host)) return chain.proceed();
                boolean hadQuota = quota.getBoolean(record), notDozing = dozing.getBoolean(record);
                // Project only the scheduler's transient quota and doze inputs. The original
                // readiness and dispatch still check app constraints, stopped users and components.
                try {
                    quota.setBoolean(record, true);
                    dozing.setBoolean(record, true);
                    Object result = chain.proceed();
                    if (Boolean.TRUE.equals(result)) projected.put(record, target);
                    return result;
                } finally {
                    quota.setBoolean(record, hadQuota);
                    dozing.setBoolean(record, notDozing);
                }
            });
            hook(group, track, chain -> {
                Object result = chain.proceed();
                synchronized (lock.get(chain.getThisObject())) { request.accept(chain.getArg(0)); }
                return result;
            });
            hook(group, controller, chain -> {
                Object result = chain.proceed();
                if (host.startupLive() && chain.getArg(0) instanceof ArraySet<?> changed) {
                    synchronized (lock.get(chain.getThisObject())) {
                        for (Object record : changed) request.accept(record);
                    }
                }
                return result;
            });
            hook(group, execute, chain -> {
                Object service = owner.get();
                if (service == null || !Thread.holdsLock(lock.get(service))) return chain.proceed();
                Object record = chain.getArg(0);
                var target = jobOwner.target(host, record);
                var admitted = projected.remove(record);
                if (admitted != null && (target == null || !target.allowed(host))) {
                    updateJobBackground(service, record, controllers, bgController, refreshBackground);
                    refreshQuota.invoke(quotaOwner.get(service), SystemClock.elapsedRealtime(), 0, admitted.app.pkg());
                    if (!(Boolean) readCurrent.invoke(record)) return false;
                }
                return chain.proceed();
            });
            hook(group, started, chain -> {
                var record = running.get(chain.getThisObject());
                var target = record == null ? null : jobOwner.target(host, record);
                Object result = chain.proceed();
                if (target != null && target.allowed(host)) host.launchEvent("STARTUP_" + target.route + "_START_ACK");
                return result;
            });
            group.commit();
        }
        return uids -> {
            Object service = owner.get();
            if (service == null) return;
            try {
                synchronized (lock.get(service)) {
                    var changed = new ArraySet<>();
                    var affectedPackages = new HashSet<String>();
                    Consumer<Object> reconsider = record -> {
                        try {
                            affectedPackages.add((String) jobOwner.source.invoke(record));
                            updateJobBackground(service, record, controllers, bgController, refreshBackground);
                            changed.add(record);
                        } catch (ReflectiveOperationException | RuntimeException error) {
                            host.unavailable("STARTUP_JOB_UPDATE", error);
                        }
                    };
                    for (int uid : uids) byUid.invoke(jobs.get(service), uid, reconsider);
                    long now = SystemClock.elapsedRealtime();
                    for (String pkg : affectedPackages) refreshQuota.invoke(quotaOwner.get(service), now, 0, pkg);
                    changed.forEach(request);
                    if (!changed.isEmpty()) controller.invoke(service, changed);
                }
            } catch (ReflectiveOperationException | RuntimeException error) { host.unavailable("STARTUP_JOBS_REFRESH", error); }
        };
    }

    private static boolean powerStop(Object reason) {
        return "deep doze".equals(reason) || "battery saver".equals(reason);
    }

    private static void updateJobBackground(Object scheduler, Object record, Field controllers, Class<?> controller, Method refresh)
            throws ReflectiveOperationException {
        for (Object candidate : (List<?>) controllers.get(scheduler)) {
            if (!controller.isInstance(candidate)) continue;
            refresh.invoke(candidate, record, SystemClock.elapsedRealtime(), 0);
            break;
        }
    }

    static void installAlarmAdmission(Hooks module, ClassLoader loader, BackgroundHost host)
            throws ReflectiveOperationException {
        var service = target(loader, "alarm.AlarmManagerService");
        var tracker = target(loader, "alarm.AlarmManagerService$DeliveryTracker");
        var alarm = target(loader, "alarm.Alarm");
        var owner = field(tracker, "this$0", service);
        var uid = field(alarm, "uid", int.class);
        var creator = field(alarm, "creatorUid", int.class);
        var pkg = field(alarm, "packageName", String.class);
        var source = field(alarm, "sourcePackage", String.class);
        var operation = field(alarm, "operation", PendingIntent.class);
        var listener = field(alarm, "listener", type(loader, "android.app.IAlarmListener"));
        var death = field(service, "mListenerDeathRecipient", IBinder.DeathRecipient.class);
        var dispatch = method(tracker, "deliverLocked", void.class, alarm, long.class);
        var deliver = method(service, "deliverAlarmsLocked", void.class, ArrayList.class, long.class);
        if (!module.deoptimize(deliver)) throw new IllegalStateException("alarm admission dispatch");
        hook(module, dispatch, chain -> {
            if (!host.startupLive()) return chain.proceed();
            Object record = chain.getArg(0);
            if (operation.get(record) == null) {
                var app = alarmIdentity(host, record, uid, creator, pkg, source);
                var callback = (IInterface) listener.get(record);
                if (callback == null || app == null || !host.strictSignalsReady() || host.foreground(app.uid())
                        || host.startup.control.launch(Path.ALARM_ADMISSION, app, null, null, StartupControl.Origin.SELF_START)
                        != StartupControl.Mode.DENY) return chain.proceed();
                // The alarm is already out of the store. Match the native listener cleanup;
                // deliverAlarmsLocked balances the outstanding alarm count.
                var recipient = (IBinder.DeathRecipient) death.get(owner.get(chain.getThisObject()));
                if (recipient != null) try { callback.asBinder().unlinkToDeath(recipient, 0); }
                catch (java.util.NoSuchElementException ignored) { /* Listener already gone. */ }
                try { host.recordLaunch("ALARM", "BLOCKED_OFF", app.uid(), app.pkg(), app.uid(), null, null, -1); }
                catch (RuntimeException ignored) { /* Diagnostic only. */ }
                return null;
            }
            // The PendingIntent's creator need not be its destination. Pass the scheduler's
            // provenance to the resolved broadcast, service or activity, within this dispatch.
            var previous = alarmDispatch.get();
            String creatorPackage = (String) source.get(record);
            if (creatorPackage == null) alarmDispatch.remove();
            else alarmDispatch.set(new AlarmSource(uid.getInt(record), creator.getInt(record), creatorPackage));
            try { return chain.proceed(); }
            finally { if (previous == null) alarmDispatch.remove(); else alarmDispatch.set(previous); }
        });
        host.launchEvent("ALARM_ADMISSION_READY");
    }

    static Consumer<Set<Integer>> installAlarms(Hooks module, ClassLoader loader, BackgroundHost host)
            throws ReflectiveOperationException {
        Class<?> service = target(loader, "alarm.AlarmManagerService");
        Class<?> alarm = target(loader, "alarm.Alarm");
        Class<?> storeType = target(loader, "alarm.AlarmStore");
        Class<?> calculator = target(loader, "alarm.AlarmStore$AlarmDeliveryCalculator");
        Method calculate = method(calculator, "updateAlarmDelivery", boolean.class, alarm);
        Field lock = field(service, "mLock", Object.class);
        Field store = field(service, "mAlarmStore", storeType);
        Field uid = field(alarm, "uid", int.class);
        Field creator = field(alarm, "creatorUid", int.class);
        Field pkg = field(alarm, "packageName", String.class);
        Field source = field(alarm, "sourcePackage", String.class);
        Field pendingNonWakeup = field(service, "mPendingNonWakeupAlarms", ArrayList.class);
        Field lastDelivery = field(service, "mLastAlarmDeliveryTime", long.class);
        var injectorType = target(loader, "alarm.AlarmManagerService$Injector");
        var injector = field(service, "mInjector", injectorType);
        var nativeDriver = method(injectorType, "isAlarmDriverPresent", boolean.class);
        Method set = method(alarm, "setPolicyElapsed", boolean.class, int.class, long.class);
        Method onStart = method(service, "onStart", void.class);
        Method adjustStandby = method(service, "adjustDeliveryTimeBasedOnBucketLocked", boolean.class, alarm);
        Method adjustIdle = method(service, "adjustDeliveryTimeBasedOnDeviceIdle", boolean.class, alarm);
        Method adjustBattery = method(service, "adjustDeliveryTimeBasedOnBatterySaver", boolean.class, alarm);
        Method backgroundRestricted = method(service, "isBackgroundRestricted", boolean.class, alarm);
        Method sendDeferred = method(service, "sendPendingBackgroundAlarmsLocked", void.class, int.class, String.class);
        Method deliver = method(service, "deliverAlarmsLocked", void.class, ArrayList.class, long.class);
        Method due = method(service, "triggerAlarmsLocked", int.class, ArrayList.class, long.class);
        Method canDelay = method(service, "checkAllowNonWakeupDelayLocked", boolean.class, long.class);
        Method update = method(storeType, "updateAlarmDeliveries", boolean.class, calculator);
        Method reschedule = method(service, "rescheduleKernelAlarmsLocked", void.class);
        Method nextClock = method(service, "updateNextAlarmClockLocked", void.class);
        var owner = new AtomicReference<Object>();
        var projected = new WeakHashMap<Object, Integer>(); // alarm lock
        var policies = List.of(adjustStandby, adjustIdle, adjustBattery);
        int[] slots = {APP_STANDBY_POLICY_INDEX, DEVICE_IDLE_POLICY_INDEX, BATTERY_SAVER_POLICY_INDEX};
        for (var caller : List.of(due, deliver)) {
            if (!module.deoptimize(caller)) throw new IllegalStateException("alarm policy: " + caller.getName());
        }
        try (var group = module.group()) {
            hook(group, onStart, chain -> {
                owner.set(chain.getThisObject());
                return chain.proceed();
            });
            for (int i = 0; i < policies.size(); i++) {
                Method adjust = policies.get(i);
                int slot = slots[i];
                hook(group, adjust, chain -> {
                    Object record = chain.getArg(0);
                    var app = alarmIdentity(host, record, uid, creator, pkg, source);
                    if (!alarmAllowed(host, app)) return chain.proceed();
                    // The requester slot and the alarm's original time/window remain intact.
                    projected.put(record, app.uid());
                    return set.invoke(record, slot, 0L);
                });
            }
            hook(group, backgroundRestricted, chain -> {
                var app = alarmIdentity(host, chain.getArg(0), uid, creator, pkg, source);
                return alarmAllowed(host, app) ? false : chain.proceed();
            });
            hook(group, due, chain -> {
                Object result = chain.proceed();
                Object alarms = chain.getThisObject();
                long now = (Long) chain.getArg(1);
                if (!host.startupLive() || (Integer) result != 0 || !(Boolean) nativeDriver.invoke(injector.get(alarms))
                        || !(Boolean) canDelay.invoke(alarms, now)) return result;
                @SuppressWarnings("unchecked")
                var triggered = (ArrayList<Object>) chain.getArg(0);
                var ready = new ArrayList<>();
                for (Object record : triggered) {
                    if (alarmAllowed(host, alarmIdentity(host, record, uid, creator, pkg, source))) ready.add(record);
                }
                if (!ready.isEmpty()) {
                    // Remove these due records before the caller batches the remaining non-wakeup alarms.
                    // An exception after entering the native owner is an unknown result, not a retry.
                    try { deliverReadyAlarms(alarms, triggered, ready, now, deliver, lastDelivery); }
                    catch (ReflectiveOperationException | RuntimeException error) {
                        host.unavailable("STARTUP_ALARM_DISPATCH", error);
                    }
                }
                return result;
            });
            group.commit();
        }
        return uids -> {
            Object alarms = owner.get();
            if (alarms == null) return;
            try {
                synchronized (lock.get(alarms)) {
                    Object alarmStore = store.get(alarms);
                    if (alarmStore == null) return;
                    Object adjust = Proxy.newProxyInstance(calculator.getClassLoader(), new Class<?>[]{calculator},
                            (proxy, called, args) -> {
                                if (!called.equals(calculate)) throw new UnsupportedOperationException(called.getName());
                                 Object record = args[0];
                                 var app = alarmIdentity(host, record, uid, creator, pkg, source);
                                 Integer previous = projected.get(record);
                                 if ((previous == null || !uids.contains(previous)) && (app == null || !uids.contains(app.uid()))) return false;
                                 projected.remove(record);
                                 boolean changed = false;
                                 for (var policy : policies) changed |= (Boolean) policy.invoke(alarms, record);
                                 return changed;
                            });
                    if ((Boolean) update.invoke(alarmStore, adjust)) {
                        reschedule.invoke(alarms);
                        nextClock.invoke(alarms);
                    }
                    // These are original alarms held by user-forced background standby, not synthetic requests.
                    for (var app : host.startup.control.protectedApps()) {
                        if (uids.contains(app.uid()) && alarmAllowed(host, app)) sendDeferred.invoke(alarms, app.uid(), app.pkg());
                    }
                    @SuppressWarnings("unchecked")
                    var pending = (ArrayList<Object>) pendingNonWakeup.get(alarms);
                    var dueNow = new ArrayList<>();
                    for (Object record : pending) {
                        var app = alarmIdentity(host, record, uid, creator, pkg, source);
                        if (app != null && uids.contains(app.uid()) && alarmAllowed(host, app)) dueNow.add(record);
                    }
                    if (!dueNow.isEmpty() && (Boolean) nativeDriver.invoke(injector.get(alarms))) {
                        deliverReadyAlarms(alarms, pending, dueNow, SystemClock.elapsedRealtime(), deliver, lastDelivery);
                        reschedule.invoke(alarms);
                        nextClock.invoke(alarms);
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException error) {
                host.unavailable("STARTUP_ALARMS_REFRESH", error);
            }
        };
    }

    private static void deliverReadyAlarms(Object service, ArrayList<Object> batch, ArrayList<Object> ready,
            long now, Method deliver, Field lastDelivery) throws ReflectiveOperationException {
        long previous = lastDelivery.getLong(service);
        batch.removeAll(ready);
        try { deliver.invoke(service, ready, now); }
        finally {
            // This delivery did not flush the unrelated non-wakeup batch.
            lastDelivery.setLong(service, previous);
        }
    }

    private static boolean alarmAllowed(BackgroundHost host, StartupControl.Identity app) {
        return host.startupLive() && host.startup.control.protect(app, null, null);
    }

    private static StartupControl.Identity alarmIdentity(BackgroundHost host, Object alarm, Field uid,
            Field creator, Field pkg, Field source) throws IllegalAccessException {
        int owner = uid.getInt(alarm);
        String name = (String) pkg.get(alarm);
        return name != null && owner == creator.getInt(alarm) && name.equals(source.get(alarm))
                ? host.startup.control.identity(owner, name) : null;
    }
}
