package dev.local.sunwindowdemo;

import android.os.Looper;
import android.service.notification.StatusBarNotification;
import java.util.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class ContactNotificationsTest {
    public static class Entry {public StatusBarNotification mSbn;}
    public interface Listener {
        void onEntryAdded(Entry entry);
        void onEntryUpdated(Entry entry);void onEntryUpdated(Entry entry,Object source);
        int unusedInt();boolean unusedBoolean();char unusedChar();double unusedDouble();
    }
    public static class Pipeline {
        Listener listener;int adds,queries,failures;List<Entry> entries=List.of();
        public void addCollectionListener(Listener listener){assertEquals(Looper.getMainLooper(),Looper.myLooper());adds++;if(failures-- >0)throw new IllegalStateException("not ready");this.listener=listener;}
        public Collection<Entry> getAllNotifs(){assertEquals(Looper.getMainLooper(),Looper.myLooper());queries++;return entries;}
    }
    @Test public void registerOnceOnMainAndDoNotQueryNativeCollectionWhileFeatureHasNoHost()throws Exception{
        var previous=SystemUiHost.live;
        try{
            SystemUiHost.live=null;
            var adapter=new ContactNotifications(Pipeline.class,Listener.class,Entry.class);var pipeline=new Pipeline();
            adapter.attach(pipeline);adapter.attach(pipeline);
            assertEquals(1,pipeline.adds);assertEquals(0,pipeline.queries);assertNotNull(pipeline.listener);
            assertTrue(pipeline.listener.equals(pipeline.listener));assertFalse(pipeline.listener.equals(new Object()));
            assertEquals(System.identityHashCode(pipeline.listener),pipeline.listener.hashCode());
            assertEquals("NcContactCollection",pipeline.listener.toString());
            assertEquals(0,pipeline.listener.unusedInt());assertFalse(pipeline.listener.unusedBoolean());
            assertEquals('\0',pipeline.listener.unusedChar());assertEquals(0d,pipeline.listener.unusedDouble(),0d);
            pipeline.listener.onEntryAdded(new Entry());pipeline.listener.onEntryUpdated(new Entry());pipeline.listener.onEntryUpdated(new Entry(),new Object());
            assertEquals(0,pipeline.queries);
        }finally{SystemUiHost.live=previous;}
    }
    @Test public void snapshotUsesNativeEntriesOnlyOnMainAndSortsByNotificationTime()throws Exception{
        var adapter=new ContactNotifications(Pipeline.class,Listener.class,Entry.class);var pipeline=new Pipeline();
        var previous=SystemUiHost.live;
        try{SystemUiHost.live=null;adapter.attach(pipeline);}finally{SystemUiHost.live=previous;}
        var recent=new Entry();recent.mSbn=new StatusBarNotification("com.tencent.mm","com.tencent.mm",1,"recent",10000,0,0,new android.app.Notification(),android.os.Process.myUserHandle(),200);
        var old=new Entry();old.mSbn=new StatusBarNotification("com.tencent.mm","com.tencent.mm",2,"old",10000,0,0,new android.app.Notification(),android.os.Process.myUserHandle(),100);
        pipeline.entries=List.of(recent,new Entry(),old);
        assertEquals(List.of(old.mSbn,recent.mSbn),adapter.snapshot());assertEquals(1,pipeline.queries);
        java.util.concurrent.atomic.AtomicReference<Throwable> failure=new java.util.concurrent.atomic.AtomicReference<>();
        var thread=new Thread(()->{try{adapter.snapshot();}catch(Throwable error){failure.set(error);}});thread.start();thread.join();
        assertTrue(failure.get() instanceof IllegalStateException);assertEquals(1,pipeline.queries);
    }
    private Entry message(android.content.Context context,int id,String title,long time){
        return message(context,id,title,time,"conversation-"+id);
    }
    private Entry message(android.content.Context context,int id,String title,long time,String shortcut){
        var pi=android.app.PendingIntent.getActivity(context,id,new android.content.Intent(context,MainActivity.class),android.app.PendingIntent.FLAG_IMMUTABLE);
        org.robolectric.Shadows.shadowOf(pi).setCreatorPackage("com.tencent.mm");
        org.robolectric.Shadows.shadowOf(pi).setCreatorUid(android.os.Process.myUid());
        var n=new android.app.Notification.Builder(context,"test").setContentTitle(title).setCategory(android.app.Notification.CATEGORY_MESSAGE)
                .setShortcutId(shortcut).setContentIntent(pi).build();
        var entry=new Entry();entry.mSbn=new StatusBarNotification("com.tencent.mm","com.tencent.mm",id,"chat-"+id,android.os.Process.myUid(),0,0,n,android.os.Process.myUserHandle(),time);return entry;
    }
    private List<String> cachedNames(ContactSwitchBar bar){
        Map<?,?> cache=org.robolectric.util.ReflectionHelpers.getField(bar,"chats");
        var names=new ArrayList<String>();for(var chat:cache.values())names.add(org.robolectric.util.ReflectionHelpers.getField(chat,"name"));return names;
    }
    @Test public void enabledHostReceivesInitialSnapshotAndBothUpdateCallbacksIntoItsRealConversationCache()throws Exception{
        var activity=org.robolectric.Robolectric.buildActivity(android.app.Activity.class).setup();
        android.content.Context context=new android.content.ContextWrapper(activity.get()){
            @Override public android.content.Context createWindowContext(int type,android.os.Bundle options){return this;}
        };
        var previousHost=SystemUiHost.live;
        var previousPreferences=dev.local.sunwindowdemo.Config.hostPreferences;
        Object previousAdapter=org.robolectric.util.ReflectionHelpers.getStaticField(ContactNotifications.class,"active");
        SystemUiHost host=null;ContactSwitchBar bar=null;
        try{
            dev.local.sunwindowdemo.Config.hostPreferences=context.getSharedPreferences("contact-positive",0);
            dev.local.sunwindowdemo.Config.hostPreferences.edit().clear().putBoolean("enabled",true).putBoolean("contactSwitch",true).commit();
            host=org.robolectric.util.ReflectionHelpers.callConstructor(SystemUiHost.class,
                org.robolectric.util.ReflectionHelpers.ClassParameter.from(android.content.Context.class,context));
            org.robolectric.util.ReflectionHelpers.setField(host,"config",new dev.local.sunwindowdemo.Config(context));
            // Keep real visibility admission closed while testing collection-to-cache delivery.
            org.robolectric.util.ReflectionHelpers.setField(host,"settingsReady",false);
            bar=new ContactSwitchBar(host);org.robolectric.util.ReflectionHelpers.setField(host,"contacts",bar);
            var adapter=new ContactNotifications(Pipeline.class,Listener.class,Entry.class);var pipeline=new Pipeline();
            SystemUiHost.live=host;org.robolectric.util.ReflectionHelpers.setStaticField(ContactNotifications.class,"active",adapter);
            pipeline.entries=List.of(message(context,2,"Bob",200),message(context,1,"Alice",100));
            adapter.attach(pipeline);
            bar.refresh();
            assertEquals(1,pipeline.queries);assertEquals(List.of("Alice","Bob"),cachedNames(bar));
            pipeline.listener.onEntryAdded(message(context,3,"Carol",300));
            assertEquals(List.of("Alice","Bob","Carol"),cachedNames(bar));
            pipeline.listener.onEntryUpdated(message(context,1,"Alice updated",400));
            assertEquals(List.of("Bob","Carol","Alice updated"),cachedNames(bar));
            pipeline.listener.onEntryUpdated(message(context,2,"Bob updated",500),new Object());
            assertEquals(List.of("Carol","Alice updated","Bob updated"),cachedNames(bar));
            assertEquals(1,pipeline.queries);
            assertEquals(0,bar.protectedRects().length);
            // Legacy providers can issue multiple notification IDs for the same normalized title.
            pipeline.listener.onEntryAdded(message(context,4,"Dave",600,null));
            pipeline.listener.onEntryAdded(message(context,5,"Dave (2条消息)",650,null));
            assertEquals(List.of("Carol","Alice updated","Bob updated","Dave"),cachedNames(bar));

            org.robolectric.util.ReflectionHelpers.setField(host,"settingsReady",true);
            org.robolectric.Shadows.shadowOf(context.getSystemService(android.os.PowerManager.class)).setIsInteractive(true);
            org.robolectric.Shadows.shadowOf(context.getSystemService(android.app.KeyguardManager.class)).setKeyguardLocked(false);
            assertTrue(host.contactSwitchInteractive());
            org.robolectric.util.ReflectionHelpers.setField(host,"keyboard",true);
            assertTrue(host.contactSwitchAllowed());assertFalse(host.contactSwitchInteractive());
            org.robolectric.util.ReflectionHelpers.setField(host,"keyboard",false);
            org.robolectric.util.ReflectionHelpers.setField(host,"systemFocus",true);
            assertTrue(host.contactSwitchAllowed());assertFalse(host.contactSwitchInteractive());
            org.robolectric.util.ReflectionHelpers.setField(host,"screenshotVisible",true);
            assertTrue(host.contactSwitchAllowed());assertFalse(host.contactSwitchInteractive());
            org.robolectric.Shadows.shadowOf(context.getSystemService(android.app.KeyguardManager.class)).setKeyguardLocked(true);
            assertFalse(host.contactSwitchAllowed());
            dev.local.sunwindowdemo.Config.hostPreferences.edit().putBoolean("contactSwitch",false).commit();bar.refresh();
            assertTrue(cachedNames(bar).isEmpty());
            pipeline.listener.onEntryAdded(message(context,4,"Off",600));assertTrue(cachedNames(bar).isEmpty());
        }finally{
            if(host!=null){org.robolectric.util.ReflectionHelpers.setField(host,"cleaned",true);android.os.Handler handler=org.robolectric.util.ReflectionHelpers.getField(host,"main");handler.removeCallbacksAndMessages(null);}
            if(bar!=null)bar.close();
            if(host!=null){java.util.concurrent.ExecutorService worker=org.robolectric.util.ReflectionHelpers.getField(host,"settingsWorker");worker.shutdownNow();}
            SystemUiHost.live=previousHost;dev.local.sunwindowdemo.Config.hostPreferences=previousPreferences;
            org.robolectric.util.ReflectionHelpers.setStaticField(ContactNotifications.class,"active",previousAdapter);
            activity.pause().stop().destroy();
        }
    }

    @Test public void failedAttachRetainsCandidateAndRetriesWithABoundedAttemptCount()throws Exception{
        var previous=SystemUiHost.live;
        try{
            SystemUiHost.live=null;var adapter=new ContactNotifications(Pipeline.class,Listener.class,Entry.class);var pipeline=new Pipeline();pipeline.failures=1;
            adapter.attach(pipeline);assertNull(pipeline.listener);assertEquals(1,pipeline.adds);
            assertSame(pipeline,org.robolectric.util.ReflectionHelpers.getField(adapter,"candidate"));
            adapter.attach(pipeline);assertEquals(1,pipeline.adds);
            android.os.SystemClock.sleep(250);adapter.attach(pipeline);assertNotNull(pipeline.listener);assertEquals(2,pipeline.adds);
            adapter.attach(pipeline);assertEquals(2,pipeline.adds);
            var bad=new Pipeline();bad.failures=10;adapter.attach(bad);
            android.os.SystemClock.sleep(250);adapter.attach(bad);android.os.SystemClock.sleep(500);adapter.attach(bad);
            android.os.SystemClock.sleep(1000);adapter.attach(bad);assertEquals(3,bad.adds);
        }finally{SystemUiHost.live=previous;}
    }
    private Object invokeHook(io.github.libxposed.api.XposedInterface.Hooker hook,java.lang.reflect.Method method,Object target,Object...args)throws Throwable{
        var chain=(io.github.libxposed.api.XposedInterface.Chain)java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{io.github.libxposed.api.XposedInterface.Chain.class},(p,m,a)->switch(m.getName()){
            case "getThisObject"->target;case "proceed"->method.invoke(target,args);default->throw new AssertionError(m);
        });return hook.intercept(chain);
    }
    @Test public void nativeGetAllCallCapturesPipelineWhoseConstructorWasAlreadyMissed()throws Throwable{
        Object previous=org.robolectric.util.ReflectionHelpers.getStaticField(ContactNotifications.class,"active");var previousHost=SystemUiHost.live;
        try{
            SystemUiHost.live=null;org.robolectric.util.ReflectionHelpers.setStaticField(ContactNotifications.class,"active",null);
            var existing=new Pipeline();var hooks=new HashMap<java.lang.reflect.Executable,io.github.libxposed.api.XposedInterface.Hooker>();
            var module=(io.github.libxposed.api.XposedInterface)java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{io.github.libxposed.api.XposedInterface.class},(p,m,a)->{
                if(!m.getName().equals("hook"))throw new AssertionError(m);var target=(java.lang.reflect.Executable)a[0];
                return java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{io.github.libxposed.api.XposedInterface.HookBuilder.class},(bp,bm,ba)->{
                    if(bm.getName().equals("setExceptionMode"))return bp;
                    if(bm.getName().equals("intercept")){hooks.put(target,(io.github.libxposed.api.XposedInterface.Hooker)ba[0]);return new io.github.libxposed.api.XposedInterface.HookHandle(){public java.lang.reflect.Executable getExecutable(){return target;}public void unhook(){hooks.remove(target);}};}
                    throw new AssertionError(bm);
                });
            });
            var loader=new ClassLoader(getClass().getClassLoader()){@Override public Class<?> loadClass(String n)throws ClassNotFoundException{return switch(n){
                case "com.android.systemui.statusbar.notification.collection.NotifPipeline"->Pipeline.class;
                case "com.android.systemui.statusbar.notification.collection.NotificationEntry"->Entry.class;
                case "com.android.systemui.statusbar.notification.collection.notifcollection.NotifCollectionListener"->Listener.class;
                default->super.loadClass(n);
            };}};
            var notes=new ArrayList<String>();ContactNotifications.install(new dev.local.sunwindowdemo.hook.bridge.LibXposedHooks(module),loader,notes::add);assertEquals(List.of("CONTACT_PIPELINE_READY"),notes);
            var get=Pipeline.class.getDeclaredMethod("getAllNotifs");assertNotNull(hooks.get(get));assertNotNull(hooks.get(Pipeline.class.getDeclaredMethod("addCollectionListener",Listener.class)));
            assertNull(existing.listener);invokeHook(hooks.get(get),get,existing);org.robolectric.Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertNotNull(existing.listener);assertEquals(1,existing.adds);
            invokeHook(hooks.get(get),get,existing);org.robolectric.Shadows.shadowOf(Looper.getMainLooper()).idle();assertEquals(1,existing.adds);
        }finally{SystemUiHost.live=previousHost;org.robolectric.util.ReflectionHelpers.setStaticField(ContactNotifications.class,"active",previous);}
    }

}
