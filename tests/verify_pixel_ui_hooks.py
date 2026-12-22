"""Check adapted Hook targets against the archived stock Pixel UI DEX, not a live ART runtime."""
import hashlib
import sys

from verify_pixel_darkaod_targets import HOSTS, HASHES, instructions, read_with_code
from verify_test4_target import ROOT

SYS = 'Lcom/android/systemui/'
COMPOSE = 'Landroidx/compose/'
RUNTIME = COMPOSE + 'runtime/'
MATERIAL = COMPOSE + 'material3/'
COMPOSER = RUNTIME + 'Composer;'
MODIFIER = COMPOSE + 'ui/Modifier;'
FUNCTION = 'Lkotlin/jvm/functions/Function'
OBJECT = 'Ljava/lang/Object;'
PRIMARY = SYS + 'bouncer/domain/interactor/PrimaryBouncerInteractor;'
FLOW = 'Lkotlinx/coroutines/flow/ReadonlyStateFlow;'
SHADE = SYS + 'shade/NotificationShadeWindowView;'
SHADE_CONTROLLER = SYS + 'shade/NotificationShadeWindowViewController;'
SHADE_HANDLER = SHADE_CONTROLLER[:-1] + '$1;'
BAR_STATE = SYS + 'statusbar/StatusBarStateControllerImpl;'
MOBILE = SYS + 'statusbar/pipeline/mobile/'
BINDER = MOBILE + 'ui/binder/MobileIconBinder;'
BIND_RESULT = BINDER[:-1] + '$bind$2;'
BINDING = SYS + 'statusbar/pipeline/shared/ui/binder/ModernStatusBarViewBinding;'
MOBILE_VIEW = MOBILE + 'ui/view/ModernStatusBarMobileView;'
LOGGER = MOBILE + 'ui/MobileViewLogger;'
MODEL = MOBILE + 'ui/viewmodel/LocationBasedMobileViewModel;'
QS = SYS + 'qs/composefragment/QSFragmentCompose'
BRIGHTNESS = SYS + 'brightness/ui/compose/BrightnessSliderKt;'
BRIGHTNESS_TYPES = SYS + 'brightness/ui/compose/'
VOLUME = SYS + 'volume/panel/component/volume/ui/composable/VolumeSliderKt;'
COLOR_RES = COMPOSE + 'ui/res/ColorResources_androidKt;'
TILE = SYS + 'qs/panels/ui/compose/infinitegrid/TileKt;'
TEXT_STYLE = COMPOSE + 'ui/text/TextStyle;'
ENTRY = SYS + 'keyguard/ui/viewmodel/DeviceEntryIconViewModel;'
FLOWS = 'Lkotlinx/coroutines/flow/'
ICONS = SYS + 'statusbar/phone/StatusIconContainer;'
DISPLAYABLE = SYS + 'statusbar/StatusIconDisplayable;'


def verify_system_ui(apk):
    targets = {PRIMARY, FLOW, SHADE, SHADE_CONTROLLER, SHADE_HANDLER, BAR_STATE,
               BINDER, BIND_RESULT, BINDING, MOBILE_VIEW, QS + 'Kt;',
               BRIGHTNESS, VOLUME, COLOR_RES, RUNTIME + 'SnapshotStateKt;', MATERIAL + 'SliderDefaults;',
               MATERIAL + 'SliderKt;', MATERIAL + 'TextKt;', TILE, TEXT_STYLE, ENTRY, ICONS, DISPLAYABLE,
               *(FLOWS + 'FlowKt__' + name + 'Kt;' for name in ('Zip', 'Builders', 'Share'))}

    class Targets(set):
        def __contains__(self, owner):
            return super().__contains__(owner) or owner.startswith(QS + '$$ExternalSyntheticLambda')

    classes, dexes = read_with_code(apk, Targets(targets))

    def method(owner, name, descriptor):
        assert any(m['name'] == name and m['descriptor'] == descriptor for m in classes[owner]['methods']), (owner, name, descriptor)
        return owner, name, descriptor

    def has_call(stream, callee):
        return any((m['owner'], m['name'], m['descriptor']) == callee for i in stream if (m := i.get('method')))

    for owner, name, field_type in ((SHADE, 'mInteractionEventHandler', SHADE_HANDLER),
                                    (SHADE_HANDLER, 'this$0', SHADE_CONTROLLER),
                                    (SHADE_CONTROLLER, 'mStatusBarStateController', BAR_STATE),
                                    (BAR_STATE, 'mUpcomingState', 'I'),
                                    (PRIMARY, 'isShowing', FLOW)):
        assert any(f['name'] == name and f['type'] == field_type and not f['access_flags'] & 8
                   for f in classes[owner]['fields']), (owner, name, field_type)
    native_value = ('Lkotlinx/coroutines/flow/StateFlowImpl;', 'getValue', '()' + OBJECT)
    delegate = '$$delegate_0'
    getter = instructions(dexes, *method(FLOW, 'getValue', '()' + OBJECT))
    assert has_call(getter, native_value)
    assert any(i.get('field', {}).get('owner') == FLOW and i['field']['name'] == delegate for i in getter)
    for name in ('dispatchTouchEvent', 'onInterceptTouchEvent'):
        stream = instructions(dexes, *method(SHADE, name, '(Landroid/view/MotionEvent;)Z'))
        assert any(i.get('field', {}).get('owner') == PRIMARY and i['field']['name'] == 'isShowing' for i in stream)
        assert any(i.get('field', {}).get('owner') == FLOW and i['field']['name'] == delegate for i in stream)
        assert has_call(stream, native_value), name

    bind = method(BINDER, 'bind', f'(Landroid/view/ViewGroup;{MODEL}I{LOGGER}){BIND_RESULT}')
    build_view = method(MOBILE_VIEW, 'constructAndBind', f'(Landroid/content/Context;{LOGGER}Ljava/lang/String;{MODEL}){MOBILE_VIEW}')
    assert has_call(instructions(dexes, *build_view), bind)
    assert classes[BINDING]['access_flags'] & 0x200
    for d in dexes:
        for i in range(d.u32(96)):
            item = d.u32(100) + 32 * i
            if d.types[d.u32(item)] == BIND_RESULT:
                offset = d.u32(item + 12)
                assert offset and BINDING in [d.types[d.u16(offset + 4 + 2 * j)] for j in range(d.u32(offset))]

    mutable_state_of = method(RUNTIME + 'SnapshotStateKt;', 'mutableStateOf$default',
                             f'({OBJECT}{RUNTIME}SnapshotMutationPolicy;I{OBJECT}){RUNTIME}MutableState;')
    assert any(i.get('field', {}).get('owner') == RUNTIME + 'StructuralEqualityPolicy;' and i['field']['name'] == 'INSTANCE'
               for i in instructions(dexes, *mutable_state_of))
    method(MATERIAL + 'SliderDefaults;', 'colors', f'({COMPOSER}I){MATERIAL}SliderColors;')
    text = method(MATERIAL + 'TextKt;', 'Text-Nvy7gAk', f'(Ljava/lang/String;{MODIFIER}JJ{COMPOSE}ui/text/font/FontWeight;J'
                  f'{COMPOSE}ui/text/style/TextAlign;JIZII{FUNCTION}1;{COMPOSE}ui/text/TextStyle;{COMPOSER}III)V')
    volume = next((VOLUME, m['name'], m['descriptor']) for m in classes[VOLUME]['methods'] if m['name'] == 'VolumeSlider')
    assert has_call(instructions(dexes, *volume), text)
    method(QS + 'Kt;', 'QuickSettingsLayout', f'({(FUNCTION + "2;") * 3}Z{COMPOSER}I)V')
    method(QS + 'Kt;', 'QuickQuickSettingsLayout', f'({(FUNCTION + "2;") * 2}Z{COMPOSER}I)V')
    color = method(COLOR_RES, 'colorResource', f'(I{COMPOSER}I)J')
    container = method(BRIGHTNESS, 'BrightnessSliderContainer', f'({SYS}brightness/ui/viewmodel/BrightnessSliderViewModel;'
                       f'{MODIFIER}{BRIGHTNESS_TYPES}ContainerColors;{BRIGHTNESS_TYPES}BrightnessSliderDimensions;Z{COMPOSER}II)V')
    callers = [d.instructions(*key) for d in dexes for key in d.code if key[0].startswith(QS + '$$ExternalSyntheticLambda')]
    assert any(has_call(stream, color) and has_call(stream, container) for stream in callers)
    caller = next((BRIGHTNESS, m['name'], m['descriptor']) for m in classes[BRIGHTNESS]['methods'] if m['name'] == 'BrightnessSliderContent')
    material_slider = method(MATERIAL + 'SliderKt;', 'Slider', f'(F{FUNCTION}1;{MODIFIER}Z{FUNCTION}0;{MATERIAL}SliderColors;'
                             f'{COMPOSE}foundation/interaction/MutableInteractionSourceImpl;Lkotlin/ranges/ClosedFloatRange;'
                             f'{FUNCTION}3;{FUNCTION}3;{COMPOSER}II)V')
    assert has_call(instructions(dexes, *caller), material_slider)

    tile = next(m for m in classes[TILE]['methods'] if m['name'] == 'Tile')
    assert tile['descriptor'].endswith(f'{SYS}qs/panels/ui/viewmodel/DetailsViewModel;Z{COMPOSER}III)V')
    method(TEXT_STYLE, 'copy-p1EtxEg$default', f'({TEXT_STYLE}JJ{COMPOSE}ui/text/font/FontWeight;'
           f'{COMPOSE}ui/text/font/FontStyle;{COMPOSE}ui/text/font/FontFamily;J{COMPOSE}ui/graphics/Shadow;IIJ'
           f'{COMPOSE}ui/text/PlatformTextStyle;{COMPOSE}ui/text/style/LineHeightStyle;II){TEXT_STYLE}')
    assert any(f['name'] == 'useBackgroundProtection' and f['type'] == FLOWS + 'StateFlow;' for f in classes[ENTRY]['fields'])
    flow = FLOWS + 'Flow;'
    combine = method(FLOWS + 'FlowKt__ZipKt;', 'combine', f'({flow * 3}{FUNCTION}4;)'
                     f'{FLOWS}FlowKt__ZipKt$combine$$inlined$combineUnsafe$FlowKt__ZipKt$1;')
    method(FLOWS + 'FlowKt__BuildersKt;', 'flowOf', f'({OBJECT}){FLOWS}FlowKt__BuildersKt$asFlow$$inlined$unsafeFlow$3;')
    state_in = method(FLOWS + 'FlowKt__ShareKt;', 'stateIn', f'({flow}Lkotlinx/coroutines/CoroutineScope;'
                      f'{FLOWS}SharingStarted;{OBJECT}){FLOW}')
    entry_ctor = next((ENTRY, m['name'], m['descriptor']) for m in classes[ENTRY]['methods'] if m['name'] == '<init>')
    assert all(has_call(instructions(dexes, *entry_ctor), call) for call in (combine, state_in))
    for name, sig in (('onMeasure', '(II)V'), ('onLayout', '(ZIIII)V')):
        stream = instructions(dexes, *method(ICONS, name, sig))
        assert any(i.get('field') == {'owner': ICONS, 'name': 'mIgnoredSlots', 'type': 'Ljava/util/Set;'} for i in stream)
        assert has_call(stream, method(DISPLAYABLE, 'getSlot', '()Ljava/lang/String;'))


def verify_launcher(launcher):
    launcher_prefix = 'Lcom/android/launcher3/'
    overlay = launcher_prefix + 'overlay/BaseFragmentOverlayManager;'
    ose = launcher_prefix + 'qsb/OSEManager;'
    host = 'Lq9/c;'
    nexus = 'Lcom/google/android/apps/nexuslauncher/NexusLauncherActivity;'
    profile = launcher_prefix + 'DeviceProfile;'
    classes, dexes = read_with_code(launcher, {overlay, ose, host, nexus, profile})
    assert any(f['name'] == 'workspaceProfile' and f['type'] == launcher_prefix + 'deviceprofile/WorkspaceProfile;'
               for f in classes[profile]['fields'])
    callback = instructions(dexes, overlay, 'onOseChanged', f'({ose[:-1]}$OSEInfo;)V')
    assert any(i.get('method') == {'owner': host, 'name': 'recreateOverlay', 'descriptor': '()V'} for i in callback)
    recreate = instructions(dexes, host, 'recreateOverlay', '()V')
    assert any(i.get('method') == {'owner': nexus, 'name': 'getDefaultOverlay', 'descriptor': '()' + overlay} for i in recreate)
    reload = instructions(dexes, ose, 'reloadOse', '()V')
    assert any(i.get('method') == {'owner': 'Landroid/content/pm/PackageManager;', 'name': 'resolveActivity',
                                  'descriptor': '(Landroid/content/Intent;I)Landroid/content/pm/ResolveInfo;'} for i in reload)


def verify_widget_services(services):
    widget_host = 'Lcom/android/server/appwidget/AppWidgetServiceImpl$Host;'
    callback_type = 'Lcom/android/internal/appwidget/IAppWidgetHost;'
    _, dexes = read_with_code(services, {widget_host})
    getter = instructions(dexes, widget_host, 'getCallbacks', '()' + callback_type)
    assert any(i.get('field') == {'owner': widget_host, 'name': 'mCallbacks', 'type': callback_type} for i in getter)


def main():
    services, ui, launcher = HOSTS['PixelUI'][1:]
    for name in (services, ui, launcher):
        path = ROOT / name
        if not path.is_file():
            print('SKIP: missing stock Pixel UI fixture:', name)
            return 2
        assert hashlib.sha256(path.read_bytes()).hexdigest() == HASHES[name], ('archive changed', name)
    verify_system_ui(ROOT / ui)
    verify_launcher(ROOT / launcher)
    verify_widget_services(ROOT / services)
    print('PASS: archived stock Pixel UI bouncer, mobile binder, QS sliders, Launcher overlay, and AppWidget targets and native calls')
    print('LIMIT: archive ABI and call edges only; no Hook installation or device behavior asserted')
    return 0


if __name__ == '__main__':
    sys.exit(main())
