package dev.local.sunwindowdemo;

import android.os.Handler;
import android.os.Looper;
import android.service.notification.StatusBarNotification;
import io.github.libxposed.api.XposedInterface;
import java.lang.reflect.*;
import java.util.*;
import java.util.function.Consumer;

/** Local adapter for the native SystemUI notification collection; all native access stays on main. */
final class ContactNotifications {
    private static ContactNotifications active;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Method add,all;
    private final Field sbn;
    private final Class<?> listenerType;
    private volatile Object pipeline;
    private Object listener,candidate;
    private int attachAttempts;
    private long nextAttachAt;
    private final Runnable retryAttach=()->{var host=SystemUiHost.live;if(host!=null&&host.contactSwitchConfigured())attach(candidate);};
    private boolean failedSnapshot,enabled=true,seeding,attachingForSeed;
    private volatile boolean attaching;

    ContactNotifications(Class<?> pipelineType,Class<?> listenerType,Class<?> entryType)throws ReflectiveOperationException{
        this.listenerType=listenerType;
        add=pipelineType.getDeclaredMethod("addCollectionListener",listenerType);
        all=pipelineType.getDeclaredMethod("getAllNotifs");
        sbn=entryType.getDeclaredField("mSbn");sbn.setAccessible(true);
        if(!listenerType.isInterface()||add.getReturnType()!=void.class||!Collection.class.isAssignableFrom(all.getReturnType())||sbn.getType()!=StatusBarNotification.class)
            throw new NoSuchMethodException("notification collection");
        listenerType.getDeclaredMethod("onEntryAdded",entryType);
        listenerType.getDeclaredMethod("onEntryUpdated",entryType);
    }
    static void install(XposedInterface module,ClassLoader loader,Consumer<String> note){
        android.util.Log.i("NcContacts","pipeline version=9 stage=1");
        if(active!=null)return;
        var handles=new ArrayList<XposedInterface.HookHandle>();ContactNotifications[] installing={null};
        try{
            String prefix="com.android.systemui.statusbar.notification.collection.";
            var type=loader.loadClass(prefix+"NotifPipeline");
            var adapter=new ContactNotifications(type,loader.loadClass(prefix+"notifcollection.NotifCollectionListener"),loader.loadClass(prefix+"NotificationEntry"));
            installing[0]=adapter;
            for(var constructor:type.getDeclaredConstructors())handles.add(module.hook(constructor).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain->{
                var result=chain.proceed();Object nativePipeline=chain.getThisObject();
                adapter.capture(nativePipeline,1);return result;
            }));
            for(var method:List.of(adapter.all,adapter.add))handles.add(module.hook(method).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain->{
                adapter.capture(chain.getThisObject(),method==adapter.all?2:3);return chain.proceed();
            }));
            active=adapter;android.util.Log.i("NcContacts","pipeline ready=1");try{note.accept("CONTACT_PIPELINE_READY");}catch(RuntimeException ignored){}
        }catch(ReflectiveOperationException|RuntimeException|LinkageError unavailable){
            if(installing[0]!=null)installing[0].enabled=false;
            for(var handle:handles)if(handle!=null)try{handle.unhook();}catch(RuntimeException ignored){}
            android.util.Log.i("NcContacts","pipeline ready=0");try{note.accept("CONTACT_PIPELINE_UNAVAILABLE "+unavailable.getClass().getSimpleName());}catch(RuntimeException ignored){}}
    }
    void capture(Object nativePipeline,int source){
        if(!enabled||nativePipeline==null||pipeline==nativePipeline||attaching&&candidate==nativePipeline)return;
        main.post(()->{
            if(!enabled||pipeline==nativePipeline)return;
            if(candidate!=nativePipeline){candidate=nativePipeline;attachAttempts=0;nextAttachAt=0;android.util.Log.i("NcContacts","pipeline capture="+source);}
            attach(nativePipeline);
        });
    }
    void attach(Object nativePipeline){
        if(Looper.myLooper()!=main.getLooper())throw new IllegalStateException("notification main thread");
        if(!enabled||nativePipeline==null||pipeline==nativePipeline)return;
        if(candidate!=nativePipeline){candidate=nativePipeline;attachAttempts=0;nextAttachAt=0;}
        if(attachAttempts>=3||android.os.SystemClock.elapsedRealtime()<nextAttachAt)return;
        attachAttempts++;nextAttachAt=android.os.SystemClock.elapsedRealtime()+attachAttempts*250L;
        try{
            Object proxy=Proxy.newProxyInstance(listenerType.getClassLoader(),new Class<?>[]{listenerType},(self,method,args)->{
                switch(method.getName()){
                    case "equals":return self==args[0];
                    case "hashCode":return System.identityHashCode(self);
                    case "toString":return "NcContactCollection";
                    case "onEntryAdded":case "onEntryUpdated":
                        if(args!=null&&args.length>0&&pipeline==nativePipeline)dispatch(args[0]);
                }
                return primitiveDefault(method.getReturnType());
            });
            attaching=true;try{add.invoke(nativePipeline,proxy);}finally{attaching=false;}pipeline=nativePipeline;listener=proxy;main.removeCallbacks(retryAttach);
            android.util.Log.i("NcContacts","pipeline attach=1 attempt="+attachAttempts);
            if(!attachingForSeed)seedCurrent();
        }catch(ReflectiveOperationException|RuntimeException failed){listener=null;android.util.Log.i("NcContacts","pipeline attach=0 attempt="+attachAttempts+" error="+failed.getClass().getSimpleName());
            var host=SystemUiHost.live;if(attachAttempts<3&&host!=null&&host.contactSwitchConfigured()){main.removeCallbacks(retryAttach);main.postDelayed(retryAttach,attachAttempts*250L);}}
    }
    static Object primitiveDefault(Class<?> type){
        if(type==boolean.class)return false;if(type==byte.class)return (byte)0;if(type==short.class)return (short)0;
        if(type==int.class)return 0;if(type==long.class)return 0L;if(type==float.class)return 0f;
        if(type==double.class)return 0d;if(type==char.class)return '\0';return null;
    }
    static boolean seed(){return active!=null&&active.seedCurrent();}
    private boolean seedCurrent(){
        if(Looper.myLooper()!=main.getLooper())return false;
        if(pipeline==null&&candidate!=null){attachingForSeed=true;try{attach(candidate);}finally{attachingForSeed=false;}}
        if(pipeline==null)return false;
        var host=SystemUiHost.live;if(host==null||!host.contactSwitchConfigured())return false;
        if(seeding)return true;
        seeding=true;
        try{
            var notices=snapshot();
            failedSnapshot=false;
            int relevant=0,accepted=0;for(var notice:notices)if(ContactSwitchBar.wanted(notice.getPackageName())){relevant++;if(ContactSwitchBar.eligible(notice))accepted++;}
            android.util.Log.i("NcContacts","snapshot source=1 total="+notices.size()+" relevant="+relevant+" accepted="+accepted+" rejected="+(relevant-accepted));
            for(var notice:notices)if(host==SystemUiHost.live)host.contactNotification(notice);
            return true;
        }catch(ReflectiveOperationException|RuntimeException failed){if(!failedSnapshot)android.util.Log.i("NcContacts","snapshot source=1 failed=1");failedSnapshot=true;return false;}finally{seeding=false;}
    }
    List<StatusBarNotification> snapshot()throws ReflectiveOperationException{
        if(Looper.myLooper()!=main.getLooper())throw new IllegalStateException("notification main thread");
        var notices=new ArrayList<StatusBarNotification>();
        for(Object entry:(Collection<?>)all.invoke(pipeline)){var notice=read(entry);if(notice!=null)notices.add(notice);}
        notices.sort(Comparator.comparingLong(StatusBarNotification::getPostTime));return notices;
    }
    private StatusBarNotification read(Object entry)throws IllegalAccessException{return entry!=null&&sbn.getDeclaringClass().isInstance(entry)?(StatusBarNotification)sbn.get(entry):null;}
    private void dispatch(Object entry){
        if(Looper.myLooper()!=main.getLooper())return;
        var host=SystemUiHost.live;if(host==null||!host.contactSwitchConfigured())return;
        try{var notice=read(entry);if(notice!=null&&ContactSwitchBar.wanted(notice.getPackageName()))host.contactNotification(notice);}
        catch(IllegalAccessException|RuntimeException ignored){}
    }
}
