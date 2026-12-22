package dev.local.sunwindowdemo;

import android.app.*;
import android.content.*;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import dev.local.sunwindowdemo.contracts.WindowLauncher;
import dev.local.sunwindowdemo.window.runtime.WindowCommands;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class NotificationWindowTest {
    private final Context context=RuntimeEnvironment.getApplication();
    private PendingIntent activity(){return PendingIntent.getActivity(context,10,new Intent(context,MainActivity.class),PendingIntent.FLAG_IMMUTABLE);}
    @Test public void protocolRequiresExplicitRejectionAndIgnoresUnknownOrDuplicateReceipts(){
        var main=new Handler(Looper.getMainLooper());
        var results=new ArrayList<WindowLauncher.Result>();
        WindowCommands.observe(reply->{
            var receiver=SystemUiLaunchers.receiver(main,reply);
            receiver.send(-1,null);
            receiver.send(1,null);
            receiver.send(0,new Bundle());
            Bundle wrong=new Bundle();
            wrong.putString("dispatched","false");wrong.putBoolean("superseded",false);
            receiver.send(0,wrong);
            wrong.putBoolean("dispatched",false);
            receiver.send(0,wrong);
            Bundle dispatched=new Bundle();
            dispatched.putBoolean("dispatched",true);dispatched.putBoolean("superseded",false);dispatched.putInt("taskId",83);
            receiver.send(0,dispatched);
            receiver.send(0,null);
        },null,results::add);
        WindowCommands.observe(reply->SystemUiLaunchers.receiver(main,reply).send(0,null),null,results::add);
        Shadows.shadowOf(main.getLooper()).idle();
        assertEquals(List.of(new WindowLauncher.Result(WindowLauncher.Status.FAILED_AFTER_DISPATCH,83),
                new WindowLauncher.Result(WindowLauncher.Status.REJECTED,-1)),results);
    }

    // The API 35 shadow lacks PendingIntent's ActivityManager-backed creator info.
    @org.robolectric.annotation.Implements(PendingIntent.class)
    public static class LocalNotification extends org.robolectric.shadows.ShadowPendingIntent {
        @org.robolectric.annotation.Implementation
        protected android.os.UserHandle getCreatorUserHandle(){return android.os.Process.myUserHandle();}
    }
    @Config(shadows=LocalNotification.class)
    @Test public void transportFailureAfterBroadcastCannotBecomePermissionToResend(){
        var main=new Handler(Looper.getMainLooper());
        var results=new ArrayList<WindowLauncher.Result>();
        int[] sent={0};
        Context uncertain=new ContextWrapper(context){
            @Override public void sendBroadcast(Intent request,String permission,Bundle options){
                sent[0]++;
                throw new IllegalStateException("transport failed after submission");
            }
        };
        PendingIntent target=activity();
        SystemUiLaunchers.notification(uncertain,main,target,null).open("example.publisher",results::add);
        Shadows.shadowOf(main.getLooper()).idle();
        assertEquals(1,sent[0]);assertTrue(results.isEmpty());
        Shadows.shadowOf(main.getLooper()).idleFor(java.time.Duration.ofSeconds(15));
        assertEquals(List.of(new WindowLauncher.Result(WindowLauncher.Status.TIMED_OUT,-1)),results);
    }

    @Test public void uncertainNativeSendCannotProduceARejectionButCancellationAndBoundTasksHaveEvidence()throws Exception{
        var ticket=new WindowNavigation.Launch(1,"example.app",null,0,0,null);
        Intent request=new Intent().putExtra("notificationLaunch",true).putExtra("openReply",true);
        var uncertain=new Intent(request);
        assertThrows(IllegalStateException.class,()->ShortcutStarter.dispatch(uncertain,ticket,()->{
            throw new IllegalStateException("no verdict");
        }));
        assertFalse(uncertain.hasExtra("openReply"));
        var unknown=new Intent(request);
        ShortcutStarter.dispatch(unknown,ticket,()->77);
        assertFalse(unknown.hasExtra("openReply"));
        var cancelled=new Intent(request);
        ShortcutStarter.dispatch(cancelled,ticket,()->ShortcutStarter.START_CANCELED);
        assertTrue(cancelled.hasExtra("openReply"));
        assertFalse(cancelled.getBooleanExtra("launchDispatched",false));
        ticket.bind(42,"example.app");
        ShortcutStarter.dispatch(request,ticket,()->ShortcutStarter.START_CANCELED);
        assertTrue(request.hasExtra("openReply"));
        assertTrue(request.getBooleanExtra("launchDispatched",false));
    }
    @Test public void onlyTheOriginalActivityContentLaunchIsEligible(){
        PendingIntent content=activity();Notification n=new Notification();n.contentIntent=content;
        assertTrue(NotificationWindow.contentLaunch(n,content));
        PendingIntent action=PendingIntent.getActivity(context,11,new Intent(context,MainActivity.class),PendingIntent.FLAG_IMMUTABLE);
        assertFalse(NotificationWindow.contentLaunch(n,action));
        PendingIntent broadcast=PendingIntent.getBroadcast(context,12,new Intent("example.REPLY"),PendingIntent.FLAG_IMMUTABLE);
        n.contentIntent=broadcast;assertFalse(NotificationWindow.contentLaunch(n,broadcast));
    }
    @Test public void summaryCallAlarmAndFullscreenNotificationsKeepNativeHandling(){
        PendingIntent content=activity();Notification n=new Notification();n.contentIntent=content;
        n.flags=Notification.FLAG_GROUP_SUMMARY;assertFalse(NotificationWindow.contentLaunch(n,content));n.flags=0;
        n.category=Notification.CATEGORY_CALL;assertFalse(NotificationWindow.contentLaunch(n,content));
        n.category=Notification.CATEGORY_ALARM;assertFalse(NotificationWindow.contentLaunch(n,content));n.category=null;
        n.fullScreenIntent=content;assertFalse(NotificationWindow.contentLaunch(n,content));
    }
    @Test public void foregroundNotificationsKeepNativeNavigationAndUnknownForegroundIsNotConverted(){
        assertFalse(NotificationWindow.backgroundTarget("example.chat","example.chat"));
        assertTrue(NotificationWindow.backgroundTarget("example.chat","example.browser"));
        assertFalse(NotificationWindow.backgroundTarget("example.chat",null));
        assertFalse(NotificationWindow.backgroundTarget(null,"example.chat"));
    }
    @Test public void notificationPreferencePersistsAndCanBeDisabled()throws Exception{
        WindowPreferenceStore store=new WindowPreferenceStore(context);
        assertTrue(store.read().getNotificationWindow());store.getClass().getMethod("boolean",String.class,boolean.class).invoke(store,"notificationWindow",false);
        assertFalse(store.read().getNotificationWindow());
    }
    @Test public void restoredEntrySwitchesRetainIndependentSavedValuesAndOriginalDefaults(){
        android.content.SharedPreferences previous=dev.local.sunwindowdemo.Config.hostPreferences;
        try{
            android.content.SharedPreferences prefs=context.getSharedPreferences("entry-switch-test",0);
            prefs.edit().clear().commit();dev.local.sunwindowdemo.Config.hostPreferences=prefs;
            dev.local.sunwindowdemo.Config config=new dev.local.sunwindowdemo.Config(context);
            assertTrue(config.notificationWindow());assertTrue(config.landscapeShareWindow());
            prefs.edit().putBoolean("notificationWindow",false).commit();
            assertFalse(config.notificationWindow());assertTrue(config.landscapeShareWindow());
            prefs.edit().putBoolean("notificationWindow",true).putBoolean("landscapeShareWindow",false).commit();
            assertTrue(config.notificationWindow());assertFalse(config.landscapeShareWindow());
        }finally{dev.local.sunwindowdemo.Config.hostPreferences=previous;}
    }
}
