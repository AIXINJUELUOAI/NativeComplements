package dev.local.sunwindowdemo;

import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.os.Handler;
import android.os.Looper;
import dev.local.sunwindowdemo.audio.runtime.PlayerGain;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.*;
import static org.junit.Assert.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,shadows=WindowAudioTest.PlaybackSnapshot.class)
public class WindowAudioTest {
    private static final int UID=10266,OTHER_UID=10267;
    @org.robolectric.annotation.Implements(AudioManager.class)
    public static class PlaybackSnapshot extends org.robolectric.shadows.ShadowAudioManager {
        static List<AudioPlaybackConfiguration> configs=List.of();
        @org.robolectric.annotation.Implementation protected List<AudioPlaybackConfiguration> getActivePlaybackConfigurations(){return configs;}
    }
    @Before public void resetSnapshot(){PlaybackSnapshot.configs=List.of();}
    static final class NativePlayer implements InvocationHandler {
        final List<Float> values=new ArrayList<>();boolean fail;
        @Override public Object invoke(Object target,Method method,Object[] args){
            if(method.getName().equals("setVolume")){
                if(fail)throw new IllegalStateException("native send failed");values.add((Float)args[0]);return null;
            }
            if(method.getName().equals("asBinder"))return new android.os.Binder();
            return null;
        }
    }
    static NativePlayer nativePlayer(AudioPlaybackConfiguration config)throws Exception{
        NativePlayer nativePlayer=new NativePlayer();
        Class<?> iplayer=Class.forName("android.media.IPlayer");
        Object proxy=Proxy.newProxyInstance(iplayer.getClassLoader(),new Class<?>[]{iplayer},nativePlayer);
        Class<?> shell=Class.forName("android.media.AudioPlaybackConfiguration$IPlayerShell");
        Constructor<?> ctor=shell.getDeclaredConstructor(AudioPlaybackConfiguration.class,iplayer);ctor.setAccessible(true);
        Field field=AudioPlaybackConfiguration.class.getDeclaredField("mIPlayerShell");field.setAccessible(true);field.set(config,ctor.newInstance(config,proxy));
        return nativePlayer;
    }

    @Test public void observedNativeBaselineComposesWithoutChangingAppGain()throws Throwable{
        var player=new PlayerGain();
        List<Float> nativeGain=new ArrayList<>();
        float appGain=.37f;
        player.mute(true,v->{nativeGain.add(v);return null;});
        player.mute(false,v->{nativeGain.add(v);return null;});
        assertEquals(List.of(0f,1f),nativeGain);
        assertEquals(.37f,appGain,0f);
    }
    @Test public void nativeOwnerLatestValueIsPreservedWhileModuleKeepsZero()throws Throwable{
        var player=new PlayerGain();
        List<Float> nativeGain=new ArrayList<>();
        WindowAudioGain.VolumeCall call=v->{nativeGain.add(v);return "original";};
        player.mute(true,call);
        assertEquals("original",player.external(.24f,call));
        player.mute(false,call);
        assertEquals(List.of(0f,0f,.24f),nativeGain);
    }
    @Test public void nativeCallMuteAndUnmuteBeforeDuringAfterModuleMuteDoNotFight()throws Throwable{
        var player=new PlayerGain();
        List<Float> values=new ArrayList<>();
        WindowAudioGain.VolumeCall call=v->{values.add(v);return null;};
        player.external(0f,call);player.mute(true,call);player.mute(false,call);
        assertEquals(List.of(0f,0f,0f),values);
        player.mute(true,call);player.external(1f,call);player.mute(false,call);
        assertEquals(List.of(0f,0f,0f,0f,0f,1f),values);
    }
    @Test public void failedOriginalDoesNotCommitAndRestoreFailureRetainsPendingGain()throws Throwable{
        var player=new PlayerGain();
        RuntimeException failure=new RuntimeException("binder");
        WindowAudioGain.VolumeCall bad=v->{throw failure;};
        try{player.external(.3f,bad);fail();}catch(RuntimeException e){assertSame(failure,e);}
        List<Float> values=new ArrayList<>();
        WindowAudioGain.VolumeCall call=v->{values.add(v);return null;};
        player.mute(true,call);
        try{player.external(.5f,bad);fail();}catch(RuntimeException e){assertSame(failure,e);}
        try{player.mute(false,bad);fail();}catch(RuntimeException e){assertSame(failure,e);}
        player.mute(false,call);player.mute(false,call);
        assertEquals(List.of(0f,1f),values);
    }
    @Test public void releasedPlayerIsNotWrittenAndOtherUidRemainsIndependent()throws Throwable{
        PlayerGain first=new PlayerGain(),other=new PlayerGain();
        List<Float> values=new ArrayList<>();
        WindowAudioGain.VolumeCall call=v->{values.add(v);return null;};
        first.mute(true,call);other.external(.6f,call);first.release();first.mute(false,call);other.mute(true,call);other.mute(false,call);
        assertEquals(List.of(0f,.6f,0f,.6f),values);
    }
    @Test public void nativeOwnerAndWorkerGainWritesAreSerializedPerPlayer()throws Throwable{
        var player=new PlayerGain();
        List<Float> values=Collections.synchronizedList(new ArrayList<>());
        CountDownLatch entered=new CountDownLatch(1),finish=new CountDownLatch(1);
        AtomicReference<Throwable> failure=new AtomicReference<>();
        Thread nativeOwner=new Thread(()->{try{player.external(.4f,v->{entered.countDown();assertTrue(finish.await(2,TimeUnit.SECONDS));values.add(v);return null;});}catch(Throwable e){failure.set(e);}});
        nativeOwner.start();assertTrue(entered.await(2,TimeUnit.SECONDS));
        Thread worker=new Thread(()->{try{player.mute(true,v->{values.add(v);return null;});}catch(Throwable e){failure.set(e);}});
        worker.start();finish.countDown();nativeOwner.join(2000);worker.join(2000);
        assertFalse(nativeOwner.isAlive());assertFalse(worker.isAlive());assertNull(failure.get());
        player.mute(false,v->{values.add(v);return null;});assertEquals(List.of(.4f,0f,.4f),values);
    }

    @SuppressWarnings("unchecked") static Map<Integer,WindowAudioGain.Player> players(WindowAudioGain gain)throws Exception{
        Field field=WindowAudioGain.class.getDeclaredField("players");field.setAccessible(true);return (Map<Integer,WindowAudioGain.Player>)field.get(gain);
    }
    static WindowAudioGain gain()throws Exception{
        // Robolectric's API35 omits API37's AAUDIO constant. Keep the production ABI gate strict;
        // only allocate this fixture without its constructor, still resolving all real proxy methods.
        Class<?> unsafeClass=Class.forName("sun.misc.Unsafe");
        Field singleton=unsafeClass.getDeclaredField("theUnsafe");singleton.setAccessible(true);
        Object unsafe=singleton.get(null);
        WindowAudioGain gain=(WindowAudioGain)unsafeClass.getMethod("allocateInstance",Class.class).invoke(unsafe,WindowAudioGain.class);
        Map<String,Object> members=new HashMap<>();
        members.put("players",new java.util.concurrent.ConcurrentHashMap<Integer,WindowAudioGain.Player>());
        members.put("ownCall",ThreadLocal.withInitial(()->false));members.put("aaudioType",13);
        for(var entry:Map.of("uid","getClientUid","id","getPlayerInterfaceId","type","getPlayerType","proxy","getPlayerProxy").entrySet()){
            Method method=AudioPlaybackConfiguration.class.getDeclaredMethod(entry.getValue());method.setAccessible(true);members.put(entry.getKey(),method);
        }
        Method setVolume=((Method)members.get("proxy")).getReturnType().getDeclaredMethod("setVolume",float.class);
        setVolume.setAccessible(true);members.put("setVolume",setVolume);
        for(var entry:members.entrySet()){
            Field field=WindowAudioGain.class.getDeclaredField(entry.getKey());field.setAccessible(true);field.set(gain,entry.getValue());
        }
        return gain;
    }
    static AudioPlaybackConfiguration config(int id,int uid)throws Exception{
        Constructor<AudioPlaybackConfiguration> ctor=AudioPlaybackConfiguration.class.getDeclaredConstructor(int.class);ctor.setAccessible(true);
        AudioPlaybackConfiguration config=ctor.newInstance(id);
        for(String name:List.of("mClientUid","mPlayerType")){
            Field field=AudioPlaybackConfiguration.class.getDeclaredField(name);field.setAccessible(true);field.set(config,name.equals("mClientUid")?uid:13);
        }
        return config;
    }

    @Test public void independentGainComposesWithWindowMuteAndLatestCallGain()throws Throwable{
        var player=new PlayerGain();
        List<Float> values=new ArrayList<>();
        WindowAudioGain.VolumeCall call=v->{values.add(v);return null;};
        player.gain(.5f,call);
        player.mute(true,call);
        player.external(.3f,call);
        player.gain(.2f,call);
        player.mute(false,call);
        player.gain(1f,call);
        assertEquals(List.of(.5f,0f,0f,0f,.3f*.2f,.3f),values);
    }

    @Test public void failedGainWriteDoesNotCommitAndResetKeepsSystemMute()throws Throwable{
        var player=new PlayerGain();
        List<Float> values=new ArrayList<>();
        WindowAudioGain.VolumeCall call=v->{values.add(v);return null;};
        player.gain(.5f,call);
        try{player.gain(.2f,v->{throw new IllegalStateException("binder");});fail();}
        catch(IllegalStateException expected){}
        player.external(.4f,call);
        player.external(0f,call);
        player.gain(1f,call);
        assertEquals(List.of(.5f,.2f,0f,0f),values);
    }

    @Test public void unknownAAudioIsRejectedRatherThanReportedAsShapedSuccess()throws Exception{
        WindowAudioGain gain=gain();
        AudioPlaybackConfiguration config=config(100,UID);
        assertNull(gain.appPlayer(config));
        WindowAudio audio=WindowAudio.create(RuntimeEnvironment.getApplication(),new Handler(Looper.getMainLooper()),s->{},gain);
        assertNotNull(audio);
        AudioPlaybackConfiguration known=config(99,UID);NativePlayer nativePlayer=nativePlayer(known);
        gain.observeBirth(known);
        PlaybackSnapshot.configs=List.of(known,config);
        assertFalse(audio.setMuted(UID,true));
        assertFalse(audio.isMuted(UID));
        assertEquals(List.of(0f,1f),nativePlayer.values);
    }
    @Test public void bornPlayerTrackingIsBoundToUidAndRestoreFailureStaysPending()throws Exception{
        WindowAudioGain gain=gain();AudioPlaybackConfiguration config=config(101,UID);
        gain.observeBirth(config);
        assertNotNull(gain.appPlayer(config));assertNull(gain.appPlayer(config(101,OTHER_UID)));
        NativePlayer nativePlayer=nativePlayer(config);
        WindowAudio audio=WindowAudio.create(RuntimeEnvironment.getApplication(),new Handler(Looper.getMainLooper()),s->{},gain);
        PlaybackSnapshot.configs=List.of(config);assertTrue(audio.setMuted(UID,true));
        nativePlayer.fail=true;assertFalse(audio.setMuted(UID,false));assertTrue(audio.isMuted(UID));
        Field gained=WindowAudio.class.getDeclaredField("gained");gained.setAccessible(true);
        assertEquals(1,((Map<?,?>)gained.get(audio)).size());
        nativePlayer.fail=false;assertTrue(audio.setMuted(UID,false));
        assertFalse(audio.isMuted(UID));assertTrue(((Map<?,?>)gained.get(audio)).isEmpty());
        assertEquals(List.of(0f,1f),nativePlayer.values);
    }
    @Test public void restoreRetriesOnWorkerWithoutAnyPlaybackEvent()throws Exception{
        WindowAudioGain gain=gain();AudioPlaybackConfiguration config=config(301,UID);
        gain.observeBirth(config);NativePlayer nativePlayer=nativePlayer(config);
        WindowAudio audio=WindowAudio.create(RuntimeEnvironment.getApplication(),new Handler(Looper.getMainLooper()),s->{},gain);
        PlaybackSnapshot.configs=List.of(config);assertTrue(audio.setMuted(UID,true));
        nativePlayer.fail=true;assertFalse(audio.setMuted(UID,false));assertTrue(audio.isMuted(UID));
        nativePlayer.fail=false;
        org.robolectric.Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1));
        assertFalse(audio.isMuted(UID));assertEquals(List.of(0f,1f),nativePlayer.values);
    }
    @Test public void bornPlayerCallbackMutesNewAAudioAndLeavesOtherUidAlone()throws Exception{
        WindowAudioGain gain=gain();
        WindowAudio audio=WindowAudio.create(RuntimeEnvironment.getApplication(),new Handler(Looper.getMainLooper()),s->{},gain);
        assertTrue(audio.setMuted(UID,true));
        AudioPlaybackConfiguration target=config(201,UID),other=config(202,OTHER_UID);
        NativePlayer targetNative=nativePlayer(target),otherNative=nativePlayer(other);
        gain.observeBirth(target);gain.observeBirth(other);
        PlaybackSnapshot.configs=List.of(target,other);gain.onBorn.run();
        org.robolectric.Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertEquals(List.of(0f),targetNative.values);assertTrue(otherNative.values.isEmpty());
        assertTrue(audio.setMuted(UID,false));assertEquals(List.of(0f,1f),targetNative.values);
    }
    @Test public void recycledIdAndUidStillRequireNewMuteAndOldRestoreCannotReachReplacement()throws Throwable{
        var gain=gain();
        var audio=WindowAudio.create(RuntimeEnvironment.getApplication(),new Handler(Looper.getMainLooper()),s->{},gain);
        var original=config(81,UID);
        var first=nativePlayer(original);
        gain.observeBirth(original);
        PlaybackSnapshot.configs=List.of(config(81,UID)); // parcel copy without an operative proxy
        assertTrue(audio.setMuted(UID,true));
        var stale=gain.windowPlayer(original);
        var staleApp=gain.appPlayer(original);
        assertSame(stale,gain.nativeOwner(original));
        var replacement=config(81,UID);
        var next=nativePlayer(replacement);
        gain.observeBirth(replacement);
        assertNull(gain.nativeOwner(original));
        assertSame(gain.windowPlayer(replacement),gain.nativeOwner(replacement));
        assertNull(gain.nativeOwner(config(81,UID)));
        PlaybackSnapshot.configs=List.of(replacement);
        gain.onBorn.run();gain.onBorn.run();
        org.robolectric.Shadows.shadowOf(Looper.getMainLooper()).idle();
        stale.mute(false);
        staleApp.gain(.3f);
        assertEquals(List.of(0f),first.values);
        assertEquals(List.of(0f),next.values);
        assertTrue(audio.setMuted(UID,false));
        assertEquals(List.of(0f,1f),next.values);
    }
    @Test public void birthObservationFollowsDemandAndOldSubscriptionsCannotDetachANewOwner()throws Exception{
        var gain=gain();
        var audio=WindowAudio.create(RuntimeEnvironment.getApplication(),new Handler(Looper.getMainLooper()),s->{},gain);
        assertNull(gain.onBorn);
        var old=gain.onWindowPlayer(()->fail("stale window owner"));
        var app=gain.onAppPlayer(()->{});
        var listener=gain.onAppBorn;
        assertTrue(audio.setMuted(UID,true));
        var active=gain.onBorn;
        old.close();old.close();
        assertNotNull(active);assertSame(active,gain.onBorn);
        assertTrue(audio.setMuted(OTHER_UID,true));
        assertTrue(audio.setMuted(UID,false));
        assertSame(active,gain.onBorn);
        active.run();
        assertTrue(audio.setMuted(OTHER_UID,false));
        assertNull(gain.onBorn);assertSame(listener,gain.onAppBorn);
        app.close();app.close();assertNull(gain.onAppBorn);
        org.robolectric.Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertFalse(audio.isMuted(OTHER_UID));
    }
    @Test public void noPlayersCanBeCancelledWithoutChangingGlobalVolume()throws Exception{
        AudioManager manager=RuntimeEnvironment.getApplication().getSystemService(AudioManager.class);
        int volume=manager.getStreamVolume(AudioManager.STREAM_MUSIC);
        WindowAudio audio=WindowAudio.create(RuntimeEnvironment.getApplication(),new Handler(Looper.getMainLooper()),s->{},null);
        assertNotNull(audio);assertTrue(audio.setMuted(UID,true));assertTrue(audio.isMuted(UID));
        assertTrue(audio.setMuted(UID,false));assertFalse(audio.isMuted(UID));
        assertEquals(volume,manager.getStreamVolume(AudioManager.STREAM_MUSIC));
        assertFalse(audio.setMuted(1000,true));
    }
}
