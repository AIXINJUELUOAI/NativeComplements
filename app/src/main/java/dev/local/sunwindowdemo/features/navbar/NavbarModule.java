package dev.local.sunwindowdemo.features.navbar;

import dev.local.sunwindowdemo.hook.bridge.HookModule;

/** Native navigation owners and the system IME navigation policy; no ordinary app hooks. */
public final class NavbarModule extends HookModule {
    private boolean systemUi, launcher, server, installed;

    @Override public void onModuleLoaded(ProcessInfo param) {
        server = param.isSystemServer();
        systemUi = !param.isSystemServer() && "com.android.systemui".equals(param.getProcessName());
        launcher = !param.isSystemServer()
                && dev.local.sunwindowdemo.core.LauncherTargets.isLauncherProcess(param.getProcessName());
        if (systemUi || launcher) NavbarHost.log(nativeHooks, "IMMERSIVE_MODULE_LOADED version="
                + dev.local.sunwindowdemo.BuildConfig.VERSION_NAME, null);
    }

    @Override public synchronized void onSystemServerStarting(Server param) {
        if (!server || installed) return;
        installed = true;
        NavbarImeHost.install(nativeHooks, param.getClassLoader());
    }

    @Override public synchronized void onPackageLoaded(LoadedPackage param) {
        boolean target = systemUi && "com.android.systemui".equals(param.getPackageName())
                || launcher && dev.local.sunwindowdemo.core.LauncherTargets.isLauncher(param.getPackageName());
        if (!target || installed) return;
        installed = true;
        NavbarHost.log(nativeHooks, "IMMERSIVE_PACKAGE_LOADED first=" + param.isFirstPackage(), null);
        if (launcher) NavbarTaskbarHost.install(nativeHooks, param.getDefaultClassLoader());
        else {
            ClassLoader loader = param.getDefaultClassLoader();
            dev.local.sunwindowdemo.ProductFeatures.installNavigationAndDoze(nativeHooks, loader,
                    () -> NavbarHost.install(nativeHooks, loader));
        }
    }
}
