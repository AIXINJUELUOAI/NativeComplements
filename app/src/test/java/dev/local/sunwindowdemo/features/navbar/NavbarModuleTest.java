package dev.local.sunwindowdemo.features.navbar;

import android.content.pm.ApplicationInfo;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModuleInterface;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, manifest = Config.NONE)
public class NavbarModuleTest {
    private final List<String> events = new ArrayList<>();
    private final List<String> darkAodEvents = new ArrayList<>();
    private final List<Throwable> failures = new ArrayList<>();

    private NavbarModule module() {
        NavbarModule module = new NavbarModule();
        module.attachFramework((XposedInterface) Proxy.newProxyInstance(XposedInterface.class.getClassLoader(),
                new Class<?>[]{XposedInterface.class}, (proxy, method, args) -> {
                    if (!"log".equals(method.getName())) throw new AssertionError("Unexpected framework call: " + method);
                    if ("NativeDarkAod".equals(args[1])) {
                        darkAodEvents.add((String) args[2]);
                        return null;
                    }
                    assertEquals("NativeNavbar", args[1]);
                    events.add((String) args[2]);
                    if (args.length == 4) failures.add((Throwable) args[3]);
                    return null;
                }));
        return module;
    }

    private XposedModuleInterface.ModuleLoadedParam process(String name, boolean server) {
        return new XposedModuleInterface.ModuleLoadedParam() {
            public boolean isSystemServer() { return server; }
            public String getProcessName() { return name; }
        };
    }

    private XposedModuleInterface.PackageLoadedParam target() { return target("com.android.systemui"); }
    private XposedModuleInterface.PackageLoadedParam target(String packageName) {
        return new XposedModuleInterface.PackageLoadedParam() {
            public String getPackageName() { return packageName; }
            public ApplicationInfo getApplicationInfo() { return new ApplicationInfo(); }
            public boolean isFirstPackage() { return true; }
            public ClassLoader getDefaultClassLoader() {
                return new ClassLoader(null) {
                    @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
                        throw new ClassNotFoundException("test missing host: " + name);
                    }
                };
            }
        };
    }

    @Test public void systemUiStartupAndPreflightFailureReachFrameworkLogOnce() {
        NavbarModule module = module();
        module.onModuleLoaded(process("com.android.systemui", false));
        module.onPackageLoaded(target());
        module.onPackageLoaded(target());
        assertEquals(3, events.size());
        assertEquals(List.of("INSTALL_FAILED_NATIVE"), darkAodEvents);
        assertTrue(events.get(0).startsWith("IMMERSIVE_MODULE_LOADED version="));
        assertEquals("IMMERSIVE_PACKAGE_LOADED first=true", events.get(1));
        assertEquals("IMMERSIVE_INSTALL_FAILED rolledBack=0", events.get(2));
        assertEquals(1, failures.size());
        assertTrue(failures.get(0) instanceof ClassNotFoundException);
    }

    @Test public void launcherUsesTaskbarBackendRatherThanSystemUiBackend() {
        NavbarModule module = module();
        module.onModuleLoaded(process("com.google.android.apps.nexuslauncher", false));
        module.onPackageLoaded(target());
        assertEquals(1, events.size());
        module.onPackageLoaded(target("com.google.android.apps.nexuslauncher"));
        assertEquals(3, events.size());
        assertEquals("IMMERSIVE_TASKBAR_INSTALL_FAILED", events.get(2));
        assertTrue(failures.get(0) instanceof ClassNotFoundException);
    }

    @Test public void ordinaryProcessesAndSystemServerDoNotInstallUiHooks() {
        for (XposedModuleInterface.ModuleLoadedParam param : new XposedModuleInterface.ModuleLoadedParam[]{
                process("app.example", false), process("com.android.systemui", true), process("system", true)}) {
            NavbarModule module = module();
            module.onModuleLoaded(param);
            module.onPackageLoaded(target());
        }
        assertTrue(events.isEmpty());
    }

    @Test public void serverImePreflightRunsOnceOnlyAtServerStartup() {
        var startup = new XposedModuleInterface.SystemServerStartingParam() {
            public ClassLoader getClassLoader() { return target().getDefaultClassLoader(); }
        };
        NavbarModule app = module();
        app.onModuleLoaded(process("app.example", false));
        app.onSystemServerStarting(startup);
        assertTrue(events.isEmpty());
        NavbarModule server = module();
        server.onModuleLoaded(process("system", true));
        server.onSystemServerStarting(startup);
        server.onSystemServerStarting(startup);
        assertEquals(List.of("IME_NAV_UNAVAILABLE"), events);
        assertEquals(1, failures.size());
        assertTrue(failures.get(0) instanceof ClassNotFoundException);
    }

    @Test public void loggerKeepsOriginalFailureWithoutDependingOnLogcat() {
        NavbarModule module = module();
        IllegalStateException error = new IllegalStateException("deopt refused");
        NavbarHost.log(new dev.local.sunwindowdemo.hook.bridge.LibXposedHooks(module), "IMMERSIVE_CONFIG_UNAVAILABLE", error);
        assertEquals(List.of("IMMERSIVE_CONFIG_UNAVAILABLE"), events);
        assertSame(error, failures.get(0));
    }
}
