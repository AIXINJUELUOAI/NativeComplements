package dev.local.sunwindowdemo.features.navbar;

import io.github.libxposed.api.*;

/** Native navigation owners and the system IME navigation policy; no ordinary app hooks. */
public final class NavbarModule extends XposedModule {
    private boolean systemUi, launcher, server, installed;

    @Override public void onModuleLoaded(ModuleLoadedParam param) {
        server = param.isSystemServer();
        systemUi = !param.isSystemServer() && "com.android.systemui".equals(param.getProcessName());
        launcher = !param.isSystemServer()
                && dev.local.sunwindowdemo.core.LauncherTargets.isLauncherProcess(param.getProcessName());
        if (systemUi || launcher) NavbarHost.log(this, "IMMERSIVE_MODULE_LOADED version="
                + dev.local.sunwindowdemo.BuildConfig.VERSION_NAME, null);
    }

    @Override public synchronized void onSystemServerStarting(SystemServerStartingParam param) {
        if (!server || installed) return;
        installed = true;
        NavbarImeHost.install(this, param.getClassLoader());
    }

    @Override public synchronized void onPackageLoaded(PackageLoadedParam param) {
        boolean target = systemUi && "com.android.systemui".equals(param.getPackageName())
                || launcher && dev.local.sunwindowdemo.core.LauncherTargets.isLauncher(param.getPackageName());
        if (!target || installed) return;
        installed = true;
        NavbarHost.log(this, "IMMERSIVE_PACKAGE_LOADED first=" + param.isFirstPackage(), null);
        if (launcher) NavbarTaskbarHost.install(this, param.getDefaultClassLoader());
        else {
            NavbarHost.install(this, param.getDefaultClassLoader());
            dev.local.sunwindowdemo.features.darkaod.DarkAodHost.install(this, param.getDefaultClassLoader());
        }
    }
}
