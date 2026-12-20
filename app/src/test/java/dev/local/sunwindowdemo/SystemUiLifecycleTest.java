package dev.local.sunwindowdemo;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Looper;
import java.lang.reflect.Proxy;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowContentResolver;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@org.robolectric.annotation.Config(sdk=35)
@LooperMode(LooperMode.Mode.PAUSED)
public class SystemUiLifecycleTest {
    private static final class Settings extends ContentProvider {
        volatile int count;
        volatile boolean unavailable;
        volatile boolean enabled;
        volatile boolean saved;
        @Override public boolean onCreate(){return true;}
        @Override public Bundle call(String method,String argument,Bundle extras){
            if("targets".equals(method)){
                saved=true;
                Bundle reply=new Bundle();
                reply.putBoolean("saved",true);
                return reply;
            }
            ++count;
            if(unavailable)return null;
            Bundle result=new Bundle();
            result.putBoolean("enabled",enabled);
            result.putInt("revision",count);
            return result;
        }
        @Override public String getType(Uri uri){return null;}
        @Override public Cursor query(Uri uri,String[] columns,String where,String[] args,String order){return null;}
        @Override public Uri insert(Uri uri,ContentValues values){throw new UnsupportedOperationException();}
        @Override public int delete(Uri uri,String where,String[] args){throw new UnsupportedOperationException();}
        @Override public int update(Uri uri,ContentValues values,String where,String[] args){throw new UnsupportedOperationException();}
    }
    private final Settings settings=new Settings();
    private SystemUiHost host;
    private ExecutorService worker;
    private Config config;
    private SharedPreferences previousPreferences;
    private SharedPreferences disk;

    @Before public void setup(){
        Context context=RuntimeEnvironment.getApplication();
        ProviderInfo info=new ProviderInfo();
        info.authority=ConfigProvider.AUTHORITY;
        settings.attachInfo(context,info);
        ShadowContentResolver.registerProviderInternal(info.authority,settings);
        host=ReflectionHelpers.callConstructor(SystemUiHost.class,ReflectionHelpers.ClassParameter.from(Context.class,context));
        previousPreferences=Config.hostPreferences;
        disk=context.getSharedPreferences(Config.HOST_PREFERENCES,Context.MODE_PRIVATE);
        disk.edit().clear().commit();
        useSettings(disk);
        worker=ReflectionHelpers.getField(host,"settingsWorker");
    }
    private void useSettings(SharedPreferences storage){
        ReflectionHelpers.callInstanceMethod(host,"useSettings",ReflectionHelpers.ClassParameter.from(SharedPreferences.class,storage));
        config=ReflectionHelpers.getField(host,"config");
    }
    @After public void tearDown(){
        try{close();}finally{Config.hostPreferences=previousPreferences;}
    }
    private void close(){ReflectionHelpers.callInstanceMethod(host,"cleanup");}
    private void request(){ReflectionHelpers.callInstanceMethod(host,"loadSettings");}
    private void drain()throws Exception{
        worker.submit(()->{}).get(5,TimeUnit.SECONDS);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    @Test public void burstPublishesOnlyLatestAndRecoveryCancelsScheduledRetry()throws Exception{
        settings.unavailable=true;
        request();drain();
        assertFalse(host.ready());
        settings.unavailable=false;
        for(int i=0;i<100;i++)request();
        drain();
        assertFalse(host.ready());
        drain();
        assertTrue(host.ready());
        assertEquals(3,config.prefs.getInt("revision",-1));
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(61,TimeUnit.SECONDS);
        drain();
        assertEquals(3,settings.count);
    }

    @Test public void throwingCompanionCannotLeaveWorkersRunningOrPublishQueuedResult()throws Exception{
        int[] releases={0};
        var extras=Proxy.newProxyInstance(HostExtras.class.getClassLoader(),new Class<?>[]{HostExtras.class},(p,m,a)->{
            if(m.getName().equals("close")){releases[0]++;throw new IllegalStateException("companion unavailable");}
            return null;
        });
        ReflectionHelpers.setField(host,"extras",extras);
        request();
        worker.submit(()->{}).get(5,TimeUnit.SECONDS);
        close();close();request();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertFalse(host.ready());
        assertFalse(host.contactSettingsReady());
        assertEquals(1,releases[0]);
        assertTrue(worker.isShutdown());
        assertEquals(1,settings.count);
    }

    @Test public void failedDiskCommitCannotMakeNewSettingsAppearCached()throws Exception{
        SharedPreferences real=disk;
        var failing=new java.util.concurrent.atomic.AtomicBoolean(true);
        // Android may expose changes through getAll() before returning false from commit().
        var failed=(SharedPreferences)Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{SharedPreferences.class},(proxy,method,args)->{
                if(!method.getName().equals("edit"))return method.invoke(real,args);
                var editor=real.edit();
                return Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{SharedPreferences.Editor.class},
                    (wrapper,m,a)->{
                        Object result=m.invoke(editor,a);
                        if(m.getName().equals("commit")&&failing.get())return false;
                        return result==editor?wrapper:result;
                    });
            });
        useSettings(failed);
        settings.enabled=true;
        request();drain();
        assertFalse(host.ready());
        assertFalse(config.enabled());
        assertTrue(real.getAll().isEmpty());
        real.edit().putBoolean("enabled",false).putInt("revision",17)
            .putStringSet("blocked",java.util.Set.of("example.blocked")).commit();
        var before=real.getAll();
        request();drain();
        assertTrue(host.ready());
        assertFalse(config.enabled());
        assertEquals(before,config.prefs.getAll());
        assertEquals(before,real.getAll());
        failing.set(false);
        request();drain();
        assertEquals(3,real.getInt("revision",-1));
        assertTrue(config.enabled());
        assertFalse(real.contains("blocked"));
    }

    @Test public void failedRollbackCannotBeReadAsCacheByReplacement()throws Exception{
        int[] edits={0};
        var corrupt=(SharedPreferences)Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{SharedPreferences.class},(proxy,method,args)->{
                if(!method.getName().equals("edit"))return method.invoke(disk,args);
                if(++edits[0]==2)throw new IllegalStateException("rollback unavailable");
                var editor=disk.edit();
                return Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{SharedPreferences.Editor.class},
                    (wrapper,m,a)->{
                        Object result=m.invoke(editor,a);
                        if(m.getName().equals("commit")&&edits[0]==1)return false;
                        return result==editor?wrapper:result;
                    });
            });
        useSettings(corrupt);
        settings.enabled=true;
        request();drain();
        assertTrue(disk.getBoolean("enabled",false));
        assertFalse(host.ready());
        assertNull(new WindowSettings(corrupt).cached());
        request();drain();
        assertTrue(host.ready());
        assertTrue(config.enabled());
        assertNotNull(new WindowSettings(corrupt).cached());
    }

    @Test public void onlyCurrentMainThreadPublicationAndConfirmedTargetSaveChangeTheLiveView()throws Exception{
        request();drain();
        settings.enabled=true;
        request();
        worker.submit(()->{}).get(5,TimeUnit.SECONDS);
        assertTrue(disk.getBoolean("enabled",false));
        assertFalse(config.enabled());
        request();
        settings.enabled=false;
        drain();drain();
        assertFalse(config.enabled());
        assertEquals(3,config.prefs.getInt("revision",-1));
        var results=new java.util.ArrayList<Boolean>();
        ReflectionHelpers.callInstanceMethod(host,"saveTargets",
            ReflectionHelpers.ClassParameter.from(java.util.List.class,java.util.List.of()),
            ReflectionHelpers.ClassParameter.from(java.util.function.Consumer.class,(java.util.function.Consumer<Boolean>)results::add));
        drain();
        assertTrue(settings.saved);
        assertEquals(java.util.List.of(true),results);
        assertEquals(4,config.prefs.getInt("revision",-1));
    }

    @Test public void oldHostCannotDetachReplacementOrPublishItsLateSettings()throws Exception{
        SystemUiHost previous=SystemUiHost.live;
        boolean connected=SystemUiHost.connected;
        var replacement=ReflectionHelpers.callConstructor(SystemUiHost.class,
            ReflectionHelpers.ClassParameter.from(Context.class,RuntimeEnvironment.getApplication()));
        try{
            SystemUiHost.live=replacement;SystemUiHost.connected=true;
            request();worker.submit(()->{}).get(5,TimeUnit.SECONDS);
            assertTrue(disk.getAll().isEmpty());
            close();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertFalse(host.ready());
            assertSame(replacement,SystemUiHost.live);
            assertTrue(SystemUiHost.connected);
        }finally{
            SystemUiHost.live=previous;SystemUiHost.connected=connected;
            ReflectionHelpers.callInstanceMethod(replacement,"cleanup");
        }
    }
}
