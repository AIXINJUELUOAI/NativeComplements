package dev.local.sunwindowdemo.features.iconlayers;

import dev.local.sunwindowdemo.hook.bridge.HookModule;

/** Standalone product entry: only observes the native themed-icon state. */
public final class LauncherThemeModule extends HookModule {
    private boolean eligible,attempted;
    @Override public void onModuleLoaded(ProcessInfo p){
        eligible=!p.isSystemServer()
                &&dev.local.sunwindowdemo.core.LauncherTargets.isLauncherProcess(p.getProcessName());
    }
    @Override public synchronized void onPackageLoaded(LoadedPackage p){
        if(!eligible||attempted||!dev.local.sunwindowdemo.core.LauncherTargets.isLauncher(p.getPackageName()))return;
        attempted=true;
        LauncherThemeReporter reporter=new LauncherThemeReporter(themed->{});
        try{reporter.install(nativeHooks,p.getDefaultClassLoader());nativeHooks.log(4,"LauncherTheme","READY");}
        catch(ReflectiveOperationException|RuntimeException failure){
            reporter.close();nativeHooks.log(4,"LauncherTheme","UNAVAILABLE "+failure.getClass().getSimpleName());
        }
    }
}
