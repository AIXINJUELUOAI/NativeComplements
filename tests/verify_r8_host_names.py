"""Verify final APK keeps host-loader reflection names (run after R8 packaging)."""
import sys
import zipfile
from pathlib import Path
import verify_signal_target as dex

PREFIX = "Ldev/local/sunwindowdemo/"
REQUIRED = {
    (PREFIX + "features/background/StartupAccountAccess;", "install"): {
        "addAccount", "addAccountAsUser", "startAddAccountSession",
        "getAuthToken", "hasFeatures", "getAccountsByFeatures", "getAccountByTypeAndFeatures",
        "confirmCredentialsAsUser", "updateCredentials", "startUpdateCredentialsSession",
        "finishSessionAsUser", "editProperties", "removeAccountAsUser", "bindToAuthenticator",
        "getServiceInfo", "mAuthenticatorCache", "mAccounts", "mExpectActivityLaunch", "componentInfo"},
    (PREFIX + "features/background/BackgroundProviderAccess;", "installAdmission"): {
        "getContentProviderImpl", "checkAssociationAndPermissionLocked", "isUserRunning"},
    (PREFIX + "features/background/StartupCompanionAccess;", "<init>"): {
        "companion.devicepresence.CompanionServiceConnector", "mUserId", "getComponentName", "isPrimary",
        "mService", "mBinding", "mUnbinding", "completeExceptionally",
        "LocalServices", "getService", "android.content.pm.PackageManagerInternal", "getPackageInfo"},
    (PREFIX + "features/background/StartupCompanionAccess;", "install"): {
        "companion.devicepresence.CompanionAppBinder", "companion.devicepresence.DevicePresenceProcessor",
        "companion.actionrequest.ActionRequestProcessor", "com.android.internal.infra.ServiceConnector$Impl",
        "com.android.internal.infra.ServiceConnector$Impl$CompletionAwareJob",
        "bindCompanionApp", "onRebindingCompanionApplicationTimeout", "getServiceConnectorForAssociation",
        "onDevicePresenceEvent", "onDevicePresenceEventByUuid", "notifyAndExemptApp",
        "postOnDevicePresenceEvent", "postOnActionRequested", "enqueue", "enqueueJobThread"},
    (PREFIX + "features/background/BackgroundBindAccess;", "installPendingServiceScope"): {
        "am.PendingIntentRecord", "am.PendingIntentRecord$Key", "key", "type", "uid", "getPackageName", "sendInner"},
    (PREFIX + "features/navbar/NavbarImeHost;", "<init>"): {
        "mContext", "mCurrentImeUserId", "mUserId", "mBindingController", "getCurDisplayId",
        "getInputMethodNavButtonFlagsLocked", "sendOnNavButtonFlagsChangedLocked",
        "android.view.DisplayInfo", "getDisplayInfo", "logicalWidth", "logicalHeight"},
    (PREFIX + "features/navbar/NavbarImeHost;", "install"): {
        "com.android.server.inputmethod.InputMethodManagerService", "com.android.server.inputmethod.UserData",
        "com.android.server.inputmethod.ImfLock", "com.android.server.inputmethod.IInputMethodInvoker",
        "attachNewInputLocked", "initializeImeLocked", "IME_NAV_READY"},
    (PREFIX + "features/navbar/NavbarRotationRecovery;", "<init>"): {
        "mRotationTouchHelperRepository", "mTaskAnimationManagerRepository", "mOverviewComponentObserver",
        "get", "getIfReady", "getContainerInterface", "isStarted", "getInputResource", "gestureState",
        "DEFAULT_STATE", "mRecentsAnimationStartPending", "isRecentsAnimationRunning", "mDisplayId",
        "mTaskListFrozen", "mExitOverviewRunnable", "getCurrentActiveRotation", "getDisplayRotation",
        "mOrientationTouchTransformer", "getQuickStepStartingRotation"},
    (PREFIX + "features/navbar/NavbarRotationRecovery;", "install"): {
        "com.android.quickstep.TouchInteractionHandler", "com.android.quickstep.RotationTouchHelper",
        "com.android.quickstep.TaskAnimationManager", "com.android.quickstep.OverviewComponentObserver",
        "com.android.quickstep.BaseContainerInterface", "com.android.quickstep.GestureState",
        "onInputEvent", "getDisplayId", "onDestroy", "onUserUnlocked", "onConfigurationChanged", "reset",
        "cleanUpRecentsAnimation", "com.android.quickstep.RecentsAnimationCallbacks",
        "com.android.quickstep.RotationTouchHelper$1", "onRecentTaskListFrozenChanged"},
    (PREFIX + "TaskCover;", "refreshScreenCorners"): {"com.android.internal.policy.ScreenDecorationsUtils"},
    (PREFIX + "WindowControls;", "buildControlsRoot"): {
        "android.view.ViewTreeObserver$OnComputeInternalInsetsListener", "android.view.ViewTreeObserver$InternalInsetsInfo"},
    (PREFIX + "features/navbar/NavbarHost;", "<init>"): {
        "mContext", "mNavBarMode", "mNavigationBarTransitions", "mBarBackground", "repositionNavigationBar",
        "providedInsets", "getType", "setInsetsSize"},
    (PREFIX + "features/navbar/NavbarHost;", "install"): {
        "com.android.systemui.navigationbar.views.NavigationBar", "android.view.InsetsFrameProvider",
        "getBarLayoutParamsForRotation", "onInit", "draw", "callApplicationOnCreate", "IMMERSIVE_PREFLIGHT_READY"},
    (PREFIX + "features/navbar/NavbarHandleHost;", "<init>"): {
        "mView", "mCurrentView", "mImeVisible", "mBottom", "mRadius", "mPaint", "isOverviewEnabled",
        "updateSlippery", "mPanelExpansionInteractor", "isFullyExpanded", "isFullyExpanded$1", "mTransientShown"},
    (PREFIX + "features/navbar/NavbarHandleHost;", "install"): {
        "getButtonLocations", "onDraw", "mOnComputeInternalInsetsListener",
        "onComputeInternalInsets", "setSlippery", "IMMERSIVE_HANDLE_READY"},
    (PREFIX + "features/navbar/NavbarHandleHost;", "installSecondaryDraw"): {
        "mOrientationHandle", "com.android.systemui.navigationbar.gestural.QuickswitchOrientedNavHandle", "mDeltaRotation", "computeHomeHandleBounds", "onDraw"},
    (PREFIX + "features/navbar/NavbarHandleHost;", "installRedrawHooks"): {
        "reorient", "setWindowState", "showTransient", "abortTransient", "onSystemBarAttributesChanged"},
    (PREFIX + "features/navbar/NavbarTaskbarHost;", "<init>"): {
        "context", "mIsDestroyed", "mDragLayer", "mWindowManager", "mWindowLayoutParams",
        "mBackgroundRenderer", "mControllers", "navbarButtonsViewController", "mTaskbarTransitions",
        "mBarBackground", "isGestureNav", "onTaskbarOrBubblebarWindowHeightOrInsetsChanged", "getType", "setInsetsSize"},
    (PREFIX + "features/navbar/NavbarTaskbarHost;", "install"): {
        "com.android.launcher3.taskbar.TaskbarInsetsController", "android.view.InsetsFrameProvider",
        "draw", "dispatchDraw", "callApplicationOnCreate"},
    (PREFIX + "features/navbar/NavbarTaskbarHost;", "providerSetter"): {"setProviderInsets"},
    (PREFIX + "features/navbar/NavbarTaskbarHost;", "watchVisualFlags"): {"updateSysuiStateFlags"},
    (PREFIX + "features/navbar/NavbarTaskbarHandleHost;", "installNativeSamplingBounds"): {"updateSampledRegion"},
    (PREFIX + "features/navbar/NavbarTaskbarHandleHost;", "<init>"): {
        "mTaskbarInsetsComputer", "mTouchableInsets", "touchableRegion", "stashedHandleViewController",
        "mStashedHandleView", "mStashedHandleBounds", "isPhoneGestureNavMode"},
    (PREFIX + "features/navbar/NavbarTaskbarHandleHost;", "install"): {
        "onComputeInternalInsets", "getOutline", "android.view.ViewTreeObserver$InternalInsetsInfo"},
    (PREFIX + "features/navbar/NavbarTaskbarHandleHost;", "installRevealOutline"): {
        "com.android.launcher3.anim.RoundedRectRevealOutlineProvider", "getOutline"},
    (PREFIX + "features/navbar/NavbarTaskbarSampling;", "<init>"): {
        "com.android.wm.shell.shared.handles.RegionSamplingHelper", "$SamplingCallback", "mSamplingRequestBounds",
        "mSamplingEnabled", "updateSamplingListener"},
    (PREFIX + "features/navbar/NavbarTransientBars;", "install"): {
        "com.android.systemui.navigationbar.TaskbarDelegate", "mTaskbarTransientShowing",
        "mDefaultDisplayId", "showTransient", "abortTransient"},
    (PREFIX + "features/navbar/NavbarShadeVisibility;", "<init>"): {
        "mSourceConsumers", "getInsetsHint", "applyRequestedVisibilityAndPositionToControl", "getAnimationType"},
    (PREFIX + "features/navbar/NavbarShadeVisibility;", "install"): {
        "applyAnimation", "android.view.InsetsController", "android.view.InsetsSourceConsumer"},
    (PREFIX + "BackBridge;", "installEdgeTouchAdmission"): {"kotlin.Unit", "com.android.systemui.shared.system.InputMonitorCompat", "inputMonitorCompat", "mInputMonitor", "pilferPointers"},
    (PREFIX + "features/shade/ComposeShadeLayout;", "resolve"): {"com.android.systemui.shade.data.repository.ShadeConfigRepository",
        "getLegacyUseSplitShade", "resources", "onConfigChanged",
        "com.android.systemui.common.ui.data.repository.ConfigurationRepositoryImpl$onConfigurationChange$1$callback$1"},
    (PREFIX + "features/shade/ComposeShadeLayout;", "emitter"): {"kotlin.coroutines.Continuation", "emit"},
    (PREFIX + "features/shade/MobileSignalBinder;", "install"): {"com.android.systemui.statusbar.pipeline.mobile.ui.binder.MobileIconBinder"},
    (PREFIX + "features/shade/SignalDisplay;", "install"): {"kotlin.Pair"},
    (PREFIX + "features/shade/SignalDisplay;", "installStacked"): {
        "kotlin.Pair", "androidx.compose.runtime.ParcelableSnapshotMutableIntState",
        "androidx.compose.runtime.Composer", "androidx.compose.ui.Modifier"},
    (PREFIX + "features/shade/StackedSignalDisplay;", "<init>"): {"sun.misc.Unsafe"},
    (PREFIX + "TaskCleanupGuard;", "install"): {"com.android.server.am.ActivityManagerService", "forceStopPackage"},
    (PREFIX + "features/appvolume/MediaVolumeAccess;", "resolve",
     "(Ljava/lang/ClassLoader;)" + PREFIX + "features/appvolume/MediaVolumeAccess;"): {
        "kotlinx.coroutines.CoroutineScope",
        "com.android.systemui.volume.dialog.ui.binder.VolumeDialogViewBinder"},
    (PREFIX + "features/appvolume/MediaVolumeAccess;", "resolve",
     "(" + "Ljava/lang/Class;" * 4 + ")" + PREFIX + "features/appvolume/MediaVolumeAccess;"): {
        "viewModel", "touchableBoundsViews", "visibilityInteractor", "resetDismissTimeout", "isVolumeDialogVertical"},
    (PREFIX + "features/appvolume/MediaVolumeModule;", "installSideMixer"): {
        "androidx.constraintlayout.widget.ConstraintLayout", "androidx.constraintlayout.widget.ConstraintLayout$LayoutParams"},
    (PREFIX + "features/appvolume/MediaPlayers;", "<init>"): {"getIPlayer", "getPlayerInterfaceId", "PLAYER_TYPE_AAUDIO"},
    (PREFIX + "features/manualhbm/ManualHbmAccess;", "resolve"): {
        "mBrightnessRangeController", "mHbmController", "mDisplayDevice", "getHighBrightnessMode"},
    (PREFIX + "features/manualhbm/ManualHbmAccess;", "limits",
     "(Ljava/lang/Class;)" + PREFIX + "features/manualhbm/ManualHbmAccess$Limits;"): {
        "mState", "mIsHdrLayerPresent", "isHdrLayerPresent"},
    (PREFIX + "features/shade/OutdoorRefreshModule;", "installHooks"): {"mVotesStorage", "mSupportedModesByDisplay", "priorityToString"},
    (PREFIX + "features/shade/LockscreenFingerprintLayers;", "hasUdfps"): {"getSensorPropertiesInternal", "isAnyUdfpsType"},
    (PREFIX + "features/minusone/LauncherMinusOne;", "connect"): {
        "com.android.launcher3.qsb.OSEManager", "reloadOse", "recreateOverlay"},
}

# Verify the delivered APK includes the restored runtime and the integrated navigation host.
RUNTIME_METHODS = {
    "WindowEngine": {"blockBackgroundTouch", "trackTouchGuard", "clientOwner", "ownerInsets", "idle", "mayAllowResize", "visibleFullscreen", "endClosedApplications"},
    "WindowPolicy": {"backgroundTouchGuard", "startsTouchGuard", "coveredFullscreen"},
    "BackBridge": {"connect", "installEdgeTouchAdmission"},
    "Config": {"longBackWindow"},
    "TaskCover": {"beforeReveal", "canRetarget", "reusesPresentation", "handoff"},
    "TaskCleanupGuard": {"install", "delay", "acquired", "check"},
    "LaunchCoverFlow": {"ready", "changed", "visibility"},
    "WindowControls": {"buildControlsRoot", "fillTouchRegion"},
    "SystemUiHost": {"cornerInput", "cancelCornerInput", "showFan", "hideFan"},
    "CornerGesture": {"event", "abandon"},
    "features/edgetouch/EdgeInputFilter": {"install", "sync"},
    "features/edgetouch/EdgeInputPolicy": {"accepted", "regions"},
    "features/iconlayers/IconOverrides": {"prune"},
    "features/iconlayers/IconPolicy": {"batch"},
    "features/navbar/NavbarModule": {"onModuleLoaded", "onPackageLoaded"},
    "features/navbar/NavbarHost": {"install", "eligible", "onLayout", "applyNavigationInset", "hideBackground", "applySettings", "refreshBars", "log"},
    "features/navbar/NavbarHandleHost": {"install", "reserveTouch", "keepGestureInNavigationWindow"},
    "features/navbar/NavbarTaskbarHost": {"install", "eligible", "onProvider", "hideBackground", "applySettings", "refreshControllers"},
    "features/navbar/NavbarTaskbarHandleHost": {"install", "applyOutline", "applyTouch", "applySlip"},
    "features/navbar/NavbarShadeVisibility": {"install", "sync", "syncNavigationControl"},
    "core/HostSnapshot": {"read", "cached", "store"},
    "features/iconlayers/IconAssets": {"imageBytes"},
    "features/iconlayers/IconImages": {"notificationSize"},
}

REMOVED_NAVBAR_CLASSES = {
    "NavbarApp", "NavbarSystem", "NavbarContainer", "NavbarRules", "NavbarStructure", "NavbarSignature",
    "NavbarTrace", "NavbarLabelHost", "NavbarViewTree", "NavbarInsets", "NavbarReflect",
    "NavbarColorCache", "NavbarColors", "NavbarWindowLayer", "NavbarLayout", "NavbarScreenKt",
}
REMOVED_NAVBAR_OWNERS = {PREFIX + "features/navbar/" + name + ";" for name in REMOVED_NAVBAR_CLASSES}


def check(apk, window=False):
    excluded = {"features/navbar/", "features/edgetouch/", "features/shade/", "features/appvolume/", "features/manualhbm/", "features/minusone/"}
    shared = lambda owner: not any(owner.startswith(prefix) for prefix in excluded) and owner not in {"features/iconlayers/IconOverrides", "features/iconlayers/IconPolicy", "features/iconlayers/IconImages"}
    required = {key: value for key, value in REQUIRED.items() if not window or shared(key[0][len(PREFIX):])}
    runtime = {PREFIX + owner + ";": methods for owner, methods in RUNTIME_METHODS.items() if not window or shared(owner)}
    dex.TARGETS = {key[0] for key in required} | set(runtime)
    found = set()
    runtime_found = set()
    with zipfile.ZipFile(apk) as archive:
        for name in archive.namelist():
            if not name.endswith(".dex"):
                continue
            data = dex.Dex(archive.read(name))
            # Inspect definitions, not type references: include nested remnants without parsing every class body.
            owners = {data.types[data.u32(data.u32(100) + 32 * i)] for i in range(data.u32(96))}
            if PREFIX + "features/appvolume/AppMixerView;" in owners:
                raise RuntimeError("Removed application volume sheet still present in final DEX")
            obsolete = {owner for owner in owners if owner.split("$", 1)[0].rstrip(";") + ";" in REMOVED_NAVBAR_OWNERS}
            if obsolete:
                raise RuntimeError(f"Removed navigation runtime still present in final DEX: {sorted(obsolete)}")
            for owner, cls in data.classes.items():
                if owner == PREFIX + "BackBridge;":
                    retired = {"cancelNativeUp", "abort", "observe", "finish", "installCornerTouch"}
                    assert not retired & {method["name"] for method in cls["methods"]}, "Retired window gesture execution in final APK"
                if owner in runtime:
                    missing = runtime[owner] - {method["name"] for method in cls["methods"]}
                    if missing:
                        raise RuntimeError(f"Missing integrated runtime methods in {owner}: {sorted(missing)}")
                    runtime_found.add(owner)
                for method in cls["methods"]:
                    key = owner, method["name"]
                    exact = (*key, method["descriptor"])
                    if exact in required:
                        key = exact
                    if key not in required:
                        continue
                    strings = set()
                    for ins in data.instructions(owner, method["name"], method["descriptor"]):
                        if ins["opcode"] == "1a":
                            strings.add(data.strings[ins["units"][1]])
                        elif ins["opcode"] == "1b":
                            strings.add(data.strings[ins["units"][1] | ins["units"][2] << 16])
                    missing = required[key] - strings
                    if missing:
                        raise RuntimeError(f"Host ABI name rewritten/removed in {key}: {sorted(missing)}")
                    found.add(key)
    if found != set(required):
        raise RuntimeError(f"Missing hook methods: {set(required) - found}")
    if runtime_found != set(runtime):
        raise RuntimeError(f"Missing integrated runtime classes: {set(runtime) - runtime_found}")
    print("PASS: final DEX retains Kotlin/Compose host-loader reflection names at all checked hooks")
    print("PASS: final DEX includes expected " + ("standalone window" if window else "full window, icon and immersive") + " runtime; removed navigation runtime absent")

if __name__ == "__main__":
    check(Path(sys.argv[1]))
