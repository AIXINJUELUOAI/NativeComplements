"""Run with Python 3. Checks production JVM units and the Android composition boundary."""
import re
from pathlib import Path
from package_release import ENTRIES, check_scopes

if not __debug__:
    raise RuntimeError("Architecture checks require assertions")

root = Path(__file__).resolve().parents[1]
domains = ("feature", "audio", "background", "window")
modules = ["foundation", "contracts"] + [f"{d}-{kind}" for d in domains for kind in ("core", "runtime")]


def sources(folder):
    for path in folder.rglob("*"):
        if path.suffix in (".java", ".kt"):
            text = path.read_text(encoding="utf-8")
            yield path.relative_to(root), re.sub(r'/\*.*?\*/|//[^\n]*|""".*?"""|"(?:\\.|[^"\\])*"', " ", text, flags=re.S)


def forbid(path, code, pattern):
    hit = re.search(pattern, code)
    if hit:
        raise AssertionError(f"{path}: dependency crossed boundary: {hit.group()}")


platform = (r"\b(android|androidx|com\.android|io\.github\.libxposed|de\.robv|java\.lang\.reflect|"
            r"java\.nio\.file|java\.io|java\.net\.(?!URI\b)\w+|java\.util\.concurrent\.Executors)\b|"
            r"\b(BuildConfig|Class\.forName|System\.(currentTimeMillis|nanoTime|getProperty|getenv)|"
            r"Thread\.sleep|getDeclaredMethod|getDeclaredField|Instant\.now|Clock\.system\w*|"
            r"ClassLoader|MethodHandle|Object|Any)\b")
base = r"\bdev\.local\.sunwindowdemo\."
internal = {p.stem for d in domains for p, _ in sources(root / (d + "-core") / "src/main")}
for module in modules:
    files = list(sources(root / module / "src/main"))
    assert files, f"No production code in {module}"
    for path, code in files:
        forbid(path, code, platform)
        domain = module.split("-")[0]
        allowed = {"foundation"}
        if module != "foundation":
            allowed.add("contracts")
        if domain in domains:
            allowed.add(domain)
        for name in re.findall(base + r"(\w+)\.", code):
            if name == "features" and module.endswith("-runtime"):
                continue
            assert name in allowed, (path, name, allowed)
        if module.endswith("-runtime"):
            # Some pure algorithms keep the existing package to preserve package-private callers.
            feature = path.parts[path.parts.index("features") + 1] if "features" in path.parts else None
            for other in re.findall(base + r"features\.(\w+)\.", code):
                assert other == feature, (path, "cross-feature reference", other)
            for name in internal:
                forbid(path, code, rf"\b(public|protected)\s+[^{{}};\n]*\b{name}\b[^{{}};]*[(;]")
        else:
            forbid(path, code, r"\b\w+\.runtime\.")
        forbid(path, code, base + r"(hook|adapters|core)\.")

entries = (root / "app/src/full/resources/META-INF/xposed/java_init.list").read_text().splitlines()
assert set(entries) == ENTRIES and len(entries) == len(ENTRIES)
check_scopes((root / "app/src/main/resources/META-INF/xposed/scope.list").read_text())
bridged = set()
native = set()
propagate = []
production = {}
feature_sources = {}
legacy_owners = {}
for folder in [root / "app/src" / source / "java" for source in ("main", "full")] + [
        root / (domain + "-runtime") / "src/main" for domain in domains]:
    for path, code in sources(folder):
        if "features" not in path.parts:
            continue
        feature = path.parts[path.parts.index("features") + 1]
        feature_sources[path] = (feature, code)
        # Legacy Android and JVM types can share the product package, requiring no import.
        if re.search(r"\bpackage\s+dev\.local\.sunwindowdemo[;\n]", code):
            legacy_owners[path.stem] = feature
for path, (feature, code) in feature_sources.items():
    referenced = set(re.findall(r"(?:\bdev\.local\.sunwindowdemo\.|(?<![.\w]))([A-Z]\w*)\b", code))
    for name in referenced & legacy_owners.keys():
        assert legacy_owners[name] == feature, (path, "implicit cross-feature access", name)

for source in ("main", "full"):
    for path, code in sources(root / "app/src" / source / "java"):
        production[path.name] = code
        forbid(path, code, r"\b(window|feature|audio|background)\.internal\.")
        if path.name in {"HookModule.java", "LibXposedHooks.java"} and "hook/bridge/" in path.as_posix():
            native.add(path.name)
        else:
            forbid(path, code, r"\bio\.github\.libxposed\.")
        if re.search(r"\bextends\s+HookModule\b", code):
            bridged.add(re.search(r"\bpackage\s+([\w.]+)", code)[1] + "." + path.stem)
        propagate.extend([path.name] * len(re.findall(r"\.propagate\s*\(", code)))
        if path.name not in {"ProductFeatures.java", "WindowAudioGain.java"}:
            forbid(path, code, r"\bWindowAudioGain\b")
        if "features" not in path.parts:
            continue
        feature = path.parts[path.parts.index("features") + 1]
        # Android-only APIs: bounded diagnostics events / local recording flag, the app's
        # launch-log export, and process-local icon snapshots or render primitives.
        for other, member in re.findall(base + r"features\.(\w+)\.(\w+|\*)", code):
            if other == feature:
                continue
            service = (other, member)
            assert (service == ("diagnostics", "Diagnostics") or
                    service == ("background", "BackgroundLaunchLog") and feature == "diagnostics" or
                    service == ("iconlayers", "IconAssets") and feature in
                    {"gamemode", "barrage", "floatingwindow", "appvolume"} or
                    service == ("iconlayers", "IconImages") and feature == "bluetooth"), (path, service)
        if feature != "diagnostics":
            forbid(path, code, r"\b(DiagnosticsStore|DiagnosticsProvider|DiagnosticsCapture)\b")
        if feature != "iconlayers":
            forbid(path, code, r"\bIconAssets\.(?!connect\b|ready\b|cover\b|colored\b|started\b|onReload\b|removeOnReload\b)")
            forbid(path, code, r"\bIconImages\.(?!render\b)")
        if feature != "floatingwindow":
            forbid(path, code, r"\b(Wire|SystemUiHost|WindowEngine|WindowController|BackBridge|MiniMagnet|Rules)\b")
        if feature != "shade":
            forbid(path, code, r"\bShadeStore\b")
        if feature == "shade":
            forbid(path, code, r"\b(IconLayerStore|NavbarStore)\b")
        if feature == "navbar":
            forbid(path, code, r"\bDarkAodHost\b")
        if feature == "gamemode":
            forbid(path, code, r"\b(AppList|WindowPresentation|Config)\b")
        if feature == "floatingwindow":
            forbid(path, code, r"\b(NavbarTaskbarHost|DarkAodHost|BackgroundHost)\b")
        if feature in {"floatingwindow", "appvolume"}:
            forbid(path, code, r"\b(BackgroundHost|GameModeHost|GameHandleSwipe|BarrageHost|SuggestionHost)\b")
        if path.name == "WindowEngine.java":
            forbid(path, code, r"\bProductFeatures\b")
        if feature == "barrage":
            forbid(path, code, r"\b(GameModeStore|GameModeHost|IndependentGameCatalog|GameSelections)\b")
        if feature in {"gamemode", "edgetouch"}:
            forbid(path, code, r"\b(BarrageStore|BarrageHost)\b")
        if feature == "edgetouch":
            forbid(path, code, r"\bGameModeStore\b")
        if path.name in {"NativeQsSliders.java", "NativeQsGridHost.java", "NativeQsVolumeSlider.java",
                         "NativeQsGrid.java", "RoundQsTiles.java", "QsTargets.java"}:
            forbid(path, code, r"\b(isPixelOS|isLineageOS|Build\.(DEVICE|BRAND|FINGERPRINT))\b")

assert native == {"HookModule.java", "LibXposedHooks.java"} and ENTRIES <= bridged
assert propagate == ["BackgroundFreezerAccess.java"], propagate
backend = production["SunWindowModule.java"].split("private void installBackend(", 1)[1]
for prepare in ("WindowServerTargets.startResult(", "ServerViewport.prepare("):
    assert backend.index(prepare) < backend.index("engine.installCleanupGuard("), prepare
assert backend.index("viewport.install(") < backend.index("engine.preflightReady()")
for filename, capabilities in {
    "ProductFeatures.java": ("GameCatalog", "getGames", "SystemUiLaunchers", "WindowAudioGain", "windowProtection",
                             "DarkAodHost.install", "NavbarTaskbarHost.onNativeSwipe", "CompanionRuntime.suspendGame"),
    "WindowEngine.java": ("BackgroundProtection", "PlaybackPorts.Mute", "WindowRouting", "WindowReceivers"),
    "SystemUiHost.java": ("CoalescedRead", "catalogReads.close", "settingsReads.close", "release(notifications::close)",
                          "WindowSettings", "settings.publish"),
    "Diagnostics.java": ("DiagnosticsEvents", "registerContentObserver"),
    "WindowAudio.java": ("PlaybackPorts.Mute", "births.close"),
    "AppVolumeHost.java": ("PlaybackPorts.Volume", "AppLevels", "audio.appPlayer", "player.attributes", "births.close"),
    "BarrageHost.kt": ("GameCatalog", "observeChanges", "selectionWatch.close"),
    "DarkAodHost.java": ("DarkAodRuntime",),
    "SystemUiLaunchers.java": ("WindowCommands.observe", "WindowLauncher"),
    "GameModeHost.kt": ("CoalescedRead", "GameSelections", "HandleSwipe.Direct", "HandleLayout.panel"),
    "SuggestionHost.java": ("CoalescedRead", "LatestOperation", "windows.bind"),
    "ModuleApp.kt": ("NavbarOptions", "BarrageRow"),
}.items():
    for capability in capabilities:
        assert capability in production[filename], (filename, capability)

app = (root / "app/build.gradle.kts").read_text()
for name in domains:
    assert f'project(":{name}-runtime")' in app and f'project(":{name}-core")' not in app
print("PASS: ten JVM units, feature boundaries, shared owners, bridge, nine entries and six scopes")
