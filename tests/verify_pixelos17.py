"""Verify PixelOS 17.2 source contracts and the manifest-selected Pixel Launcher DEX.

The source tree and prebuilts are external. This does not build the ROM or run its hooks.
"""
from __future__ import annotations

import argparse
from functools import cache
from hashlib import sha256
from pathlib import Path
import subprocess
import sys
from xml.etree import ElementTree as ET
from zipfile import ZipFile

from verify_navbar_target import check_taskbar
from verify_pixel_darkaod_targets import instructions, read_with_code
from verify_pixel_ui_hooks import verify_launcher
from verify_pixel_window_targets import CHECKS, INHERITED, TargetSet, members

EXTERNAL = Path(__file__).resolve().parents[2] / "域外源码库"
MANIFEST = "9a1763be2da6f2763fefac2f0d6e9d381bedbcb8"
ANDROID_TAG = "refs/tags/android-17.0.0_r2"
BASE = "frameworks/base"
LAUNCHER = "vendor/pixel/launcher"
AOSP_LAUNCHER = "packages/apps/Launcher3"
ICONLOADER = "frameworks/libs/systemui"
GMS = "vendor/pixel/gms"
TELECOM = "packages/services/Telecomm"
TELEPHONY = "frameworks/opt/telephony"
SETTINGS = "packages/apps/Settings"
MEDIA = "packages/providers/MediaProvider"
VOLD = "system/vold"
CUSTOM = "vendor/custom"
PROJECTS = {
    BASE: ("android_frameworks_base", "ec8f3f4e679e4c964840182c1c6fa8b83aa8bca6"),
    LAUNCHER: ("proprietary_vendor_pixel_launcher", "a26288c54f8e2187941b3279d8eda1fe8cf0a542"),
    GMS: ("proprietary_vendor_pixel_gms-17.2", "4069da085dd46bcf84baf49494f9d72c170688e2"),
    TELECOM: ("android_packages_services_Telecomm", "cb44a032a3a8d313bd24cdbaec802795c3e1f13d"),
    TELEPHONY: ("android_frameworks_opt_telephony", "3db01dca9e74f150282c292ae7f03398f077b27b"),
    SETTINGS: ("android_packages_apps_Settings", "b803b39482ca3ba43baa95c8d1284805d3864b13"),
    MEDIA: ("android_packages_providers_MediaProvider", "47ba7bdd1aa93a77678ce075b6dc98d6c6ad2fb2"),
    VOLD: ("android_system_vold", "3fca65869f37cde63883fba0b91fd4ec6b089023"),
    CUSTOM: ("android_vendor_custom", "f7019d0bd656bba60cefc9f7ab11529c3264fa74"),
}
AOSP_PROJECTS = {
    AOSP_LAUNCHER: "91b64952f67240db038e90bfeed2c7e297697d9c",
    ICONLOADER: "0299634ef3abacd2110085a93bbd5ae8752c3950",
}
PHONE_SHA256 = "109196f424d10102896b2b6a96ac284ec42012db12fdf923632d4a9a7c58159c"
TABLET_SHA256 = "abde4cc6a729261eb9cc33723c8fe7ff8a81cd85340c775b7cedd0e07df06fa9"
PREBUILT = "common/proprietary/system_ext/priv-app/NexusLauncherRelease"
SERVER = "services/core/java/com/android/server"
UI = "packages/SystemUI/src/com/android/systemui"


def git(repo, *args):
    return subprocess.check_output(["git", "-C", str(repo), *args], text=True).strip()


def verify_manifest(manifest, source):
    assert git(manifest, "rev-parse", "HEAD") == MANIFEST, "PixelOS manifest revision changed"
    manifest_text = ET.fromstring(git(manifest, "show", "HEAD:default.xml"))
    defaults = manifest_text.find("default")
    assert defaults.get("revision") == ANDROID_TAG and defaults.get("remote") == "aosp"
    assert manifest_text.find("./remote[@name='github']").get("revision") == "refs/heads/seventeen-qpr2"
    assert manifest_text.find("./remote[@name='gitlab']").get("revision") == "seventeen-qpr2"
    assert "snippets/pixelos.xml" in {node.get("name") for node in manifest_text.findall("include")}
    projects = ET.fromstring(git(manifest, "show", "HEAD:snippets/pixelos.xml"))
    for path, (name, revision) in PROJECTS.items():
        project = projects.find(f"./project[@path='{path}']")
        assert project is not None and project.get("name") == f"PixelOS-AOSP/{name}", path
        assert project.get("remote") == ("gitlab" if path in (LAUNCHER, GMS) else "github"), path
        assert project.get("revision") is None, path
        assert git(source / path, "rev-parse", "HEAD") == revision, path
    for path, revision in AOSP_PROJECTS.items():
        project = manifest_text.find(f"./project[@path='{path}']")
        assert project is not None and project.get("name") == f"platform/{path}", path
        assert project.get("revision") is None and project.get("remote") is None, path
        assert projects.find(f"./project[@path='{path}']") is None, path
        assert git(source / path, "rev-parse", "HEAD") == revision, path


def verify_source(root):
    @cache
    def read(project, file):
        return " ".join(git(root / project, "show", f"HEAD:{file}").split())

    def require(project, file, *fragments):
        content = read(project, file)
        for fragment in fragments:
            assert fragment in content, (project, file, fragment)

    def base(file, *fragments):
        require(BASE, file, *fragments)

    base(f"{SERVER}/pm/UserTypeFactory.java", "customizeBuilders(builders, parser);",
         "builders.valueAt(i).createUserTypeDetails()", ".setName(USER_TYPE_PROFILE_CLONE)",
         ".setMaxAllowedPerParent(1)", ".setMediaSharedWithParent(true)", ".setDeleteAppWithParent(true)")
    base(f"{SERVER}/pm/UserManagerService.java", "mUserTypes = UserTypeFactory.getUserTypes();",
         "synchronized (mPackagesLock) { synchronized (mUsersLock) { final int userRemovability = getUserRemovabilityLockedLU(userId);",
         "return removeUserWithProfilesUnchecked(userId);", "addRemovingUserIdLU(userId);",
         "mPackagesLock = packagesLock;", "finishRemoveUser(userIdParam);")
    base(f"{SERVER}/pm/PackageManagerService.java",
         "new UserManagerService(context, pm,", "return snapshotComputer(true /*allowLiveComputer*/);", "return mLiveComputer;",
         "public void registerPackageMonitorCallback(@NonNull IRemoteCallback callback, int userId)")
    base(f"{SERVER}/pm/Computer.java", "ArrayMap<String, ? extends PackageStateInternal> getPackageStates();")
    base(f"{SERVER}/pm/Settings.java", "ps.setFirstInstallTime(currentTimeMillis, userHandle);")
    base("core/java/android/os/UserManager.java", "return mService.getRemainingCreatableProfileCount(userType, mUserId);",
         "UserHandle createProfile(@NonNull String name, @NonNull String userType,")
    base("core/java/android/app/IActivityManager.aidl", "boolean startProfile(int userId);")
    base("core/java/android/content/pm/IPackageManager.aidl", "int installExistingPackageAsUser(")
    base(f"{SERVER}/pm/BroadcastHelper.java", "extras.putBoolean(Intent.EXTRA_DATA_REMOVED, dataRemoved);",
         "extras.putBoolean(Intent.EXTRA_USER_INITIATED, !removedBySystem);",
         "extras.putBoolean(Intent.EXTRA_REMOVED_FOR_ALL_USERS, isRemovedForAllUsers);",
         "sendPackageBroadcastAndNotify(Intent.ACTION_PACKAGE_REMOVED, removedPackage, extras, 0, null /*targetPackage*/")
    base(f"{SERVER}/pm/PackageMonitorCallbackHelper.java",
         "uid = UserHandle.getUid(userId, UserHandle.getAppId(uid));",
         "intent.putExtra(Intent.EXTRA_USER_HANDLE, userId);", "callback.sendResult(bundle);")
    base("packages/PackageInstaller/src/com/android/packageinstaller/v2/model/UninstallRepository.kt",
         "uninstalledUser = intent.getParcelableExtra(Intent.EXTRA_USER, UserHandle::class.java)",
         "Process.myUserHandle() == userManager!!.getProfileParent(uninstalledUser!!)",
         ".packageManager.packageInstaller.uninstall(")
    print("PASS: native clone type/quota, per-user install/uninstall, package events and locked removal")

    base(f"{SERVER}/wm/ActivityTaskManagerService.java", 'return removeTask(taskId, "remove-by-pid#" + pid, uid, pid);',
         "removeTask(task, reason, callingUid, callingPid);",
         "mTaskSupervisor.removeTask(task, true, REMOVE_FROM_RECENTS, reason, callingUid, callingPid, null);",
         "getRecentTasks().removeAllVisibleTasks(mAmInternal.getCurrentUserId());")
    base(f"{SERVER}/wm/RecentTasks.java", "restoreRecentTasks(userId, persistedTaskIds, taskFiles);",
         "final ArrayList<Task> tasks = mTaskPersister.restoreTasksForUser(userId, taskFiles); synchronized (mService.mGlobalLock)",
         "mTasks.addAll(tasks); cleanupLocked(userId);",
         "notifyTaskRemoved(task, true /* wasTrimmed */, true /* killProcess */);")
    base(f"{SERVER}/wm/ActivityTaskSupervisor.java",
         "PooledLambda.obtainMessage(ActivityManagerInternal::cleanUpServices, mService.mAmInternal, task.mUserId, component, new Intent(baseIntent));",
         "if (!killProcess || task.mKillProcessesOnDestroyed)")
    base(f"{SERVER}/am/ActivityManagerService.java",
         "pm.setPackageStoppedState(packageName, true, user);",
         "ApplicationExitInfo.SUBREASON_UNKNOWN, callingUid, callingPid); finishForceStopPackageLocked(packageName, pkgUid);",
         "int userId, String reasonString, @Reason int reason, @SubReason int subReason, @OomAdjust int minOomAdj, int callingUid, int callingPid)",
         "mServices.cleanUpServicesLocked(userId, component, baseIntent);",
         "void stopAppForUserInternal(final String packageName, @UserIdInt final int userId, int callingUid, int callingPid)")
    base(f"{SERVER}/am/ActiveServices.java",
         "stopServiceLocked(sr, true, SERVICE_BIND_OOMADJ_POLICY_LEGACY, callingUid, callingPid);",
         "private void stopServiceLocked(ServiceRecord service, boolean enqueueOomAdj, @ServiceBindingOomAdjPolicy int serviceBindingOomAdjPolicy, int callingUid, int callingPid)",
         "private void bringDownServiceLocked(ServiceRecord r, boolean enqueueOomAdj, @ServiceBindingOomAdjPolicy int serviceBindingOomAdjPolicy, int callingUid, int callingPid)",
         'SERVICE_BIND_OOMADJ_POLICY_LEGACY, "app start mode restriction", -1, -1);',
         "boolean scheduleServiceRestartLocked(ServiceRecord r, boolean allowCancel)")
    print("PASS: actual HOME swipe/clear callers, task restoration, force-stop commit and service teardown")

    base(f"{SERVER}/wm/Session.java", "public AddWindowResult addToDisplay(", "public AddWindowResult addToDisplayAsUser(",
         "return mService.addWindow(this, window, attrs, viewVisibility, displayId, userId,")
    base(f"{SERVER}/wm/WindowManagerService.java", "public AddWindowResult addWindow(")
    options = "core/java/android/app/ActivityOptions.java"
    base(options, "boolean getLaunchedFromBubble()", "boolean getRemoveWithTaskOranizer()")
    for project_file in (options, f"{SERVER}/wm/ActivityStarter.java", f"{SERVER}/wm/Task.java"):
        assert "LaunchNextToBubble" not in read(BASE, project_file), project_file
    base(f"{SERVER}/wm/Task.java", "final boolean mRemoveWithTaskOrganizer;",
         "mRemoveWithTaskOrganizer = mActivityOptions.getRemoveWithTaskOranizer();")
    base("libs/WindowManager/Shell/src/com/android/wm/shell/taskview/TaskViewTransitions.java",
         "options.setRemoveWithTaskOrganizer(true);")
    base(f"{UI}/shade/data/repository/ShadeConfigRepository.kt", "var legacyUseSplitShade: Boolean by mutableStateOf(false)",
         "private fun updateFromResources()", "resources.getBoolean(R.bool.config_use_split_notification_shade)",
         "resources.getBoolean(R.bool.config_isFullWidthShade)", ".collect { updateFromResources() }")
    base(f"{UI}/common/ui/data/repository/ConfigurationRepository.kt",
         'trySendWithFailureLogging(Unit, "ConfigurationRepository#onConfigChanged")')
    base(f"{UI}/qs/composefragment/QSFragmentCompose.kt",
         "fun QuickQuickSettingsLayout( tiles: @Composable () -> Unit, media: @Composable () -> Unit, mediaInRow: Boolean,",
         "fun QuickSettingsLayout( brightness: @Composable () -> Unit, tiles: @Composable () -> Unit,")
    base(f"{UI}/statusbar/phone/StatusBarNotificationActivityStarter.java",
         "return sendPendingIntent(intent, fillInIntent, options, entry);")
    base(f"{UI}/navigationbar/gestural/DisplayBackGestureHandler.kt", "override fun pilferPointers() = inputMonitorCompat.pilferPointers()")
    print("PASS: native viewport, bubble ownership, notification handoff and hydrated SystemUI source")

    volume = f"{UI}/volume/dialog"
    base(f"{volume}/ui/binder/VolumeDialogViewBinder.kt",
         "private val viewModel: VolumeDialogViewModel,",
         "fun CoroutineScope.bind( dialog: Dialog, isVolumeDialogVertical: Boolean = true, shouldAnimateVisibility: Boolean = true,",
         "viewModel.fillTouchableBounds(this)")
    base(f"{volume}/VolumeDialog.kt", "setContentView(R.layout.volume_dialog)",
         "shouldAnimateVisibility = animation is VolumeDialogAnimation.Spring")
    base(f"{volume}/ui/viewmodel/VolumeDialogViewModel.kt", "private val touchableBoundsViews: MutableCollection<View>",
         "it.invokeOnCancellation { touchableBoundsViews.removeAll(views.toSet()) }")
    base(f"{volume}/settings/ui/binder/VolumeDialogSettingsButtonViewBinder.kt",
         "view.requireViewById<ImageButton>(R.id.volume_dialog_settings)", "button.setOnClickListener { viewModel.onButtonClicked() }")
    base("packages/SystemUI/res/layout/volume_dialog.xml", "<androidx.constraintlayout.widget.ConstraintLayout",
         'android:id="@+id/volume_dialog_main_slider_container"', 'android:id="@+id/volume_dialog_floating_sliders_container"')
    base("packages/SystemUI/AndroidManifest.xml", 'android:name="android.permission.MODIFY_AUDIO_ROUTING"',
         'android:name="android.permission.MANAGE_BIOMETRIC"')
    base("media/java/android/media/AudioPlaybackConfiguration.java", "PLAYER_TYPE_AAUDIO = 13;", "IPlayer getIPlayer()",
         "dest.writeStrongInterface(ips == null ? null : ips.getIPlayer());")
    base("media/java/android/media/PlayerProxy.java", "public void setVolume(float vol)", "public void applyVolumeShaper(")
    base(f"{SERVER}/audio/AudioService.java", "mPlaybackMonitor.getActivePlaybackConfigurations(")
    base(f"{SERVER}/audio/PlaybackActivityMonitor.java", "AudioSystem.newAudioPlayerId()", "void releasePlayer(int piid, int binderUid)")
    base("core/java/android/hardware/fingerprint/FingerprintManager.java",
         "public List<FingerprintSensorPropertiesInternal> getSensorPropertiesInternal()")
    base("core/java/android/hardware/fingerprint/FingerprintSensorPropertiesInternal.java", "boolean isAnyUdfpsType()")
    base(f"{UI}/keyguard/ui/view/DeviceEntryIconView.kt",
         "context: Context, attrs: AttributeSet?, defStyleAttrs: Int = 0, logger: TouchHandlingViewLogger? = null,",
         "IconType.FINGERPRINT -> lockIconState[0] = android.R.attr.state_middle")
    base(f"{UI}/keyguard/ui/binder/DeviceEntryIconViewBinder.kt",
         "fgIconView.setImageState( view.getIconState(viewModel.type, viewModel.useAodVariant),")
    base(f"{UI}/statusbar/phone/StatusIconContainer.java", "mIgnoredSlots.contains(icon.getSlot())")
    base("core/res/res/values/config.xml", 'name="status_bar_wifi">wifi', 'name="status_bar_mobile">mobile',
         'name="status_bar_stacked_mobile">stacked_mobile')
    qs = f"{UI}/qs/panels"
    base(f"{qs}/data/repository/QSColumnsRepository.kt", "@ShadeDisplayAware configurationRepository: ConfigurationRepository",
         "val columns: Flow<Int>", "resources.getInteger(R.integer.quick_settings_infinite_grid_num_columns)")
    base(f"{qs}/data/repository/QuickQuickSettingsRowRepository.kt",
         "resources.getInteger(R.integer.quick_qs_paginated_grid_num_rows)")
    base(f"{qs}/ui/compose/PaginatedGridLayout.kt", "integerResource(R.integer.quick_settings_paginated_grid_num_rows)")
    base(f"{qs}/ui/compose/infinitegrid/CommonTile.kt", "fun LargeTileLabels(", "private fun TileLabel(",
         "get() = dimensionResource(id = R.dimen.common_tile_default_tile_height)")
    base(f"{qs}/ui/compose/infinitegrid/Tile.kt", "fun ContentScope.Tile(", "private fun TileExpandable(",
         'return animateShapeAsState(targetValue = tileRadius(uiState), label = "QSTileCornerRadius")')
    base(f"{UI}/brightness/ui/compose/BrightnessSlider.kt", "drawSliderBackground: Boolean = true,")
    display = f"{SERVER}/display"
    base(f"{display}/DisplayPowerController.java", "private final HighBrightnessModeController mHbmController;",
         "private DisplayDevice mDisplayDevice;", "mBrightnessClamperController.setIsHbmAllowed(mHbmController.isHbmCurrentlyAllowed());",
         "mHandler = new DisplayControllerHandler(handler.getLooper());", "private void sendUpdatePowerState()")
    base(f"{display}/HighBrightnessModeController.java", "private final HighBrightnessModeState mState;",
         "return mState.isTimeAvailable() && !mState.isHdrLayerPresent() && mState.isAutoBrightnessEnabled() && !mState.isBlockedByLowPowerMode()",
         "int getHighBrightnessMode() { return mState.getHbmMode(); }",
         "mState.setHbmMode(newHbmMode);", "return BrightnessInfo.HIGH_BRIGHTNESS_MODE_SUNLIGHT;")
    base(f"{display}/mode/DisplayModeDirector.java", "public void start(SensorManager sensorManager)",
         "getDesiredDisplayModeSpecs(int displayId) { synchronized (mLock) { SparseArray<Vote> votes = mVotesStorage.getVotes(displayId);",
         "Display.Mode[] modes = mSupportedModesByDisplay.get(displayId);", "void notifyDesiredDisplayModeSpecsChangedLocked()")
    base(f"{display}/mode/VotesStorage.java", "SparseArray<Vote> getVotes(int displayId)", "GLOBAL_ID")
    base(f"{display}/mode/Vote.java", "static Vote forPhysicalRefreshRates(float minRefreshRate, float maxRefreshRate)",
         "static Vote forSupportedModes(List<Integer> modeIds)", 'return "PRIORITY_FLICKER_REFRESH_RATE_SWITCH";',
         'return "PRIORITY_LOW_POWER_MODE_RENDER_RATE";', 'return "PRIORITY_SKIN_TEMPERATURE";', 'return "PRIORITY_UDFPS";')
    print("PASS: QPR2 native volume animation and ownership, fingerprint layers, QS and display protection")

    require(TELECOM, "src/com/android/server/telecom/CallsManager.java",
            "void onCallFilteringComplete(Call incomingCall, CallFilteringResult result, boolean timeout)")
    phone = "src/java/com/android/internal/telephony"
    require(TELEPHONY, f"{phone}/InboundSmsHandler.java", "boolean processMessagePart(InboundSmsTracker tracker)",
            "block = BlockChecker.isBlocked(mContext, tracker.getDisplayAddress(), null);",
            "deleteFromRawTable(tracker.getDeleteWhere(), tracker.getDeleteWhereArgs(), DELETE_PERMANENTLY);")
    require(TELEPHONY, f"{phone}/BlockChecker.java",
            "return getBlockStatus(context, phoneNumber, extras) != BlockedNumberContract.STATUS_NOT_BLOCKED;")
    require(SETTINGS, "src/com/android/settings/applications/appinfo/AppInfoDashboardFragment.java",
            "mState.ensureIcon(mAppEntry);")
    base("core/java/android/util/IconDrawableFactory.java", "mPm.loadUnbadgedItemIcon(itemInfo, appInfo)")
    require(CUSTOM, "config/version.mk", "CUSTOM_PLATFORM_VERSION := 17.2", "net.pixelos.version=$(CUSTOM_VERSION_PROP)")
    require(CUSTOM, "config/pixel.mk", "WITH_GMS := true", "vendor/pixel/launcher/products/launcher.mk")
    require(LAUNCHER, "products/launcher.mk", "ifeq ($(WITH_GMS),true)",
            "$(call inherit-product, vendor/pixel/launcher/common/common-vendor.mk)")
    require(LAUNCHER, "common/common-vendor.mk",
            "NexusLauncherRelease ifeq ($(TARGET_IS_TABLET),true) PRODUCT_PACKAGES += \\ NexusLauncherReleaseTablet")
    require(LAUNCHER, "common/Android.bp", 'name: "NexusLauncherRelease"',
            'name: "NexusLauncherReleaseTablet"', '"Launcher3QuickStep"')
    assert "SystemUIGoogle.apk" not in git(root / GMS, "ls-tree", "-r", "--name-only", "HEAD")
    print("PASS: source call/SMS/Settings hooks, product and actual Launcher selection")

    launcher = "src/com/android/launcher3"
    require(AOSP_LAUNCHER, f"{launcher}/allapps/ActivityAllAppsContainerView.java",
            "private final int mType;", "public static final int MAIN = 0;",
            "void setup(@NonNull View rv, @Nullable Predicate<ItemInfo> matcher) { mAppsList.updateItemFilter(matcher);",
            "mAH.get(AdapterHolder.MAIN).setup(mainRecyclerView, mPersonalMatcher);")
    require(AOSP_LAUNCHER, f"{launcher}/allapps/AlphabeticalAppsList.java",
            "appSteam = appSteam.filter(mItemFilter);")
    require(AOSP_LAUNCHER, f"{launcher}/LauncherAppState.kt",
            "val model: LauncherModel,", "@JvmStatic fun getInstance(context: Context) = INSTANCE[context]")
    require(AOSP_LAUNCHER, f"{launcher}/LauncherModel.kt",
            "fun newModelCallbacks() = ModelLauncherCallbacks(this::enqueueModelUpdateTask)")
    require(AOSP_LAUNCHER, f"{launcher}/model/ModelLauncherCallbacks.kt",
            "override fun onPackageChanged(packageName: String, user: UserHandle) { taskExecutor.accept(PackageUpdatedTask(OP_UPDATE, user, packageName))")
    require(AOSP_LAUNCHER, f"{launcher}/SecondaryDropTarget.java",
            ".putExtra(Intent.EXTRA_USER, info.user); context.startActivity(i);")
    require(AOSP_LAUNCHER, f"{launcher}/BubbleTextView.java",
            "info.newIcon(getContext(), getIconCreationFlagsForInfo(info))")
    require(AOSP_LAUNCHER, f"{launcher}/model/data/ItemInfoWithIcon.java",
            "newIcon(Context context, @DrawableCreationFlags int creationFlags)",
            "bitmap.newIcon(context, creationFlags, iconShape)")
    require(ICONLOADER, f"iconloaderlib/{launcher}/icons/BitmapInfo.kt",
            "private fun getBadgeDrawable(context: Context, creationFlag: Int)",
            "getBadgeDrawable(context, creationFlags)", "flags.hasMask(FLAG_CLONE) -> BadgeType.CLONE")
    print("PASS: AOSP Launcher3 drawer, per-user model and uninstall, and native clone badge source")

    base(f"{SERVER}/am/ContentProviderHelper.java",
         "else if (isAuthorityRedirectedForCloneProfileCached(name)) { if (isMediaSharedWithParent) { userId = umInternal.getProfileParentId(userId);")
    media = "src/com/android/providers/media"
    require(MEDIA, f"{media}/LocalCallingIdentity.java", "int binderUid = Binder.getCallingUid();",
            "new LocalCallingIdentity(context, Binder.getCallingPid(), binderUid, user, callingPackage, callingAttributionTag)",
            "return checkPermissionReadImages( context, pid, uid, getPackageName(), attributionTag, targetSdkIsAtLeastT, forDataDelivery);")
    require(MEDIA, f"{media}/util/PermissionUtils.java", "? READ_MEDIA_IMAGES : READ_EXTERNAL_STORAGE;",
            "checkAppOpAllowingLegacy(context, OPSTR_READ_MEDIA_IMAGES, pid, uid, packageName, attributionTag,")
    print("PASS: parent MediaProvider routing retains the caller UID for native photo authorization")
    base(f"{SERVER}/StorageManagerService.java", "mUserSharesMediaWith.put(userId, parentUserId);",
         "mUserSharesMediaWith.put(parentUserId, userId);")
    require(MEDIA, f"{media}/util/UserCache.java", "userManager.isMediaSharedWithParent();")
    require(VOLD, "model/EmulatedVolume.cpp", "mSharedStorageMountPath = dstPath;", "UnmountTree(mSharedStorageMountPath)")
    print("LIMIT: native shared media is present; the reverse association and mount path are single-valued")


def verify_launcher_dex(phone, tablet):
    for apk, expected in ((phone, PHONE_SHA256), (tablet, TABLET_SHA256)):
        assert sha256(apk.read_bytes()).hexdigest() == expected, apk
    with ZipFile(phone) as phone_zip, ZipFile(tablet) as tablet_zip:
        names = [n for n in phone_zip.namelist() if n.startswith("classes") and n.endswith(".dex")]
        assert names == [n for n in tablet_zip.namelist() if n.startswith("classes") and n.endswith(".dex")]
        assert names and all(phone_zip.read(n) == tablet_zip.read(n) for n in names)
    p = "Lcom/android/launcher3/"
    drawer = p + "allapps/ActivityAllAppsContainerView;"
    holder = drawer[:-1] + "$AdapterHolder;"
    items = p + "allapps/AlphabeticalAppsList;"
    state = p + "LauncherAppState;"
    companion = state[:-1] + "$Companion;"
    model = p + "LauncherModel;"
    callbacks = p + "model/ModelLauncherCallbacks;"
    item, row = p + "model/data/ItemInfo;", p + "model/data/ItemInfoWithIcon;"
    bitmap, icon = p + "icons/BitmapInfo;", p + "icons/FastBitmapDrawable;"
    bubble = p + "BubbleTextView;"
    uninstall = p + "SecondaryDropTarget;"
    wrapper = "Lcom/android/systemui/shared/system/ActivityManagerWrapper;"
    checks = {c for c in CHECKS if c[0].startswith((p, "Lcom/android/quickstep/", "Lcom/google/android/apps/nexuslauncher/"))}
    targets = {drawer, holder, items, state, companion, model, callbacks, item, row, bitmap, icon, bubble, uninstall, wrapper}
    classes, dexes = read_with_code(phone, TargetSet(targets | {c[0] for c in checks}))
    for owner, kind, name, signature in sorted(checks):
        key = "descriptor" if kind == "methods" else "type"
        rows = members(classes, owner, kind) if (owner, kind, name, signature) in INHERITED else classes[owner][kind]
        assert any(m["name"] == name and m[key] == signature for m in rows), (owner, name, signature)

    def code(owner, name, sig):
        return instructions(dexes, owner, name, sig)

    def uses(stream, owner, name, sig, kind="method"):
        key = "descriptor" if kind == "method" else "type"
        assert any(i.get(kind) == {"owner": owner, "name": name, key: sig} for i in stream), (owner, name, sig)

    def field(owner, name, descriptor):
        assert any(f["name"] == name and f["type"] == descriptor for f in classes[owner]["fields"]), (owner, name, descriptor)

    predicate = "Ljava/util/function/Predicate;"
    ctx, user = "Landroid/content/Context;", "Landroid/os/UserHandle;"
    drawable = "Landroid/graphics/drawable/Drawable;"
    component = "Landroid/content/ComponentName;"
    setup = f"(Landroid/view/View;{predicate})V"
    field(holder, "mType", "B")
    uses(code(drawer, "rebindAdapters", "(Z)V"), holder, "setup", setup)
    uses(code(holder, "setup", setup), items, "mItemFilter", predicate, "field")
    uses(code(holder, "setup", setup), items, "onAppsUpdated", "()V")
    uses(code(items, "onAppsUpdated", "()V"), items, "mItemFilter", predicate, "field")
    field(item, "user", user)
    code(item, "getTargetComponent", f"(){component}")
    field(state, "model", model)
    code(companion, "getInstance", f"({ctx}){state}")
    code(model, "newModelCallbacks", f"(){callbacks}")
    uses(code(callbacks, "onPackageChanged", f"(Ljava/lang/String;{user})V"),
         p + "model/tasks/PackageUpdatedTask;", "<init>", f"([Ljava/lang/String;{user}Z)V")

    field(row, "bitmap", bitmap)
    field(bitmap, "badgeInfo", bitmap)
    uses(code(bubble, "setStandardIcon", f"({row})V"), row, "newIcon", f"(I{ctx}){icon}")
    factory = f"({ctx}I{p}icons/IconShape;){icon}"
    uses(code(row, "newIcon", f"(I{ctx}){icon}"), bitmap, "newIcon", factory)
    uses(code(bitmap, "newIcon", factory), bitmap, "getBadgeDrawable", f"(I{ctx}){drawable}")
    uses(code(bitmap, "getBadgeDrawable", f"(I{ctx}){drawable}"), bitmap, "getBadgeType", f"(){p}BadgeProvider$BadgeType;")
    uses(code(icon, "onBoundsChange", "(Landroid/graphics/Rect;)V"), drawable, "setBounds", "(IIII)V")
    uses(code(icon, "draw", "(Landroid/graphics/Canvas;)V"), drawable, "draw", "(Landroid/graphics/Canvas;)V")
    native_remove = code(uninstall, "performUninstall", f"({ctx}{component}{item}){component}")
    uses(native_remove, item, "user", user, "field")
    uses(native_remove, "Landroid/content/Intent;", "putExtra", "(Ljava/lang/String;Landroid/os/Parcelable;)Landroid/content/Intent;")
    uses(native_remove, ctx, "startActivity", "(Landroid/content/Intent;)V")
    assert any("android.intent.extra.USER" in d.strings for d in dexes)
    atm = "Landroid/app/IActivityTaskManager;"
    uses(code(wrapper, "removeTask", "(I)V"), atm, "removeTask", "(I)Z")
    uses(code(wrapper, "removeAllRecentTasks", "()V"), atm, "removeAllVisibleRecentTasks", "()V")
    print(f"PASS: {len(checks)} Launcher/Quickstep entries and native drawer, number badge, model, uninstall and recents calls")
    check_taskbar("PixelOS 17.2 Pixel Launcher", phone, PHONE_SHA256, qpr2=True)
    verify_launcher(phone)
    print("PASS: exact overlay recreation and native overlay resolution; phone/tablet code is identical")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, default=EXTERNAL / "PixelOS-17")
    parser.add_argument("--manifest", type=Path, default=EXTERNAL / "PixelOS-17-manifest")
    args = parser.parse_args()
    source, manifest = args.source.resolve(), args.manifest.resolve()
    apk_path = source / LAUNCHER / PREBUILT
    phone, tablet = (apk_path / f"NexusLauncherRelease{suffix}.apk" for suffix in ("", "Tablet"))
    projects = (*PROJECTS, *AOSP_PROJECTS)
    missing = [p for p in [manifest / ".git", *(source / p / ".git" for p in projects), phone, tablet] if not p.exists()]
    if missing:
        print("SKIP: PixelOS source or Launcher prebuilts missing", *missing, sep="\n")
        return 2
    verify_manifest(manifest, source)
    verify_source(source)
    verify_launcher_dex(phone, tablet)
    print("LIMIT: PixelOS framework/SystemUI are source checks; no ART hook or device behavior asserted")
    return 0


if __name__ == "__main__":
    sys.exit(main())
