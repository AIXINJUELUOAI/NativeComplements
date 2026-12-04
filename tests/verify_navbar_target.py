"""Read-only exact SystemUI/framework preflight for the immersive navigation host."""
from pathlib import Path
import hashlib
import zipfile
import verify_signal_target as dex

ROOT = Path(__file__).resolve().parents[1]
NAV = "Lcom/android/systemui/navigationbar/views/NavigationBar;"
NAV_VIEW = "Lcom/android/systemui/navigationbar/views/NavigationBarView;"
HANDLE = "Lcom/android/systemui/navigationbar/gestural/NavigationHandle;"
ORIENTED = "Lcom/android/systemui/navigationbar/gestural/QuickswitchOrientedNavHandle;"
VIEW_CONTROLLER = "Lcom/android/systemui/util/ViewController;"
PANEL = "Lcom/android/systemui/shade/domain/interactor/PanelExpansionInteractor;"
REGION_REQUEST = "(ZZ)Landroid/graphics/Region;"
INTERNAL_INSETS = "(Landroid/view/ViewTreeObserver$InternalInsetsInfo;)V"
PARAMS = "Landroid/view/WindowManager$LayoutParams;"
PROVIDER = "Landroid/view/InsetsFrameProvider;"
TRANSITIONS = "Lcom/android/systemui/shared/statusbar/phone/BarTransitions;"
NAV_TRANSITIONS = "Lcom/android/systemui/navigationbar/views/NavigationBarTransitions;"
BACKGROUND = "Lcom/android/systemui/shared/statusbar/phone/BarTransitions$BarBackgroundDrawable;"
METHODS = {
    NAV: [("getBarLayoutParamsForRotation", "(I)" + PARAMS), ("repositionNavigationBar", "(I)V"), ("onInit", "()V"),
          ("setWindowState", "(III)V"), ("showTransient", "(IIZ)V"), ("abortTransient", "(II)V"),
          ("onSystemBarAttributesChanged",
           "(II[Lcom/android/internal/view/AppearanceRegion;ZIILjava/lang/String;[Lcom/android/internal/statusbar/LetterboxDetails;)V")],
    "Landroid/app/Instrumentation;": [("callApplicationOnCreate", "(Landroid/app/Application;)V")],
    PROVIDER: [("getType", "()I"), ("setInsetsSize", "(Landroid/graphics/Insets;)" + PROVIDER)],
    BACKGROUND: [("draw", "(Landroid/graphics/Canvas;)V")],
    NAV_TRANSITIONS: [],
    NAV_VIEW: [("isOverviewEnabled", "()Z"), ("updateSlippery", "()V"), ("setSlippery", "(Z)V"), ("reorient", "()V")],
    ORIENTED: [("computeHomeHandleBounds", "()Landroid/graphics/RectF;")],
    HANDLE: [("onDraw", "(Landroid/graphics/Canvas;)V")],
}
FIELDS = {
    NAV: [("mContext", "Landroid/content/Context;"), ("mNavBarMode", "I"),
          ("mNavigationBarTransitions", NAV_TRANSITIONS), ("mImeVisible", "Z"),
          ("mOrientationHandle", ORIENTED), ("mTransientShown", "Z")],
    NAV_VIEW: [("mCurrentView", "Landroid/view/View;"), ("mPanelExpansionInteractor", PANEL)],
    HANDLE: [("mBottom", "F"), ("mRadius", "F"), ("mPaint", "Landroid/graphics/Paint;")],
    ORIENTED: [("mDeltaRotation", "I")],
    VIEW_CONTROLLER: [("mView", "Landroid/view/View;")],
    PARAMS: [("providedInsets", "[" + PROVIDER)],
    TRANSITIONS: [("mBarBackground", BACKGROUND)],
}
ARCHIVES = {
    "current API37": [
        ("verification/navbar-system/framework.jar", "89faef564a6b48459c5ffa39ff73523801481524b669493b5b054709cc0e734f"),
        ("verification/split-shade-device/SystemUI.apk", "a4bf853b529f6ec7480409fa4f6ba53044a2e409f84c8f20bd320e928c883972"),
    ],
    "Pixel QPR2 20261113": [
        ("verification/pixel-qpr2-20261113/framework.jar", "466ba9aa9934aa5bc113f9ee738e3fd66cf92b0bb3d02a144d0669b59381015f"),
        ("verification/pixel-qpr2-20261113/apk/SystemUIGoogle.apk", "458b481b241552d67d33963f3cb449a9e5e53d4cfcd28e8bb1d919b814fd982f"),
    ],
}


def dex_views(raw):
    """DEX 041 logical headers share offsets into the physical container."""
    header = 0
    while True:
        view = bytearray(raw)
        if header:
            view[:120] = raw[header:header + 120]
        yield dex.Dex(view)
        if raw[header + 4:header + 7] != b"041":
            break
        size = int.from_bytes(raw[header + 32:header + 36], "little")
        assert size >= 120, ("invalid logical DEX size", header, size)
        header += size
        if header == len(raw):
            break
        assert header < len(raw) and raw[header:header + 4] == b"dex\n", ("invalid DEX header", header)


def check(label, artifacts):
    listener_suffix = {"current API37": "19", "Pixel QPR2 20261113": "9"}[label]
    listener = NAV[:-1] + "$$ExternalSyntheticLambda" + listener_suffix + ";"
    dex.TARGETS = set(METHODS) | set(FIELDS) | {listener, PANEL}
    classes, definitions = {}, {}
    for relative, expected_hash in artifacts:
        path = ROOT / relative
        raw = path.read_bytes()
        assert hashlib.sha256(raw).hexdigest() == expected_hash, relative
        with zipfile.ZipFile(path) as archive:
            for name in archive.namelist():
                if not name.startswith("classes") or not name.endswith(".dex") or "/" in name:
                    continue
                for data in dex_views(archive.read(name)):
                    for owner, cls in data.classes.items():
                        assert owner not in classes, ("duplicate definition", owner, relative, name)
                        classes[owner] = cls
                        definitions[owner] = data
    for owner, methods in METHODS.items():
        assert owner in classes, (label, owner)
        for name, descriptor in methods:
            matches = [m for m in classes[owner]["methods"] if m["name"] == name and m["descriptor"] == descriptor]
            assert len(matches) == 1 and matches[0]["access_flags"] & 1, (label, owner, name, descriptor)
    for owner, fields in FIELDS.items():
        assert owner in classes, (label, owner)
        for name, field_type in fields:
            assert any(f["name"] == name and f["type"] == field_type for f in classes[owner]["fields"]), (label, owner, name, field_type)
    # These are the two direct getter callers deoptimized by NavbarHost, including initial addView.
    for caller, descriptor, update in [("onInit", "()V", "addView"), ("repositionNavigationBar", "(I)V", "updateViewLayout")]:
        instructions = definitions[NAV].instructions(NAV, caller, descriptor)
        calls = [ins["method"] for ins in instructions if "method" in ins]
        assert sum(m["owner"] == NAV and m["name"] == "getBarLayoutParamsForRotation"
                   and m["descriptor"] == "(I)" + PARAMS for m in calls) == 2, (label, caller)
        assert any(m["owner"] == "Landroid/view/WindowManager;" and m["name"] == update
                   and m["descriptor"] == "(Landroid/view/View;Landroid/view/ViewGroup$LayoutParams;)V" for m in calls), (label, caller)
    assert classes[NAV_TRANSITIONS]["superclass"] == TRANSITIONS, label
    assert classes[NAV]["superclass"] == VIEW_CONTROLLER, label
    assert any(f["name"] == "mOnComputeInternalInsetsListener" and f["type"] == listener
               for f in classes[NAV]["fields"]), label
    touch = definitions[listener].instructions(listener, "onComputeInternalInsets", INTERNAL_INSETS)
    assert any(i.get("method", {}) == {"owner": NAV, "name": "getButtonLocations", "descriptor": REGION_REQUEST}
               for i in touch), label
    assert any(i.get("method", {}).get("name") == "setTouchableInsets" for i in touch), label
    draw = definitions[HANDLE].instructions(HANDLE, "onDraw", "(Landroid/graphics/Canvas;)V")
    assert any(i.get("method", {}) == {"owner": "Landroid/graphics/Canvas;", "name": "drawRoundRect",
                                      "descriptor": "(FFFFFFLandroid/graphics/Paint;)V"} for i in draw), label
    assert classes[ORIENTED]["superclass"] == HANDLE, label
    draw = definitions[ORIENTED].instructions(ORIENTED, "onDraw", "(Landroid/graphics/Canvas;)V")
    assert {i["method"]["name"] for i in draw if "method" in i} == {"computeHomeHandleBounds", "drawRoundRect"}, label
    panel_expanded = "isFullyExpanded" if label == "current API37" else "isFullyExpanded$1"
    assert any(m["name"] == panel_expanded and m["descriptor"] == "()Z" for m in classes[PANEL]["methods"]), label
    update_slippery = definitions[NAV_VIEW].instructions(NAV_VIEW, "updateSlippery", "()V")
    assert any(i.get("method", {}) == {"owner": NAV_VIEW, "name": "setSlippery", "descriptor": "(Z)V"}
               for i in update_slippery), label
    set_slippery = definitions[NAV_VIEW].instructions(NAV_VIEW, "setSlippery", "(Z)V")
    assert any(i.get("field", {}).get("name") == "flags" for i in set_slippery), label
    assert any(i.get("method", {}).get("name") == "updateViewLayout" for i in set_slippery), label
    background = definitions[BACKGROUND].instructions(BACKGROUND, "draw", "(Landroid/graphics/Canvas;)V")
    read_fields = {ins["field"]["name"] for ins in background if "field" in ins and ins["opcode"] in ("52", "54", "55")}
    assert {"mMode", "mColor", "mGradientAlpha", "mAnimating"} <= read_fields, label
    draw_calls = {(ins["method"]["owner"], ins["method"]["name"], ins["method"]["descriptor"])
                  for ins in background if "method" in ins}
    assert {
        ("Landroid/graphics/Canvas;", "drawRect", "(Landroid/graphics/Rect;Landroid/graphics/Paint;)V"),
        ("Landroid/graphics/Canvas;", "drawPaint", "(Landroid/graphics/Paint;)V"),
        ("Landroid/graphics/drawable/Drawable;", "draw", "(Landroid/graphics/Canvas;)V"),
        ("Landroid/graphics/drawable/Drawable;", "invalidateSelf", "()V"),
    } <= draw_calls, label
    print(f"PASS: {label}: archive hashes, exact navigation/Insets/background members, native refresh, handle draw and touch-region/transfer calls")


def check_taskbar(label, relative, digest, qpr2=False):
    base = "Lcom/android/launcher3/taskbar/"
    controller, owner = base + "TaskbarInsetsController;", base + "TaskbarActivityContext;"
    layer, renderer = base + "TaskbarDragLayer;", base + "TaskbarBackgroundRenderer;"
    controllers, buttons = base + "TaskbarControllers;", base + "NavbarButtonsViewController;"
    transitions = base + "TaskbarTransitions;"
    gesture = "Lcom/android/quickstep/AbsSwipeUpHandler;"
    logic = "Lcom/android/quickstep/SwipeUpAnimationLogic;"
    handle = "Lcom/android/quickstep/RemoteTargetGluer$RemoteTargetHandle;"
    simulator = "Lcom/android/quickstep/util/TaskViewSimulator;"
    reveal = "Lcom/android/launcher3/anim/RoundedRectRevealOutlineProvider;"
    stashed_handle = base + "StashedHandleView;"
    sampler = "Lcom/android/wm/shell/shared/handles/RegionSamplingHelper;"
    sample_callback = sampler[:-1] + "$SamplingCallback;"
    outline = "(Landroid/view/View;Landroid/graphics/Outline;)V"
    setter = "(" + PROVIDER + ("IIII" if qpr2 else "II") + ")V"
    notify_descriptor = "(Z)V" if qpr2 else "()V"
    methods = {
        controller: [("setProviderInsets", setter),
                     ("onTaskbarOrBubblebarWindowHeightOrInsetsChanged", "()V")],
        owner: [("isGestureNav", "()Z"), ("notifyUpdateLayoutParams", notify_descriptor), ("updateSysuiStateFlags", "(JZ)V")],
        stashed_handle: [("updateSampledRegion", "(Landroid/graphics/Rect;)V")],
        sampler: [("<init>", "(Landroid/view/View;" + sample_callback
                   + "Ljava/util/concurrent/Executor;Ljava/util/concurrent/Executor;)V"),
                  ("updateSamplingListener", "()V"), ("stopAndDestroy", "()V")],
        sample_callback: [("getSampledRegion", "()Landroid/graphics/Rect;"), ("onRegionDarknessChanged", "(Z)V")],
        layer: [("dispatchDraw", "(Landroid/graphics/Canvas;)V")],
        reveal: [("getOutline", outline)],
        renderer: [("draw", "(Landroid/graphics/Canvas;)V")],
        gesture: [("applyScrollAndTransform", "()V")],
        simulator: [("getCurrentCropRect", "()Landroid/graphics/RectF;"), ("getCurrentMatrix", "()Landroid/graphics/Matrix;")],
        BACKGROUND: [("draw", "(Landroid/graphics/Canvas;)V")],
    }
    fields = {
        controller: [("context", owner)],
        owner: [("mIsDestroyed", "Z"), ("mDragLayer", layer), ("mControllers", controllers),
                ("mWindowManager", "Landroid/view/WindowManager;"), ("mWindowLayoutParams", PARAMS),
                ("mLastUpdatedLayoutParams", PARAMS)],
        layer: [("mBackgroundRenderer", renderer)],
        controllers: [("navbarButtonsViewController", buttons)],
        buttons: [("mTaskbarTransitions", transitions)],
        sampler: [("mSamplingRequestBounds", "Landroid/graphics/Rect;"), ("mWindowVisible", "Z"),
                  ("mSamplingEnabled", "Z"), ("mFirstSamplingAfterStart", "Z"), ("mLastMedianLuma", "F")],
        logic: [("mRemoteTargetHandles", "[" + handle)],
        handle: [("mTaskViewSimulator", simulator)],
        TRANSITIONS: [("mBarBackground", BACKGROUND)],
    }
    dex.TARGETS = set(methods) | set(fields) | {transitions}
    path = ROOT / relative
    assert hashlib.sha256(path.read_bytes()).hexdigest() == digest, relative
    classes, definitions = {}, {}
    with zipfile.ZipFile(path) as archive:
        for name in archive.namelist():
            if not name.startswith("classes") or not name.endswith(".dex") or "/" in name:
                continue
            for data in dex_views(archive.read(name)):
                for key, cls in data.classes.items():
                    assert key not in classes, key
                    classes[key], definitions[key] = cls, data
    for key, required in methods.items():
        for name, descriptor in required:
            assert any(m["name"] == name and m["descriptor"] == descriptor for m in classes[key]["methods"]), (key, name, descriptor)
    for key, required in fields.items():
        for name, kind in required:
            assert any(f["name"] == name and f["type"] == kind for f in classes[key]["fields"]), (key, name, kind)
    assert classes[transitions]["superclass"] == TRANSITIONS
    assert classes[gesture]["superclass"] == logic
    assert classes[reveal]["superclass"] == "Landroid/view/ViewOutlineProvider;"
    reveal_draw = definitions[reveal].instructions(reveal, "getOutline", outline)
    assert any(i.get("method", {}).get("name") == "setRoundRect" for i in reveal_draw)
    transform = definitions[gesture].instructions(gesture, "applyScrollAndTransform", "()V")
    assert any(i.get("method", {}).get("owner") == simulator
               and i["method"]["name"] == "apply" for i in transform)
    refresh = definitions[controller].instructions(controller, "onTaskbarOrBubblebarWindowHeightOrInsetsChanged", "()V")
    calls = [ins["method"] for ins in refresh if "method" in ins]
    assert sum(m["owner"] == controller and m["name"] == "setProviderInsets" and m["descriptor"] == setter for m in calls) == 2
    assert any(ins.get("field", {}).get("name") == "paramsForRotation" for ins in refresh)
    assert any(m["owner"] == owner and m["name"] == "notifyUpdateLayoutParams" for m in calls)
    provider_calls = [i["method"] for i in definitions[controller].instructions(controller, "setProviderInsets", setter) if "method" in i]
    assert any(m["owner"] == PROVIDER and m["name"] == "getType" for m in provider_calls)
    assert any(m["owner"] == PROVIDER and m["name"] == "setInsetsSize" for m in provider_calls)
    notify = definitions[owner].instructions(owner, "notifyUpdateLayoutParams", notify_descriptor)
    assert any(ins.get("method", {}).get("name") == "copyFrom" for ins in notify)
    assert any(ins.get("method", {}).get("name") == "updateViewLayout" for ins in notify)
    draw = definitions[layer].instructions(layer, "dispatchDraw", "(Landroid/graphics/Canvas;)V")
    assert any(ins.get("method", {}).get("owner") == renderer and ins["method"]["name"] == "draw" for ins in draw)
    source = (ROOT / "app/src/main/java/dev/local/sunwindowdemo/features/navbar/NavbarTaskbarHost.java").read_text(encoding="utf-8")
    assert 'Method setter = providerSetter(controller, provider);' in source
    assert 'controller.getDeclaredMethod("setProviderInsets", provider, int.class, int.class)' in source
    assert 'controller.getDeclaredMethod("setProviderInsets", provider, int.class, int.class, int.class, int.class)' in source
    assert 'host.onProvider(chain.getThisObject(), chain.getArg(0),' in source
    assert 'int gravityArgument = setter.getParameterCount() - 2;' in source
    print(f"PASS: {label}: exact setter {setter}, native main/rotation refresh, notify {notify_descriptor} and owned backgrounds")


def main():
    for label, artifacts in ARCHIVES.items():
        check(label, artifacts)
    check_taskbar("PixelOS launcher", "verification/navbar-system/NexusLauncher.apk",
                  "3d7c14c02a7a42c9b88b0d5ced4662330ce6e6989563dab5abe9a8158cd70b56")
    check_taskbar("PixelUI QPR2 launcher", "verification/pixel-qpr2-20261113/apk/NexusLauncherRelease.apk",
                  "109196f424d10102896b2b6a96ac284ec42012db12fdf923632d4a9a7c58159c", qpr2=True)
    print("UNVERIFIED: live gesture bar, IME, rotation, transitions and disable restoration; archive ABI evidence is not device behavior")


if __name__ == "__main__":
    main()
