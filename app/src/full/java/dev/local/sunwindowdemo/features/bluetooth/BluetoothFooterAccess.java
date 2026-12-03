package dev.local.sunwindowdemo.features.bluetooth;

import android.app.Dialog;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.VectorDrawable;
import dev.local.sunwindowdemo.BuildConfig;
import io.github.libxposed.api.XposedInterface;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.function.Predicate;

final class BluetoothFooterAccess {
    private static final String SYS = "com.android.systemui.";
    private static final String FOOTER = SYS + "qs.footer.";
    private static final String FLOW = "kotlinx.coroutines.flow.";
    private static final String FUNCTIONS = "kotlin.jvm.functions.";
    private final ClassLoader loader;

    final Constructor<?> interactor;
    final Field originalFlow;
    final Field securityUtils;
    final Field transformOwner;
    final Field transformSecurity;
    final Field transformSupervision;
    final Field vpnName;
    final Field supervised;
    final Field[] disclosureFlags;
    final Method nativeConfig;
    final Method createViewModel;
    final Method createViewModelStatic;
    final Field securityButtonFlow;
    final Field securityButtonClick;
    private final Field securityButtonModel;
    private final Field buttonIcon;
    final Method nativeClick;
    final Method invokeClick;
    final Class<?> function2;
    final Class<?> function3;

    private final Class<?> config;
    private final Field icon;
    private final Field text;
    private final Field clickable;
    private final Constructor<?> configConstructor;
    private final Constructor<?> iconConstructor;
    private final Method allocate;
    private final Object unsafe;
    private final Method combine;
    private final Method stateFactory;
    private final Method setValue;
    private final Object suspended;

    private final Field mContext;
    private final Field factory;
    private final Field animator;
    private final Field dialogContexts;
    private final Method shadeContext;
    private final Method createDialog;
    private final Method expand;
    private final Method animate;

    BluetoothFooterAccess(ClassLoader loader) throws ReflectiveOperationException {
        this.loader = loader;
        Class<?> impl = type(FOOTER + "domain.interactor.FooterActionsInteractorImpl");
        interactor = onlyConstructor(impl);
        originalFlow = field(impl, "securityButtonConfig");
        securityUtils = field(impl, "qsSecurityFooterUtils");
        Class<?> map = type(impl.getName() + "$securityButtonConfig$1$1");
        transformOwner = field(map, "this$0");
        transformSecurity = field(map, "$security");
        transformSupervision = field(map, "$supervision");
        vpnName = field(transformSecurity.getType(), "primaryVpnName");
        supervised = field(transformSupervision.getType(), "isSupervisionEnabled");
        String[] flags = {"isDeviceManaged", "hasWorkProfile", "hasCACertInCurrentUser",
                "hasCACertInWorkProfile", "isNetworkLoggingEnabled",
                "isParentalControlsEnabled", "isProfileOwnerOfOrganizationOwnedDevice"};
        disclosureFlags = new Field[flags.length];
        for (int i = 0; i < flags.length; i++) disclosureFlags[i] = field(transformSecurity.getType(), flags[i]);
        nativeConfig = method(map, "invokeSuspend", Object.class);
        config = type(FOOTER + "domain.model.SecurityButtonConfig");
        icon = field(config, "icon");
        text = field(config, "text");
        clickable = field(config, "isClickable");
        iconConstructor = constructor(type(SYS + "common.shared.model.Icon$Loaded"), Drawable.class);
        Constructor<?> nativeConstructor;
        try {
            nativeConstructor = constructor(config, icon.getType(), String.class, boolean.class);
        } catch (NoSuchMethodException optimized) {
            nativeConstructor = null;
        }
        configConstructor = nativeConstructor;
        if (configConstructor == null) {
            // On these hosts R8 emits the three writes inline and removes the constructor.
            Class<?> unsafeType = Class.forName("sun.misc.Unsafe");
            unsafe = field(unsafeType, "theUnsafe").get(null);
            allocate = method(unsafeType, "allocateInstance", Class.class);
        } else {
            unsafe = null;
            allocate = null;
        }
        Object probeIcon = iconConstructor.newInstance(new ColorDrawable());
        Object probe = build(probeIcon, "Bluetooth", true);
        if (icon.get(probe) != probeIcon || !"Bluetooth".equals(text.get(probe)) || !clickable.getBoolean(probe)) {
            throw new IllegalStateException("footer model");
        }

        function2 = type(FUNCTIONS + "Function2");
        function3 = type(FUNCTIONS + "Function3");
        invokeClick = method(function2, "invoke", Object.class, Object.class);
        Class<?> vm = type(FOOTER + "ui.viewmodel.FooterActionsViewModel");
        Class<?> vmFactory = type(vm.getName() + "$Factory");
        createViewModel = findViewModelFactory(vmFactory, "create", vm);
        if (createViewModel == null) throw new NoSuchMethodException(vmFactory.getName() + ".create");
        createViewModelStatic = findViewModelFactory(type(vm.getName() + "Kt"), "createFooterActionsViewModel", vm);
        securityButtonFlow = field(vm, "security");
        Class<?> security = type(FOOTER + "ui.viewmodel.FooterActionsSecurityButtonViewModel");
        securityButtonClick = field(security, "onClick");
        securityButtonModel = field(security, "model");
        buttonIcon = field(securityButtonModel.getType(), "icon");
        Class<?> expandable = type(SYS + "animation.Expandable");
        nativeClick = method(impl, "showDeviceMonitoringDialog", Context.class, expandable);
        suspended = field(type("kotlin.coroutines.intrinsics.CoroutineSingletons"), "COROUTINE_SUSPENDED").get(null);
        Class<?> flow = type(FLOW + "Flow");
        Method zip = null;
        for (String name : new String[] {"FlowKt", "FlowKt__ZipKt"}) {
            try {
                Method candidate = method(type(FLOW + name), "flowCombine", flow, flow, function3);
                if (originalFlow.getType().isAssignableFrom(candidate.getReturnType())) {
                    zip = candidate;
                    break;
                }
            } catch (ClassNotFoundException | NoSuchMethodException unused) {}
        }
        if (zip == null) throw new NoSuchMethodException("flowCombine");
        combine = zip;
        stateFactory = method(type(FLOW + "StateFlowKt"), "MutableStateFlow", Object.class);
        setValue = method(type(FLOW + "StateFlowImpl"), "setValue", Object.class);

        Class<?> utils = securityUtils.getType();
        mContext = field(utils, "mContext");
        factory = field(utils, "mSystemUIDialogFactory");
        animator = field(utils, "mDialogTransitionAnimator");
        dialogContexts = field(utils, "mShadeDialogContextInteractor");
        shadeContext = method(dialogContexts.getType(), "getContext");
        createDialog = method(factory.getType(), "create", Context.class);
        expand = method(expandable, "dialogTransitionController", type(SYS + "animation.DialogCuj"));
        animate = method(animator.getType(), "show", Dialog.class,
                type(SYS + "animation.DialogTransitionAnimator$Controller"), boolean.class);
    }

    boolean canWrap(Object result) {
        return result != suspended && (result == null || result.getClass() == config);
    }

    boolean canUseFooter(Object transform, Object result, Object utils) throws ReflectiveOperationException {
        Object supervision = transformSupervision.get(transform);
        Object security = transformSecurity.get(transform);
        if (supervision == null || security == null || supervised.getBoolean(supervision)) return false;
        for (Field flag : disclosureFlags) if (flag.getBoolean(security)) return false;
        String name = (String) vpnName.get(security);
        if (result == null) return name == null;
        if (name == null || !clickable.getBoolean(result)) return false;
        Context context = (Context) mContext.get(utils);
        int resource = context.getResources().getIdentifier("quick_settings_disclosure_named_vpn", "string", context.getPackageName());
        return resource != 0 && context.getString(resource, name).equals(text.get(result));
    }

    Object createIcon(Object utils, int iconId) throws ReflectiveOperationException {
        Context context = (Context) mContext.get(utils);
        try {
            Context module = context.createPackageContext(BuildConfig.APPLICATION_ID, 0);
            Drawable glyph = module.getDrawable(iconId);
            if (!(glyph instanceof VectorDrawable)) throw new IllegalStateException("Bluetooth footer vector");
            // Icon.Loaded uses the host DrawablePainter. Icon.Resource sends drawable selectors to painterResource.
            return iconConstructor.newInstance(glyph.mutate());
        } catch (PackageManager.NameNotFoundException unavailable) {
            throw new IllegalStateException("Bluetooth footer resources", unavailable);
        }
    }

    boolean isBluetoothButton(Object button, Object bluetoothIcon) throws IllegalAccessException {
        return button != null && bluetoothIcon != null && securityButtonModel.getDeclaringClass().isInstance(button)
                && buttonIcon.get(securityButtonModel.get(button)) == bluetoothIcon;
    }

    void installBluetoothLayout(XposedInterface module, Predicate<Object> ownedIcon)
            throws ReflectiveOperationException {
        Class<?> modifier = type("androidx.compose.ui.Modifier");
        Class<?> composer = type("androidx.compose.runtime.Composer");
        Class<?> padding = type("androidx.compose.foundation.layout.PaddingKt");
        Method content = method(type(FOOTER + "ui.compose.FooterActionsKt"), "TextButtonContent",
                icon.getType(), String.class, modifier, boolean.class, boolean.class, composer, int.class, int.class);
        Method horizontal = method(padding, "padding-VpY3zN4$default",
                modifier, float.class, float.class, int.class, Object.class);
        Method edges = method(padding, "padding-qDBjuR0$default",
                modifier, float.class, float.class, float.class, float.class, int.class, Object.class);
        ThreadLocal<Boolean> bluetooth = new ThreadLocal<>();
        module.hook(horizontal).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
            if (!Boolean.TRUE.equals(bluetooth.get()) || (int) chain.getArg(3) != 2) return chain.proceed();
            Object[] args = chain.getArgs().toArray();
            // The native glyph is 20dp. A 10dp inset centers it in a 40dp circle.
            args[1] = Math.min(10f, (float) args[1]);
            return chain.proceed(args);
        });
        module.hook(edges).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
            if (!Boolean.TRUE.equals(bluetooth.get())) return chain.proceed();
            int defaults = (int) chain.getArg(5);
            int gap = defaults == 11 && (float) chain.getArg(3) == 12f ? 3
                    : defaults == 14 && (float) chain.getArg(1) == 8f ? 1 : 0;
            if (gap == 0) return chain.proceed();
            Object[] args = chain.getArgs().toArray();
            args[gap] = 4f;
            return chain.proceed(args);
        });
        module.hook(content).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
            Boolean previous = bluetooth.get();
            boolean own = ownedIcon.test(chain.getArg(0));
            if (!own && previous == null) return chain.proceed();
            bluetooth.set(own);
            try {
                return chain.proceed();
            } finally {
                if (previous == null) bluetooth.remove();
                else bluetooth.set(previous);
            }
        });
    }

    private static Method findViewModelFactory(Class<?> owner, String name, Class<?> returnType) {
        Method factory = Arrays.stream(owner.getDeclaredMethods())
                .filter(m -> m.getName().equals(name) && m.getReturnType() == returnType)
                .findFirst().orElse(null);
        if (factory != null) factory.setAccessible(true);
        return factory;
    }

    Object build(Object image, String title, boolean active) throws ReflectiveOperationException {
        if (configConstructor != null) return configConstructor.newInstance(image, title, active);
        Object value = allocate.invoke(unsafe, config);
        icon.set(value, image);
        text.set(value, title);
        clickable.setBoolean(value, active);
        VarHandle.storeStoreFence();
        return value;
    }

    Object newState(Object initial) throws ReflectiveOperationException {
        return stateFactory.invoke(null, initial);
    }

    void publish(Object state, Object value) throws ReflectiveOperationException {
        setValue.invoke(state, value);
    }

    Object combine(Object source, Object updates, InvocationHandler callback) throws ReflectiveOperationException {
        return combine.invoke(null, source, updates, proxy(function3, callback));
    }

    Dialog dialog(Object utils, Context context) throws ReflectiveOperationException {
        if (utils == null) return null;
        Object owner = factory.get(utils);
        if (context == null) context = (Context) shadeContext.invoke(dialogContexts.get(utils));
        if (context == null) return null;
        var windows = context.getSystemService(android.view.WindowManager.class);
        if (windows == null || windows.getDefaultDisplay().getDisplayId() != android.view.Display.DEFAULT_DISPLAY) return null;
        return (Dialog) createDialog.invoke(owner, context);
    }

    void show(Object utils, Dialog dialog, Object source) throws ReflectiveOperationException {
        if (source != null) {
            try {
                Object controller = expand.invoke(source, new Object[]{null});
                if (controller != null) animate.invoke(animator.get(utils), dialog, controller, false);
            } catch (ReflectiveOperationException | RuntimeException unavailable) { }
            if (dialog.isShowing()) return;
        }
        dialog.show();
    }

    Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName(name, false, loader);
    }

    static Object proxy(Class<?> role, InvocationHandler callback) {
        return Proxy.newProxyInstance(role.getClassLoader(), new Class<?>[]{role}, (proxy, method, args) -> {
            return switch (method.getName()) {
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                case "toString" -> role.getSimpleName();
                default -> callback.invoke(proxy, method, args);
            };
        });
    }

    static Field field(Class<?> owner, String name) throws NoSuchFieldException {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    static Method method(Class<?> owner, String name, Class<?>... args) throws NoSuchMethodException {
        Method method = owner.getDeclaredMethod(name, args);
        method.setAccessible(true);
        return method;
    }

    private static Constructor<?> constructor(Class<?> owner, Class<?>... args) throws NoSuchMethodException {
        Constructor<?> constructor = owner.getDeclaredConstructor(args);
        constructor.setAccessible(true);
        return constructor;
    }

    private static Constructor<?> onlyConstructor(Class<?> owner) throws NoSuchMethodException {
        Constructor<?>[] constructors = owner.getDeclaredConstructors();
        if (constructors.length != 1) throw new NoSuchMethodException(owner.getName());
        constructors[0].setAccessible(true);
        return constructors[0];
    }
}
