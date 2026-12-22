package dev.local.sunwindowdemo;

import dev.local.sunwindowdemo.hook.bridge.Hooks;
import android.content.*;
import android.service.notification.*;
import java.util.function.Consumer;
import dev.local.sunwindowdemo.contracts.Foreground;
import dev.local.sunwindowdemo.contracts.GameCatalog;
import dev.local.sunwindowdemo.feature.runtime.CompanionRuntime;
import dev.local.sunwindowdemo.foundation.Operation;

/** Assemble the process-local capabilities and independent hosts of the full product. */
public final class ProductFeatures {
    private ProductFeatures() {}
    private static void warning(String event){android.util.Log.w("NativeComplements",event);}

    // Each adapter owns its handles. An absent framework class must not stop the next feature.
    static void isolated(String feature,Consumer<String> note,Runnable start){
        try{start.run();}
        catch(RuntimeException | LinkageError failure){
            note.accept(feature+"_FAILED "+failure.getClass().getSimpleName());
        }
    }
    static PlaybackPorts.Mute windowPlayback(Hooks hooks,ClassLoader loader,Consumer<String> note){
        return WindowAudioGain.install(hooks,loader,note);
    }
    static dev.local.sunwindowdemo.contracts.BackgroundProtection windowProtection(){
        return dev.local.sunwindowdemo.features.background.BackgroundHost.windowProtection();
    }
    static void installServer(Hooks module,ClassLoader loader,Consumer<String> note){
        isolated("SuggestionEnvironment",note,()->SuggestionEnvironment.install(module,loader,note,
            access->new SuggestionInput(access)::start));
        isolated("MinusOneWidgetRefresh",note,()->dev.local.sunwindowdemo.features.minusone.MinusOneWidgetRefresh.install(module,loader,note));
        isolated("ManualHbmModule",note,()->dev.local.sunwindowdemo.features.manualhbm.ManualHbmModule.install(module,loader,note));
        isolated("CompanionEvents",note,()->CompanionEvents.installUndimSuggestion(module,loader,note));
        isolated("EdgeInputFilter",note,()->dev.local.sunwindowdemo.features.edgetouch.EdgeInputFilter.install(module,loader,note));
        isolated("MotionAccess",note,()->dev.local.sunwindowdemo.features.motion.MotionAccess.install(module,loader,note));
        isolated("BackgroundHost",note,()->dev.local.sunwindowdemo.features.background.BackgroundHost.install(module,loader,note,
                new dev.local.sunwindowdemo.features.background.StartupControl()));
        isolated("MultiAppQuota", note, () -> dev.local.sunwindowdemo.features.multiapp.MultiAppQuotaAccess.install(module, loader, note));
        isolated("MultiAppHost", note, () -> dev.local.sunwindowdemo.features.multiapp.MultiAppHost.install(module, loader, note));
        isolated("FloatingCallRefresh",note,()->dev.local.sunwindowdemo.features.callrefresh.FloatingCallRefresh.install(module,loader,note));
        isolated("AppVolumeHost",note,()->AppVolumeHost.install(module,loader,note,
            ()->WindowAudioGain.install(module,loader,note)));
        isolated("OutdoorRefreshModule",note,()->dev.local.sunwindowdemo.features.shade.OutdoorRefreshModule.install(module,loader));
    }
    static void installSystemUi(Hooks module,ClassLoader loader,Consumer<String> note){
        isolated("LandscapeShade",note,()->dev.local.sunwindowdemo.features.shade.LandscapeShade.install(module,loader,note));
        isolated("NativeQsSliders",note,()->dev.local.sunwindowdemo.features.shade.NativeQsSliders.install(module,loader));
        isolated("StatusBarOffset",note,()->dev.local.sunwindowdemo.features.shade.StatusBarOffset.install(module,loader,note));
        isolated("WifiSignalVisibility",note,()->dev.local.sunwindowdemo.features.shade.WifiSignalVisibility.install(module,loader,note));
        isolated("SignalDisplay",note,()->dev.local.sunwindowdemo.features.shade.SignalDisplay.install(module,loader,note));
        isolated("MediaVolumeModule",note,()->dev.local.sunwindowdemo.features.appvolume.MediaVolumeModule.install(module,loader,note));
        isolated("LockscreenDoubleTap",note,()->LockscreenDoubleTap.install(module,loader,note));
        isolated("LockscreenFingerprintLayers",note,()->dev.local.sunwindowdemo.features.shade.LockscreenFingerprintLayers.install(module,loader,note));
        isolated("RotationSuggestion",note,()->RotationSuggestion.install(module,loader,note,()->SystemUiHost.live));
        isolated("NativeQsGridHost",note,()->dev.local.sunwindowdemo.features.shade.NativeQsGridHost.install(module,loader,note));
        isolated("BluetoothCenter",note,()->dev.local.sunwindowdemo.features.bluetooth.BluetoothCenter.install(module,loader,note));
    }
    /** The existing SystemUI entry owns this installation phase, with independent rollback. */
    public static void installNavigationAndDoze(Hooks hooks,ClassLoader loader,Runnable navigation){
        isolated("NAVBAR",ProductFeatures::warning,navigation);
        isolated("DARK_AOD",ProductFeatures::warning,()->
            dev.local.sunwindowdemo.features.darkaod.DarkAodHost.install(hooks,loader));
    }
    static void installNotifications(Hooks module,ClassLoader loader,Consumer<String> note){
        isolated("CompanionEvents",note,()->CompanionEvents.installSuggestionNotifications(module,loader,note));
        isolated("ContactNotifications",note,()->ContactNotifications.install(module,loader,note));
        isolated("BarrageHeadsUp",note,()->BarrageHeadsUp.install(module,loader,note,sbn->{
            var host=SystemUiHost.live;
            return host!=null&&host.suppressBarrageHeadsUp(sbn);
        }));
    }
    static void connectSystemUi(android.app.Application app,Consumer<String> note){
        isolated("SHADE_STATUS",note,()->dev.local.sunwindowdemo.features.shade.ShadeHostStatus.connect(app,
            ()->dev.local.sunwindowdemo.features.appvolume.MediaVolumeModule.available(app)));
        isolated("SHADE_CONNECT",note,()->dev.local.sunwindowdemo.features.shade.LandscapeShade.connect(app));
        isolated("STATUS_BAR_CONNECT",note,()->dev.local.sunwindowdemo.features.shade.StatusBarOffset.connect(app));
        isolated("SignalDisplay",note,()->dev.local.sunwindowdemo.features.shade.SignalDisplay.connect(app));
        isolated("NativeQsSliders",note,()->dev.local.sunwindowdemo.features.shade.NativeQsSliders.connect(app));
        isolated("BluetoothCenter",note,()->dev.local.sunwindowdemo.features.bluetooth.BluetoothCenter.connect(app));
        isolated("DesktopSleepHost",note,()->DesktopSleepHost.connect(app,note));
        isolated("LockscreenDoubleTap",note,()->LockscreenDoubleTap.connect(app,note));
        isolated("RotationSuggestion",note,()->RotationSuggestion.connect(app,()->SystemUiHost.live));
    }
    static void installLauncher(Hooks module,ClassLoader loader,Consumer<String> note){
        isolated("MultiAppLauncher", note, () -> dev.local.sunwindowdemo.features.multiapp.MultiAppLauncher.install(module, loader, note));
        isolated("LauncherMinusOne",note,()->dev.local.sunwindowdemo.features.minusone.LauncherMinusOne.install(module,loader,note));
        isolated("LauncherRotationSuggestion",note,()->LauncherRotationSuggestion.install(module,loader,note));
        isolated("DesktopDoubleTap",note,()->DesktopDoubleTap.install(module,loader,note));
    }
    static void installSwipe(Hooks module,ClassLoader loader,Consumer<String> note){
        isolated("NATIVE_SWIPE",note,()->NativeSwipe.install(module,loader,note,
            (gesture,started,home)->dev.local.sunwindowdemo.features.navbar.NavbarTaskbarHost.onNativeSwipe(gesture,started,home)));
    }
    static void connectLauncher(Context context){
        isolated("MULTIAPP_LAUNCHER", ProductFeatures::warning, () -> dev.local.sunwindowdemo.features.multiapp.MultiAppLauncher.connect(context));
        isolated("LauncherRotationSuggestion",ProductFeatures::warning,()->LauncherRotationSuggestion.connect(context));
        isolated("DesktopDoubleTap",ProductFeatures::warning,()->DesktopDoubleTap.connect(context));
    }
    static HostExtras hostExtras(Context context){return new FullHostExtras(context);}

    static BarrageHost barrage(Context context,GameCatalog catalog){
        return new BarrageHost(context,(main,worker)->{
            if(catalog!=null)return new BarrageHost.Catalog(catalog,Operation.NONE);
            var fallback=new IndependentGameCatalog(context,main,worker);
            return new BarrageHost.Catalog(fallback,fallback::close);
        });
    }

    private static final class FullHostExtras implements HostExtras {
        private final Context context;
        private SuggestionHost suggestions;
        private BarrageHost barrage;
        private volatile GameModeHost gameMode;
        private volatile dev.local.sunwindowdemo.features.edgetouch.EdgeTouchHost edgeTouch;
        private boolean closed;
        FullHostExtras(Context context){this.context=context;}
        public void startCompanions(){
            if(closed)return;
            if(suggestions==null)isolated("SUGGESTIONS_HOST",ProductFeatures::warning,()->
                suggestions=new SuggestionHost(context.getApplicationContext(),SystemUiLaunchers::suggestion,Wire::inputDigits));
            if(edgeTouch==null)isolated("EDGE_TOUCH_HOST",ProductFeatures::warning,()->
                edgeTouch=new dev.local.sunwindowdemo.features.edgetouch.EdgeTouchHost(context.getApplicationContext()));
        }
        public void startBarrage(){
            if(closed||barrage!=null)return;
            var launcher=SystemUiLaunchers.apps(context);
            try{if(gameMode==null)gameMode=new GameModeHost(context,pkg->{launcher.open(pkg,result->{});return kotlin.Unit.INSTANCE;},id->{quick(id);return kotlin.Unit.INSTANCE;});}
            catch(RuntimeException | LinkageError unavailable){warning("GAMEMODE_HOST_UNAVAILABLE");}
            try{barrage=ProductFeatures.barrage(context,gameMode==null?null:gameMode.getGames());}
            catch(RuntimeException | LinkageError unavailable){warning("BARRAGE_HOST_UNAVAILABLE");}
        }
        private void quick(String id){SystemUiHost host=SystemUiHost.live;if(host!=null)host.quickAction(id);}
        public void notification(NotificationListenerService source,StatusBarNotification notification){
            if(suggestions!=null)isolated("SUGGESTIONS_NOTICE",ProductFeatures::warning,()->suggestions.notification(source,notification));
            if(barrage!=null)isolated("BARRAGE_NOTICE",ProductFeatures::warning,()->barrage.notification(notification));
        }
        public boolean suppressBarrageHeadsUp(StatusBarNotification notification){return barrage!=null&&barrage.suppressHeadsUp(notification);}
        public void notificationRemoved(StatusBarNotification notification){
            if(suggestions!=null)isolated("SUGGESTIONS_REMOVED",ProductFeatures::warning,()->suggestions.notificationRemoved(notification.getKey()));
            if(barrage!=null)isolated("BARRAGE_REMOVED",ProductFeatures::warning,()->barrage.notificationRemoved(notification));
        }
        public boolean rotationSuggestion(Runnable click,Runnable restore){if(suggestions==null){RotationDiagnostics.update("host","建议宿主未初始化");return false;}return suggestions.rotationSuggestion(click,restore);}
        public void publishRotationSettings(){if(suggestions!=null)suggestions.publishRotationSettings();}
        public boolean blocksEdgeTouch(float x,float y){return edgeTouch!=null&&edgeTouch.blocks(x,y);}
        public Input gameHandleInput(android.view.MotionEvent event,Runnable claim){
            GameModeHost game=gameMode;
            if(game==null)return Input.PASS;
            return switch(game.handleSwipeInput(event,claim)){
                case GameHandleSwipe.CONSUME -> Input.CONSUME;
                case GameHandleSwipe.OBSERVE -> Input.OBSERVE;
                default -> Input.PASS;
            };
        }
        public void environment(String foreground,boolean fullscreen,boolean systemFocus,String title,boolean keyboard,boolean screenshotVisible,boolean panelShown,boolean openWaitShown,int imeTop,String actualForeground){
            var facts = new Foreground(foreground,fullscreen,actualForeground,systemFocus,
                "ScreenshotUI".equals(title),keyboard,screenshotVisible,panelShown,openWaitShown,imeTop);
            if(barrage!=null)isolated("BARRAGE_ENV",ProductFeatures::warning,()->barrage.environment(
                facts.fullscreenApp(),facts.fullscreen(),CompanionRuntime.suspendBarrage(facts),facts.focusedApp()));
            if(gameMode!=null)isolated("GAME_ENV",ProductFeatures::warning,()->gameMode.environment(
                facts.fullscreenApp(),facts.fullscreen(),CompanionRuntime.suspendGame(facts),facts.focusedApp()));
            if(suggestions!=null)isolated("SUGGESTIONS_ENV",ProductFeatures::warning,()->
                suggestions.environment(CompanionRuntime.suspendSuggestions(facts),facts.imeTop()));
        }
        public void edgeEnvironment(boolean systemOverlay,boolean keyboard){if(edgeTouch!=null)edgeTouch.setEnvironment(systemOverlay,keyboard);}
        public void protectedRects(int[] rectangles){if(edgeTouch!=null)edgeTouch.setProtectedRects(rectangles);if(gameMode!=null)gameMode.protectedRects(rectangles);}
        public void closeBarrage(){
            var messages=barrage; barrage=null;
            var games=gameMode; gameMode=null;
            if(messages!=null)isolated("BARRAGE_CLOSE",ProductFeatures::warning,messages::close);
            if(games!=null)isolated("GAME_CLOSE",ProductFeatures::warning,games::close);
        }
        public void close(){
            if(closed)return;
            closed=true;
            closeBarrage();
            var actions=suggestions; suggestions=null;
            var edges=edgeTouch; edgeTouch=null;
            if(actions!=null)isolated("SUGGESTIONS_CLOSE",ProductFeatures::warning,actions::close);
            if(edges!=null)isolated("EDGE_CLOSE",ProductFeatures::warning,edges::close);
        }
    }
}
