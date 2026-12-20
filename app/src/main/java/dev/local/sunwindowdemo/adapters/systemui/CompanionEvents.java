package dev.local.sunwindowdemo;

import dev.local.sunwindowdemo.hook.bridge.Hooks;
import android.content.*;
import android.os.*;
import android.service.notification.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.function.Consumer;

/** Native power and notification sources. Preserve the result and timing of the original call. */
final class CompanionEvents {
    private CompanionEvents() {}

    static void installUndimSuggestion(Hooks module,ClassLoader loader,Consumer<String> note){
        try{
            Class<?> power=Class.forName("com.android.server.power.PowerManagerService",false,loader);
            Class<?> group=Class.forName("com.android.server.power.PowerGroup",false,loader);
            Method event=power.getDeclaredMethod("userActivityNoUpdateLocked",group,long.class,int.class,int.class,int.class);
            Method dim=group.getDeclaredMethod("isPolicyDimLocked"),id=group.getDeclaredMethod("getGroupId"),wake=group.getDeclaredMethod("getWakefulnessLocked");
            Field context=power.getDeclaredField("mContext");
            int touch=android.os.PowerManager.class.getDeclaredField("USER_ACTIVITY_EVENT_TOUCH").getInt(null);
            int noLights=android.os.PowerManager.class.getDeclaredField("USER_ACTIVITY_FLAG_NO_CHANGE_LIGHTS").getInt(null);
            if(event.getReturnType()!=boolean.class||dim.getReturnType()!=boolean.class||id.getReturnType()!=int.class
                ||wake.getReturnType()!=int.class||context.getType()!=Context.class)throw new NoSuchMethodException("undim signature");
            event.setAccessible(true);dim.setAccessible(true);id.setAccessible(true);wake.setAccessible(true);context.setAccessible(true);
            Handler main=new Handler(Looper.getMainLooper());
            module.hook(event).intercept(chain->{
                boolean offer=false;long time=(Long)chain.getArg(1);
                try{Object g=chain.getArg(0);
                    boolean touched=(Integer)chain.getArg(2)==touch,lights=touched&&((Integer)chain.getArg(3)&noLights)==0;
                    int groupId=lights?(Integer)id.invoke(g):-1,wakefulness=lights&&groupId==0?(Integer)wake.invoke(g):-1;
                    boolean dimmed=lights&&groupId==0&&wakefulness==1&&(Boolean)dim.invoke(g);
                    offer=dev.local.sunwindowdemo.features.suggestions.SuggestionRules.undimEvent(touched,lights,groupId,wakefulness,dimmed);}
                catch(Exception ignored){}
                Object result=chain.proceed();
                if(offer&&Boolean.TRUE.equals(result))try{
                    Context c=(Context)context.get(chain.getThisObject());
                    main.post(()->{try{
                        long age=SystemClock.uptimeMillis()-time;
                        boolean fresh=age>=0&&age<=1500;
                        boolean interactive=fresh&&c.getSystemService(PowerManager.class).isInteractive();
                        boolean keyguard=interactive&&c.getSystemService(android.app.KeyguardManager.class).isKeyguardLocked();
                        if(!dev.local.sunwindowdemo.features.suggestions.SuggestionRules.undimReady(age,interactive,keyguard))return;
                        c.sendBroadcast(new Intent(dev.local.sunwindowdemo.features.suggestions.SuggestionStore.AWAKE)
                            .setPackage(BackBridge.PACKAGE).putExtra("time",time),null,
                            android.app.BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle());
                    }catch(RuntimeException ignored){}});
                }catch(Exception ignored){}
                return result;
            });
            note.accept("SUGGESTIONS_UNDIM_READY");
        }catch(Throwable unavailable){note.accept("SUGGESTIONS_UNDIM_UNAVAILABLE "+unavailable.getClass().getSimpleName());}
    }
    static void installSuggestionNotifications(Hooks module,ClassLoader loader,Consumer<String> note){
        List<Hooks.HookHandle> installed=new ArrayList<>();
        try{
            Class<?> listener=Class.forName("com.android.systemui.statusbar.NotificationListener",false,loader);
            if(!NotificationListenerService.class.isAssignableFrom(listener))throw new NoSuchMethodException("notification service");
            Method posted=listener.getDeclaredMethod("onNotificationPosted",StatusBarNotification.class,NotificationListenerService.RankingMap.class);
            Method removed=listener.getDeclaredMethod("onNotificationRemoved",StatusBarNotification.class,NotificationListenerService.RankingMap.class,int.class);
            if(posted.getReturnType()!=void.class||removed.getReturnType()!=void.class)throw new NoSuchMethodException("notification callbacks");
            installed.add(module.hook(posted).intercept(chain->{
                Object result=chain.proceed();SystemUiHost host=SystemUiHost.live;
                if(host!=null)host.suggestionNotification((NotificationListenerService)chain.getThisObject(),(StatusBarNotification)chain.getArg(0));return result;
            }));
            installed.add(module.hook(removed).intercept(chain->{
                Object result=chain.proceed();SystemUiHost host=SystemUiHost.live;
                StatusBarNotification notification=(StatusBarNotification)chain.getArg(0);
                if(host!=null&&notification!=null)host.suggestionNotificationRemoved(notification);return result;
            }));
            note.accept("SUGGESTIONS_NOTIFICATIONS_READY");
        }catch(Throwable unavailable){Hooks.rollback(installed);note.accept("SUGGESTIONS_NOTIFICATIONS_UNAVAILABLE "+unavailable.getClass().getSimpleName());}
    }
}
