package dev.local.sunwindowdemo.hook.bridge;

import io.github.libxposed.api.XposedModule;

/** Entry lifecycle bridge. Defer class loader access until the entry has checked its scope. */
public abstract class HookModule extends XposedModule {
    protected final Hooks nativeHooks = new LibXposedHooks(this);

    protected record ProcessInfo(boolean isSystemServer, String getProcessName) {}
    protected interface LoadedPackage {
        String getPackageName();
        boolean isFirstPackage();
        ClassLoader getDefaultClassLoader();
    }
    @FunctionalInterface protected interface Server { ClassLoader getClassLoader(); }

    @Override public final void onModuleLoaded(ModuleLoadedParam event) {
        onModuleLoaded(new ProcessInfo(event.isSystemServer(), event.getProcessName()));
    }
    @Override public final void onPackageLoaded(PackageLoadedParam event) {
        onPackageLoaded(new LoadedPackage() {
            public String getPackageName() { return event.getPackageName(); }
            public boolean isFirstPackage() { return event.isFirstPackage(); }
            public ClassLoader getDefaultClassLoader() { return event.getDefaultClassLoader(); }
        });
    }
    @Override public final void onSystemServerStarting(SystemServerStartingParam event) {
        onSystemServerStarting((Server) event::getClassLoader);
    }
    protected void onModuleLoaded(ProcessInfo event) {}
    protected void onPackageLoaded(LoadedPackage event) {}
    protected void onSystemServerStarting(Server event) {}
}
