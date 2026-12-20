package dev.local.sunwindowdemo.features.background.recovery;

import android.content.pm.ApplicationInfo;
import dev.local.sunwindowdemo.features.background.BackgroundHost;
import dev.local.sunwindowdemo.features.background.StartupControl;
import java.lang.reflect.*;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, manifest = Config.NONE)
public class ProviderRecoveryTest {
    BackgroundHost host;
    Object access;
    Method recover;
    ActivityManagerService am;
    ContentProviderHelper helper;
    ContentProviderConnection connection;

    static void put(Object object, String name, Object value) throws Exception {
        Field f = BackgroundHost.class.getDeclaredField(name);
        f.setAccessible(true); f.set(object, value);
    }
    @Before public void setup() throws Exception {
        var constructor = BackgroundHost.class.getDeclaredConstructor(Consumer.class, StartupControl.class);
        constructor.setAccessible(true);
        var control = new StartupControl();
        host = constructor.newInstance((Consumer<String>) s -> {}, control);
        control.configure(new StartupControl.Settings(true, Set.of("example.provider")),
                Map.of(10123, new StartupControl.Identity("example.provider", 10123, 10)), true);
        control.arbitration(StartupControl.Arbitration.AVAILABLE);
        control.restoreStops(Set.of(), true);
        am = new ActivityManagerService(); put(host, "manager", am);
        helper = new ContentProviderHelper(); helper.mService = am;
        connection = new ContentProviderConnection();
        connection.client = new ProcessRecord(10124, 202);
        connection.provider = new ContentProviderRecord();
        connection.provider.mProc = new ProcessRecord(10123, 201);
        Class<?> type = Class.forName("dev.local.sunwindowdemo.features.background.BackgroundProviderAccess");
        var init = type.getDeclaredConstructor(BackgroundHost.class, Class.class, Class.class, Class.class,
            Class.class, Class.class, Class.class, Class.class, Class.class); init.setAccessible(true);
        access = init.newInstance(host, ActivityManagerService.class, ProcessRecord.class, ContentProviderRecord.class,
            ProcessCachedOptimizerRecord.class, ContentProviderConnection.class, ContentProviderHelper.class,
            ActivityManagerGlobalLock.class, ProcessRecord.class);
        recover = type.getDeclaredMethod("recover", Object.class, Object.class, int.class, int.class);
        recover.setAccessible(true);
    }
    @After public void cleanup() throws Exception {
        Field f = BackgroundHost.class.getDeclaredField("worker"); f.setAccessible(true);
        var worker = (android.os.Handler) f.get(host);
        worker.removeCallbacksAndMessages(null); worker.getLooper().quitSafely();
    }
    boolean recover(int uid, int pid) throws Exception {
        return (boolean) recover.invoke(access, helper, connection, uid, pid);
    }
    @Test public void frozenProviderUsesNativeThawWithLocksAndProviderReason() throws Exception {
        connection.provider.mProc.mOptRecord.frozen = true;
        assertTrue(recover(10124, 202));
        assertEquals(1, am.calls); assertEquals(7, am.reason);
        assertSame(connection.provider.mProc, am.last);
        assertTrue(am.locked);
        assertFalse(recover(10124, 202));
    }
    @Test public void pendingFreezeIsCancelledBeforeTheNativePing() throws Exception {
        connection.provider.mProc.mOptRecord.pending = true;
        assertTrue(recover(10124, 202)); assertEquals(1, am.calls);
    }
    @Test public void staleForeignAndUnmanagedRecordsDoNotThaw() throws Exception {
        connection.provider.mProc.mOptRecord.frozen = true;
        assertFalse(recover(10124, 203)); assertFalse(recover(10125, 202));
        assertFalse(recover(110124, 202));
        connection.provider.mProc.info.uid = 10125;
        assertFalse(recover(10124, 202));
        connection.provider.mProc.info.uid = 10123;
        connection.provider.mProc.info.flags = ApplicationInfo.FLAG_SYSTEM;
        assertFalse(recover(10124, 202));
        assertEquals(0, am.calls);
    }
    @Test public void deadAndAlreadyRunningProvidersStayOnNativeDeathPath() throws Exception {
        assertFalse(recover(10124, 202));
        connection.provider.mProc = null;
        assertFalse(recover(10124, 202)); assertEquals(0, am.calls);
    }
    @Test public void thawFailurePropagatesToHookFallback() throws Exception {
        connection.provider.mProc.mOptRecord.frozen = true; am.fail = true;
        assertThrows(InvocationTargetException.class, () -> recover(10124, 202));
        assertTrue(connection.provider.mProc.mOptRecord.frozen);
    }
}

class ActivityManagerGlobalLock {}
class ActivityManagerService {
    final ActivityManagerGlobalLock mProcLock = new ActivityManagerGlobalLock();
    int calls, reason; boolean locked, fail; ProcessRecord last;
    public void unfreezeTemporarily(ProcessRecord app, int reason) {
        calls++; this.reason = reason; last = app;
        locked = Thread.holdsLock(this) && Thread.holdsLock(mProcLock);
        if (fail) throw new IllegalStateException("thaw failed");
        app.mOptRecord.frozen = app.mOptRecord.pending = false;
    }
}
class ProcessCachedOptimizerRecord {
    boolean frozen, pending;
    public boolean isFrozen() { return frozen; }
    public boolean isPendingFreeze() { return pending; }
}
class ProcessRecord {
    ApplicationInfo info = new ApplicationInfo();
    String processName = "example.provider";
    ProcessCachedOptimizerRecord mOptRecord = new ProcessCachedOptimizerRecord();
    int pid, uid;
    ProcessRecord(int uid, int pid) {
        this.uid = uid; this.pid = pid; info.uid = uid; info.packageName = "example.provider";
    }
    public int getPid() { return pid; }
    public int getApplicationUid() { return uid; }
}
class ContentProviderRecord { ProcessRecord mProc; }
class ContentProviderConnection { ContentProviderRecord provider; ProcessRecord client; }
class ContentProviderHelper { ActivityManagerService mService; }
