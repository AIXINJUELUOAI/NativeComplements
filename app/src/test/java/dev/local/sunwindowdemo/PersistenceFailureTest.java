package dev.local.sunwindowdemo;

import android.app.Activity;
import android.app.Notification;
import android.content.*;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.view.WindowManager;
import dev.local.sunwindowdemo.features.barrage.BarrageProvider;
import dev.local.sunwindowdemo.features.barrage.BarrageStore;
import dev.local.sunwindowdemo.features.suggestions.SuggestionStore;
import java.lang.reflect.Proxy;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowBinder;
import org.robolectric.shadows.ShadowContentResolver;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
@LooperMode(LooperMode.Mode.PAUSED)
public class PersistenceFailureTest {
    private static void invoke(Object target,String method)throws Exception {
        var call=target.getClass().getDeclaredMethod(method);call.setAccessible(true);call.invoke(target);
    }
    private static void drain(Object host)throws Exception {
        ExecutorService worker=ReflectionHelpers.getField(host,"worker");
        worker.submit(()->{}).get(5,TimeUnit.SECONDS);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }
    private static Bundle entry(){
        Bundle entry=new Bundle();entry.putString("package","example.sender");entry.putString("text","message");return entry;
    }
    private static void register(String authority,ContentProvider provider,Context context){
        ProviderInfo info=new ProviderInfo();info.authority=authority;
        provider.attachInfo(context,info);ShadowContentResolver.registerProviderInternal(authority,provider);
    }
    private abstract static class Provider extends ContentProvider {
        @Override public boolean onCreate(){return true;}
        @Override public Cursor query(Uri u,String[] p,String s,String[] a,String o){throw new UnsupportedOperationException();}
        @Override public String getType(Uri u){return null;}
        @Override public Uri insert(Uri u,ContentValues v){throw new UnsupportedOperationException();}
        @Override public int delete(Uri u,String s,String[] a){throw new UnsupportedOperationException();}
        @Override public int update(Uri u,ContentValues v,String s,String[] a){throw new UnsupportedOperationException();}
    }

    @Test public void shortcutCommitSurvivesNotificationFailureAndNeedsNoFollowUpRead()throws Exception {
        Context app=RuntimeEnvironment.getApplication();
        var authority=new ConfigProvider();
        Context manager=new ContextWrapper(app){
            @Override public void sendBroadcast(Intent intent,String permission,Bundle options){throw new SecurityException("broadcast unavailable");}
        };
        ProviderInfo info=new ProviderInfo();info.authority=ConfigProvider.AUTHORITY;authority.attachInfo(manager,info);
        AtomicInteger calls=new AtomicInteger();
        register(ConfigProvider.AUTHORITY,new Provider(){
            @Override public Bundle call(String method,String arg,Bundle extras){
                calls.incrementAndGet();
                if(!"targets".equals(method))throw new IllegalStateException("reads unavailable");
                return authority.call(method,arg,extras);
            }
        },app);
        var constructor=SystemUiHost.class.getDeclaredConstructor(Context.class);constructor.setAccessible(true);
        var host=constructor.newInstance(app);
        var cache=app.getSharedPreferences("shortcut-host",0);cache.edit().clear().putBoolean("doubleClose",true).commit();
        var worker=(ExecutorService)ReflectionHelpers.getField(host,"settingsWorker");
        try {
            dev.local.sunwindowdemo.Config.hostPreferences=cache;
            var local=new dev.local.sunwindowdemo.Config(app);
            dev.local.sunwindowdemo.Config.hostPreferences=null;
            ReflectionHelpers.setField(host,"config",local);
            var missing="example.notlisted";
            local.targets(java.util.List.of(missing),java.util.List.of("Saved label"));
            var select=SystemUiHost.class.getDeclaredMethod("selectedTargets",boolean.class);select.setAccessible(true);
            @SuppressWarnings("unchecked") var selected=(java.util.List<ShortcutTarget>)select.invoke(host,true);
            assertEquals("Saved label",selected.get(0).label);
            assertTrue(((java.util.List<?>)select.invoke(host,false)).isEmpty());
            selected.add(ShortcutTarget.fromKey(app,"quick:wifi",java.util.List.of()));
            AtomicBoolean saved=new AtomicBoolean();
            var save=SystemUiHost.class.getDeclaredMethod("saveTargets",java.util.List.class,java.util.function.Consumer.class);
            save.setAccessible(true);save.invoke(host,selected,(java.util.function.Consumer<Boolean>)saved::set);
            worker.submit(()->{}).get(5,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertTrue(saved.get());assertEquals(1,calls.get());
            var expected=java.util.List.of(missing,"quick:wifi");
            assertEquals(expected,local.targets());assertTrue(cache.getBoolean("doubleClose",false));
            assertEquals(expected,new dev.local.sunwindowdemo.Config(manager).targets());
            ShadowBinder.setCallingUid(android.os.Process.myUid()+100000);
            assertThrows(SecurityException.class,()->authority.call("targets",null,new Bundle()));
            assertEquals(expected,local.targets());
        }finally {
            ShadowBinder.setCallingUid(android.os.Process.myUid());
            dev.local.sunwindowdemo.Config.hostPreferences=null;worker.shutdownNow();
        }
    }

    @Test public void historyCommitResultReachesProviderSavedFlag(){
        Context app=RuntimeEnvironment.getApplication();
        SharedPreferences real=BarrageStore.prefs(app);real.edit().clear().commit();
        AtomicBoolean committed=new AtomicBoolean(false);
        AtomicInteger commits=new AtomicInteger();
        SharedPreferences prefs=(SharedPreferences)Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{SharedPreferences.class},(proxy,method,args)->{
            if(!method.getName().equals("edit"))return method.invoke(real,args);
            SharedPreferences.Editor editor=real.edit();
            return Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{SharedPreferences.Editor.class},(p,m,a)->{
                if(m.getName().equals("commit")){commits.incrementAndGet();return committed.get()&&editor.commit();}
                Object result=m.invoke(editor,a);return result==editor?p:result;
            });
        });
        Context storage=new ContextWrapper(app){
            @Override public Context createDeviceProtectedStorageContext(){return this;}
            @Override public SharedPreferences getSharedPreferences(String name,int mode){return prefs;}
        };
        PackageInfo systemUi=new PackageInfo();systemUi.packageName="com.android.systemui";
        systemUi.applicationInfo=new ApplicationInfo();systemUi.applicationInfo.uid=1000;
        Shadows.shadowOf(app.getPackageManager()).installPackage(systemUi);
        BarrageProvider provider=new BarrageProvider();register(BarrageStore.AUTHORITY,provider,storage);
        try{
            ShadowBinder.setCallingUid(1000);
            assertFalse(BarrageStore.addHistory(storage,entry()));
            assertFalse(provider.call("addHistory",null,entry()).getBoolean("saved"));
            assertTrue(BarrageStore.readHistory(storage).isEmpty());
            committed.set(true);
            assertTrue(provider.call("addHistory",null,entry()).getBoolean("saved"));
            assertEquals(1,BarrageStore.readHistory(storage).size());
            assertEquals(3,commits.get());
        }finally{ShadowBinder.reset();}
    }

    public static class Listener extends NotificationListenerService {}

    @Test public void barrageKeepsOriginalNotificationWhenHistoryIsNotSaved()throws Exception {
        try(var activity=Robolectric.buildActivity(Activity.class).setup()){
            Context app=RuntimeEnvironment.getApplication();
            AtomicBoolean saved=new AtomicBoolean(false);AtomicInteger writes=new AtomicInteger();
            Bundle config=new Bundle();config.putBoolean("enabled",true);
            config.putStringArrayList("apps",new java.util.ArrayList<>(java.util.List.of("example.foreground")));
            register(BarrageStore.AUTHORITY,new Provider(){
                @Override public Bundle call(String method,String arg,Bundle extras){
                    if(method.equals("read"))return config;
                    assertEquals("addHistory",method);writes.incrementAndGet();
                    Bundle result=new Bundle();result.putBoolean("saved",saved.get());return result;
                }
            },app);
            WindowManager real=activity.get().getSystemService(WindowManager.class);
            WindowManager windows=(WindowManager)Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{WindowManager.class},(p,m,a)->{
                if(m.getName().equals("addView")||m.getName().equals("removeViewImmediate"))return null;
                return m.invoke(real,a);
            });
            Context context=new ContextWrapper(app){
                @Override public Object getSystemService(String name){return WINDOW_SERVICE.equals(name)?windows:super.getSystemService(name);}
            };
            dev.local.sunwindowdemo.features.gamemode.GameModeStore.prefs(app).edit().clear()
                .putStringSet("apps",java.util.Set.of("example.foreground")).commit();
            Shadows.shadowOf(app.getSystemService(PowerManager.class)).setIsInteractive(true);
            Shadows.shadowOf(app.getSystemService(android.app.KeyguardManager.class)).setKeyguardLocked(false);
            BarrageHost host=new BarrageHost(context);
            try{
                drain(host);host.environment("example.foreground",true,false);host.environment("example.foreground",true,false);
                NotificationListenerService listener=Robolectric.buildService(Listener.class).create().get();
                Notification notification=new Notification();notification.extras.putString(Notification.EXTRA_TEXT,"message");
                StatusBarNotification sbn=new StatusBarNotification("example.sender","example.sender",1,null,12345,0,0,notification,android.os.Process.myUserHandle(),System.currentTimeMillis());
                Shadows.shadowOf(listener).addActiveNotification(sbn);
                host.notification(sbn);drain(host);
                assertEquals(1,writes.get());assertEquals(1,((java.util.Map<?,?>)ReflectionHelpers.getField(host,"playing")).size());
                assertEquals(1,listener.getActiveNotifications().length);
                saved.set(true);host.notification(sbn);drain(host);
                assertEquals(2,writes.get());assertEquals(1,listener.getActiveNotifications().length);
            }finally{host.close();}
        }
    }

    @Test public void settingsReadFailureReleasesAwakeAndClearsOffer()throws Exception {
        Context context=RuntimeEnvironment.getApplication();
        for(boolean throwsException:new boolean[]{false,true}){
            register(SuggestionStore.AUTHORITY,new Provider(){
                @Override public Bundle call(String method,String arg,Bundle extras){
                    if(throwsException)throw new IllegalStateException("settings unavailable");
                    return null;
                }
            },context);
            SuggestionHost host=new SuggestionHost(context);
            // Isolate settings reload from unrelated display/camera initialization.
            Handler main=ReflectionHelpers.getField(host,"main");main.removeCallbacksAndMessages(null);
            PowerManager.WakeLock lock=context.getSystemService(PowerManager.class).newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK,"test:awake");
            lock.acquire();ReflectionHelpers.setField(host,"awakeLock",lock);
            ReflectionHelpers.setField(host,"awakeUntil",SystemClock.elapsedRealtime()+60000);
            Bundle settings=new Bundle();settings.putBoolean("enabled",true);settings.putBoolean("awake",true);
            ReflectionHelpers.setField(host,"settings",settings);
            try{
                invoke(host,"loadSettings");drain(host);
                assertFalse(lock.isHeld());assertEquals(0L,(long)ReflectionHelpers.getField(host,"awakeUntil"));
                assertFalse(((Bundle)ReflectionHelpers.getField(host,"settings")).getBoolean("enabled"));
            }finally{host.close();}
        }
    }
}
