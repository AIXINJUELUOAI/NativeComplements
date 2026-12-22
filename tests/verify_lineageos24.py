"""Static LineageOS 24.0 contract audit against the official local source tree.

This does not build or run LineageOS. It proves that the class/member shapes used by the
module exist in the pinned LineageOS 24.0 source, including the Kotlin property migrations
that differ from PixelOS.
"""
from __future__ import annotations

import json
import re
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT.parent / "域外源码库" / "LineageOS-24.0"
MANIFEST = ROOT.parent / "域外源码库" / "LineageOS-24.0-manifest"
PROVENANCE = ROOT / "tests" / "lineageos24-provenance.json"


def fail(message: str) -> None:
    raise AssertionError(message)


def text(relative: str) -> str:
    path = SOURCE / relative
    if path.is_file():
        return path.read_text(encoding="utf-8", errors="replace")
    for prefix in ("frameworks_base", "frameworks_libs_systemui", "Launcher3",
                   "packages_services/Telecomm", "packages_apps_ThemePicker",
                   "packages_apps_WallpaperPicker2", "frameworks_opt_telephony",
                   "packages_services_Telephony"):
        if relative.startswith(prefix + "/"):
            repo = SOURCE / prefix
            inner = relative[len(prefix) + 1:]
            try:
                return subprocess.check_output(
                    ["git", "-C", str(repo), "show", f"HEAD:{inner}"],
                    text=True, stderr=subprocess.DEVNULL,
                )
            except (OSError, subprocess.CalledProcessError):
                break
    fail(f"missing LineageOS source: {relative}")


def has(relative: str, pattern: str, label: str) -> None:
    if re.search(pattern, text(relative), re.MULTILINE | re.DOTALL) is None:
        fail(f"{label}: {relative} does not match /{pattern}/")


def has_not(relative: str, pattern: str, label: str) -> None:
    if re.search(pattern, text(relative), re.MULTILINE | re.DOTALL) is not None:
        fail(f"{label}: {relative} unexpectedly matches /{pattern}/")


def commit(relative: str) -> str:
    try:
        return subprocess.check_output(
            ["git", "-C", str(SOURCE / relative), "rev-parse", "HEAD"],
            text=True, stderr=subprocess.DEVNULL,
        ).strip()
    except (OSError, subprocess.CalledProcessError):
        return ""


def repo_head(key: str) -> str:
    if key == "manifest":
        try:
            return subprocess.check_output(
                ["git", "-C", str(MANIFEST), "rev-parse", "HEAD"],
                text=True, stderr=subprocess.DEVNULL,
            ).strip()
        except (OSError, subprocess.CalledProcessError):
            return ""
    return commit({
        "frameworks_base": "frameworks_base",
        "frameworks_native": "frameworks_native",
        "frameworks_libs_systemui": "frameworks_libs_systemui",
        "launcher3": "Launcher3",
        "telecomm": "packages_services/Telecomm",
        "telephony": "frameworks_opt_telephony",
        "telephony_app": "packages_services_Telephony",
        "themepicker": "packages_apps_ThemePicker",
        "wallpaperpicker2": "packages_apps_WallpaperPicker2",
        "settings": "packages_apps_Settings",
        "lineage_sdk": "lineage-sdk",
    }.get(key, key))


def verify_startup(wm: str) -> None:
    server = "frameworks_base/services/core/java/com/android/server"
    am = f"{server}/am"
    scheduler = "frameworks_base/apex/jobscheduler/service/java/com/android/server"
    contracts = {
        f"{wm}/ActivityTaskManagerService.java": (
            r"public boolean removeTask\(int taskId\).*?enforceCallingPermission\(REMOVE_TASKS.*?removeTask\(taskId,",
            r"boolean removeTask\(int taskId, @NonNull String reason\).*?removeTask\(task, reason\);",
            r"public void removeAllVisibleRecentTasks\(\).*?enforceCallingPermission\(REMOVE_TASKS.*?removeAllVisibleTasks\(",
            r"boolean isCallerRecents\(int callingUid\)", r"ActivityManagerInternal mAmInternal;",
        ),
        f"{wm}/RecentTasks.java": (
            r"void removeAllVisibleTasks\(int userId\).*?mTasks.remove\(i\);\s*notifyTaskRemoved\(task, true /\* wasTrimmed \*/, true /\* killProcess \*/\)",
            r"void restoreRecentTasksLocked\(int userId, SparseBooleanArray persistedTaskIds,"
            r"\s*TaskPersister.RecentTaskFiles taskFiles\).*?mTasks.addAll\(tasks\);",
            r"void notifyTaskAdded\(Task task\)", r"void remove\(Task task\).*?mTasks.remove\(task\);\s*notifyTaskRemoved\(task, false",
        ),
        f"{wm}/ActivityTaskSupervisor.java": (
            r"void removeTask\(Task task, boolean killProcess, boolean removeFromRecents, String reason,\s*"
            r"int callingUid, int callingPid, String callerActivityClassName\).*?"
            r"task.removeActivities\(reason, false /\* excludingTaskOverlay \*/\);\s*cleanUpRemovedTask\(",
            r"void onRecentTaskRemoved\(Task task, boolean wasTrimmed, boolean killProcess,\s*@Nullable Task replacingTask\)"
            r".*?removeTaskById\(task\.mTaskId, killProcess, false",
            r"void cleanUpRemovedTask\(Task task, boolean killProcess, boolean removeFromRecents\)"
            r".*?PooledLambda\.obtainMessage\(ActivityManagerInternal::cleanUpServices,\s*"
            r"mService\.mAmInternal, task\.mUserId, component, new Intent\(baseIntent\)\).*?if \(!killProcess",
        ),
        f"{wm}/Task.java": (
            r"int effectiveUid;", r"boolean inRecents;", r"int mUserId;", r"Intent getBaseIntent\(\)",
        ),
        f"{am}/ActivityManagerService.java": (
            r"final ActivityManagerGlobalLock mGlobalLock = ActivityManagerService.this;",
            r"void onBootPhase\(int phase\).*?phase == PHASE_THIRD_PARTY_APPS_CAN_START",
            r"void forceStopPackage\(final String packageName,.*?int userId,\s*int userRunningFlags, String reason\)"
            r".*?setPackageStoppedState\(packageName, true, user\).*?forceStopPackageLocked\(packageName, UserHandle.getAppId\(pkgUid\)",
            r"boolean forceStopPackageLocked\(String packageName, int appId,\s*boolean callerWillRestart, boolean purgeCache, boolean doit,\s*"
            r"boolean evenPersistent, boolean uninstalling, boolean packageStateStopped,\s*int userId, String reasonString\)",
            r"int getAppStartModeLOSP\(int uid, String packageName, int packageTargetSdk,\s*int callingPid,"
            r" boolean alwaysRestrict, boolean disabledOnly, boolean forcedStandby\)",
            r"public boolean isPendingTopUid\(int uid\)",
        ),
        f"{am}/CachedAppOptimizer.java": (
            r"void freezeAppAsyncLSP\(ProcessRecord app, @UptimeMillisLong long delayMillis\)\s*"
            r"\{\s*freezeAppAsyncInternalLSP\(app, delayMillis, false /\* force \*/\)",
            r"void forceFreezeAppAsyncLSP\(ProcessRecord app\)\s*\{\s*"
            r"freezeAppAsyncInternalLSP\(app, 0 /\* delayMillis \*/, true /\* force \*/\)",
            r"boolean unfreezeAppInternalLSP\(ProcessRecord app, @UnfreezeReason int reason,"
            r"\s*boolean force\).*?opt.isPendingFreeze\(\).*?opt.setPendingFreeze\(false\)",
            r"case SET_FROZEN_PROCESS_MSG:.*?synchronized \(mAm\).*?freezeProcess\(proc\)",
            r"void freezeProcess\(final ProcessRecord proc\).*?synchronized \(mProcLock\)"
            r".*?opt.isPendingFreeze\(\).*?opt.setPendingFreeze\(false\)",
        ),
        f"{am}/ActivityManagerShellCommand.java": (
            r"int runFreeze\(PrintWriter pw, boolean freeze\).*?boolean isSticky = false;"
            r".*?setFreezeSticky\(isSticky\).*?forceFreezeAppAsyncLSP\(proc\)",
        ),
        f"{am}/ActiveServices.java": (
            r"void cleanUpServices\(int userId, ComponentName component, Intent baseIntent\)"
            r".*?ServiceInfo.FLAG_STOP_WITH_TASK.*?stopServiceLocked\(sr, true, SERVICE_BIND_OOMADJ_POLICY_LEGACY\)",
            r"void stopServiceLocked\(ServiceRecord service, boolean enqueueOomAdj,\s*@ServiceBindingOomAdjPolicy int serviceBindingOomAdjPolicy\)",
            r"boolean scheduleServiceRestartLocked\(ServiceRecord r, boolean allowCancel\)",
            r"boolean scheduled = scheduleServiceRestartLocked\(sr,\s*true.*?if \(!scheduled\) \{\s*bringDownServiceLocked\(sr",
            r"void performServiceRestartLocked\(ServiceRecord r\)",
            r"void stopInBackgroundLocked\(int uid\)", r"void rescheduleDelayedStartsLocked\(\)",
            r"boolean isBgFgsRestrictionEnabled\(ServiceRecord r, int actualCallingUid\)",
            r"boolean appRestrictedAnyInBackground\(final int uid, final String packageName\)",
            r"void onFgsTimeout\(ServiceRecord sr\)", r"void onFgsCrashTimeout\(ServiceRecord sr\)",
            r"String bringUpServiceLocked\(ServiceRecord r, int intentFlags, boolean execInFg,\s*"
            r"boolean whileRestarting, boolean permissionsReviewRequired, boolean packageFrozen,"
            r"\s*boolean enqueueOomAdj, @ServiceBindingOomAdjPolicy int serviceBindingOomAdjPolicy\)",
        ),
        f"{am}/ContentProviderHelper.java": (
            r"HostingRecord.forContentProvider\(.*?callingUid, r != null \? r.processName : null,"
            r"\s*name, stable\);.*?proc = mService.startProcessLocked\("
            r".*?if \(proc == null\) \{[^}]*return null;",
            r"checkAssociationAndPermissionLocked\(r, cpi, callingUid, userId, !singleton,\s*name, startTime\);"
            r".*?if \(!mService.mUserController.isUserRunning\(userId, 0\)\) \{[^}]*return null;[^}]*\}"
            r".*?notifyComponentUsed\(.*?scheduleInstallProvider\(cpi\)",
        ),
        f"{am}/PendingIntentRecord.java": (
            r"int sendInner\(IApplicationThread caller, int code, Intent intent,.*?"
            r"case ActivityManager.INTENT_SENDER_SERVICE:\s*case ActivityManager.INTENT_SENDER_FOREGROUND_SERVICE:"
            r".*?startServiceInPackage\(uid, finalIntent, resolvedType,",
        ),
        f"{server}/notification/NotificationManagerService.java": (
            r"c.serviceInterface = NotificationListenerService.SERVICE_INTERFACE;"
            r".*?c.bindPermission = android.Manifest.permission.BIND_NOTIFICATION_LISTENER_SERVICE;",
        ),
        f"{server}/accounts/AccountManagerService.java": (
            r"boolean bindToAuthenticator\(String authenticatorType\).*?"
            r"mAuthenticatorCache.getServiceInfo\(\s*AuthenticatorDescription.newKey\(authenticatorType\), mAccounts.userId\);"
            r"\s*if \(authenticatorInfo == null\)\s*\{[^}]*return false;[^}]*\}"
            r".*?"
            r"intent.setAction\(AccountManager.ACTION_AUTHENTICATOR_INTENT\);\s*"
            r"intent.setComponent\(authenticatorInfo.componentName\);.*?"
            r"!mContext.bindServiceAsUser\(intent, this, Context.BindServiceFlags.of\(flags\),\s*"
            r"UserHandle.of\(mAccounts.userId\)\).*?return false;",
            r"if \(!bindToAuthenticator\(mAccountType\)\) \{.*?onError\(.*?\"bind failure\"",
        ),
        "frameworks_base/core/java/com/android/internal/infra/ServiceConnector.java": (
            r"boolean bindService\(@NonNull ServiceConnection serviceConnection\).*?"
            r"return mContext.bindService\(mIntent, Context.BIND_AUTO_CREATE \| mBindingFlags,",
            r"mHandler.post\(\(\) -> enqueueJobThread\(job\)\);.*?mQueue.offer\(job\).*?"
            r"else if \(!mBinding\).*?bindService\(mServiceConnection\).*?completeExceptionally\(job,",
        ),
        "frameworks_base/services/companion/java/com/android/server/companion/devicepresence/CompanionAppBinder.java": (
            r"boolean isPrimary = i == 0;.*?CompanionServiceConnector.newInstance\(.*?isPrimary\)",
            r"for \(CompanionServiceConnector serviceConnector : serviceConnectors\) \{\s*serviceConnector.connect\(\);",
        ),
        "frameworks_base/services/companion/java/com/android/server/companion/devicepresence/DevicePresenceProcessor.java": (
            r"case EVENT_BLE_APPEARED:\s*case EVENT_BT_CONNECTED:.*?"
            r"if \(association.shouldBindWhenPresent\(\)\) \{\s*bindApplicationIfNeeded\(",
            r"getPrimaryServiceConnector\(userId, packageName\).*?primaryServiceConnector.postOnDevicePresenceEvent\(event\)",
        ),
        "frameworks_base/services/companion/java/com/android/server/companion/actionrequest/ActionRequestProcessor.java": (
            r"getServiceConnectorForAssociation\(association\);\s*if \(connector != null\) \{\s*"
            r"connector.postOnActionRequested\(association, request\);",
            r"mDevicePresenceProcessor.bindApplicationIfNeeded\(\s*userId, packageName, association.isSelfManaged\(\)\);"
            r".*?mCompanionAppBinder.getPrimaryServiceConnector\(userId, packageName\);",
        ),
        f"{am}/ProcessList.java": (r"long killAppIfBgRestrictedAndCachedIdleLocked\(ProcessRecordInternal app, long nowElapsed\)",),
        f"{am}/psc/OomAdjuster.java": (
            r"boolean getFreezePolicy\(ProcessRecordInternal proc\)", r"void applyOomAdjLSP\(ProcessRecordInternal state,",
        ),
        f"{server}/power/PowerManagerService.java": (
            r"boolean setWakeLockDisabledStateLocked\(WakeLock wakeLock\).*?mLowPowerStandbyAllowlist"
            r".*?mGlobalForceDisableWakelocks.*?return wakeLock.setDisabled\(disabled\);",
        ),
        f"{server}/net/NetworkPolicyManagerService.java": (
            r"boolean isAllowlistedFromPowerSaveUL\(int uid, boolean deviceIdleMode\)",
            r"void setUidFirewallRulesUL\(int chain, SparseIntArray uidRules\)",
            r"void updateRulesForPowerRestrictionsUL\(int uid\)",
        ),
        f"{am}/psc/ServiceRecordInternal.java": (r"public final ComponentName instanceName;",),
        f"{am}/BroadcastProcessQueue.java": (
            r"long mForcedDelayedDurationMs;", r"long getRunnableAt\(\)", r"SomeArgs peekNextBroadcast\(\)",
        ),
        f"{am}/BroadcastQueueImpl.java": (
            r"void enqueueBroadcastLocked\(@NonNull BroadcastRecord r\)",
            r"Flags.deferOutgoingBroadcasts\(\) && isProcessFreezable\(r.callerApp\)"
            r".*?freezeAppAsyncImmediateLSP\(r.callerApp\)",
            r"void setDeliveryState\(@Nullable BroadcastProcessQueue queue,\s*@Nullable ProcessRecord app,"
            r" @NonNull BroadcastRecord r, int index,\s*@NonNull Object receiver, @DeliveryState int newDeliveryState,",
        ),
        f"{am}/BroadcastRecord.java": (
            r"final int realCallingUid;",
            r"final boolean alarm;", r"boolean isBlocked\(int index\)", r"int getDeliveryState\(int index\)",
        ),
        f"{am}/BroadcastFilter.java": (r"final ReceiverList receiverList;", r"final int owningUid;", r"final int owningUserId;"),
        f"{scheduler}/job/JobSchedulerService.java": (
            r"final JobHandler mHandler;", r"void startTrackingJobLocked\(JobStatus jobStatus, JobStatus lastJob\)",
            r"void onControllerStateChanged\(@Nullable ArraySet<JobStatus> changedJobs\)"
            r"\s*\{\s*if \(changedJobs == null\).*?MSG_CHECK_JOB",
            r"void onControllerStateChanged\(@Nullable ArraySet<JobStatus> changedJobs\)", r"void onRunJobNow\(JobStatus jobStatus\)"
            r".*?MSG_CHECK_INDIVIDUAL_JOB.*?isReadyToBeExecutedLocked\(js\).*?mPendingJobQueue.add\(js\)",
            r"boolean isReadyToBeExecutedLocked\(JobStatus job, boolean rejectActive\).*?mJobs.containsJob\(job\)"
            r".*?areUsersStartedLocked\(job\).*?checkIfRestricted\(job\).*?return isComponentUsable\(job\);",
        ),
        f"{scheduler}/job/JobConcurrencyManager.java": (
            r"void stopNonReadyActiveJobsLocked\(\).*?running.isReady\(\).*?cancelExecutingJobLocked\(",
            r"void stopUnexemptedJobsForDoze\(\).*?!executing.canRunInDoze\(\).*?cancelExecutingJobLocked\(",
            r"void stopOvertimeJobsLocked\(.*?String debugReason\).*?cancelExecutingJobLocked\(stopReason, internalReason, debugReason\)",
        ),
        f"{scheduler}/job/JobStore.java": (r"void forEachJobForSourceUid\(int sourceUid, Consumer<JobStatus> functor\)",),
        f"{scheduler}/job/controllers/BackgroundJobsController.java": (
            r"updateSingleJobRestrictionLocked\(JobStatus jobStatus, final long nowElapsed,\s*int activeState\)"
            r".*?final boolean canRun = !isStopped.*?areJobsRestricted\(",
        ),
        f"{scheduler}/job/controllers/JobStatus.java": (
            r"boolean mReadyWithinQuota;", r"boolean mReadyNotDozing;", r"String serviceProcessName;",
            r"boolean isReady\(int satisfiedConstraints\).*?mReadyNotRestrictedInBg.*?isConstraintsSatisfied\(satisfiedConstraints\)",
        ),
        f"{scheduler}/job/JobServiceContext.java": (
            r"boolean executeRunnableJob\(JobStatus job, @JobConcurrencyManager.WorkType int workType\)"
            r".*?job.shouldTreatAsUserInitiatedJob\(\).*?bindServiceAsUser\(",
            r"void handleStartedLocked\(boolean workOngoing\)", r"JobStatus mRunningJob;",
        ),
        f"{scheduler}/alarm/AlarmManagerService.java": (
            r"boolean adjustDeliveryTimeBasedOnDeviceIdle\(Alarm alarm\)",
            r"boolean adjustDeliveryTimeBasedOnBucketLocked\(Alarm alarm\)",
            r"boolean adjustDeliveryTimeBasedOnBatterySaver\(Alarm alarm\)",
            r"boolean isBackgroundRestricted\(Alarm alarm\)", r"void sendPendingBackgroundAlarmsLocked\(int uid, String packageName\)",
            r"void deliverAlarmsLocked\(ArrayList<Alarm> triggerList, long nowELAPSED\)"
            r".*?mDeliveryTracker.deliverLocked\(alarm, nowELAPSED\).*?decrementAlarmCount\(alarm.uid, 1\);",
        ),
        f"{scheduler}/alarm/AlarmStore.java": (r"boolean updateAlarmDeliveries\(AlarmDeliveryCalculator deliveryCalculator\)",),
        f"{server}/content/SyncManager.java": (
            r"new ComponentName\(mContext, SyncJobService.class\)\)\s*\.setExtras\(syncOperation.toJobInfoExtras\(\)\)",
            r"scheduleAsPackage\(ji, syncOperation.owningPackage,\s*syncOperation.target.userId,",
        ),
        f"{server}/content/SyncOperation.java": (
            r"SyncOperation createOneTimeSyncOperation\(\).*?new SyncOperation\(target, owningUid, owningPackage, reason, syncSource,"
            r"\s*mImmutableExtras, allowParallelSyncs, false, jobId /\* sourcePeriodicId \*/,",
        ),
        f"{am}/PhantomProcessList.java": (
            r"void trimPhantomProcessesIfNecessary\(\).*?synchronized \(mService.mProcLock\)\s*\{\s*synchronized \(mLock\)"
            r".*?proc.killLocked\(\"Trimming phantom processes\", true\)",
        ),
        f"{server}/inputmethod/InputMethodSettings.java": (
            r"void putSelectedInputMethod\(String imeId\).*?putString\(Settings.Secure.DEFAULT_INPUT_METHOD, imeId\);",
        ),
        f"{server}/inputmethod/InputMethodManagerService.java": (
            r"void setSelectedInputMethodAndSubtypeLocked\(InputMethodInfo imi, int subtypeIndex,"
            r"\s*boolean setSubtypeOnly, @UserIdInt int userId\)",
            r"settings.putSelectedInputMethod\(imi != null \? imi.getId\(\) : \"\"\);",
            r"queryIntentServices\(\s*new Intent\(InputMethod.SERVICE_INTERFACE\)",
            r"Manifest.permission.BIND_INPUT_METHOD.equals\(si.permission\)",
        ),
        "frameworks_base/core/res/AndroidManifest.xml": (
            r'<protected-broadcast android:name="android.intent.action.PACKAGE_UNSTOPPED" />',
        ),
        "Launcher3/quickstep/src/com/android/quickstep/views/RecentsDismissUtils.kt": (
            r"activityManagerWrapper.removeTask\(taskId\)", r"activityManagerWrapper.removeAllRecentTasks\(\)",
        ),
    }
    for path, patterns in contracts.items():
        source = text(path)
        for pattern in patterns:
            if re.search(pattern, source, re.MULTILINE | re.DOTALL) is None:
                fail(f"Startup ABI: {path} does not match /{pattern}/")

    # Release dex can omit these fields after inlining all their native uses.
    adapters = ROOT / "app/src/main/java/dev/local/sunwindowdemo/features/background"
    constants = (
        (f"{am}/ActiveServices.java", "StartupServiceRestartAccess.java", ("SERVICE_BIND_OOMADJ_POLICY_LEGACY",)),
        (f"{am}/BroadcastRecord.java", "BackgroundBootAccess.java", ("DELIVERY_DELIVERED",)),
        (f"{server}/SystemService.java", "BackgroundHost.java", ("PHASE_THIRD_PARTY_APPS_CAN_START",)),
        ("frameworks_base/core/java/android/app/ApplicationExitInfo.java", "StartupStopAccess.java", ("SUBREASON_STOP_APP",)),
        ("frameworks_base/core/java/android/app/ActivityManager.java", "BackgroundBindAccess.java",
         ("INTENT_SENDER_SERVICE", "INTENT_SENDER_FOREGROUND_SERVICE")),
        (f"{scheduler}/job/JobSchedulerService.java", "StartupScheduleAccess.java",
         ("EXEMPTED_INDEX", "MSG_CHECK_INDIVIDUAL_JOB")),
        (f"{scheduler}/alarm/Alarm.java", "StartupScheduleAccess.java",
         ("APP_STANDBY_POLICY_INDEX", "DEVICE_IDLE_POLICY_INDEX", "BATTERY_SAVER_POLICY_INDEX")),
    )
    for platform_file, adapter_file, names in constants:
        platform = text(platform_file)
        adapter = (adapters / adapter_file).read_text(encoding="utf-8")
        for name in names:
            declaration = rf"\bstatic final int {name}\s*=\s*(\d+);"
            native = re.search(declaration, platform)
            local = re.search(declaration, adapter)
            if native is None or local is None or native[1] != local[1]:
                fail(f"Startup ABI: {adapter_file} must use {name} from {platform_file} as a compile-time constant")


def main() -> None:
    if not SOURCE.is_dir():
        print(f"SKIP: LineageOS source not present at {SOURCE}")
        return
    data = json.loads(PROVENANCE.read_text(encoding="utf-8"))
    manifest_file = MANIFEST / "default.xml"
    if not manifest_file.is_file():
        fail("missing official LineageOS manifest checkout")
    manifest = ET.parse(manifest_file).getroot()
    default = manifest.find("default")
    aosp = manifest.find("./remote[@name='aosp']")
    if default is None or default.get("revision") != "refs/heads/lineage-24.0":
        fail("manifest is not pinned to lineage-24.0")
    if aosp is None or aosp.get("revision") != "refs/tags/android-17.0.0_r1":
        fail("unexpected AOSP baseline for lineage-24.0")
    projects = list(manifest.findall("project"))
    for include in manifest.findall("include"):
        projects.extend(ET.parse(MANIFEST / include.attrib["name"]).getroot().findall("project"))
    selected = {project.attrib["name"]: project for project in projects}
    for key, expected in data.items():
        if key in {"distribution", "source_root"}:
            continue
        if isinstance(expected, dict):
            if key != "manifest":
                repository = expected["repository"].removeprefix("https://github.com/").removesuffix(".git")
                project = selected.get(repository)
                if project is None or project.get("remote", default.get("remote")) != "github":
                    fail(f"{key} is not selected by the official manifest")
                revision = project.get("revision", default.get("revision"))
                if revision not in {expected["branch"], "refs/heads/" + expected["branch"]}:
                    fail(f"{key} revision differs from the manifest: {revision}")
            actual = repo_head(key)
            if not actual:
                fail(f"missing local checkout for {key}")
            if actual != expected["commit"]:
                fail(f"{key} commit changed: {actual} != {expected['commit']}")

    # Framework/task/transition/lifecycle shapes used by WindowEngine and SunWindowModule.
    wm = "frameworks_base/services/core/java/com/android/server/wm"
    has(f"{wm}/WindowManagerService.java",
        r"public static WindowManagerService main\(@NonNull final Context context,", "WMS.main 5-arg")
    has(f"{wm}/Task.java", r"void prepareSurfaces\(\)", "Task.prepareSurfaces")
    has(f"{wm}/Task.java", r"private void computeFreeformBounds\(", "Task.computeFreeformBounds")
    has(f"{wm}/Task.java", r"private void moveTaskToBackInner\(", "Task.moveTaskToBackInner")
    has(f"{wm}/Task.java", r"boolean isResizeable\(", "Task.isResizeable")
    has(f"{wm}/ActivityRecord.java", r"void setState\(State state, String reason\)", "ActivityRecord.setState")
    has(f"{wm}/ActivityRecord.java", r"static void activityResumedLocked\(", "ActivityRecord.activityResumedLocked")
    has(f"{wm}/ActivityRecord.java", r"boolean updateAndCheckVisibility\(", "ActivityRecord.updateAndCheckVisibility")
    has(f"{wm}/ActivityRecord.java", r"boolean shouldBeVisibleUnchecked\(", "ActivityRecord.shouldBeVisibleUnchecked")
    has(f"{wm}/TaskFragment.java", r"final boolean resumeTopActivity\(", "TaskFragment.resumeTopActivity")
    has(f"{wm}/TaskFragment.java", r"boolean shouldSleepActivities\(", "TaskFragment.shouldSleepActivities")
    has(f"{wm}/TaskFragment.java", r"boolean sleepIfPossible\(", "TaskFragment.sleepIfPossible")
    has(f"{wm}/WindowState.java", r"boolean finishDrawing\(", "WindowState.finishDrawing")
    has(f"{wm}/WindowState.java", r"boolean canReceiveTouchInput\(", "WindowState.canReceiveTouchInput")
    has(f"{wm}/WindowState.java", r"public boolean canReceiveKeys\(boolean", "WindowState.canReceiveKeys")
    has(f"{wm}/ActivityRecordInputSink.java",
        r"private InputWindowHandleWrapper getInputWindowHandleWrapper\(", "InputSink wrapper")
    has(f"{wm}/ActivityStarter.java",
        r"private @Nullable Task handleStartResult\(@NonNull ActivityRecord started,", "ActivityStarter.handleStartResult")
    has(f"{wm}/ActivityStarter.java",
        r"private int startActivityUnchecked\(final ActivityRecord r, ActivityRecord sourceRecord,", "ActivityStarter.startActivityUnchecked")
    has(f"{wm}/ActivityStarter.java", r"private ActivityRecord mSourceRecord;", "ActivityStarter.mSourceRecord")
    has(f"{wm}/ActivityStarter.java", r"private int mRealCallingUid;", "ActivityStarter.mRealCallingUid")
    has(f"{wm}/ActivityCallerState.java", r"public static final class CallerInfo", "ActivityCallerState.CallerInfo")

    # SystemUI paths changed from PixelOS synthetic callbacks to Kotlin receivers.
    ui = "frameworks_base/packages/SystemUI/src/com/android/systemui"
    has(f"{ui}/navigationbar/gestural/DisplayBackGestureHandler.kt",
        r"private val onInputEvent: \(InputEvent\) -> Unit", "LOS input callback")
    has(f"{ui}/navigationbar/gestural/EdgeBackGestureHandler.java",
        r"onInputEvent\(ev\);", "LOS edge callback dispatch")
    has(f"{ui}/navigationbar/gestural/EdgeBackGestureHandler.java",
        r"private void cancelGesture\(MotionEvent ev\)", "LOS edge cancelGesture")
    has(f"{ui}/navigationbar/gestural/EdgeBackGestureHandler.java",
        r"mDisplayBackGestureHandlerFactory\.create\([^;]*?\(ev\) -> \{", "LOS edge lambda construction")
    has(f"{ui}/navigationbar/gestural/EdgeBackGestureHandler.java",
        r"return Unit\.INSTANCE;", "LOS edge Kotlin Unit return")
    has(f"{ui}/navigationbar/gestural/DisplayBackGestureHandler.kt",
        r"private val inputMonitorCompat = InputMonitorCompat", "LOS edge input monitor")
    has(f"{ui}/navigationbar/gestural/DisplayBackGestureHandler.kt",
        r"override fun pilferPointers\(\) = inputMonitorCompat\.pilferPointers\(\)",
        "LOS edge pilfer")
    has("frameworks_base/packages/SystemUI/shared/src/com/android/systemui/shared/system/InputMonitorCompat.java",
        r"private final InputMonitor mInputMonitor", "LOS shared input monitor")
    has("frameworks_base/core/java/android/view/InputMonitor.java",
        r"public void pilferPointers\(\)", "LOS native pilfer")
    has(f"{ui}/screenshot/ScreenshotWindow.kt", r"val window: PhoneWindow", "ScreenshotWindow getter")
    has(f"{ui}/screenshot/ScreenshotController.kt", r"override fun handleScreenshot\(", "ScreenshotController.handleScreenshot")
    has(f"{ui}/statusbar/phone/StatusBarNotificationActivityStarter.java",
        r"private int sendPendingIntent\(\s*PendingIntent intent, Intent fillInIntent, Bundle options, NotificationEntry entry\)",
        "LOS sendPendingIntent")
    has(f"{ui}/statusbar/NotificationListener.java",
        r"public void onNotificationPosted\(", "NotificationListener.posted")
    has(f"{ui}/statusbar/NotificationListener.java",
        r"public void onNotificationRemoved\(", "NotificationListener.removed")
    has(f"{ui}/statusbar/notification/collection/NotificationEntry.java",
        r"public StatusBarNotification getSbn\(\)", "LOS NotificationEntry.getSbn")
    has(f"{ui}/statusbar/pipeline/mobile/ui/binder/MobileIconBinder.kt",
        r"fun bind\(\s*view: ViewGroup,\s*viewModel: LocationBasedMobileViewModel,"
        r"\s*@StatusBarIconView\.VisibleState initialVisibilityState: Int = STATE_HIDDEN,"
        r"\s*logger: MobileViewLogger,\s*\): ModernStatusBarViewBinding",
        "LOS MobileIconBinder.bind exact")
    has(f"{ui}/statusbar/pipeline/mobile/ui/binder/MobileIconBinder.kt",
        r"mobile_signal", "LOS mobile signal view id")
    has(f"{ui}/statusbar/pipeline/mobile/ui/binder/MobileIconBinder.kt",
        r"iconView\.setImageDrawable\(mobileDrawable\)", "LOS mobile drawable attach")
    has(f"{ui}/statusbar/pipeline/mobile/ui/binder/MobileIconBinder.kt",
        r"mobileDrawable\.level = packedSignalDrawableState", "LOS mobile drawable level")
    has(f"{ui}/statusbar/pipeline/mobile/ui/model/DualSim.kt",
        r"data class DualSim", "LOS DualSim")
    has(f"{ui}/shade/data/repository/ShadeConfigRepository.kt",
        r"val legacyUseSplitShade: Flow<Boolean>", "LOS shade flow")
    has(f"{ui}/statusbar/policy/SplitShadeStateControllerImpl.kt",
        r"override fun shouldUseSplitNotificationShade\(", "LOS split-shade controller")
    has(f"{ui}/shade/NotificationPanelViewController.java",
        r"private final SplitShadeStateController mSplitShadeStateController",
        "LOS panel split-shade interface field")
    has(f"{ui}/navigationbar/views/NavigationBar.java",
        r"private WindowManager.LayoutParams getBarLayoutParamsForRotation\(", "LOS navbar layout")
    has(f"{ui}/navigationbar/views/NavigationBar.java", r"private int mNavBarMode", "LOS navbar mode")
    has(f"{ui}/navigationbar/views/NavigationBar.java", r"private final Context mContext", "LOS navbar context")
    has(f"{ui}/navigationbar/views/NavigationBar.java",
        r"private final NavigationBarTransitions mNavigationBarTransitions", "LOS navbar transitions field")
    has(f"{ui}/navigationbar/views/NavigationBar.java",
        r"private void repositionNavigationBar\(int", "LOS navbar reposition")
    has(f"{ui}/navigationbar/views/NavigationBarTransitions.java",
        r"class NavigationBarTransitions extends BarTransitions", "LOS navbar transitions")
    has("frameworks_base/telephony/java/android/telephony/TelephonyManager.java",
        r"public void registerTelephonyCallback\(\s*@NonNull @CallbackExecutor Executor executor,"
        r"\s*@NonNull TelephonyCallback callback\)", "LOS TelephonyManager.registerTelephonyCallback")
    has("frameworks_base/core/java/android/widget/ImageView.java",
        r"public void setImageDrawable\(@Nullable Drawable drawable\)", "LOS ImageView.setImageDrawable")
    has("frameworks_base/graphics/java/android/graphics/drawable/Drawable.java",
        r"public final boolean setLevel\(@IntRange\(from=0,to=10000\) int level\)", "LOS Drawable.setLevel")

    # Remaining SystemUI/launcher adapters used by status bar, rotation and recording tile.
    has(f"{ui}/statusbar/phone/PhoneStatusBarView.java",
        r"private void updateStatusBarHeight\(\)", "LOS status bar height")
    has(f"{ui}/statusbar/StatusBarIconView.java",
        r"private boolean updateDrawable\(boolean withClear\)", "LOS status icon drawable")
    has(f"{ui}/statusbar/StatusBarIconView.java",
        r"Drawable getIcon\(StatusBarIcon icon\)", "LOS status icon getter")
    has(f"{ui}/statusbar/StatusBarIconView.java",
        r"private boolean mShowsConversation", "LOS status icon conversation")
    has(f"{ui}/statusbar/StatusBarIconView.java",
        r"mOriginalStatusBarIconSize", "LOS status icon reference size")
    has(f"{ui}/statusbar/phone/KeyguardStatusBarView.java",
        r"public class KeyguardStatusBarView", "LOS keyguard status bar")
    has("frameworks_base/packages/SystemUI/shared/src/com/android/systemui/shared/rotation/RotationButtonController.java",
        r"setRotateSuggestionButtonState\(final boolean visible, final boolean force\)",
        "LOS rotation suggestion state")
    has("frameworks_base/packages/SystemUI/shared/src/com/android/systemui/shared/rotation/RotationButtonController.java",
        r"mCancelPendingRotationProposal", "LOS rotation cancellation")
    has("frameworks_base/packages/SystemUI/shared/src/com/android/systemui/shared/rotation/RotationButtonController.java",
        r"private RotationButton mRotationButton", "LOS rotation button interface")
    has("frameworks_base/packages/SystemUI/shared/src/com/android/systemui/shared/rotation/RotationButton.java",
        r"default View getCurrentView\(\)", "LOS rotation current view")
    has(f"{ui}/qs/tileimpl/QSFactoryImpl.java",
        r"public final QSTile createTile\(String tileSpec\)", "LOS QS createTile")
    has(f"{ui}/qs/tileimpl/QSTileImpl.java",
        r"public void setTileSpec\(String tileSpec\)", "LOS QS setTileSpec")
    has(f"{ui}/qs/tileimpl/QSTileImpl.java",
        r"public void click\(@Nullable Expandable expandable\)", "LOS QS click")
    has("frameworks_base/packages/SystemUI/animation/src/com/android/systemui/animation/Expandable.kt",
        r"class Expandable", "LOS Expandable")
    has("frameworks_base/libs/WindowManager/Shell/src/com/android/wm/shell/startingsurface/SplashscreenContentDrawer.java",
        r"private class SplashViewBuilder", "LOS splash builder")
    has("frameworks_base/libs/WindowManager/Shell/src/com/android/wm/shell/startingsurface/SplashscreenContentDrawer.java",
        r"private final SplashScreenWindowAttrs mTmpAttrs", "LOS splash attrs")
    has("frameworks_base/services/core/java/com/android/server/input/InputManagerService.java",
        r"final boolean filterInputEvent\(InputEvent event, int policyFlags\)", "LOS input filter")
    has("frameworks_base/services/core/java/com/android/server/input/InputManagerService.java",
        r"public void setInputFilter\(IInputFilter filter\)", "LOS input filter setter")
    has("frameworks_base/services/core/java/com/android/server/input/NativeInputManagerService.java",
        r"void setInputFilterEnabled\(boolean enable\)", "LOS native filter switch")
    has("frameworks_base/services/core/java/com/android/server/am/ActivityManagerService.java",
        r"void forceStopPackage\(final String packageName,", "LOS force stop")
    has(f"{wm}/ActivityRecord.java", r"boolean isFocusedActivityOnDisplay\(\)", "LOS focused activity")

    # Additional post-integration ABI shapes: Lifecycle/Doze/Compose shade/desktop sleep.
    has("Launcher3/src/com/android/launcher3/Launcher.java",
        r"public LauncherDragController getDragController\(\)", "LOS covariant Launcher drag controller")
    has("Launcher3/src/com/android/launcher3/dragndrop/LauncherDragController.java",
        r"class LauncherDragController extends DragController", "LOS LauncherDragController base")
    has(f"{ui}/doze/DozeMachine.java", r"private final DozeHost mDozeHost;", "LOS DozeMachine host interface")
    has(f"{ui}/doze/DozeMachine.java", r"private void transitionTo\(State requestedState, int pulseReason\)",
        "LOS DozeMachine transition")
    has(f"{ui}/doze/DozeMachine.java", r"public void requestState\(State requestedState\)",
        "LOS DozeMachine request")
    for state in ("DOZE_AOD", "DOZE_AOD_PAUSING", "DOZE_AOD_PAUSED"):
        has(f"{ui}/doze/DozeMachine.java", rf"\b{state}\b", f"LOS doze state {state}")
    has(f"{ui}/doze/DozeService.java", r"private DozeMachine mDozeMachine;", "LOS DozeService machine")
    has(f"{ui}/doze/DozeService.java", r"public void onCreate\(\)", "LOS DozeService create")
    has(f"{ui}/doze/DozeService.java", r"public void onDestroy\(\)", "LOS DozeService destroy")
    has(f"{ui}/doze/DozeTriggers.java", r"private final DozeSensors mDozeSensors;", "LOS DozeTriggers sensors")
    has(f"{ui}/statusbar/phone/DozeServiceHost.java", r"private boolean mAlwaysOnSuppressed;",
        "LOS DozeServiceHost suppressed field")
    has(f"{ui}/statusbar/phone/DozeServiceHost.java", r"private final BatteryController mBatteryController;",
        "LOS DozeServiceHost battery field")
    has(f"{ui}/doze/DozeSensors.java", r"private final ProximitySensor mProximitySensor;",
        "LOS DozeSensors proximity")
    has(f"{ui}/util/sensors/ProximitySensorImpl.java", r"protected boolean mPaused;", "LOS proximity paused")
    has("frameworks_base/packages/SystemUI/pods/util/settings/src/api/UserSettingsProxy.kt",
        r"public fun getIntForUser\(name: String, default: Int, userHandle: Int\): Int",
        "LOS settings name-first")
    has(f"{ui}/shade/data/repository/ShadeConfigRepository.kt",
        r"val legacyUseSplitShade: Flow<Boolean>", "LOS shade getter flow")
    has(f"{ui}/common/ui/data/repository/ConfigurationRepository.kt",
        r"override val onConfigurationChange: Flow<Unit>", "LOS config change flow")
    for reader in ("QSColumnsRepository", "QuickQuickSettingsRowRepository"):
        has(f"{ui}/qs/panels/data/repository/{reader}.kt",
            r"constructor\(\s*@ShadeDisplayAware private val resources: Resources,\s*"
            r"@ShadeDisplayAware configurationRepository: ConfigurationRepository,",
            f"LOS {reader} interface constructor")
    for layout in ("QuickQuickSettingsLayout", "QuickSettingsLayout"):
        has(f"{ui}/qs/composefragment/QSFragmentCompose.kt",
            rf"fun {layout}\(\s*brightness: @Composable \(\) -> Unit,\s*tiles: @Composable \(\) -> Unit,"
            r"\s*media: @Composable \(\) -> Unit,\s*mediaInRow: Boolean,",
            f"LOS {layout} three native slots")
    has(f"{ui}/qs/composefragment/QSFragmentCompose.kt",
        r"private fun rememberQsBrightnessSettings\(\): QsBrightnessSettings.*"
        r"private data class QsBrightnessSettings\(\s*val sliderAtTop: Boolean,\s*val showSlider: Int,",
        "LOS Compose brightness slot settings")
    ime = "frameworks_base/services/core/java/com/android/server/inputmethod"
    has(f"{ime}/InputMethodManagerService.java",
        r"private int getInputMethodNavButtonFlagsLocked\(@NonNull UserData userData\)",
        "LOS IME navigation owner")
    has(f"{ime}/InputMethodManagerService.java",
        r"curIme\.onNavButtonFlagsChanged\(getInputMethodNavButtonFlagsLocked\(userData\)\)",
        "LOS IME navigation flags refresh")
    has(f"{ui}/navigationbar/NavigationModeController.java",
        r"Secure\.NAVIGATION_MODE,\s*String\.valueOf\(mode\)", "LOS real IME navigation mode")
    compose = "frameworks_base/packages/SystemUI/compose"
    has(f"{compose}/core/src/com/android/compose/PlatformSlider.kt",
        r"object PlatformSliderDefaults\s*\{.*fun defaultPlatformSliderColors\(\): PlatformSliderColors",
        "LOS Compose platform color factory owner")
    has(f"{compose}/features/src/com/android/systemui/volume/panel/component/volume/ui/composable/VolumeSlider.kt",
        r"fun VolumeSlider\(\s*state: SliderState,.*showLabel: Boolean = true,\s*"
        r"dimensions: VolumeSliderDimensions = VolumeSliderDimensions\.Defaults,\s*materialSliderColors: SliderColors",
        "LOS volume slider source defaults")

    # Launcher taskbar and quickstep shapes used by the optional immersive/cover paths.
    has("Launcher3/quickstep/src/com/android/launcher3/taskbar/TaskbarInsetsController.kt",
        r"class TaskbarInsetsController\(val context: TaskbarActivityContext\)", "LOS taskbar controller")
    has("Launcher3/quickstep/src/com/android/launcher3/taskbar/TaskbarInsetsController.kt",
        r"private fun setProviderInsets\(provider: InsetsFrameProvider, gravity: Int, endRotation: Int\)",
        "LOS taskbar provider")
    has("Launcher3/quickstep/src/com/android/launcher3/taskbar/TaskbarInsetsController.kt",
        r"fun onTaskbarOrBubblebarWindowHeightOrInsetsChanged\(\)", "LOS taskbar refresh")
    has("Launcher3/quickstep/src/com/android/launcher3/taskbar/TaskbarActivityContext.java",
        r"private final TaskbarDragLayer mDragLayer;", "LOS taskbar drag layer")
    has("Launcher3/quickstep/src/com/android/launcher3/taskbar/TaskbarActivityContext.java",
        r"private final TaskbarControllers mControllers;", "LOS taskbar controllers")
    has("Launcher3/quickstep/src/com/android/launcher3/taskbar/TaskbarActivityContext.java",
        r"private final WindowManager mWindowManager;", "LOS taskbar window manager")
    has("Launcher3/quickstep/src/com/android/launcher3/taskbar/TaskbarActivityContext.java",
        r"private WindowManager.LayoutParams mWindowLayoutParams;", "LOS taskbar layout params")
    has("Launcher3/quickstep/src/com/android/launcher3/taskbar/TaskbarActivityContext.java",
        r"private boolean mIsDestroyed = false;", "LOS taskbar destroyed")
    has("Launcher3/quickstep/src/com/android/launcher3/taskbar/TaskbarActivityContext.java",
        r"public boolean isGestureNav\(\)", "LOS taskbar gesture mode")
    has("Launcher3/quickstep/src/com/android/launcher3/taskbar/TaskbarControllers.java",
        r"public final NavbarButtonsViewController navbarButtonsViewController;", "LOS taskbar nav buttons")
    has("Launcher3/quickstep/src/com/android/launcher3/taskbar/NavbarButtonsViewController.java",
        r"private TaskbarTransitions mTaskbarTransitions;", "LOS taskbar transitions owner")
    has("Launcher3/quickstep/src/com/android/launcher3/taskbar/TaskbarDragLayer.java",
        r"private final TaskbarBackgroundRenderer mBackgroundRenderer;", "LOS taskbar renderer")
    has("Launcher3/quickstep/src/com/android/launcher3/taskbar/TaskbarTransitions.java",
        r"class TaskbarTransitions extends BarTransitions", "LOS taskbar transitions base")
    has("Launcher3/quickstep/src/com/android/quickstep/LauncherBackAnimationController.java",
        r"private RemoteAnimationTarget mBackTarget;", "LOS back target")
    has("Launcher3/quickstep/src/com/android/quickstep/LauncherBackAnimationController.java",
        r"private final QuickstepLauncher mLauncher;", "LOS back launcher")
    has("Launcher3/quickstep/src/com/android/quickstep/LauncherBackAnimationController.java",
        r"private final Rect mStartRect = new Rect\(\);", "LOS back start rect")
    has("Launcher3/quickstep/src/com/android/quickstep/LauncherBackAnimationController.java",
        r"private void applyTransform\(RectF targetRect, float cornerRadius\)", "LOS back transform")
    has("Launcher3/quickstep/src/com/android/quickstep/LauncherBackAnimationController.java",
        r"private void onCancelFinished\(\)", "LOS back cancel finish")
    has("frameworks_base/core/java/android/view/RemoteAnimationTarget.java",
        r"public final int taskId;", "LOS back task id")
    has("frameworks_base/core/java/android/view/RemoteAnimationTarget.java",
        r"public final SurfaceControl leash;", "LOS back leash")
    has("Launcher3/quickstep/src/com/android/quickstep/SwipeUpAnimationLogic.java",
        r"public void updateDisplacement\(float displacement\)", "LOS swipe displacement")
    has("Launcher3/quickstep/src/com/android/quickstep/AbsSwipeUpHandler.java",
        r"private GestureEndTarget calculateEndTarget\(", "LOS swipe target")
    has("Launcher3/quickstep/src/com/android/quickstep/AbsSwipeUpHandler.java",
        r"protected void performHapticFeedback\(\)", "LOS swipe haptic")
    has("Launcher3/quickstep/src/com/android/quickstep/RemoteTargetGluer.java",
        r"public TaskViewSimulator getTaskViewSimulator\(\)", "LOS swipe simulator")
    has("Launcher3/quickstep/src/com/android/quickstep/RemoteTargetGluer.java",
        r"public TransformParams getTransformParams\(\)", "LOS swipe params")
    has("Launcher3/quickstep/src/com/android/quickstep/util/TaskViewSimulator.java",
        r"public RectF getCurrentCropRect\(\)", "LOS swipe surface crop")
    has("Launcher3/quickstep/src/com/android/quickstep/util/TaskViewSimulator.java",
        r"public Matrix getCurrentMatrix\(\)", "LOS swipe surface matrix")
    has("Launcher3/quickstep/src/com/android/quickstep/util/TaskViewSimulator.java",
        r"public float getCurrentCornerRadius\(\)", "LOS swipe radius")
    has("frameworks_base/core/java/android/view/Display.java",
        r"public boolean getDisplayInfo\(DisplayInfo outDisplayInfo\)", "LOS raw display info")
    for dimension in ("Width", "Height"):
        has("frameworks_base/core/java/android/view/DisplayInfo.java",
            rf"public int logical{dimension};", f"LOS raw logical {dimension.lower()}")
    has("Launcher3/quickstep/src/com/android/quickstep/RecentsAnimationDeviceState.java",
        r"public NavBarPosition getNavBarPosition\(\)", "LOS native navigation axis")
    for edge, rotation in (("Left", 270), ("Right", 90)):
        has("Launcher3/quickstep/src/com/android/quickstep/util/NavBarPosition.kt",
            rf"val is{edge}Edge: Boolean\s+get\(\) = mode != NO_BUTTON && "
            rf"displayRotation == Surface\.ROTATION_{rotation} && !isLargeScreen",
            f"LOS boolean JVM getter is{edge}Edge")
    has("Launcher3/quickstep/src/com/android/quickstep/LauncherSwipeHandlerV2.java",
        r"private View findWorkspaceView\(List<IBinder> launchCookies, TaskView sourceTaskView\)",
        "LOS swipe workspace view")
    has("Launcher3/quickstep/src/com/android/quickstep/AbsSwipeUpHandler.java",
        r"private void invalidateHandler\(\)", "LOS swipe invalidate")
    has("Launcher3/quickstep/src/com/android/quickstep/AbsSwipeUpHandler.java",
        r"private void invalidateHandlerWithLauncher\(\)", "LOS swipe launcher invalidate")
    has("Launcher3/quickstep/src/com/android/quickstep/views/RecentsView.java",
        r"protected void applyLoadPlan\(List<GroupTask> taskGroups, int taskListChangeId\)",
        "LOS recents load plan")
    has("Launcher3/quickstep/src/com/android/quickstep/views/RecentsView.java",
        r"public void reloadIfNeeded\(\)", "LOS recents reload")
    has("Launcher3/quickstep/src/com/android/quickstep/views/RecentsView.java",
        r"private int mAppliedTaskListChangeId = -1;", "LOS recents change id")

    # Desktop double-tap sleep and the exact launcher child geometry.
    has("Launcher3/src/com/android/launcher3/touch/WorkspaceTouchListener.java",
        r"private final Launcher mLauncher;", "LOS desktop launcher field")
    has("Launcher3/src/com/android/launcher3/touch/WorkspaceTouchListener.java",
        r"private final Workspace<\?> mWorkspace;", "LOS desktop workspace field")
    has("Launcher3/src/com/android/launcher3/touch/WorkspaceTouchListener.java",
        r"public boolean onTouch\(View view, MotionEvent ev\)", "LOS desktop touch entry")
    has("Launcher3/src/com/android/launcher3/PagedView.java", r"public boolean isPageInTransition\(\)",
        "LOS paged transition")
    has("Launcher3/src/com/android/launcher3/PagedView.java", r"public boolean isHandlingTouch\(\)",
        "LOS paged handling")
    has("Launcher3/src/com/android/launcher3/PagedView.java", r"public View getPageAt\(int index\)",
        "LOS paged page access")
    has("Launcher3/src/com/android/launcher3/CellLayout.java", r"public void pointToCellExact\(int x, int y, int\[\] result\)",
        "LOS cell mapping")
    has("Launcher3/src/com/android/launcher3/CellLayout.java", r"public boolean isOccupied\(int x, int y\)",
        "LOS cell occupancy")
    has("Launcher3/src/com/android/launcher3/CellLayout.java",
        r"public void cellToRect\(int cellX, int cellY, int cellHSpan, int cellVSpan, Rect resultRect\)",
        "LOS cell geometry")
    has("Launcher3/src/com/android/launcher3/Workspace.java", r"private boolean mIsSwitchingState = false;",
        "LOS workspace switch flag")
    has("Launcher3/src/com/android/launcher3/Workspace.java", r"private boolean mOverlayShown = false;",
        "LOS workspace overlay flag")
    has("Launcher3/src/com/android/launcher3/AbstractFloatingView.java",
        r"public static AbstractFloatingView getTopOpenView\(ActivityContext activity\)",
        "LOS floating view probe")
    has("Launcher3/src/com/android/launcher3/Launcher.java",
        r"public LauncherDragController getDragController\(\)", "LOS desktop drag owner")
    has("Launcher3/src/com/android/launcher3/dragndrop/DragController.java",
        r"public boolean isDragging\(\)", "LOS drag state")

    # Icon animation probe and package refresh.
    has("Launcher3/src/com/android/launcher3/views/FloatingIconView.java",
        r"private IconLoadResult mIconLoadResult;", "LOS floating icon result")
    has("Launcher3/src/com/android/launcher3/views/FloatingIconView.java",
        r"private ClipIconView mClipIconView;", "LOS floating clip view")
    has("Launcher3/src/com/android/launcher3/views/FloatingIconView.java",
        r"private void setIcon\(@Nullable Drawable drawable, @Nullable Drawable badge,", "LOS floating setIcon")
    has("Launcher3/src/com/android/launcher3/views/ClipIconView.java",
        r"private @Nullable Drawable mForeground;", "LOS clip foreground")
    has("Launcher3/src/com/android/launcher3/views/ClipIconView.java",
        r"private @Nullable Drawable mBackground;", "LOS clip background")
    has("Launcher3/src/com/android/launcher3/views/FloatingIconView.java",
        r"final ItemInfo itemInfo;", "LOS icon load item info")
    has("Launcher3/src/com/android/launcher3/views/FloatingIconView.java",
        r"final boolean isThemed;", "LOS icon load theme flag")
    has("Launcher3/src/com/android/launcher3/LauncherModel.kt", r"fun newModelCallbacks\(\)",
        "LOS model callbacks")
    has("Launcher3/src/com/android/launcher3/model/ModelLauncherCallbacks.kt",
        r"override fun onPackageChanged\(packageName: String, user: UserHandle\)",
        "LOS package changed callback")

    # Rotation suggestion uses the RotationButton interface, not a narrowed key view.
    has("frameworks_base/packages/SystemUI/shared/src/com/android/systemui/shared/rotation/RotationButton.java",
        r"default boolean hide\(\)", "LOS rotation hide")
    has("frameworks_base/packages/SystemUI/shared/src/com/android/systemui/shared/rotation/RotationButtonController.java",
        r"private final Handler mUiHandler;", "LOS rotation handler")
    has("frameworks_base/packages/SystemUI/shared/src/com/android/systemui/shared/rotation/RotationButtonController.java",
        r"private boolean mPendingRotationSuggestion;", "LOS rotation pending")

    # Undim suggestion and notification listener.
    power = "frameworks_base/services/core/java/com/android/server/power"
    has(f"{power}/PowerManagerService.java",
        r"private boolean userActivityNoUpdateLocked\(final PowerGroup powerGroup, long eventTime,",
        "LOS power activity entry")
    has(f"{power}/PowerManagerService.java", r"private final Context mContext;", "LOS power context")
    has(f"{power}/PowerGroup.java", r"int getWakefulnessLocked\(\)", "LOS power group wakefulness")
    has(f"{power}/PowerGroup.java", r"int getGroupId\(\)", "LOS power group id")
    has(f"{power}/PowerGroup.java", r"public boolean isPolicyDimLocked\(\)", "LOS power group dim")
    has(f"{ui}/statusbar/NotificationListener.java",
        r"public void onNotificationPosted\(final StatusBarNotification sbn,", "LOS notification posted")
    has(f"{ui}/statusbar/NotificationListener.java",
        r"public void onNotificationRemoved\(StatusBarNotification sbn, RankingMap rankingMap,",
        "LOS notification removed")

    # Root back and linked-window server entry points.
    has(f"{wm}/ActivityClientController.java",
        r"public void onBackPressed\(IBinder token, IRequestFinishCallback callback\)",
        "LOS back press entry")
    has(f"{wm}/ActivityClientController.java",
        r"public boolean finishActivity\(IBinder token, int resultCode, Intent resultData,",
        "LOS finish activity entry")
    has(f"{wm}/WindowState.java", r"OnBackInvokedCallbackInfo getOnBackInvokedCallbackInfo\(\)",
        "LOS back callback info")
    has("frameworks_base/core/java/android/window/OnBackInvokedCallbackInfo.java",
        r"public final class OnBackInvokedCallbackInfo", "LOS back callback class")
    has(f"{wm}/ActivityTaskManagerService.java", r"private RecentTasks mRecentTasks;", "LOS recent tasks field")
    has(f"{wm}/RecentTasks.java", r"private boolean isRecentTasksLoaded\(int userId\)", "LOS recent loaded flag")
    has(f"{wm}/ActivityRecord.java", r"final ComponentName mActivityComponent;", "LOS activity component")
    has("frameworks_base/core/java/android/view/Choreographer.java",
        r"public static Choreographer getSfInstance\(\)", "LOS SF choreographer")
    has("frameworks_base/core/java/android/view/Choreographer.java",
        r"public void postVsyncCallback\(@NonNull VsyncCallback callback\)", "LOS vsync callback")
    has("frameworks_base/core/java/android/view/Choreographer.java",
        r"public long getFrameTimeNanos\(\)", "LOS frame time")
    has("frameworks_base/core/java/android/view/Choreographer.java",
        r"public FrameTimeline getPreferredFrameTimeline\(\)", "LOS frame timeline")
    has(f"{wm}/Task.java", r"mLastSurfaceSize", "LOS task surface size")
    has(f"{wm}/Task.java", r"mLastTimeMoved", "LOS task move time")
    has(f"{wm}/WindowState.java", r"mLastReportedConfiguration", "LOS window reported config")
    has(f"{wm}/WindowState.java", r"getMergedConfiguration\(", "LOS merged configuration")
    has(f"{wm}/DisplayPolicy.java", r"mTopFullscreenOpaqueWindowState", "LOS top fullscreen")
    has(f"{wm}/WindowManagerService.java", r"mHidingNonSystemOverlayWindows", "LOS overlay hide list")
    has(f"{wm}/WindowManagerService.java",
        r"public int addWindow\(Session session, IWindow client, LayoutParams attrs,", "LOS addWindow int")
    has("frameworks_base/apex/jobscheduler/framework/java/android/os/PowerExemptionManager.java",
        r"public void addToTemporaryAllowList\(", "LOS temporary allow list")
    has("frameworks_base/apex/jobscheduler/framework/java/android/os/PowerExemptionManager.java",
        r"REASON_OTHER", "LOS allow-list reason")
    has("frameworks_base/core/java/android/view/ViewRootImpl.java",
        r"public BackgroundBlurDrawable createBackgroundBlurDrawable\(\)", "LOS blur drawable")
    has("frameworks_base/core/java/com/android/internal/graphics/drawable/BackgroundBlurDrawable.java",
        r"public void setBlurRadius\(int blurRadius\)", "LOS blur radius")
    has("frameworks_base/core/java/com/android/internal/graphics/drawable/BackgroundBlurDrawable.java",
        r"public void setCornerRadius\(float cornerRadius\)", "LOS blur corner")
    has("frameworks_base/core/java/com/android/internal/graphics/drawable/BackgroundBlurDrawable.java",
        r"public void setColor\(@ColorInt int color\)", "LOS blur color")
    has("frameworks_base/core/java/android/view/WindowManager.java",
        r"public void setTrustedOverlay\(\)", "LOS trusted overlay")

    # Background management hooks against AM/WM/Power shapes.
    verify_startup(wm)
    has("frameworks_base/services/core/java/com/android/server/am/ActivityManagerService.java",
        r"public void systemReady\(final Runnable goingCallback, @NonNull TimingsTraceAndSlog t\)",
        "LOS AMS ready")
    has("frameworks_base/services/core/java/com/android/server/am/ActivityManagerService.java",
        r"final void updateOomAdjLocked\(@OomAdjReason int oomAdjReason\)", "LOS AMS oom entry")
    has("frameworks_base/services/core/java/com/android/server/am/ActivityManagerService.java",
        r"final Context mContext;", "LOS AMS context")
    has("frameworks_base/services/core/java/com/android/server/wm/MirrorActiveUids.java",
        r"void onUidActive\(int uid, int procState\)", "LOS mirror active")
    has("frameworks_base/services/core/java/com/android/server/wm/MirrorActiveUids.java",
        r"void onUidInactive\(int uid\)", "LOS mirror inactive")
    has("frameworks_base/services/core/java/com/android/server/wm/MirrorActiveUids.java",
        r"void onUidProcStateChanged\(int uid, int procState\)", "LOS mirror state")
    has("frameworks_base/services/core/java/com/android/server/wm/VisibleActivityProcessTracker.java",
        r"void onAnyActivityVisible\(WindowProcessController wpc\)", "LOS visible activity")
    has("frameworks_base/services/core/java/com/android/server/wm/VisibleActivityProcessTracker.java",
        r"void onAllActivitiesInvisible\(WindowProcessController wpc\)", "LOS invisible activity")
    has("frameworks_base/services/core/java/com/android/server/wm/VisibleActivityProcessTracker.java",
        r"CpuTimeRecord removeProcess\(WindowProcessController wpc\)", "LOS visible removal")
    has("frameworks_base/services/core/java/com/android/server/wm/WindowProcessController.java",
        r"final int mUid;", "LOS window process uid")
    has("frameworks_base/services/core/java/com/android/server/am/ProcessRecord.java",
        r"class ProcessRecord extends ProcessRecordInternal", "LOS process state controller")
    has("frameworks_base/services/core/java/com/android/server/am/ProcessRecord.java",
        r"volatile ApplicationInfo info;", "LOS process info")
    has("frameworks_base/services/core/java/com/android/server/am/ProcessRecord.java",
        r"final ProcessCachedOptimizerRecord mOptRecord;", "LOS process optimizer record")
    has("frameworks_base/services/core/java/com/android/server/am/ProcessRecord.java",
        r"public void killLocked\(\s*String reason,\s*String description,\s*@Reason int reasonCode,\s*@SubReason int subReason,\s*@Nullable ApplicationExitInfo\.AnrInfo anrInfo,\s*boolean noisy,\s*boolean asyncKPG\)",
        "LOS process kill")
    has("frameworks_base/services/core/java/com/android/server/am/psc/ProcessRecordInternal.java",
        r"public final String processName;", "LOS process name")
    has("frameworks_base/services/core/java/com/android/server/am/psc/ProcessRecordInternal.java",
        r"public final int uid;", "LOS process uid")
    has("frameworks_base/services/core/java/com/android/server/am/psc/ProcessRecordInternal.java",
        r"int getCurAdj\(\)", "LOS process adj getter")
    has("frameworks_base/services/core/java/com/android/server/am/psc/ProcessRecordInternal.java",
        r"void setCurAdj\(@OomAdjust int curAdj\)", "LOS process adj setter")
    has("frameworks_base/services/core/java/com/android/server/am/psc/ProcessRecordInternal.java",
        r"@ProcessState int getCurProcState\(\)", "LOS process state getter")
    has("frameworks_base/services/core/java/com/android/server/am/psc/ProcessRecordInternal.java",
        r"void setCurProcState\(@ProcessState int curProcState\)", "LOS process state setter")
    has("frameworks_base/services/core/java/com/android/server/am/psc/OomAdjuster.java",
        r"protected void applyOomAdjLSP\(ProcessRecordInternal state, boolean isBatchingOomAdj\)",
        "LOS oom apply")
    has("frameworks_base/services/core/java/com/android/server/am/psc/OomAdjuster.java",
        r"public static boolean getFreezePolicy\(ProcessRecordInternal proc\)", "LOS freeze policy")
    has("frameworks_base/services/core/java/com/android/server/am/psc/OomAdjuster.java",
        r"void onProcessFreezabilityChanged\(ProcessRecordInternal app, boolean freezePolicy,", "LOS freezability callback")
    has("frameworks_base/services/core/java/com/android/server/am/CachedAppOptimizer.java",
        r"public boolean useFreezer\(\)", "LOS freezer enabled")
    has("frameworks_base/services/core/java/com/android/server/am/CachedAppOptimizer.java",
        r"private void freezeAppAsyncLSP\(ProcessRecord app, @UptimeMillisLong long delayMillis\)",
        "LOS freeze delay")
    has("frameworks_base/services/core/java/com/android/server/am/CachedAppOptimizer.java",
        r"private long updateEarliestFreezableTime\(ProcessRecord app, long delayMillis\)",
        "LOS earliest freeze")
    has("frameworks_base/services/core/java/com/android/server/am/CachedAppOptimizer.java",
        r"void unfreezeAppLSP\(ProcessRecord app, @UnfreezeReason int reason\)", "LOS unfreeze")
    has("frameworks_base/services/core/java/com/android/server/am/CachedAppOptimizer.java",
        r"void onCleanupApplicationRecordLocked\(ProcessRecord app\)", "LOS freezer cleanup")
    has("frameworks_base/services/core/java/com/android/server/am/Freezer.java",
        r"public void setProcessFrozen\(int pid, int uid, boolean frozen\)", "LOS freezer process state")
    has("frameworks_base/services/core/java/com/android/server/am/Freezer.java",
        r"public int freezeBinder\(int pid, boolean freeze, int timeoutMs\)", "LOS binder freeze")
    has("frameworks_base/services/core/java/com/android/server/am/ProcessCachedOptimizerRecord.java",
        r"boolean isFrozen\(\)", "LOS optimizer frozen")
    has("frameworks_base/services/core/java/com/android/server/am/ProcessCachedOptimizerRecord.java",
        r"void setLastUsedTimeout\(long lastUsedTimeout\)", "LOS optimizer timeout")
    has("frameworks_base/services/core/java/com/android/server/power/PowerManagerService.java",
        r"private final ArrayList<WakeLock> mWakeLocks = new ArrayList<>\(", "LOS wake list")
    has("frameworks_base/services/core/java/com/android/server/power/PowerManagerService.java",
        r"private final Object mLock = LockGuard\.installNewLock", "LOS power lock")
    has("frameworks_base/services/core/java/com/android/server/power/PowerManagerService.java",
        r"public boolean setDisabled\(boolean disabled\)", "LOS wake disabled setter")
    has("frameworks_base/services/core/java/com/android/server/power/PowerManagerService.java",
        r"private boolean setWakeLockDisabledStateLocked\(WakeLock wakeLock\)", "LOS wake decision")
    has("frameworks_base/services/core/java/com/android/server/power/PowerManagerService.java",
        r"public final int mOwnerUid;", "LOS wake owner")
    has("frameworks_base/services/core/java/com/android/server/power/PowerManagerService.java",
        r"public final String mPackageName;", "LOS wake package")
    has("frameworks_base/services/core/java/com/android/server/power/PowerManagerService.java",
        r"public WorkSource mWorkSource;", "LOS wake source")
    has("frameworks_base/services/core/java/com/android/server/power/PowerManagerService.java",
        r"public boolean mDisabled;", "LOS wake disabled field")
    has("frameworks_base/services/core/java/com/android/server/location/provider/LocationProviderManager.java",
        r"public final CallerIdentity getIdentity\(\)", "LOS location identity")
    has("frameworks_base/services/core/java/com/android/server/location/provider/LocationProviderManager.java",
        r"public final LocationRequest getRequest\(\)", "LOS location request")
    has("frameworks_base/services/core/java/com/android/server/location/provider/LocationProviderManager.java",
        r"protected void onActive\(\)", "LOS location active")
    has("frameworks_base/services/core/java/com/android/server/location/provider/LocationProviderManager.java",
        r"protected void onInactive\(\)", "LOS location inactive")
    has("frameworks_base/location/java/android/location/util/identity/CallerIdentity.java",
        r"public int getUid\(\)", "LOS caller uid")
    has("frameworks_base/media/java/android/media/AudioPlaybackConfiguration.java",
        r"public int getClientUid\(\)", "LOS playback uid")
    has("frameworks_base/media/java/android/media/AudioPlaybackConfiguration.java",
        r"public int getClientPid\(\)", "LOS playback pid")
    has("frameworks_base/media/java/android/media/AudioPlaybackConfiguration.java",
        r"public @IntRange\(from = 0\) int getSessionId\(\)", "LOS playback session")
    has("frameworks_base/media/java/android/media/AudioPlaybackConfiguration.java",
        r"public int getPlayerInterfaceId\(\)", "LOS playback interface")
    has("frameworks_base/media/java/android/media/AudioPlaybackConfiguration.java",
        r"public boolean isActive\(\)", "LOS playback active")
    has("frameworks_base/core/java/android/os/ServiceManager.java",
        r"public static IBinder checkService\(String name\)", "LOS service check")
    has("frameworks_base/media/java/android/media/AudioManager.java",
        r"public void addOnModeChangedListener\(", "LOS audio mode listener")
    has("frameworks_base/media/java/android/media/AudioManager.java",
        r"public void registerAudioPlaybackCallback\(@NonNull AudioPlaybackCallback cb,", "LOS playback callback")

    # Kotlin-migrated launcher/iconloader shapes used by the current hooks.
    has("Launcher3/src/com/android/launcher3/graphics/ThemeManager.kt",
        r"@JvmField val INSTANCE = DaggerSingletonObject", "LOS theme manager instance")
    has("Launcher3/src/com/android/launcher3/graphics/ThemeManager.kt",
        r"private fun verifyIconState\(\)", "LOS theme verify")
    has("Launcher3/src/com/android/launcher3/LauncherAppState.kt",
        r"@JvmField var INSTANCE = DaggerSingletonObject", "LOS app state instance")
    has("Launcher3/src/com/android/launcher3/icons/IconCache.kt",
        r"fun updateIconInBackground\(", "LOS icon background update")
    has("Launcher3/src/com/android/launcher3/icons/IconCache.kt",
        r"fun getTitleAndIcon\(\s*infoInOut: ItemInfoWithIcon,\s*lookupFlag: CacheLookupFlag,\s*activityInfoProvider: Supplier<LauncherActivityInfo\?>,\s*\)",
        "LOS icon supplier lookup")
    has("frameworks_libs_systemui/iconloaderlib/src/com/android/launcher3/icons/BitmapInfo.kt",
        r"fun newIcon\(\s*context: Context,\s*@DrawableCreationFlags creationFlags: Int = 0,\s*iconShape: IconShape\? = null,\s*\)",
        "LOS bitmap new icon")
    has("frameworks_libs_systemui/iconloaderlib/src/com/android/launcher3/icons/cache/CacheLookupFlag.kt",
        r"private fun updateMask\(@LookupFlag mask: Int, addMask: Boolean\)", "LOS lookup mask")
    has("Launcher3/src/com/android/launcher3/views/FloatingIconView.java",
        r"private static @Nullable IconLoadResult sIconLoadResult;", "LOS static icon result")
    has("Launcher3/src/com/android/launcher3/LauncherModel.kt", r"fun rebindCallbacks\(reason: String\)",
        "LOS model rebind")
    has("Launcher3/quickstep/src/com/android/quickstep/util/GroupTask.kt", r"fun containsTask\(taskId: Int\)",
        "LOS group task contains")
    has("Launcher3/quickstep/src/com/android/quickstep/util/GroupTask.kt", r"val tasks: List<Task>",
        "LOS group task list")
    has("Launcher3/quickstep/src/com/android/quickstep/TouchInteractionService.kt", r"override fun onCreate\(\)",
        "LOS touch service Kotlin create")
    has("Launcher3/quickstep/src/com/android/quickstep/TouchInteractionService.kt", r"override fun onDestroy\(\)",
        "LOS touch service Kotlin destroy")

    # Mobile icon binder is a Kotlin object on LineageOS and exposes a static @JvmStatic bind.
    has(f"{ui}/statusbar/pipeline/mobile/ui/binder/MobileIconBinder.kt",
        r"object MobileIconBinder", "LOS mobile binder object")
    has(f"{ui}/statusbar/pipeline/mobile/ui/binder/MobileIconBinder.kt",
        r"@JvmStatic\s+fun bind\(", "LOS mobile binder static")
    has(f"{ui}/statusbar/pipeline/mobile/ui/binder/MobileIconBinder.kt",
        r"\): ModernStatusBarViewBinding", "LOS mobile binder return")

    # Signal stack and telephony callback classes.
    has(f"{ui}/statusbar/pipeline/shared/ui/composable/StackedMobileIcon.kt",
        r"fun StackedMobileIcon\(viewModel: StackedMobileIconViewModel, modifier: Modifier = Modifier\)",
        "LOS stacked icon root")
    has(f"{ui}/statusbar/pipeline/shared/ui/composable/StackedMobileIcon.kt",
        r"private fun StackedMobileIcon\(\s*viewModel: DualSim,\s*color: Color,\s*contentDescription: String\?,",
        "LOS stacked icon render")
    has(f"{ui}/statusbar/pipeline/mobile/ui/model/DualSim.kt",
        r"val primary: SignalIconModel\.CellularTypeIconModel\.Cellular", "LOS dual primary")
    has(f"{ui}/statusbar/pipeline/mobile/ui/model/DualSim.kt",
        r"val secondary: SignalIconModel\.CellularTypeIconModel\.Cellular", "LOS dual secondary")
    has(f"{ui}/statusbar/pipeline/mobile/ui/model/DualSim.kt", r"fun tryParseDualSim\(",
        "LOS dual parser")
    has(f"{ui}/statusbar/pipeline/mobile/domain/model/SignalIconModel.kt",
        r"data class Cellular\(", "LOS cellular model")
    has(f"{ui}/statusbar/pipeline/mobile/data/repository/prod/MobileConnectionRepositoryImpl.kt",
        r"override fun onSignalStrengthsChanged\(signalStrength: SignalStrength\)",
        "LOS signal callback")
    has(f"{ui}/statusbar/pipeline/mobile/data/repository/prod/MobileConnectionRepositoryImpl.kt",
        r"override fun onServiceStateChanged\(serviceState: ServiceState\)",
        "LOS service callback")
    has(f"{ui}/statusbar/pipeline/mobile/data/repository/prod/MobileConnectionRepositoryImpl.kt",
        r"override fun onCarrierRoamingNtnModeChanged\(active: Boolean\)",
        "LOS NTN callback")

    # SMS tracker/handler members and telecom builder coverage.
    sms = "frameworks_opt_telephony/src/java/com/android/internal/telephony"
    telecom = "packages_services/Telecomm/src/com/android/server/telecom"
    has(f"{sms}/InboundSmsHandler.java", r"public final class SmsBroadcastReceiver extends BroadcastReceiver",
        "LOS SMS receiver")
    has(f"{sms}/InboundSmsHandler.java", r"private class DeliveringState extends State", "LOS SMS state")
    has(f"{sms}/InboundSmsTracker.java", r"public byte\[\] getPdu\(\)", "LOS tracker PDU")
    has(f"{sms}/InboundSmsTracker.java", r"public int getSubId\(\)", "LOS tracker sub id")
    has(f"{sms}/InboundSmsTracker.java", r"public int getMessageCount\(\)", "LOS tracker count")
    has(f"{sms}/InboundSmsTracker.java", r"public String\[\] getDeleteWhereArgs\(\)", "LOS tracker delete args")
    has(f"{sms}/BlockChecker.java",
        r"public static boolean isBlocked\(Context context, String phoneNumber, Bundle extras\)",
        "LOS block checker")
    has(f"{telecom}/Call.java", r"public boolean isIncoming\(\)", "LOS call incoming")
    has(f"{telecom}/Call.java", r"public boolean isSelfManaged\(\)", "LOS call self managed")
    has(f"{telecom}/Call.java", r"public boolean isEmergencyCall\(\)", "LOS call emergency")
    has(f"{telecom}/Call.java", r"public boolean isInECBM\(\)", "LOS call ecbm")
    has(f"{telecom}/Call.java", r"public Uri getHandle\(\)", "LOS call handle")
    has(f"{telecom}/Call.java", r"public int getState\(\)", "LOS call state")
    has(f"{telecom}/Call.java", r"public UserHandle getAssociatedUser\(\)", "LOS call user")
    has(f"{telecom}/Call.java", r"public int getHandlePresentation\(\)", "LOS call presentation")
    has(f"{telecom}/callfiltering/CallFilteringResult.java",
        r"public Builder setCallScreeningResponse\(\s*ParcelableCallResponse response, boolean isFromSystemDialer\)",
        "LOS screening response")
    has(f"{telecom}/callfiltering/CallFilteringResult.java",
        r"public Builder setShouldAllowCall\(boolean shouldAllowCall\)", "LOS allow setter")
    has(f"{telecom}/callfiltering/CallFilteringResult.java",
        r"public Builder setShouldReject\(boolean shouldReject\)", "LOS reject setter")
    has(f"{telecom}/PhoneAccountRegistrar.java",
        r"public int getSubscriptionIdForPhoneAccount\(PhoneAccountHandle accountHandle\)",
        "LOS account subscription")

    # Launcher3/iconloader property migrations.
    launcher = "Launcher3"
    has(f"{launcher}/AndroidManifest.xml", r'package="com.android.launcher3"', "Launcher3 package")
    lib = "frameworks_libs_systemui/iconloaderlib/src/com/android/launcher3/icons"
    has(f"{lib}/IconProvider.java",
        r"private Drawable getIcon\(PackageItemInfo info, ApplicationInfo appInfo, int iconDpi\)",
        "LOS IconProvider private getIcon")
    has(f"{lib}/IconProvider.java", r"public class IconProvider", "LOS IconProvider class")
    has(f"{lib}/BitmapInfo.kt", r"data class BitmapInfo", "LOS BitmapInfo")
    has(f"{lib}/BitmapInfo.kt", r"val themedBitmap: ThemedBitmap\?", "LOS themedBitmap getter")
    has(f"{lib}/BitmapInfo.kt", r"fun newIcon\(", "LOS BitmapInfo.newIcon")
    has(f"{lib}/cache/CacheLookupFlag.kt", r"fun updateMask\(", "LOS CacheLookupFlag.updateMask")
    has(f"{lib}/cache/BaseIconCache.kt", r"fun removeIconsForPkg\(packageName: String, user: UserHandle\)",
        "LOS removeIconsForPkg order")
    has(f"{launcher}/src/com/android/launcher3/icons/IconCache.kt",
        r"fun updateIconInBackground\(", "LOS IconCache.updateIconInBackground")
    has(f"{launcher}/src/com/android/launcher3/icons/IconCache.kt",
        r"fun getTitleAndIcon\(", "LOS IconCache.getTitleAndIcon")
    has(f"{launcher}/src/com/android/launcher3/LauncherAppState.kt",
        r"val iconCache: IconCache", "LOS LauncherAppState.iconCache")
    has(f"{launcher}/src/com/android/launcher3/LauncherAppState.kt",
        r"val model: LauncherModel", "LOS LauncherAppState.model")
    has(f"{launcher}/src/com/android/launcher3/graphics/ThemeManager.kt",
        r"var iconState", "LOS ThemeManager.iconState")
    has(f"{launcher}/src/com/android/launcher3/graphics/ThemeManager.kt",
        r"val themeController", "LOS ThemeManager.themeController")
    has(f"{launcher}/src/com/android/launcher3/graphics/ThemeManager.kt",
        r"fun verifyIconState\(", "LOS ThemeManager.verifyIconState")
    has(f"{launcher}/src/com/android/launcher3/graphics/ThemeManager.kt",
        r"@JvmField val INSTANCE", "LOS ThemeManager.INSTANCE")
    has(f"{launcher}/src/com/android/launcher3/graphics/ThemeManager.kt",
        r"private val themePreference: ThemePreference", "LOS ThemeManager.themePreference")
    has(f"{launcher}/src/com/android/launcher3/graphics/theme/ThemePreference.kt",
        r"@JvmField val MONO_THEME_VALUE", "LOS ThemePreference.MONO_THEME_VALUE")
    has(f"{launcher}/src/com/android/launcher3/graphics/theme/ThemePreference.kt",
        r"@JvmOverloads\s+fun setValue\(", "LOS ThemePreference.setValue")
    has(f"{launcher}/src/com/android/launcher3/graphics/theme/ThemePreference.kt",
        r": ListenableRef<ThemeValue\?> by themePref", "LOS ThemePreference.getValue delegate")

    # ThemePicker's own capability probe for the "Minimal" (MONOCHROME) style.
    picker = "packages_apps_ThemePicker"
    has(f"{picker}/src/com/android/customization/model/themedicon/ThemedIconUtils.java",
        r"boolean isThemedIconAvailable\(\)", "LOS ThemedIconUtils.isThemedIconAvailable")
    has(f"{picker}/src/com/android/customization/picker/icon/shared/model/ThemePickerIconStyle.kt",
        r"MONOCHROME\(R\.string\.app_icons_style_minimal", "LOS Minimal icon style")
    has(f"{picker}/src/com/android/customization/picker/icon/data/repository/ThemePickerIconStyleRepository.kt",
        r"override val isCustomizationAvailable", "LOS ThemePicker availability flow")
    has(f"{picker}/res/values/strings.xml",
        r'<string name="app_icons_style_minimal"', "LOS Minimal label")
    has(f"{launcher}/quickstep/src/com/android/launcher3/taskbar/TaskbarInsetsController.kt",
        r"fun onTaskbarOrBubblebarWindowHeightOrInsetsChanged\(", "LOS Taskbar refresh")
    has(f"{launcher}/quickstep/src/com/android/launcher3/taskbar/TaskbarInsetsController.kt",
        r"private fun setProviderInsets\(", "LOS Taskbar provider setter")
    has(f"{launcher}/quickstep/src/com/android/launcher3/taskbar/TaskbarActivityContext.java",
        r"private final TaskbarDragLayer mDragLayer", "LOS Taskbar drag layer")
    has(f"{launcher}/quickstep/src/com/android/launcher3/taskbar/TaskbarActivityContext.java",
        r"private WindowManager.LayoutParams mWindowLayoutParams", "LOS Taskbar params")
    has(f"{launcher}/quickstep/src/com/android/launcher3/taskbar/TaskbarActivityContext.java",
        r"private boolean mIsDestroyed", "LOS Taskbar destroyed flag")
    has(f"{launcher}/quickstep/src/com/android/launcher3/taskbar/TaskbarActivityContext.java",
        r"private final WindowManager mWindowManager", "LOS Taskbar window manager")
    has(f"{launcher}/quickstep/src/com/android/launcher3/taskbar/TaskbarActivityContext.java",
        r"public boolean isGestureNav\(\)", "LOS Taskbar gesture nav")
    has(f"{launcher}/quickstep/src/com/android/launcher3/taskbar/TaskbarControllers.java",
        r"public final NavbarButtonsViewController navbarButtonsViewController", "LOS Taskbar controllers")
    has(f"{launcher}/quickstep/src/com/android/launcher3/taskbar/NavbarButtonsViewController.java",
        r"private TaskbarTransitions mTaskbarTransitions", "LOS Taskbar nav transitions")
    has(f"{launcher}/quickstep/src/com/android/launcher3/taskbar/TaskbarTransitions.java",
        r"class TaskbarTransitions extends BarTransitions", "LOS Taskbar transitions base")
    has("frameworks_base/packages/SystemUI/shared/src/com/android/systemui/shared/statusbar/phone/BarTransitions.java",
        r"protected final BarBackgroundDrawable mBarBackground", "LOS bar background")
    has(f"{launcher}/src/com/android/launcher3/graphics/ThemeManager.kt",
        r"@JvmField val INSTANCE", "LOS ThemeManager.INSTANCE")
    has(f"{launcher}/src/com/android/launcher3/LauncherAppState.kt",
        r"@JvmField var INSTANCE", "LOS LauncherAppState.INSTANCE")
    has(f"{lib}/cache/BaseIconCache.kt", r"@JvmField val workerHandler", "LOS BaseIconCache.workerHandler")

    # SMS blocking stays inside the source-verified phone-stack ingress path.
    sms = "frameworks_opt_telephony/src/java/com/android/internal/telephony"
    has("packages_services_Telephony/AndroidManifest.xml", r'package="com.android\.phone"',
        "LOS phone package identity")
    has(f"{sms}/InboundSmsHandler.java", r"protected final Context mContext;", "LOS inbound context")
    has(f"{sms}/InboundSmsHandler.java", r"private final ContentResolver mResolver;", "LOS inbound resolver")
    has(f"{sms}/InboundSmsHandler.java", r"protected static final Uri sRawUriPermanentDelete",
        "LOS permanent delete URI")
    has(f"{sms}/InboundSmsHandler.java", r"private boolean processMessagePart\(InboundSmsTracker tracker\)",
        "LOS SMS part entry")
    has(f"{sms}/InboundSmsHandler.java",
        r"private boolean filterSms\(byte\[\]\[\] pdus, int destPort,\s*InboundSmsTracker tracker,"
        r"\s*SmsBroadcastReceiver resultReceiver, boolean userUnlocked,\s*boolean block\)",
        "LOS SMS filter shape")
    has(f"{sms}/InboundSmsHandler.java",
        r"private void deleteFromRawTable\(String deleteWhere, String\[\] deleteWhereArgs,\s*int deleteType\)",
        "LOS SMS delete shape")
    has(f"{sms}/InboundSmsTracker.java", r"public String getDisplayAddress\(\)", "LOS tracker display address")
    has(f"{sms}/InboundSmsTracker.java", r"public String getDeleteWhere\(\)", "LOS tracker delete where")
    has(f"{sms}/BlockChecker.java", r"public static int getBlockStatus\(Context context, String phoneNumber, Bundle extras\)",
        "LOS block status")

    # Telecom bridge.
    telecom = "packages_services/Telecomm/src/com/android/server/telecom"
    has(f"{telecom}/CallsManager.java",
        r"public void onCallFilteringComplete\(Call incomingCall, CallFilteringResult result,", "LOS Telecom filtering")
    has(f"{telecom}/CallsManager.java", r"public Context getContext\(\)", "LOS Telecom context")
    has(f"{telecom}/Call.java", r"public boolean hasProperty\(int property\)", "LOS Call.hasProperty")
    has(f"{telecom}/callfiltering/CallFilteringResult.java", r"public static class Builder", "LOS filtering builder")
    has(f"{telecom}/callfiltering/CallFilteringResult.java", r"public static Builder from\(", "LOS filtering builder.from")

    ui = "frameworks_base/packages/SystemUI/src/com/android/systemui"
    volume = f"{ui}/volume/dialog"
    has(f"{volume}/ui/binder/VolumeDialogViewBinder.kt",
        r"private val viewModel: VolumeDialogViewModel,", "LOS native mixer private view model")
    has(f"{volume}/ui/binder/VolumeDialogViewBinder.kt",
        r"fun CoroutineScope\.bind\(dialog: Dialog, isVolumeDialogVertical: Boolean = true\)", "LOS three-argument bind")
    has(f"{volume}/ui/viewmodel/VolumeDialogViewModel.kt",
        r"private val touchableBoundsViews: MutableCollection<View>", "LOS native mixer touchable owner")
    has(f"{volume}/VolumeDialog.kt", r"bind\(this@VolumeDialog, isVolumeDialogVertical\)", "LOS native volume binder caller")
    has(f"{volume}/VolumeDialog.kt",
        r"if \(volumePanelOnLeft\)\s*View\.LAYOUT_DIRECTION_RTL.*LineageSettings\.Secure\.VOLUME_PANEL_ON_LEFT",
        "LOS native panel position and inherited layout direction")
    has(f"{volume}/settings/ui/binder/VolumeDialogSettingsButtonViewBinder.kt",
        r"R\.id\.volume_dialog_settings.*button\.setOnClickListener \{ viewModel\.onButtonClicked\(\) \}",
        "LOS native settings action")
    has("frameworks_base/packages/SystemUI/res/layout/volume_dialog.xml",
        r'<androidx\.constraintlayout\.widget\.ConstraintLayout.*android:id="@\+id/volume_dialog_main_slider_container"'
        r'.*android:id="@\+id/volume_dialog_floating_sliders_container"', "LOS native volume constraints")
    has("frameworks_base/packages/SystemUI/AndroidManifest.xml",
        r'android:name="android.permission.MODIFY_AUDIO_ROUTING"', "LOS native playback authorization")
    has("frameworks_base/media/java/android/media/AudioPlaybackConfiguration.java",
        r"PLAYER_TYPE_AAUDIO = 13;.*IPlayer getIPlayer\(\).*dest\.writeStrongInterface",
        "LOS AAudio type and native player endpoint")
    has("frameworks_base/media/java/android/media/PlayerProxy.java", r"public void applyVolumeShaper\(", "LOS VolumeShaper")
    has("frameworks_base/services/core/java/com/android/server/audio/PlaybackActivityMonitor.java",
        r"AudioSystem\.newAudioPlayerId\(\).*void releasePlayer\(int piid, int binderUid\)", "LOS native player lifecycle")
    has(f"{ui}/keyguard/ui/view/DeviceEntryIconView.kt",
        r"attrs: AttributeSet\?.*defStyleAttrs: Int = 0,.*logger: TouchHandlingViewLogger\? = null",
        "LOS original device entry constructor")
    has(f"{ui}/keyguard/ui/view/DeviceEntryIconView.kt",
        r"IconType\.FINGERPRINT -> lockIconState\[0\] = android\.R\.attr\.state_middle", "LOS fingerprint image state")
    has(f"{ui}/keyguard/ui/binder/DeviceEntryIconViewBinder.kt",
        r"fgIconView\.setImageState\(\s*view\.getIconState\(viewModel\.type, viewModel\.useAodVariant\),", "LOS fingerprint bind")
    has(f"{ui}/statusbar/phone/StatusIconContainer.java",
        r"mIgnoredSlots\.contains\(icon\.getSlot\(\)\)", "LOS native signal filtering")
    has("frameworks_base/core/res/res/values/config.xml",
        r'name="status_bar_wifi">wifi</string>.*name="status_bar_mobile">mobile</string>.*'
        r'name="status_bar_stacked_mobile">stacked_mobile</string>', "LOS native signal slots")
    qs = f"{ui}/qs/panels/ui/compose"
    has(f"{qs}/infinitegrid/CommonTile.kt", r"fun LargeTileLabels\(.*private fun TileLabel\(", "LOS native labels")
    has(f"{qs}/infinitegrid/Tile.kt", r"fun ContentScope\.Tile\(.*private fun TileExpandable\(.*"
        r'label = "QSTileCornerRadius"', "LOS native tile shape")
    has(f"{ui}/brightness/ui/compose/BrightnessSlider.kt",
        r"if \(hasAutoBrightness && showAutoBrightness\).*drawAutoBrightnessButton\(autoMode = autoMode, onIconClick = onIconClick\)"
        r".*LineageSettings\.Secure\.QS_SHOW_AUTO_BRIGHTNESS.*onIconClick = \{ viewModel\.onIconClick\(\) \}",
        "LOS native adaptive brightness control")
    display = "frameworks_base/services/core/java/com/android/server/display"
    has(f"{display}/DisplayPowerController.java",
        r"private DisplayDevice mDisplayDevice;.*mHandler = new DisplayControllerHandler\(handler\.getLooper\(\)\);"
        r".*private void sendUpdatePowerState\(\)",
        "LOS display owner, panel and handler")
    has(f"{display}/DisplayPowerController.java", r"private final BrightnessRangeController mBrightnessRangeController;",
        "LOS display range owner")
    has(f"{display}/BrightnessRangeController.java",
        r"private final HighBrightnessModeController mHbmController;.*"
        r"boolean isHbmCurrentlyAllowed\(\) \{\s*return mHbmController\.isHbmCurrentlyAllowed\(\);",
        "LOS nested HBM controller")
    has(f"{display}/HighBrightnessModeController.java",
        r"return !mIsHdrLayerPresent\s*&& \(mIsAutoBrightnessEnabled && mIsTimeAvailable && mIsInAllowedAmbientRange"
        r"\s*&& !mIsBlockedByLowPowerMode\);", "LOS native HBM protections")
    has(f"{display}/HighBrightnessModeController.java",
        r"int getHighBrightnessMode\(\).*private void updateHbmMode\(\).*return BrightnessInfo\.HIGH_BRIGHTNESS_MODE_SUNLIGHT;",
        "LOS native HBM status and update")
    has(f"{display}/mode/DisplayModeDirector.java",
        r"public void start\(SensorManager sensorManager\)", "LOS display start")
    has(f"{display}/mode/DisplayModeDirector.java",
        r"getDesiredDisplayModeSpecs\(int displayId\) \{\s*synchronized \(mLock\) \{\s*"
        r"SparseArray<Vote> votes = mVotesStorage\.getVotes\(displayId\);\s*"
        r"Display\.Mode\[\] modes = mSupportedModesByDisplay\.get\(displayId\);",
        "LOS synchronized default display vote owner")
    has(f"{display}/mode/VotesStorage.java", r"SparseArray<Vote> getVotes\(int displayId\).*GLOBAL_ID", "LOS merged native votes")
    for priority in ("FLICKER_REFRESH_RATE_SWITCH", "LOW_POWER_MODE_RENDER_RATE", "SKIN_TEMPERATURE", "UDFPS"):
        has(f"{display}/mode/Vote.java", rf'return "PRIORITY_{priority}";', f"LOS refresh priority {priority}")
    print("PASS: LOS native panel side, playback ownership, fingerprint, native QS controls and display protection")

    print("PASS: LineageOS 24.0 source contract "
          "(framework/window, SystemUI, Launcher3/iconloader, Telecom, SMS/telephony); "
          "static source only, no device behavior implied")


if __name__ == "__main__":
    try:
        main()
    except AssertionError as error:
        print(f"FAIL: {error}", file=sys.stderr)
        raise SystemExit(1)
