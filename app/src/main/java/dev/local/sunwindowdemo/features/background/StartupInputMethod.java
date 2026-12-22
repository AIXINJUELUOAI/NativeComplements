package dev.local.sunwindowdemo.features.background;

import android.Manifest;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.provider.Settings.Secure;
import android.view.inputmethod.InputMethod;
import android.view.inputmethod.InputMethodInfo;
import dev.local.sunwindowdemo.hook.bridge.Hooks;
import java.util.Map;

/** The selected input method is an allowance for its actual installed service. */
final class StartupInputMethod {
    static final Uri URI = Secure.getUriFor(Secure.DEFAULT_INPUT_METHOD);

    private StartupInputMethod() {}

    static void install(Hooks module, ClassLoader loader, BackgroundHost host) throws ReflectiveOperationException {
        var service = BackgroundHost.target(loader, "inputmethod.InputMethodManagerService");
        var change = BackgroundHost.method(service, "setSelectedInputMethodAndSubtypeLocked", void.class,
                InputMethodInfo.class, int.class, boolean.class, int.class);
        BackgroundHost.hook(module, change, chain -> {
            Object result = chain.proceed();
            if (!Boolean.TRUE.equals(chain.getArg(2))) {
                var ime = (InputMethodInfo) chain.getArg(0);
                var owner = ime == null ? null : ime.getServiceInfo();
                host.startup.nativeInputMethod((Integer) chain.getArg(3),
                        owner != null && Manifest.permission.BIND_INPUT_METHOD.equals(owner.permission)
                        ? owner.applicationInfo : null);
            }
            return result;
        });
    }

    static StartupControl.Identity selectedIdentity(Context system, Map<Integer, StartupControl.Identity> eligible) {
        String id = Secure.getString(system.getContentResolver(), Secure.DEFAULT_INPUT_METHOD);
        if (id == null) return null;
        ComponentName selected = ComponentName.unflattenFromString(id);
        if (selected == null) return null;
        var intent = new Intent(InputMethod.SERVICE_INTERFACE).setPackage(selected.getPackageName());
        int flags = PackageManager.MATCH_DIRECT_BOOT_AWARE | PackageManager.MATCH_DIRECT_BOOT_UNAWARE;
        for (var resolved : system.getPackageManager().queryIntentServices(intent, flags)) {
            var service = resolved.serviceInfo;
            if (service == null || !selected.getPackageName().equals(service.packageName)
                    || !selected.getClassName().equals(service.name)
                    || !Manifest.permission.BIND_INPUT_METHOD.equals(service.permission)
                    || !BackgroundStore.startupApp(service.applicationInfo)) continue;
            var app = eligible.get(service.applicationInfo.uid);
            if (app != null && selected.getPackageName().equals(app.pkg())) return app;
        }
        return null;
    }
}
