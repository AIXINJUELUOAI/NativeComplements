package dev.local.sunwindowdemo;

import android.app.ActivityOptions;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/** The real LauncherApps PendingIntent, with the user's sender admission and native verdict. */
final class ShortcutStarter {
    // ActivityManager.START_CANCELED in the native send verdict; do not infer cancellation from an exception or timeout.
    static final int START_CANCELED=-96;

    @android.annotation.SuppressLint({"BlockedPrivateApi","SoonBlockedPrivateApi"})
    static android.os.IBinder sender(PendingIntent pending)throws Exception{
        Object target=PendingIntent.class.getDeclaredMethod("getTarget").invoke(pending);
        return ((android.os.IInterface)target).asBinder();
    }
    @FunctionalInterface interface Send { int dispatch() throws Exception; }

    // System-server only, exact API37 method recorded in launch-input-members.json.
    @android.annotation.SuppressLint({"BlockedPrivateApi","SoonBlockedPrivateApi"})
    static Send prepare(PendingIntent pending,Context context,Intent fillIn,PendingIntent.OnFinished finished,
            Handler handler,ActivityOptions options)throws Exception{
        options.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS);
        Method send=PendingIntent.class.getDeclaredMethod("sendAndReturnResult",Context.class,int.class,Intent.class,
            PendingIntent.OnFinished.class,Handler.class,String.class,Bundle.class);
        if(send.getReturnType()!=int.class)throw new NoSuchMethodException("shortcut start verdict");
        Bundle args=options.toBundle();
        return ()->{
            try{return (Integer)send.invoke(pending,context,0,fillIn,finished,handler,null,args);}
            catch(InvocationTargetException error){
                if(error.getCause() instanceof Exception cause)throw cause;
                throw error;
            }
        };
    }

    /** Protocol 16 has no unknown result. Never return a pre-dispatch rejection after an uncertain send. */
    static int dispatch(Intent request,WindowNavigation.Launch ticket,Send send)throws Exception{
        boolean notification=request.getBooleanExtra("notificationLaunch",false);
        boolean confirmed=false;
        try{
            int result=send.dispatch();
            confirmed=result>=0&&result<=3 || result==START_CANCELED&&!ticket.dispatched&&ticket.taskId<0;
            return result;
        }finally{
            if(notification&&!confirmed){
                if(ticket.dispatched||ticket.taskId>=0)request.putExtra("launchDispatched",true);
                else request.removeExtra("openReply"); // SystemUI expires the observation without replay.
            }
        }
    }
}
