"""Verify background-management members in the two local Android 17 host archives."""

import argparse
from pathlib import Path
import re
import sys

import verify_test4_target as dex
from verify_pixel_darkaod_targets import instructions, read_with_code


AM = 'Lcom/android/server/am/'
AMS = AM + 'ActivityManagerService;'
AMS_LOCAL = AM + 'ActivityManagerService$LocalService;'
WM = 'Lcom/android/server/wm/'
PROC = AM + 'ProcessRecord;'
STATE = AM + 'psc/ProcessRecordInternal;'
APP = 'Landroid/content/pm/ApplicationInfo;'
THREAD = 'Landroid/app/IApplicationThread;'
STRING = 'Ljava/lang/String;'
CONTEXT = 'Landroid/content/Context;'
WP = WM + 'WindowProcessController;'
TRACKER = WM + 'VisibleActivityProcessTracker;'
LOC = 'Lcom/android/server/location/provider/LocationProviderManager'
IDENTITY = 'Landroid/location/util/identity/CallerIdentity;'
AUDIO = 'Landroid/media/AudioPlaybackConfiguration;'
FREEZER = AM + 'Freezer;'
OPTIMIZER = AM + 'CachedAppOptimizer;'
CACHED_RECORD = AM + 'ProcessCachedOptimizerRecord;'
FREEZE_HANDLER = AM + 'CachedAppOptimizer$FreezeHandler;'
ANDROID_PROCESS = 'Landroid/os/Process;'
SERVICE_MANAGER = 'Landroid/os/ServiceManager;'
BR = AM + 'BroadcastRecord;'
INTENT = 'Landroid/content/Intent;'
PROVIDER = AM + 'ContentProviderHelper;'
SERVICES = AM + 'ActiveServices;'
LOOKUP = AM + 'ActiveServices$ServiceLookupResult;'
SERVICE = AM + 'ServiceRecord;'
START_REQUEST = WM + 'ActivityStarter$Request;'
IBINDER = 'Landroid/os/IBinder;'
PROVIDER_HOLDER = 'Landroid/app/ContentProviderHolder;'
POWER = 'Lcom/android/server/power/PowerManagerService;'
WAKE_LOCK = 'Lcom/android/server/power/PowerManagerService$WakeLock;'
WORK_SOURCE = 'Landroid/os/WorkSource;'
HOSTING = AM + 'HostingRecord;'
JOB_CONTEXT = 'Lcom/android/server/job/JobServiceContext;'
PROCESS_STARTED = f'({PROC}IZJZ)Z'
EXECUTE_JOB = '(Lcom/android/server/job/controllers/JobStatus;I)Z'
USER_CONTROLLER = AM + 'UserController;'
EXIT_TRACKER = AM + 'AppExitInfoTracker;'
PM_INTERNAL = 'Landroid/content/pm/PackageManagerInternal;'
START_PROCESS = f'({STRING}{APP}ZI{HOSTING}IZZ){PROC}'
PROCESS_LIST = AM + 'ProcessList;'
PROCESS_START = f'({STRING}{APP}ZI{HOSTING}IZZIZI{STRING * 3}[{STRING}Ljava/lang/Runnable;){PROC}'
BROADCAST_QUEUE = AM + 'BroadcastProcessQueue;'
QUEUE_IMPL = AM + 'BroadcastQueueImpl;'
BROADCAST_COLD = f'({BROADCAST_QUEUE})Z'
BROADCAST_SKIP = f'({BROADCAST_QUEUE}{BR}I{INTENT}){STRING}'
SYNC = 'Lcom/android/server/content/'
SYNC_MANAGER = SYNC + 'SyncManager;'
SYNC_HANDLER = SYNC + 'SyncManager$SyncHandler;'
SYNC_OP = SYNC + 'SyncOperation;'
SYNC_ENDPOINT = SYNC + 'SyncStorageEngine$EndPoint;'
SYNC_PROBE = f'({CONTEXT}Landroid/content/pm/RegisteredServicesCache$ServiceInfo;I{SYNC}SyncManager$OnReadyCallback;)V'
BUNDLE = 'Landroid/os/Bundle;'
FIREWALL = 'Lcom/android/server/firewall/IntentFirewall;'
ATMS = WM + 'ActivityTaskManagerService;'
MIRROR = WM + 'MirrorActiveUids;'
STARTER = WM + 'ActivityStarter;'
FIREWALL_ACTIVITY = f'({INTENT}II{STRING}{APP})Z'
PRIVILEGES = 'Landroid/app/BackgroundStartPrivileges;'
ACTIVITY = WM + 'ActivityRecord;'
VISIBILITY_HELPER = WM + 'EnsureActivitiesVisibleHelper;'
VISIBILITY_SET = f'({ACTIVITY * 2}Z)V'
BOOT_COMPLETED = f'({INTENT}III)V'
UID = AM + 'psc/UidRecordInternal;'
UID_HOST = AM + 'UidRecord;'
AM_CONSTANTS = AM + 'ActivityManagerConstants;'
OOM_CALLBACK = AM + 'ActivityManagerService$OomAdjusterCallback;'
PROC_SERVICES = AM + 'psc/ProcessServiceRecordInternal;'
PROC_SERVICE = AM + 'psc/ServiceRecordInternal;'
PROC_PROVIDERS = AM + 'psc/ProcessProviderRecordInternal;'
PROC_PROVIDER = AM + 'psc/ContentProviderRecordInternal;'
PROC_RECEIVERS = AM + 'psc/ProcessReceiverRecordInternal;'
ACCOUNT = 'Lcom/android/server/accounts/AccountManagerService;'
ACCOUNT_SESSION = ACCOUNT.replace(';', '$Session;')
ACCOUNT_STUB = 'Landroid/accounts/IAccountManager$Stub;'
ACCOUNT_BIND = f'({INTENT}Landroid/content/ServiceConnection;Landroid/content/Context$BindServiceFlags;Landroid/os/UserHandle;)Z'
ACCOUNT_RESPONSE = 'Landroid/accounts/IAccountManagerResponse;'
ANDROID_ACCOUNT = 'Landroid/accounts/Account;'
PENDING = AM + 'PendingIntentRecord;'
PENDING_KEY = AM + 'PendingIntentRecord$Key;'
PENDING_SEND = f'({THREAD}I{INTENT}{STRING}{IBINDER}Landroid/content/IIntentReceiver;{STRING}{IBINDER}{STRING}III{BUNDLE})I'

METHODS = {
    ACCOUNT: {
        'addAccount': f'(Landroid/accounts/IAccountManagerResponse;{STRING}{STRING}[{STRING}Z{BUNDLE})V',
        'addAccountAsUser': f'(Landroid/accounts/IAccountManagerResponse;{STRING}{STRING}[{STRING}Z{BUNDLE}I)V',
        'addAccountAndLogMetrics': f'(Landroid/accounts/IAccountManagerResponse;{STRING}{STRING}[{STRING}Z{BUNDLE}I)V',
        'startAddAccountSession': f'(Landroid/accounts/IAccountManagerResponse;{STRING}{STRING}[{STRING}Z{BUNDLE})V',
        'getAuthToken': f'(Landroid/accounts/IAccountManagerResponse;Landroid/accounts/Account;{STRING}ZZLandroid/os/Bundle;)V',
        'getAuthTokenLabel': f'({ACCOUNT_RESPONSE}{STRING * 2})V',
        'hasFeatures': f'(Landroid/accounts/IAccountManagerResponse;Landroid/accounts/Account;[{STRING}I{STRING})V',
        'getAccountsByFeatures': f'(Landroid/accounts/IAccountManagerResponse;{STRING}[{STRING}{STRING})V',
        'getAccountByTypeAndFeatures': f'({ACCOUNT_RESPONSE}{STRING}[{STRING}{STRING})V',
        'confirmCredentialsAsUser': f'({ACCOUNT_RESPONSE}{ANDROID_ACCOUNT}{BUNDLE}ZI)V',
        'updateCredentials': f'({ACCOUNT_RESPONSE}{ANDROID_ACCOUNT}{STRING}Z{BUNDLE})V',
        'startUpdateCredentialsSession': f'({ACCOUNT_RESPONSE}{ANDROID_ACCOUNT}{STRING}Z{BUNDLE})V',
        'finishSessionAsUser': f'({ACCOUNT_RESPONSE}{BUNDLE}Z{BUNDLE}I)V',
        'editProperties': f'({ACCOUNT_RESPONSE}{STRING}Z)V',
        'isCredentialsUpdateSuggested': f'({ACCOUNT_RESPONSE}{ANDROID_ACCOUNT}{STRING})V',
        'copyAccountToUser': f'({ACCOUNT_RESPONSE}{ANDROID_ACCOUNT}II)V',
        'removeAccountAsUser': f'({ACCOUNT_RESPONSE}{ANDROID_ACCOUNT}ZI)V',
    },
    ACCOUNT_SESSION: {'bindToAuthenticator': f'({STRING})Z', 'bind': '()V', 'onError': f'(I{STRING})V'},
    PENDING: {'sendInner': PENDING_SEND, 'getPackageName': f'(){STRING}'},
    'Landroid/app/ContextImpl;': {'bindServiceAsUser': ACCOUNT_BIND},
    AMS: {
        'systemReady': '(Ljava/lang/Runnable;Lcom/android/server/utils/TimingsTraceAndSlog;)V', 'updateOomAdjLocked': '(I)V',
        'getFreezer': f'(){FREEZER}', 'startProcessLocked': START_PROCESS,
        'enqueueUidChangeLocked': f'({UID_HOST}II)V', 'idleUidsLocked': '()V',
        'getRecordForAppLOSP': f'({THREAD}){PROC}', 'getProcessRecordLocked': f'({STRING}I){PROC}',
        'isOnDeviceIdleAllowlistLOSP': '(IZ)Z', 'getUidProcessStateInnerLOSP': '(I)I',
    },
    HOSTING: {'getType': f'(){STRING}', 'getTriggerType': f'(){STRING}', 'getCallerUid': '()I',
              'getCallerProcessName': f'(){STRING}', 'getName': f'(){STRING}', 'isProviderStable': '()Z', 'isPcc': '()Z'},
    JOB_CONTEXT: {'executeRunnableJob': EXECUTE_JOB},
    USER_CONTROLLER: {'broadcastBootCompletedIntent': BOOT_COMPLETED},
    EXIT_TRACKER: {'scheduleNoteLmkdProcKilled': '(III)V'},
    PM_INTERNAL: {'isPackageStopped': f'({STRING}I)Z'},
    'Lcom/android/server/LocalServices;': {'getService': '(Ljava/lang/Class;)Ljava/lang/Object;'},
    AMS_LOCAL: {'setDeviceIdleAllowlist': '([I[I)V'},
    OOM_CALLBACK: {'onProcessFreezabilityChanged': f'({STATE}ZIZII)V'},
    UID: {'getUid': '()I', 'isIdle': '()Z', 'getCurProcState': '()I', 'isCurAllowListed': '()Z',
          'getHasForegroundServices': '()Z', 'getLastBackgroundTime': '()J'},
    PROC_SERVICES: {'hasExecutingServices': '()Z', 'hasForegroundServices': '()Z', 'numberOfRunningServices': '()I',
                    'getRunningServiceInternalAt': f'(I){PROC_SERVICE}'},
    PROC_SERVICE: {'getConnectionsSize': '()I'},
    PROC_PROVIDERS: {'numberOfProviders': '()I', 'getProviderInternalAt': f'(I){PROC_PROVIDER}'},
    PROC_PROVIDER: {'numberOfConnections': '()I', 'getHasExternalProcessHandles': '()Z'},
    PROC_RECEIVERS: {'isReceivingBroadcast': '()Z'},
    TRACKER: {'onAnyActivityVisible': f'({WP})V', 'onAllActivitiesInvisible': f'({WP})V',
              'removeProcess': f'({WP}){WM}VisibleActivityProcessTracker$CpuTimeRecord;'},
    AM + 'psc/OomAdjuster;': {'applyOomAdjLSP': f'({STATE}Z)V', 'getFreezePolicy': f'({STATE})Z'},
    OPTIMIZER: {'freezeAppAsyncLSP': f'({PROC})V', 'updateEarliestFreezableTime': f'({PROC}J)J',
                'unfreezeAppLSP': f'({PROC}I)V', 'unfreezeAppInternalLSP': f'({PROC}IZ)Z',
                'onCleanupApplicationRecordLocked': f'({PROC})V', 'useFreezer': '()Z'},
    CACHED_RECORD: {'isFrozen': '()Z', 'setLastUsedTimeout': '(J)V'},
    FREEZER: {'setProcessFrozen': '(IIZ)V', 'freezeBinder': '(IZI)I'},
    FREEZE_HANDLER: {'freezeProcess': f'({PROC})V'},
    ANDROID_PROCESS: {'getUidForPid': '(I)I', 'setProcessFrozen': '(IIZ)V'},
    STATE: {'getCurAdj': '()I', 'setCurAdj': '(I)V', 'getCurProcState': '()I', 'setCurProcState': '(I)V',
            'getCurCpuTimeReasons': '()I', 'getCurImplicitCpuTimeReasons': '()I', 'getCurCapability': '()I',
            'getUidRecord': f'(){UID}', 'getHasStartedServices': '()Z', 'isKilled': '()Z',
            'getServices': f'(){PROC_SERVICES}', 'getProviders': f'(){PROC_PROVIDERS}', 'getReceivers': f'(){PROC_RECEIVERS}'},
    PROC: {'getPid': '()I', 'getStartSeq': '()J', 'getThread': f'(){THREAD}', 'getApplicationUid': '()I',
           'isPendingStart': '()Z', 'getHostingRecord': f'(){HOSTING}',
           'getWindowProcessController': f'(){WP}',
           'killLocked': f'({STRING * 2}IILandroid/app/ApplicationExitInfo$AnrInfo;ZZ)V'},
    LOC + ';': {'getName': f'(){STRING}'},
    LOC + '$Registration;': {'onActive': '()V', 'onInactive': '()V', 'getIdentity': f'(){IDENTITY}',
                              'getRequest': '()Landroid/location/LocationRequest;'},
    AUDIO: {'getClientUid': '()I', 'getClientPid': '()I', 'getSessionId': '()I',
            'getPlayerInterfaceId': '()I', 'isActive': '()Z'},
    SERVICE_MANAGER: {'checkService': f'({STRING})Landroid/os/IBinder;'},
    QUEUE_IMPL: {'enqueueBroadcastLocked': f'({BR})V', 'scheduleReceiverColdLocked': BROADCAST_COLD,
                 'shouldSkipReceiver': BROADCAST_SKIP},
    SYNC_HANDLER: {'dispatchSyncOperation': f'({SYNC_OP})Z', 'startSyncH': f'({SYNC_OP})V'},
    SYNC_MANAGER: {'sendOnUnsyncableAccount': SYNC_PROBE},
    SYNC_OP: {'getClonedExtras': f'(){BUNDLE}', 'isExpedited': '()Z',
              'isScheduledAsExpeditedJob': '()Z', 'isInitialization': '()Z'},
    ATMS: {'getProcessController': f'({THREAD}){WP}'},
    MIRROR: {'getUidState': '(I)I', 'onUidActive': '(II)V', 'onUidInactive': '(I)V', 'onUidProcStateChanged': '(II)V'},
    FIREWALL: {'checkStartActivity': FIREWALL_ACTIVITY},
    AM + 'BroadcastSkipPolicy;': {'shouldSkipMessage': f'({BR}Landroid/content/pm/ResolveInfo;Z){STRING}'},
    SERVICES: {
        'startServiceLocked': f'({THREAD}{INTENT}{STRING}IIZ{STRING * 2}ILandroid/app/BackgroundStartPrivileges;ZI{STRING * 2})Landroid/content/ComponentName;',
        'retrieveServiceLocked': f'({INTENT}{STRING}ZI{STRING * 3}IIIZZZZLandroid/app/ForegroundServiceDelegationOptions;ZZZ){LOOKUP}',
    },
    SERVICE: {'getServiceUid': '()I', 'getHostProcess': f'(){PROC}', 'getIsolationHostProcess': f'(){PROC}'},
    PROCESS_LIST: {'getUidRecordLOSP': f'(I){UID_HOST}', 'startProcessLocked': PROCESS_START,
                   'handleProcessStartedLocked': PROCESS_STARTED},
    BROADCAST_QUEUE: {'getActive': f'(){BR}', 'getActiveIndex': '()I'},
    WM + 'Task;': {'isFocused': '()Z'},
    ACTIVITY: {'getState': f'(){WM}ActivityRecord$State;', 'shouldBeVisibleUnchecked': '()Z'},
    VISIBILITY_HELPER: {'setActivityVisibilityState': VISIBILITY_SET},
    WP: {'hasVisibleActivities': '()Z', 'getCurrentProcState': '()I', 'getPid': '()I'},
    'Landroid/app/BroadcastOptions;': {'getTemporaryAppAllowlistDuration': '()J'},
    WM + 'ActivityStarter;': {'executeRequest': f'({START_REQUEST})I'},
    PROVIDER: {'checkContentProviderPermission': f'(Landroid/content/pm/ProviderInfo;IIIZ{STRING}){STRING}'},
    POWER: {'systemReady': '()V', 'updatePowerStateLocked': '()V', 'updateWakeLockDisabledStatesLocked': '()V',
            'setWakeLockDisabledStateLocked': f'({WAKE_LOCK})Z'},
    WAKE_LOCK: {'setDisabled': '(Z)Z', 'updateWorkSource': f'({WORK_SOURCE})V'},
}

FIELDS = {
    PENDING: {'key': PENDING_KEY, 'uid': 'I'},
    PENDING_KEY: {'type': 'I'},
    AM_CONSTANTS: {'BACKGROUND_SETTLE_TIME': 'J'},
    WP: {'mUid': 'I', 'mInfo': APP},
    ATMS: {'mGlobalLock': WM + 'WindowManagerGlobalLock;', 'mIntentFirewall': FIREWALL, 'mActiveUids': MIRROR},
    STARTER: {'mService': ATMS},
    SYNC_ENDPOINT: {'userId': 'I'},
    SYNC_OP: {'target': SYNC_ENDPOINT, 'owningUid': 'I', 'owningPackage': STRING, 'reason': 'I', 'syncSource': 'I',
              'isPeriodic': 'Z', 'sourcePeriodicId': 'I', 'retries': 'I', 'syncExemptionFlag': 'I', 'scheduleEjAsRegularJob': 'Z'},
    FREEZE_HANDLER: {'this$0': OPTIMIZER},
    STATE: {'uid': 'I', 'processName': STRING}, PROC: {'info': APP, 'mOptRecord': CACHED_RECORD},
    LOC + '$Registration;': {'this$0': LOC + ';'},
    BR: {'callingPid': 'I', 'callingUid': 'I', 'realCallingUid': 'I', 'intent': INTENT, 'callerPackage': STRING,
         'userId': 'I', 'callerApp': PROC, 'interactive': 'Z', 'mBackgroundStartPrivileges': PRIVILEGES,
         'options': 'Landroid/app/BroadcastOptions;', 'ordered': 'Z', 'sticky': 'Z',
         'resultTo': 'Landroid/content/IIntentReceiver;', 'receivers': 'Ljava/util/List;'},
    PRIVILEGES: {'NONE': PRIVILEGES},
    PROCESS_LIST: {'mService': AMS},
    HOSTING: {'mIsNativeService': 'Z'},
    AM + 'BroadcastFilter;': {'owningUid': 'I', 'packageName': STRING},
    LOOKUP: {'record': SERVICE},
    SERVICES: {'mAm': AMS},
    AMS: {'mContext': CONTEXT, 'mProcLock': AM + 'ActivityManagerGlobalLock;',
          'mGlobalLock': AM + 'ActivityManagerGlobalLock;', 'mProcessList': AM + 'ProcessList;',
          'mCachedAppOptimizer': OPTIMIZER, 'mDeviceIdleAllowlist': '[I', 'mConstants': AM_CONSTANTS},
    PROC_SERVICE: {'isSdkSandbox': 'Z'},
    SERVICE: {'appInfo': APP, 'userId': 'I', 'processName': STRING, 'serviceInfo': 'Landroid/content/pm/ServiceInfo;',
              'inSharedIsolatedProcess': 'Z', 'mIsNativeIsolated': 'Z'},
    START_REQUEST: {'caller': THREAD, 'callingUid': 'I', 'realCallingUid': 'I', 'realCallingPid': 'I', 'callingPackage': STRING,
                    'originatingPendingIntent': AM + 'PendingIntentRecord;',
                    'activityInfo': 'Landroid/content/pm/ActivityInfo;'},
    'Landroid/app/ActivityManager;': {'START_ABORTED': 'I'},
    POWER: {'mLock': 'Ljava/lang/Object;', 'mWakeLocks': 'Ljava/util/ArrayList;'},
    WAKE_LOCK: {'mFlags': 'I', 'mOwnerUid': 'I', 'mPackageName': STRING,
                'mWorkSource': WORK_SOURCE, 'mDisabled': 'Z'},
}


def verify_cold_bind(code, base, sig):
    lookup = METHODS[SERVICES]['retrieveServiceLocked']
    refs = instructions(code, SERVICES, 'bindServiceLocked', sig)
    at = next(i for i, r in enumerate(refs) if r.get('method', {}).get('descriptor') == lookup)
    record_at = next(i for i, r in enumerate(refs[at:], at) if r.get('field', {}).get('owner') == LOOKUP
                     and r['field']['name'] == 'record')
    branch, ret = refs[record_at - 2:record_at]
    result_reg = refs[at + 1]['units'][0] >> 8
    assert refs[at + 1]['opcode'] == '0c' and branch['opcode'] == '39' and branch['units'][0] >> 8 == result_reg
    # A null lookup takes the existing return path, not the record-null permission-error path.
    assert branch['offset'] + branch['units'][1] == refs[record_at]['offset'] and ret['opcode'] == '0f'
    zero = ret['units'][0] >> 8
    for r in reversed(refs[:at]):
        if r['opcode'] == '02' and r['units'][0] >> 8 == zero:
            zero = r['units'][1]  # move/from16 to the return register
        elif r['opcode'] == '12' and (r['units'][0] >> 8) & 0xf == zero:
            assert r['units'][0] >> 12 == 0, (base, 'bind failure returns zero')
            break
    else:
        raise AssertionError((base, 'bind failure zero register'))
    names = [r.get('method', {}).get('name') for r in refs]
    assert record_at < names.index('retrieveAppBindingLocked') < names.index('addConnection') < names.index('bringUpServiceLocked'), base
    refs = instructions(code, SERVICES, 'retrieveServiceLocked', lookup)
    names = [r.get('method', {}).get('name') for r in refs]
    assert names.index('checkService') < names.index('checkComponentPermission') < names.index('checkOpNoThrow'), base
    refs = instructions(code, AMS, 'getUidProcessStateInnerLOSP', '(I)I')
    assert any(r.get('method', {}).get('name') == 'isPendingTopUid' for r in refs), (base, 'pending activity protection')


def verify_cold_start(code, base, provider_sig):
    # startService returns null on the same lookup rejection used by the bind gate.
    start_sig = METHODS[SERVICES]['startServiceLocked']
    lookup = METHODS[SERVICES]['retrieveServiceLocked']
    wrapper = lookup.replace('ZZZ)', 'ZZ)')
    refs = instructions(code, SERVICES, 'retrieveServiceLocked', wrapper)
    assert any(r.get('method', {}).get('descriptor') == lookup for r in refs), base
    refs = instructions(code, SERVICES, 'startServiceLocked', start_sig)
    at = next(i for i, r in enumerate(refs) if r.get('method', {}).get('descriptor') == wrapper)
    record_at = next(i for i, r in enumerate(refs[at:], at) if r.get('field', {}).get('owner') == LOOKUP)
    branch, ret = refs[record_at - 2:record_at]
    assert branch['opcode'] == '39' and branch['offset'] + branch['units'][1] == refs[record_at]['offset'], base
    assert ret['opcode'] == '11'  # native null return, before service state admission
    refs = instructions(code, PROVIDER, 'getContentProviderImpl', provider_sig)
    names = [r.get('method', {}).get('name') for r in refs]
    assert names.index('forContentProvider') < names.index('startProcessLocked') < names.index('handleProcessContentProviderStart'), base
    refs = instructions(code, AMS, 'startProcessLocked', START_PROCESS)
    assert any(r.get('method', {}) == {'owner': PROCESS_LIST, 'name': 'startProcessLocked', 'descriptor': PROCESS_START}
               for r in refs), base


def verify_lineage_admission(base):
    """Check the LineageOS-specific event and rejection edges in a device's system DEX."""
    component = 'Landroid/content/ComponentName;'
    service_info = 'Landroid/content/pm/RegisteredServicesCache$ServiceInfo;'
    authenticator = 'Landroid/accounts/AuthenticatorDescription;'
    cache = 'Lcom/android/server/accounts/AccountAuthenticatorCache;'
    cache_interface = 'Lcom/android/server/accounts/IAccountAuthenticatorCache;'
    resolve = f'({authenticator}I){service_info}'
    cdm = 'Lcom/android/server/companion/devicepresence/'
    companion = cdm + 'CompanionServiceConnector;'
    companion_binder = cdm + 'CompanionAppBinder;'
    presence = cdm + 'DevicePresenceProcessor;'
    actions = 'Lcom/android/server/companion/actionrequest/ActionRequestProcessor;'
    association = 'Landroid/companion/AssociationInfo;'
    event = 'Landroid/companion/DevicePresenceEvent;'
    action = 'Landroid/companion/ActionRequest;'
    connector = 'Lcom/android/internal/infra/ServiceConnector$Impl;'
    job = 'Lcom/android/internal/infra/ServiceConnector$Job;'
    completion = connector[:-1] + '$CompletionAwareJob;'
    future = 'Lcom/android/internal/infra/AndroidFuture;'
    enqueue_job, enqueue_completion = f'({job})Z', f'({completion})V'
    pm = 'Landroid/content/pm/PackageManagerInternal;'
    local_services = 'Lcom/android/server/LocalServices;'
    phantom = AM + 'PhantomProcessList;'
    shell = AM + 'ActivityManagerShellCommand;'
    concurrency = 'Lcom/android/server/job/JobConcurrencyManager;'
    job_status = 'Lcom/android/server/job/controllers/JobStatus;'
    scheduler = 'Lcom/android/server/job/JobSchedulerService;'
    alarm = 'Lcom/android/server/alarm/Alarm;'
    alarm_manager = 'Lcom/android/server/alarm/AlarmManagerService;'
    delivery_tracker = alarm_manager.replace(';', '$DeliveryTracker;')
    recent = WM + 'RecentTasks;'
    task = WM + 'Task;'
    supervisor = WM + 'ActivityTaskSupervisor;'
    cleanup = f'(I{component}{INTENT})V'
    stop_package = f'({STRING}IZZZZZZI{STRING})Z'
    user_accounts = ACCOUNT.replace(';', '$UserAccounts;')
    members = {
        cache: {'getServiceInfo': resolve},
        PROVIDER: {'checkAssociationAndPermissionLocked': f'({PROC}Landroid/content/pm/ProviderInfo;IIZ{STRING}J)V'},
        USER_CONTROLLER: {'isUserRunning': '(II)Z'},
        companion: {'getComponentName': f'(){component}', 'isPrimary': '()Z',
                    'postOnDeviceAppeared': f'({association})V', 'postOnDeviceDisappeared': f'({association})V',
                    'postOnDevicePresenceEvent': f'({event})V', 'postOnActionRequested': f'({association}{action})V'},
        companion_binder: {'bindCompanionApp': f'(I{STRING}Z{companion[:-1]}$Listener;)V',
                           'onRebindingCompanionApplicationTimeout': f'(I{STRING}{companion})V'},
        presence: {'bindApplicationIfNeeded': f'(I{STRING}Z)V', 'onDevicePresenceEvent': f'(Ljava/util/Set;I{event}Z)V',
                   'onDevicePresenceEventByUuid': f'({cdm}ObservableUuid;I)V',
                   'notifyAndExemptApp': f'(I{association}{STRING}I)V',
                   'processNotifyAssociationRemoved': f'(I{STRING}{event}{STRING}Z)V',
                   'notifyDevicePresenceEvent': f'(I{STRING}{STRING}{event})V',
                   'legacyNotifyDevicePresenceEvent': f'({association}Z)V'},
        actions: {'getServiceConnectorForAssociation': f'({association}){companion}',
                  'postActionRequest': f'({association}{action})V'},
        pm: {'getPackageInfo': f'({STRING}JII)Landroid/content/pm/PackageInfo;'},
        local_services: {'getService': '(Ljava/lang/Class;)Ljava/lang/Object;'},
        event: {'getEvent': '()I'},
        connector: {'bindService': '(Landroid/content/ServiceConnection;)Z',
                    'enqueueJobThread': f'({job})V', 'enqueue': enqueue_job, 'connect': f'(){future}',
                    'post': f'(Lcom/android/internal/infra/ServiceConnector$VoidJob;){future}',
                    'postForResult': f'({job}){completion}', 'completeExceptionally': f'({job}Ljava/lang/Throwable;)V'},
        OPTIMIZER: {'freezeAppAsyncInternalLSP': f'({PROC}JZ)V', 'freezeAppAsyncLSP': f'({PROC}J)V',
                    'forceFreezeAppAsyncLSP': f'({PROC})V',
                    'unfreezeAppLSP': f'({PROC}I)V'},
        FREEZE_HANDLER: {'handleMessage': '(Landroid/os/Message;)V', 'freezeProcess': f'({PROC})V'},
        CACHED_RECORD: {'isFreezeSticky': '()Z', 'isPendingFreeze': '()Z', 'isFrozen': '()Z',
                        'getFreezeUnfreezeTime': '()J'},
        shell: {'runFreeze': '(Ljava/io/PrintWriter;Z)I'},
        ANDROID_PROCESS: {'getUidForPid': '(I)I'},
        AM + 'psc/OomAdjuster;': {'getFreezePolicy': f'({STATE})Z', 'updateAppFreezeStateLSP': f'({STATE}IZII)V'},
        FREEZER: {'freezeBinder': '(IZI)I'},
        AMS: {'checkExcessivePowerUsageLPr': f'(JZJ{STRING * 2}I{PROC})Z',
              'getFreezer': f'(){FREEZER}', 'updateOomAdjLocked': f'({PROC}I)Z',
              'forceStopPackage': f'({STRING}II{STRING})V', 'forceStopPackageLocked': stop_package,
              'stopAppForUserInternal': f'({STRING}I)V'},
        PROC: {'isThreadReady': '()Z', 'isRemoved': '()Z'},
        SERVICE: {'getConnections': '()Landroid/util/ArrayMap;'},
        SERVICES: {'killServicesLocked': f'({PROC}Z)V', 'scheduleServiceRestartLocked': f'({SERVICE}Z)Z',
                   'performServiceRestartLocked': f'({SERVICE})V', 'bringDownServiceLocked': f'({SERVICE}ZI)V',
                   'cleanUpServices': cleanup},
        AMS_LOCAL: {'cleanUpServices': cleanup},
        phantom: {'trimPhantomProcessesIfNecessary': '()V'},
        concurrency: {'stopUnexemptedJobsForDoze': '()V', 'stopOvertimeJobsLocked': f'(II{STRING})V',
                      'startJobLocked': f'({JOB_CONTEXT}{job_status}I)V'},
        scheduler: {'isReadyToBeExecutedLocked': f'({job_status}Z)Z'},
        job_status: {'canRunInDoze': '()Z', 'shouldTreatAsUserInitiatedJob': '()Z'},
        alarm_manager: {'deliverAlarmsLocked': '(Ljava/util/ArrayList;J)V'},
        delivery_tracker: {'deliverLocked': f'({alarm}J)V'},
        recent: {'notifyTaskRemoved': f'({task}ZZ{task})V', 'removeAllVisibleTasks': '(I)V'},
        supervisor: {'cleanUpRemovedTask': f'({task}ZZ)V'},
    }
    fields = {
        ACCOUNT: {'mAuthenticatorCache': cache_interface},
        ACCOUNT_SESSION: {'this$0': ACCOUNT, 'mAccounts': user_accounts, 'mExpectActivityLaunch': 'Z'},
        user_accounts: {'userId': 'I'},
        service_info: {'componentName': component, 'uid': 'I', 'componentInfo': 'Landroid/content/pm/ComponentInfo;'},
        AMS: {'mUserController': USER_CONTROLLER},
        companion: {'mUserId': 'I'},
        connector: {'mService': 'Landroid/os/IInterface;', 'mBinding': 'Z', 'mUnbinding': 'Z'},
        event: {'EVENT_ASSOCIATION_REMOVED': 'I'},
        SERVICE: {'definingUid': 'I', 'definingPackageName': STRING, 'bindings': 'Landroid/util/ArrayMap;'},
        AM + 'IntentBindRecord;': {'apps': 'Landroid/util/ArrayMap;', 'received': 'Z', 'requested': 'Z', 'doRebind': 'Z'},
        delivery_tracker: {'this$0': alarm_manager},
        JOB_CONTEXT: {'mLock': 'Ljava/lang/Object;'},
    }
    owners = set(members) | set(fields)
    classes, code = read_with_code(base / 'services.jar', owners)
    framework_classes, framework_code = read_with_code(base / 'framework.jar', owners)
    classes.update(framework_classes)
    for kind, expected, signature in (('methods', members, 'descriptor'), ('fields', fields, 'type')):
        for owner, requires in expected.items():
            actual = {(m['name'], m[signature]) for m in classes[owner][kind]}
            assert set(requires.items()) <= actual, (base.name, owner, set(requires.items()) - actual)

    def calls(refs):
        return [ref.get('method', {}).get('name') for ref in refs]

    # A method in the source tree is not necessarily present in the release DEX.
    # Check every named freezer reflection lookup as well as the native edges below.
    freezer_adapter = (Path(__file__).resolve().parents[1] / 'app/src/main/java/dev/local/sunwindowdemo'
                       / 'features/background/BackgroundFreezerAccess.java').read_text(encoding='utf-8')
    needed = set(re.findall(r'\bmethod\([^;]+?,\s*"(\w+)"\s*,', freezer_adapter))
    owners = (AMS, OPTIMIZER, FREEZE_HANDLER, CACHED_RECORD, FREEZER, ANDROID_PROCESS, AM + 'psc/OomAdjuster;')
    available = {method['name'] for owner in owners for method in classes[owner]['methods']}
    assert needed <= available, (base.name, 'freezer reflection preflight', sorted(needed - available))
    for owner, caller, callee in (
            (OPTIMIZER, 'freezeAppAsyncLSP', 'freezeAppAsyncInternalLSP'),
            (OPTIMIZER, 'forceFreezeAppAsyncLSP', 'freezeAppAsyncInternalLSP'),
            (FREEZE_HANDLER, 'handleMessage', 'freezeProcess'),
            (AMS_LOCAL, 'cleanUpServices', 'cleanUpServices'),
            (SERVICES, 'performServiceRestartLocked', 'bringUpServiceLocked')):
        assert callee in calls(instructions(code, owner, caller, members[owner][caller])), (base.name, caller)
    refs = instructions(code, shell, 'runFreeze', members[shell]['runFreeze'])
    names = calls(refs)
    assert names.index('setFreezeSticky') < names.index('forceFreezeAppAsyncLSP'), 'native explicit freeze'

    refs = instructions(code, ACCOUNT_SESSION, 'bindToAuthenticator', f'({STRING})Z')
    i = next(i for i, r in enumerate(refs) if r.get('method') == {
        'owner': cache_interface, 'name': 'getServiceInfo', 'descriptor': resolve})
    branch = refs[i + 4]
    assert refs[i + 1]['opcode'] == '0c' and branch['opcode'] == '39'
    assert refs[i + 1]['units'][0] >> 8 == branch['units'][0] >> 8, 'resolved authenticator null check'
    nonnull = branch['offset'] + branch['units'][1]
    assert any(r['opcode'] == '0f' and r['offset'] < nonnull for r in refs[i + 5:]), 'native unsuccessful bind'
    assert calls(refs).index('bindServiceAsUser') > i, 'gate before creating the account service connection'

    signature = f'({THREAD}{STRING}{IBINDER}I{STRING * 2}ZI){PROVIDER_HOLDER}'
    refs = instructions(code, PROVIDER, 'getContentProviderImpl', signature)
    names = calls(refs)
    at = names.index('isUserRunning')
    assert names.index('checkAssociationAndPermissionLocked') < at < names.index('notifyComponentUsed')
    assert names.index('notifyComponentUsed') < names.index('scheduleInstallProvider') < names.index('startProcessLocked')
    branch = refs[at + 2]
    assert branch['opcode'] == '39' and refs[at + 1]['opcode'] == '0a'
    assert any(r['opcode'] == '11' and r['offset'] < branch['offset'] + branch['units'][1]
               for r in refs[at + 3:]), 'null holder before unstop, provider installation or fork'

    for entry in ('onDevicePresenceEvent', 'onDevicePresenceEventByUuid', 'notifyAndExemptApp', 'processNotifyAssociationRemoved'):
        assert 'bindApplicationIfNeeded' in calls(instructions(code, presence, entry, members[presence][entry])), entry
    refs = instructions(code, presence, 'bindApplicationIfNeeded', members[presence]['bindApplicationIfNeeded'])
    assert calls(refs).index('isCompanionApplicationBound') < calls(refs).index('bindCompanionApp')
    for entry in members[companion_binder]:
        refs = instructions(code, companion_binder, entry, members[companion_binder][entry])
        assert 'connect' in calls(refs), entry
    refs = instructions(code, actions, 'getServiceConnectorForAssociation', members[actions]['getServiceConnectorForAssociation'])
    assert calls(refs).index('bindApplicationIfNeeded') < calls(refs).index('getPrimaryServiceConnector')
    refs = instructions(code, actions, 'postActionRequest', members[actions]['postActionRequest'])
    assert calls(refs).index('getServiceConnectorForAssociation') < calls(refs).index('postOnActionRequested')
    for entry in ('postOnDeviceAppeared', 'postOnDeviceDisappeared', 'postOnDevicePresenceEvent', 'postOnActionRequested'):
        refs = instructions(code, companion, entry, members[companion][entry])
        assert any(ref.get('method') == {'owner': connector, 'name': 'post', 'descriptor': members[connector]['post']}
                   for ref in refs), entry
    for entry, signature, callee, target_sig in (
            ('connect', members[connector]['connect'], 'enqueue', enqueue_completion),
            ('post', members[connector]['post'], 'postForResult', members[connector]['postForResult']),
            ('postForResult', members[connector]['postForResult'], 'enqueue', enqueue_completion),
            ('enqueue', enqueue_completion, 'enqueue', enqueue_job)):
        refs = instructions(framework_code, connector, entry, signature)
        assert any(ref.get('method') == {'owner': connector, 'name': callee, 'descriptor': target_sig}
                   for ref in refs), (entry, signature)
    refs = instructions(framework_code, connector, 'enqueue', enqueue_job)
    assert any(ref.get('method', {}).get('owner') == 'Landroid/os/Handler;' and ref['method']['name'] == 'post'
               for ref in refs), 'companion connector posts the same job to its handler'
    assert any('enqueueJobThread' in calls(instructions(framework_code, connector, member['name'], member['descriptor']))
               for member in classes[connector]['methods'] if member['name'].startswith('lambda$enqueue')), (
        'the handler dispatches the original connector job')
    refs = instructions(framework_code, connector, 'enqueueJobThread', members[connector]['enqueueJobThread'])
    names = calls(refs)
    assert names.index('offer') < names.index('isBound') < names.index('bindService')
    assert 'completeExceptionally' in names[names.index('bindService') + 1:], 'native failed-bind completion'
    refs = instructions(code, concurrency, 'stopUnexemptedJobsForDoze', '()V')
    names = calls(refs)
    assert names.index('canRunInDoze') < names.index('cancelExecutingJobLocked')
    refs = instructions(code, phantom, 'trimPhantomProcessesIfNecessary', '()V')
    assert 'killLocked' in calls(refs), 'native phantom trim precedes the child kill'
    refs = instructions(code, concurrency, 'startJobLocked', members[concurrency]['startJobLocked'])
    start = next(i for i, r in enumerate(refs) if r.get('method', {}).get('name') == 'executeRunnableJob')
    assert refs[start + 1]['opcode'] == '0a' and refs[start + 2]['opcode'] in ('38', '39')
    assert 'unprepareFromExecutionLocked' in calls(refs[start + 3:]), 'native job dispatch failure unwinds controllers'
    refs = instructions(code, alarm_manager, 'deliverAlarmsLocked', members[alarm_manager]['deliverAlarmsLocked'])
    names = calls(refs)
    assert names.index('deliverLocked') < names.index('decrementAlarmCount'), 'native alarm accounting after delivery'
    refs = instructions(code, recent, 'removeAllVisibleTasks', '(I)V')
    names = calls(refs)
    assert names.index('remove') < names.index('notifyTaskRemoved'), 'recents event after removal'
    refs = instructions(code, supervisor, 'cleanUpRemovedTask', members[supervisor]['cleanUpRemovedTask'])
    names = calls(refs)
    assert names.index('remove') < names.index('obtainMessage'), 'recents queues native service cleanup'
    refs = instructions(code, AMS, 'forceStopPackage', members[AMS]['forceStopPackage'])
    names = calls(refs)
    assert names.index('setPackageStoppedState') < names.index('forceStopPackageLocked'), 'native package stop'


def verify(base):
    targets = set(METHODS) | set(FIELDS) | {AM + 'ProcessList$2;'}
    classes, code = read_with_code(base / 'services.jar', targets)
    dex.TARGETS = targets
    classes.update(dex.read_archive(base / 'framework.jar'))
    for kind, expected in (('methods', METHODS), ('fields', FIELDS)):
        for owner, members in expected.items():
            actual = {(m['name'], m.get('descriptor', m.get('type'))) for m in classes.get(owner, {}).get(kind, [])}
            missing = set(members.items()) - actual
            if missing:
                raise AssertionError(f'{base.name}: {owner} missing {sorted(missing)}')
    assert classes[ACCOUNT]['superclass'] == ACCOUNT_STUB, base
    # Addition binds synchronously after recording the real Binder caller. Do not infer identity from Bundle.
    for entry in ('addAccount', 'addAccountAsUser'):
        refs = instructions(code, ACCOUNT, entry, METHODS[ACCOUNT][entry])
        names = [r.get('method', {}).get('name') for r in refs]
        assert names.index('getCallingUid') < names.index('addAccountAndLogMetrics'), (base, entry)
    for entry in ('addAccountAndLogMetrics', 'startAddAccountSession'):
        refs = instructions(code, ACCOUNT, entry, METHODS[ACCOUNT][entry])
        names = [r.get('method', {}).get('name') for r in refs]
        assert names.index('getCallingUid') < names.index('clearCallingIdentity') < names.index('bind') < names.index('restoreCallingIdentity'), (base, entry)

    account_calls = instructions(code, ACCOUNT_SESSION, 'bindToAuthenticator', f'({STRING})Z')
    assert any(row.get('method') == {'owner': CONTEXT, 'name': 'bindServiceAsUser', 'descriptor': ACCOUNT_BIND}
               for row in account_calls), base
    # A denied bind must complete the native callback and close its Session.
    refs = instructions(code, ACCOUNT_SESSION, 'bind', '()V')
    at = next(i for i, row in enumerate(refs) if row.get('method', {}).get('name') == 'bindToAuthenticator')
    error_at = next(i for i, row in enumerate(refs) if row.get('method', {}).get('name') == 'onError')
    assert refs[at + 1]['opcode'] == '0a' and refs[at + 2]['opcode'] == '39', base
    branch = refs[at + 2]
    assert branch['offset'] + branch['units'][1] > refs[error_at]['offset'], base
    error = instructions(code, ACCOUNT_SESSION, 'onError', f'(I{STRING})V')
    names = [row.get('method', {}).get('name') for row in error]
    assert names.index('getResponseAndClose') < names.index('onError'), base
    close = instructions(code, ACCOUNT_SESSION, 'getResponseAndClose', '()Landroid/accounts/IAccountManagerResponse;')
    assert any(row.get('method', {}).get('name') == 'close' for row in close), base
    extra = 'II' if base.name == 'pixel-qpr2-20261113' else ''
    bindings = {m['descriptor'] for m in classes[SERVICES]['methods'] if m['name'] == 'bindServiceLocked'}
    bind_sig = f'({THREAD}{IBINDER}{INTENT}{STRING}Landroid/app/IServiceConnection;J{STRING}ZI{STRING}{THREAD}{STRING}I{extra})I'
    assert bind_sig in bindings
    verify_cold_bind(code, base.name, bind_sig)
    job = instructions(code, JOB_CONTEXT, 'executeRunnableJob', EXECUTE_JOB)
    job_calls = [r.get('method', {}).get('name') for r in job]
    bind_at = job_calls.index('bindServiceAsUser')
    assert job_calls.index('getServiceComponent') < bind_at < job_calls.index('noteActive'), base
    assert any(r['opcode'] == '17' and r['units'][1:] == [0x8105, 0] for r in job[bind_at-32:bind_at]), base
    started = [r.get('method', {}).get('name') for r in instructions(code, PROCESS_LIST, 'handleProcessStartedLocked', PROCESS_STARTED)]
    assert started.index('getHostingRecord') < started.index('setPid') < started.index('dispatchProcessStarted'), base
    providers = {m['descriptor'] for m in classes[PROVIDER]['methods'] if m['name'] == 'getContentProviderImpl'}
    provider_sig = f'({THREAD}{STRING}{IBINDER}I{"I" if extra else ""}{STRING * 2}ZI){PROVIDER_HOLDER}'
    assert provider_sig in providers
    verify_cold_start(code, base.name, provider_sig)
    process_controllers = {m['descriptor'] for m in classes[ATMS]['methods'] if m['name'] == 'getProcessController'}
    assert {f'({STRING}I){WP}', f'(II){WP}'} <= process_controllers, base
    assert any(row.get('method', {}).get('name') == 'startServiceInPackage'
               for row in instructions(code, PENDING, 'sendInner', PENDING_SEND)), base
    cold = instructions(code, QUEUE_IMPL, 'scheduleReceiverColdLocked', BROADCAST_COLD)
    cold_names = [r.get('method', {}).get('name') for r in cold]
    skip_at, fork_at = cold_names.index('shouldSkipReceiver'), cold_names.index('startProcessLocked')
    assert 'finishReceiverActiveLocked' in cold_names[skip_at + 1:fork_at], base
    assert cold[skip_at + 1]['opcode'] == '0c' and cold[skip_at + 2]['opcode'] == '38', base
    sync_names = [r.get('method', {}).get('name') for r in instructions(code, SYNC_HANDLER, 'startSyncH', f'({SYNC_OP})V')]
    assert 'callJobFinished' in sync_names[sync_names.index('dispatchSyncOperation') + 1:], base
    assert 'bindServiceAsUser' in [r.get('method', {}).get('name') for r in instructions(code, SYNC_MANAGER, 'sendOnUnsyncableAccount', SYNC_PROBE)], base
    activity = instructions(code, STARTER, 'executeRequest', f'({START_REQUEST})I')
    firewall_at = next(i for i, r in enumerate(activity) if r.get('method', {}).get('descriptor') == FIREWALL_ACTIVITY
                       and r['method']['owner'] == FIREWALL)
    assert activity[firewall_at + 1]['opcode'] == '0a', base
    assert any(r.get('method', {}).get('name') == 'sendResult' for r in activity[firewall_at+1:]), base
    skip = {m['descriptor'] for m in classes[AM + 'BroadcastSkipPolicy;']['methods'] if m['name'] == 'shouldSkipMessage'}
    assert f'({BR}{AM}BroadcastFilter;Z){STRING}' in skip
    refs = instructions(code, POWER, 'setWakeLockDisabledStateLocked', f'({WAKE_LOCK})Z')
    assert any(call.get('owner') == WAKE_LOCK and call['name'] == 'setDisabled' and call['descriptor'] == '(Z)Z'
               for ref in refs if (call := ref.get('method'))), (base.name, 'native wake lock decision')
    # CallerIdentity is outside the supplied definitions. The location service's
    # own invoke establishes the exact dependency without guessing its ABI.
    refs = instructions(code, LOC + '$Registration;', 'onRegister', '()V')
    assert any(call.get('owner') == IDENTITY and call['name'] == 'getUid' and call['descriptor'] == '()I'
               for ref in refs if (call := ref.get('method'))), (base.name, 'location identity UID invoke')
    refs = instructions(code, OPTIMIZER, 'freezeAppAsyncLSP', f'({PROC})V')
    assert any(call.get('owner') == OPTIMIZER and call['name'] == 'updateEarliestFreezableTime' and call['descriptor'] == f'({PROC}J)J'
               for ref in refs if (call := ref.get('method'))), (base.name, 'ordinary freeze scheduling')
    refs = instructions(code, AMS_LOCAL, 'setDeviceIdleAllowlist', '([I[I)V')
    lock, store = (next(i for i, ref in enumerate(refs) if ref.get('field', {}).get('owner') == AMS
                        and ref['field']['name'] == name and ref['opcode'] == op)
                   for name, op in (('mProcLock', '54'), ('mDeviceIdleAllowlist', '5b')))
    lock_reg = (refs[lock]['units'][0] >> 8) & 0xf
    assert any(ref['opcode'] == '1d' and ref['units'][0] >> 8 == lock_reg for ref in refs[lock+1:store]), (
        base.name, 'permanent allowlist write under process lock')

    temporary = f'({PROC}IJ)V'
    refs = instructions(code, OPTIMIZER, 'unfreezeTemporarily', temporary)
    calls = [call['name'] for ref in refs if (call := ref.get('method')) and call['owner'] == OPTIMIZER]
    assert calls.index('updateEarliestFreezableTime') < calls.index('unfreezeAppLSP') < calls.index('freezeAppAsyncLSP'), (
        base.name, 'native temporary thaw and requeue')
    refs = instructions(code, AM + 'BroadcastQueueImpl;', 'dispatchReceivers',
                        f'({AM}BroadcastProcessQueue;{BR}I{INTENT})Z')
    calls = [call['name'] for ref in refs if (call := ref.get('method'))]
    assert calls.index('unfreezeTemporarily') < calls.index('scheduleRegisteredReceiver') < calls.index('scheduleReceiver'), (
        base.name, 'native broadcast delivery thaw before receiver callbacks')
    adjuster = AM + 'psc/OomAdjuster;'
    for source, source_sig, dest, dest_sig in (
        ('applyResultsLSP', f'({STATE}ZJJIZ)Z', 'updateAppFreezeStateLSP', f'({STATE}IZII)V'),
        ('updateAppFreezeStateLSP', f'({STATE}IZII)V', 'getFreezePolicy', f'({STATE})Z'),
    ):
        refs = instructions(code, adjuster, source, source_sig)
        assert any(call['owner'] == adjuster and call['name'] == dest and call['descriptor'] == dest_sig
                   for ref in refs if (call := ref.get('method'))), (base.name, 'OOM freeze protection refresh', source)
    for owner, name, sig, thaw, thaw_sig in (
        (AMS_LOCAL, 'addPendingTopUid', f'(II{THREAD})V', 'unfreezeProcess', '(II)V'),
        (AM + 'ActivityManagerService$OomAdjusterCallback;', 'onProcessFreezabilityChanged',
         f'({STATE}ZIZII)V', 'unfreezeAppLSP', f'({PROC}I)V'),
    ):
        refs = instructions(code, owner, name, sig)
        assert any(call['owner'] == OPTIMIZER and call['name'] == thaw and call['descriptor'] == thaw_sig
                   for ref in refs if (call := ref.get('method'))), (base.name, 'native activity/OOM recovery', name)
    refs = instructions(code, adjuster, 'getFreezePolicy', f'({STATE})Z')
    assert any(r['opcode'] == 'd5' and r['units'][1] == 0x180 for r in refs), (base.name, 'native CPU capability mask')
    refs = instructions(code, adjuster, 'getCpuTimeReasons', f'({STATE}IZ)I')
    assert {'hasForegroundServices', 'hasExecutingServices', 'isReceivingBroadcast', 'isCurAllowListed'} <= {
        r.get('method', {}).get('name') for r in refs}, (base.name, 'native active work protection')
    refs = instructions(code, AMS, 'doStopUidLocked', f'(I{UID_HOST})V')
    assert any(r['opcode'] == '14' and r['units'][1:] == [2, 0x8000] for r in refs), (base.name, 'UID idle event')
    for owner, source, descriptor, dest in (
        (AMS, 'idleUidsLocked', '()V', 'doStopUidLocked'),
        (AMS, 'doStopUidLocked', f'(I{UID_HOST})V', 'enqueueUidChangeLocked'),
        (adjuster, 'updateUidsLSP', f'({AM}psc/ActiveUidsInternal;J)V', 'setIdle'),
        (OOM_CALLBACK, 'onUidUpdated', f'({UID}I)V', 'enqueueUidChangeLocked'),
        (OOM_CALLBACK, 'onProcessFreezabilityChanged', f'({STATE}ZIZII)V', 'freezeAppAsyncLSP'),
    ):
        refs = instructions(code, owner, source, descriptor)
        assert any(r.get('method', {}).get('name') == dest for r in refs), (base.name, 'UID idle freeze path', source, dest)
    local_start = instructions(code, AMS_LOCAL, 'startProcess', f'({STRING}{APP}ZZ{STRING}Landroid/content/ComponentName;ZI{STRING})V')
    lock = next(i for i, ref in enumerate(local_start) if ref.get('field', {}).get('name') == 'mGlobalLock')
    call = next(i for i, ref in enumerate(local_start) if ref.get('method', {}).get('descriptor') == START_PROCESS)
    assert any(ref['opcode'] == '1d' for ref in local_start[lock+1:call]), (base.name, 'process start lock')
    for owner, name, signature, dest, target in (
        (USER_CONTROLLER, 'broadcastBootCompletedIntent', BOOT_COMPLETED, USER_CONTROLLER[:-1] + '$Injector;', 'broadcastIntent'),
        (AMS, 'startProcessLocked', START_PROCESS, AM + 'ProcessList;', 'startProcessLocked'),
        (AM + 'ProcessList$2;', 'handleUnsolicitedMessage', '(Ljava/io/DataInputStream;I)Z', EXIT_TRACKER, 'scheduleNoteLmkdProcKilled'),
    ):
        refs = instructions(code, owner, name, signature)
        assert any(call['owner'] == dest and call['name'] == target
                   for ref in refs if (call := ref.get('method'))), (base.name, 'autostart', owner, name)
    queue = AM + 'BroadcastQueueImpl;'
    skip = AM + 'BroadcastSkipPolicy;'
    route = f'({AM}BroadcastProcessQueue;{BR}I{INTENT}){STRING}'
    receiver = f'({BR}Ljava/lang/Object;){STRING}'
    checked = f'({BR}Ljava/lang/Object;Z){STRING}'
    for owner, name, signature, dest, target, target_sig in (
        (queue, 'shouldSkipReceiver', route, skip, 'shouldSkipMessage', receiver),
        (skip, 'shouldSkipMessage', receiver, skip, 'shouldSkipMessage', checked),
        (skip, 'shouldSkipMessage', checked, skip, 'shouldSkipMessage', METHODS[skip]['shouldSkipMessage']),
    ):
        refs = instructions(code, owner, name, signature)
        assert any(call['owner'] == dest and call['name'] == target and call['descriptor'] == target_sig
                   for ref in refs if (call := ref.get('method'))), (base.name, 'boot delivery', owner, name)
    cold = instructions(code, queue, 'scheduleReceiverColdLocked', f'({AM}BroadcastProcessQueue;)Z')
    calls = [call['name'] for ref in cold if (call := ref.get('method'))]
    assert calls.index('shouldSkipReceiver') < calls.index('startProcessLocked'), (base.name, 'boot gate before cold start')
    visibility = instructions(code, VISIBILITY_HELPER, 'setActivityVisibilityState', VISIBILITY_SET)
    calls = [r['method']['name'] for r in visibility if r.get('method', {}).get('owner') == ACTIVITY]
    assert 'makeInvisible' in calls[calls.index('shouldBeVisibleUnchecked') + 1:], base.name
    for owner, name, sig in ((FREEZE_HANDLER, 'freezeProcess', f'({PROC})V'),
                             (OPTIMIZER, 'unfreezeAppInternalLSP', f'({PROC}IZ)Z')):
        refs = instructions(code, owner, name, sig)
        operations = [call['name'] for ref in refs if (call := ref.get('method')) and call['owner'] == FREEZER]
        assert operations.index('freezeBinder') < operations.index('setProcessFrozen'), (base.name, name)
    refs = instructions(code, FREEZER, 'setProcessFrozen', '(IIZ)V')
    assert any(call.get('owner') == ANDROID_PROCESS and call['name'] == 'setProcessFrozen' and call['descriptor'] == '(IIZ)V'
               for ref in refs if (call := ref.get('method'))), (base.name, 'native API path')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--lineageos', type=Path, help='directory containing the LineageOS device services.jar and framework.jar')
    args = parser.parse_args()
    if args.lineageos is not None:
        if not all((args.lineageos / name).is_file() for name in ('services.jar', 'framework.jar')):
            print(f'SKIP: missing LineageOS archives in {args.lineageos}')
            return 2
        verify(args.lineageos)
        verify_lineage_admission(args.lineageos)
        print('PASS: LineageOS 24.0 device DEX background-management ABI and dispatch contracts')
        return 0
    root = Path(__file__).resolve().parents[1] / 'verification'
    hosts = (root / 'navbar-system', root / 'pixel-qpr2-20261113')
    missing = [str(base / name) for base in hosts for name in ('services.jar', 'framework.jar') if not (base / name).is_file()]
    if missing:
        print('SKIP: missing archives: ' + ', '.join(missing))
        return 2
    for base in hosts:
        verify(base)
        print(f'PASS: {base.name} background-management ABI')
    return 0


if __name__ == '__main__':
    sys.exit(main())
