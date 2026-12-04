"""Verify system IME flags and native frame/inset/touch cleanup; not device acceptance."""
from pathlib import Path
import sys
from verify_pixel_darkaod_targets import read_with_code, instructions

SERVICE = 'Lcom/android/server/inputmethod/InputMethodManagerService;'
USER = 'Lcom/android/server/inputmethod/UserData;'
BINDING = 'Lcom/android/server/inputmethod/InputMethodBindingController;'
CONTROLLER = 'Landroid/inputmethodservice/NavigationBarController;'
INSETS = 'Landroid/inputmethodservice/InputMethodService$Insets;'


def verify(base):
    classes, code = read_with_code(base / 'services.jar', {SERVICE, USER, BINDING,
        'Lcom/android/server/inputmethod/ImfLock;'})
    for owner, name, kind in ((SERVICE, 'mContext', 'Landroid/content/Context;'),
                             (SERVICE, 'mCurrentImeUserId', 'I'), (USER, 'mUserId', 'I'),
                             (USER, 'mBindingController', BINDING)):
        assert any(f['name'] == name and f['type'] == kind for f in classes[owner]['fields']), (owner, name)
    assert any(m['name'] == 'getCurDisplayId' and m['descriptor'] == '()I'
               for m in classes[BINDING]['methods'])
    expected = {'attachNewInputLocked', 'initializeImeLocked', 'sendOnNavButtonFlagsChangedLocked'}
    callers = set()
    for method in classes[SERVICE]['methods']:
        try:
            refs = instructions(code, SERVICE, method['name'], method['descriptor'])
        except (KeyError, AssertionError):
            continue
        if any(r.get('method', {}).get('name') == 'getInputMethodNavButtonFlagsLocked' for r in refs):
            callers.add(method['name'])
    assert callers == expected, (base, callers)
    notify = instructions(code, SERVICE, 'sendOnNavButtonFlagsChangedLocked', f'({USER})V')
    assert any(r.get('method', {}).get('name') == 'onNavButtonFlagsChanged' for r in notify)
    assert instructions(code, SERVICE, 'getInputMethodNavButtonFlagsLocked', f'({USER})I')
    display_manager = 'Landroid/view/Display;'
    display_info = 'Landroid/view/DisplayInfo;'
    framework_classes, framework = read_with_code(base / 'framework.jar', {CONTROLLER, display_manager, display_info})
    assert any(m['name'] == 'getDisplayInfo' and m['descriptor'] == f'({display_info})Z'
               for m in framework_classes[display_manager]['methods'])
    live = instructions(framework, display_manager, 'getDisplayInfo', f'({display_info})Z')
    assert any(r.get('method', {}).get('name') == 'updateDisplayInfoLocked' for r in live)
    assert any(r.get('method', {}).get('name') == 'copyFrom' for r in live)
    assert not any(r.get('method', {}).get('name') in ('getConfiguration', 'getMaxBounds') for r in live)
    assert {('logicalWidth', 'I'), ('logicalHeight', 'I')} <= {
        (f['name'], f['type']) for f in framework_classes[display_info]['fields']}
    change = instructions(framework, CONTROLLER, 'onNavButtonFlagsChanged', '(I)V')
    names = {r.get('method', {}).get('name') for r in change}
    assert {'setImeCaptionBarInsetsHeight', 'getImeCaptionBarHeight',
            'installNavigationBarFrameIfNecessary', 'uninstallNavigationBarFrameIfNecessary'} <= names
    remove = instructions(framework, CONTROLLER, 'uninstallNavigationBarFrameIfNecessary', '()V')
    assert any(r.get('method', {}).get('name') == 'removeView' for r in remove)
    height = instructions(framework, CONTROLLER, 'getImeCaptionBarHeight', '(Z)I')
    zero = next(r for r in height if r['offset'] == height[0]['offset'] + height[0]['units'][1])
    assert height[0]['opcode'] == '38' and zero['opcode'] == '12' and zero['units'][0] >> 12 == 0
    for name, signature in (('updateInsets', f'({INSETS})V'),
                            ('updateTouchableInsets', f'({INSETS}Landroid/view/ViewTreeObserver$InternalInsetsInfo;)V')):
        refs = instructions(framework, CONTROLLER, name, signature)
        assert refs[0].get('field', {}).get('name') == 'mImeDrawsImeNavBar'
        branch = refs[1]
        assert branch['opcode'] == '38'
        dest = next(r for r in refs if r['offset'] == branch['offset'] + branch['units'][1])
        assert dest['opcode'] == '0e', (base, name, 'disabled path must return before adding insets')


if __name__ == '__main__':
    root = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).resolve().parents[1] / 'verification'
    for name in ('navbar-system', 'pixel-qpr2-20261113'):
        base = root / name
        if any(not (base / jar).exists() for jar in ('services.jar', 'framework.jar')):
            print('SKIP: missing IME archives:', base)
            sys.exit(2)
        verify(base)
        print('PASS:', name, 'IME flags, caption height, frame removal and touch exclusion')
