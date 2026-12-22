package dev.local.sunwindowdemo;

import dev.local.sunwindowdemo.hook.bridge.Hooks;
import android.app.BroadcastOptions;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Process;
import android.util.Log;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import dev.local.sunwindowdemo.audio.runtime.AppLevels;
import dev.local.sunwindowdemo.foundation.Operation;
import java.util.function.Supplier;
import java.util.function.Consumer;

/** SystemUI-only AAudio attenuation, sharing the window/call multiplier owner. */
public final class AppVolumeHost {
    public static final String ACTION="dev.nativecomplements.module.APP_VOLUME_GAIN";
    public static final String STATUS="dev.nativecomplements.module.APP_VOLUME_GAIN_STATUS";
    private static final String SYSTEM_UI="com.android.systemui";
    private final Context context;
    private final Handler worker;
    private final PlaybackPorts.Volume audio;
    private final AudioManager manager;
    private final int systemUiUid;
    private final AppLevels rules=new AppLevels();
    private Operation births;
    private IBinder owner;
    private IBinder.DeathRecipient death;
    private final Runnable retry=this::sync;
    private boolean restoring;
    private final java.util.concurrent.atomic.AtomicBoolean pendingBirth=new java.util.concurrent.atomic.AtomicBoolean();
    private final Runnable born=()->{
        pendingBirth.set(false);
        if(restoring||!rules.isEmpty())sync();
    };

    AppVolumeHost(Context context,Handler worker,PlaybackPorts.Volume audio)throws Exception{
        this.context=context;this.worker=worker;this.audio=audio;
        manager=context.getSystemService(AudioManager.class);
        if(manager==null)throw new IllegalStateException("AudioManager missing");
        ApplicationInfo info=context.getPackageManager().getApplicationInfo(SYSTEM_UI,0);
        if((info.flags&(ApplicationInfo.FLAG_SYSTEM|ApplicationInfo.FLAG_UPDATED_SYSTEM_APP))==0
                ||info.uid/100000!=Process.myUid()/100000)throw new SecurityException("SystemUI owner");
        systemUiUid=info.uid;
    }

    private void playerBorn(){
        if(pendingBirth.compareAndSet(false,true)&&!worker.post(born))pendingBirth.set(false);
    }

    private void observePlayers(){
        if(!rules.isEmpty()){
            if(births==null)births=audio.onAppPlayer(this::playerBorn);
        }else if(births!=null){
            births.close();
            births=null;
            worker.removeCallbacks(born);
            pendingBirth.set(false);
        }
    }

    public static boolean media(AudioAttributes attributes){
        int usage=attributes.getUsage();
        if(usage==AudioAttributes.USAGE_MEDIA||usage==AudioAttributes.USAGE_GAME)return true;
        if(usage!=AudioAttributes.USAGE_UNKNOWN)return false;
        try{return (Integer)AudioAttributes.class.getMethod("getVolumeControlStream").invoke(attributes)==3;}
        catch(ReflectiveOperationException|RuntimeException unavailable){return false;}
    }

    static void install(Hooks module,ClassLoader loader,Consumer<String> note,Supplier<PlaybackPorts.Volume> playback){
        if(Build.VERSION.SDK_INT!=37)return;
        try{
            Class<?> service=Class.forName("com.android.server.audio.AudioService",false,loader);
            Method ready=service.getDeclaredMethod("systemReady");
            Method phase=Class.forName("com.android.server.audio.AudioService$Lifecycle",false,loader)
                    .getDeclaredMethod("onBootPhase",int.class);
            var field=service.getDeclaredField("mContext");
            if(ready.getReturnType()!=void.class||phase.getReturnType()!=void.class||Modifier.isStatic(ready.getModifiers())
                    ||field.getType()!=Context.class||Modifier.isStatic(field.getModifiers()))throw new NoSuchMethodException("audio context");
            field.setAccessible(true);
            if(!module.deoptimize(phase))throw new IllegalStateException("audio boot caller deoptimize");
            PlaybackPorts.Volume gain=playback.get();
            if(gain==null)return;
            var connected=new java.util.concurrent.atomic.AtomicBoolean();
            module.hook(ready).intercept(chain->{
                Object result=chain.proceed();
                if(!connected.compareAndSet(false,true))return result;
                try{
                    connect((Context)field.get(chain.getThisObject()),gain);
                    note.accept("APP_VOLUME_GAIN_CONNECTED");
                }catch(Exception | LinkageError failure){
                    connected.set(false);
                    note.accept("APP_VOLUME_GAIN_CONNECT_FAILED "+failure.getClass().getSimpleName());
                }
                return result;
            });
        }catch(Exception | LinkageError failure){note.accept("APP_VOLUME_GAIN_UNAVAILABLE "+failure.getClass().getSimpleName());}
    }

    static void connect(Context context,PlaybackPorts.Volume gain)throws Exception{
        var thread=new HandlerThread("NativeComplements-AppVolume");
        thread.start();
        try{
            var handler=new Handler(thread.getLooper());
            var host=new AppVolumeHost(context,handler,gain);
            var callback=new AudioManager.AudioPlaybackCallback(){
                @Override public void onPlaybackConfigChanged(java.util.List<AudioPlaybackConfiguration> configs){
                    if(host.restoring||!host.rules.isEmpty())host.sync();
                }
            };
            boolean observing=false;
            try{
                host.manager.registerAudioPlaybackCallback(callback,handler);
                observing=true;
                context.registerReceiver(new BroadcastReceiver(){
                    @Override public void onReceive(Context c,Intent intent){
                        if(!isOrderedBroadcast() || getSentFromUid()!=host.systemUiUid)return;
                        setResultCode(STATUS.equals(intent.getAction()) || host.receive(getSentFromUid(),intent)?1:0);
                    }
                },volumeActions(),null,handler,Context.RECEIVER_EXPORTED);
            }catch(RuntimeException | LinkageError failure){
                if(observing)try{host.manager.unregisterAudioPlaybackCallback(callback);}catch(RuntimeException ignored){}
                throw failure;
            }
        }catch(Exception | LinkageError failure){
            thread.quit();
            throw failure;
        }
    }

    private static IntentFilter volumeActions(){
        var filter=new IntentFilter(ACTION);
        filter.addAction(STATUS);
        return filter;
    }

    boolean receive(int sender,Intent intent){
        if(sender!=systemUiUid||!ACTION.equals(intent.getAction()))return false;
        try{
            Bundle extras=intent.getExtras();
            IBinder token=extras==null?null:extras.getBinder("owner");
            if(token==null||!token.isBinderAlive())return false;
            boolean reset=intent.getBooleanExtra("reset",false);
            int uid=intent.getIntExtra("uid",-1),level=intent.getIntExtra("level",-1);
            String pkg=intent.getStringExtra("package");
            if(!reset&&(uid<10000||uid/100000!=Process.myUid()/100000
                    ||!rules.accepts(uid,level)||!owns(uid,pkg)))return false;
            if(!token.equals(owner)){
                clearOwner();
                death=()->worker.post(()->{if(token.equals(owner))clearOwner();});
                token.linkToDeath(death,0);owner=token;
            }
            if(reset)rules.clear();
            else rules.update(uid,pkg,level);
            return sync();
        }catch(Exception failure){return false;}
    }

    private boolean owns(int uid,String pkg){
        String[] names=context.getPackageManager().getPackagesForUid(uid);
        return pkg!=null&&names!=null&&names.length==1&&pkg.equals(names[0]);
    }

    private void clearOwner(){
        if(owner!=null){
            try{owner.unlinkToDeath(death,0);}catch(java.util.NoSuchElementException ignored){}
            owner=null;death=null;
        }
        rules.clear();sync();
    }

    private boolean sync(){
        worker.removeCallbacks(retry);
        restoring=true;
        boolean complete=true;
        java.util.List<AudioPlaybackConfiguration> configs;
        try{
            observePlayers();
            configs=manager.getActivePlaybackConfigurations();
            if(configs==null)throw new IllegalStateException("audio snapshot");
        }
        catch(RuntimeException unavailable){worker.postDelayed(retry,1000);return false;}
        for(AudioPlaybackConfiguration config:configs)try{
            if(!audio.isAAudio(config))continue;
            // One birth owns both the usage check and the write. Playback snapshots may
            // contain a parcel copy or a stale entry after an interface ID was recycled.
            var player=audio.appPlayer(config);
            int uid=player!=null?player.uid():audio.clientUid(config);
            String expected=rules.packageName(uid);
            float level=expected!=null&&owns(uid,expected)
                    &&media(player!=null?player.attributes():config.getAudioAttributes())?rules.gain(uid):1f;
            if(player==null){if(level!=1f)complete=false;continue;}
            player.gain(level);
        }catch(Throwable failure){complete=false;}
        if(!complete)worker.postDelayed(retry,1000);
        restoring=!complete;
        return complete;
    }

    public static void send(Context context,Handler handler,IBinder owner,int uid,String pkg,int level,
                            boolean reset,Consumer<Boolean> complete){
        Bundle extras=new Bundle();extras.putBinder("owner",owner);
        Intent request=new Intent(ACTION).setPackage("android").putExtras(extras)
                .putExtra("uid",uid).putExtra("package",pkg).putExtra("level",level).putExtra("reset",reset);
        request(context,handler,request,complete);
    }

    public static void status(Context context,Handler handler,Consumer<Boolean> complete){
        request(context,handler,new Intent(STATUS).setPackage("android"),complete);
    }

    private static void request(Context context,Handler handler,Intent request,Consumer<Boolean> complete){
        try{
            context.sendOrderedBroadcast(request,null,BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle(),
                    new BroadcastReceiver(){
                        @Override public void onReceive(Context c,Intent result){complete.accept(getResultCode()==1);}
                    },handler,0,null,null);
        }catch(RuntimeException failure){Log.w("PixelOSMediaVolume","AAudio request failed",failure);complete.accept(false);}
    }
}
