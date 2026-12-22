package dev.local.sunwindowdemo;

import dev.local.sunwindowdemo.hook.bridge.Hooks;
import dev.local.sunwindowdemo.foundation.Operation;
import android.media.AudioPlaybackConfiguration;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/** AAudio's IPlayer gain is separate from its app/stream gain, but shared with native call mute.
 * Observe that slot from player birth; never assume an already-existing player's gain was one.
 */
final class WindowAudioGain implements PlaybackPorts.Mute, PlaybackPorts.Volume {
    @FunctionalInterface interface VolumeCall extends dev.local.sunwindowdemo.contracts.GainPort<Object> {}

    static final class Player implements PlaybackPorts.WindowPlayer, PlaybackPorts.AppPlayer {
        private final int uid;
        private final AudioPlaybackConfiguration source;
        private final VolumeCall write;
        private final dev.local.sunwindowdemo.audio.runtime.PlayerGain state = new dev.local.sunwindowdemo.audio.runtime.PlayerGain();
        Player(int uid,AudioPlaybackConfiguration source,VolumeCall write){this.uid=uid;this.source=source;this.write=write;}
        @Override public int uid(){return uid;}
        @Override public android.media.AudioAttributes attributes(){return source.getAudioAttributes();}
        Object external(float volume,VolumeCall call)throws Throwable{return state.external(volume,call);}
        @Override public void mute(boolean value)throws Throwable{state.mute(value,write);}
        @Override public void gain(float value)throws Throwable{state.gain(value,write);}
        void release(){state.release();}
    }

    volatile Runnable onBorn;
    volatile Runnable onAppBorn;
    @Override public synchronized Operation onWindowPlayer(Runnable listener){
        Runnable subscription=listener::run;
        onBorn=subscription;
        return ()->{synchronized(this){if(onBorn==subscription)onBorn=null;}};
    }
    @Override public synchronized Operation onAppPlayer(Runnable listener){
        Runnable subscription=listener::run;
        onAppBorn=subscription;
        return ()->{synchronized(this){if(onAppBorn==subscription)onAppBorn=null;}};
    }
    @Override public int clientUid(AudioPlaybackConfiguration config)throws Exception{return (Integer)uid.invoke(config);}
    private static volatile WindowAudioGain installed;
    private final Map<Integer,Player> players=new ConcurrentHashMap<>();
    private final ThreadLocal<Boolean> ownCall=ThreadLocal.withInitial(()->false);
    private final Method uid,id,type,proxy,setVolume;
    private final int aaudioType;

    private WindowAudioGain()throws Exception{
        uid=member(AudioPlaybackConfiguration.class,"getClientUid");
        id=member(AudioPlaybackConfiguration.class,"getPlayerInterfaceId");
        type=member(AudioPlaybackConfiguration.class,"getPlayerType");
        proxy=member(AudioPlaybackConfiguration.class,"getPlayerProxy");
        setVolume=member(proxy.getReturnType(),"setVolume",float.class);
        Field aaudio=AudioPlaybackConfiguration.class.getDeclaredField("PLAYER_TYPE_AAUDIO");
        if(aaudio.getType()!=int.class||!Modifier.isStatic(aaudio.getModifiers())||!Modifier.isFinal(aaudio.getModifiers()))throw new NoSuchFieldException("PLAYER_TYPE_AAUDIO");
        aaudioType=aaudio.getInt(null);
        if(aaudioType!=13)throw new NoSuchFieldException("PLAYER_TYPE_AAUDIO value");
        for(Method method:new Method[]{uid,id,type})check(method,int.class);
        check(proxy,Class.forName("android.media.PlayerProxy"));check(setVolume,void.class);
    }
    private static Method member(Class<?> owner,String name,Class<?>... args)throws Exception{
        Method method=owner.getDeclaredMethod(name,args);method.setAccessible(true);return method;
    }
    private static void check(Method method,Class<?> result)throws NoSuchMethodException{
        if(method.getReturnType()!=result||Modifier.isStatic(method.getModifiers()))throw new NoSuchMethodException(method.toString());
    }
    @Override public boolean isAAudio(AudioPlaybackConfiguration config)throws Exception{return (Integer)type.invoke(config)==aaudioType;}
    private Player player(AudioPlaybackConfiguration config)throws Exception{
        Player player=players.get((Integer)id.invoke(config));
        return player!=null&&player.uid==(Integer)uid.invoke(config)?player:null;
    }
    // The native monitor writes through its original PlayerProxy.mConf. A stale proxy must
    // never set the baseline of a newer player, even when its numeric identifiers match.
    Player nativeOwner(AudioPlaybackConfiguration source)throws Exception{
        Player player=players.get((Integer)id.invoke(source));
        return player!=null&&player.source==source?player:null;
    }
    @Override public PlaybackPorts.AppPlayer appPlayer(AudioPlaybackConfiguration config)throws Exception{
        return player(config);
    }
    @Override public PlaybackPorts.WindowPlayer windowPlayer(AudioPlaybackConfiguration config)throws Exception{
        return player(config);
    }
    private Object write(AudioPlaybackConfiguration source,float volume)throws Exception{
        Object target=proxy.invoke(source);
        if(target==null)throw new IllegalStateException("AAudio player released");
        boolean previous=ownCall.get();ownCall.set(true);
        try{return setVolume.invoke(target,volume);}
        finally{if(previous)ownCall.set(true);else ownCall.remove();}
    }
    // A playback snapshot can be a parcel copy. Bind writes to the observed original, including
    // retries and restoration; never resolve an old owner's write through a recycled integer ID.
    void observeBirth(AudioPlaybackConfiguration source)throws Exception{
        int piid=(Integer)id.invoke(source);
        Player next=new Player(clientUid(source),source,volume->write(source,volume));
        Player replaced=players.put(piid,next);
        if(replaced!=null)replaced.release();
    }

    /** Called synchronously at backend selection, before AudioService/player registration starts. */
    static synchronized WindowAudioGain install(Hooks module,ClassLoader loader,Consumer<String> log){
        if(installed!=null)return installed;
        List<Hooks.HookHandle> handles=new ArrayList<>();
        try{
            WindowAudioGain gain=new WindowAudioGain();
            Class<?> card=Class.forName("android.media.PlayerBase$PlayerIdCard",false,loader);
            Constructor<?> born=AudioPlaybackConfiguration.class.getDeclaredConstructor(card,int.class,int.class,int.class);
            Class<?> monitor=Class.forName("com.android.server.audio.PlaybackActivityMonitor",false,loader);
            Method release=member(monitor,"releasePlayer",int.class,int.class);
            Field nativePlayers=monitor.getDeclaredField("mPlayers"),nativeLock=monitor.getDeclaredField("mPlayerLock");
            nativePlayers.setAccessible(true);nativeLock.setAccessible(true);
            Field conf=gain.proxy.getReturnType().getDeclaredField("mConf");conf.setAccessible(true);
            if(conf.getType()!=AudioPlaybackConfiguration.class||Modifier.isStatic(conf.getModifiers())||
                !Map.class.isAssignableFrom(nativePlayers.getType())||Modifier.isStatic(nativePlayers.getModifiers())||
                nativeLock.getType()!=Object.class||Modifier.isStatic(nativeLock.getModifiers()))throw new NoSuchFieldException("AAudio monitor fields");
            Method track=member(monitor,"trackPlayer",card);
            Method muteCall=member(monitor,"mutePlayersForCall",int[].class),unmuteCall=member(monitor,"unmutePlayersForCall");
            check(release,void.class);check(track,int.class);check(muteCall,void.class);check(unmuteCall,void.class);
            Method death=member(monitor,"playerDeath",int.class);
            Method serviceRelease=member(Class.forName("com.android.server.audio.AudioService",false,loader),"releasePlayer",int.class);
            check(death,void.class);check(serviceRelease,void.class);
            if(!module.deoptimize(track)||!module.deoptimize(muteCall)||!module.deoptimize(unmuteCall)||
                !module.deoptimize(death)||!module.deoptimize(serviceRelease))throw new IllegalStateException("AAudio gain caller deoptimize");
            handles.add(module.hook(born).intercept(chain->{
                Object result=chain.proceed();
                try{
                    AudioPlaybackConfiguration config=(AudioPlaybackConfiguration)chain.getThisObject();
                    if(gain.isAAudio(config)){
                        gain.observeBirth(config);
                        Runnable notify=gain.onBorn;
                        if(notify!=null)try{notify.run();}catch(RuntimeException e){log.accept("WINDOW_AUDIO_NOTIFY_FAILED");}
                        Runnable appNotify=gain.onAppBorn;if(appNotify!=null)appNotify.run();
                    }
                }catch(Exception e){log.accept("WINDOW_AUDIO_GAIN_BIRTH_FAILED "+FrameworkAccess.reason(e));}
                return result;
            }));
            handles.add(module.hook(gain.setVolume).intercept(chain->{
                if(gain.ownCall.get())return chain.proceed();
                Player player;
                try{player=gain.nativeOwner((AudioPlaybackConfiguration)conf.get(chain.getThisObject()));}
                catch(Exception e){log.accept("WINDOW_AUDIO_GAIN_OBSERVE_FAILED "+FrameworkAccess.reason(e));return chain.proceed();}
                if(player==null)return chain.proceed();
                return player.external((Float)chain.getArg(0),volume->chain.proceed(new Object[]{volume}));
            }));
            handles.add(module.hook(release).intercept(chain->{
                Object result=chain.proceed();
                try{
                    int piid=(Integer)chain.getArg(0);
                    Player removed=null;
                    synchronized(nativeLock.get(chain.getThisObject())){
                        // An unauthorized release returns normally, but leaves the native player alive.
                        if(!((Map<?,?>)nativePlayers.get(chain.getThisObject())).containsKey(piid))removed=gain.players.remove(piid);
                    }
                    if(removed!=null)removed.release();
                }catch(Exception e){log.accept("WINDOW_AUDIO_GAIN_RELEASE_FAILED "+FrameworkAccess.reason(e));}
                return result;
            }));
            log.accept("WINDOW_AUDIO_GAIN_READY observed AAudio native multiplier");
            installed=gain;
        }catch(Throwable failure){
            Hooks.rollback(handles);
            log.accept("WINDOW_AUDIO_GAIN_UNAVAILABLE "+FrameworkAccess.reason(failure));
        }
        return installed;
    }
}
