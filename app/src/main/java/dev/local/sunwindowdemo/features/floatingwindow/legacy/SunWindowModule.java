package dev.local.sunwindowdemo;

import dev.local.sunwindowdemo.hook.bridge.Hooks;
import dev.local.sunwindowdemo.hook.bridge.HookModule;
import android.graphics.Rect;
import java.util.*;

public final class SunWindowModule extends HookModule {
    private boolean eligible, attempted;
    @Override public void onModuleLoaded(ProcessInfo p) {
        eligible = p.isSystemServer();
        note("MODULE_LOADED process=" + p.getProcessName() + " systemServer=" + eligible + " version=" + BuildConfig.VERSION_NAME);
    }
    @Override public void onSystemServerStarting(Server p) {
        note("SYSTEM_SERVER_START eligible=" + eligible + " attempted=" + attempted);
        if (!eligible || attempted) return;
        attempted = true;
        ClassLoader loader=p.getClassLoader();
        ProductFeatures.installServer(nativeHooks,loader,this::note);
        Hooks.HookHandle startup=null;
        try{
            Class<?> wms=Class.forName("com.android.server.wm.WindowManagerService",false,loader);
            java.lang.reflect.Method main=wms.getDeclaredMethod("main",android.content.Context.class,
                Class.forName("com.android.server.input.InputManagerService",false,loader),boolean.class,
                Class.forName("com.android.server.policy.WindowManagerPolicy",false,loader),
                Class.forName("com.android.server.wm.ActivityTaskManagerService",false,loader));
            if(!java.lang.reflect.Modifier.isStatic(main.getModifiers())||main.getReturnType()!=wms)throw new NoSuchMethodException("WMS startup");
            java.lang.reflect.Method caller=Class.forName("com.android.server.SystemServer",false,loader)
                .getDeclaredMethod("startOtherServices",Class.forName("com.android.server.utils.TimingsTraceAndSlog",false,loader));
            final boolean[] selected={false};
            startup=nativeHooks.hook(main).intercept(chain->{
                if(!selected[0]){selected[0]=true;
                    try{
                        int eligibility=dev.local.sunwindowdemo.core.WindowBackendEligibility.readSystem(loader,Wire.PKG);
                        String owner=dev.local.sunwindowdemo.core.WindowBackendOwnership.claimEligible(Wire.PKG,eligibility);
                        boolean delegated=eligibility==0&&dev.local.sunwindowdemo.core.ModuleIdentity.FULL_PACKAGE.equals(Wire.PKG);
                        note("WINDOW_BACKEND_SELECTED eligibility="+eligibility+" owner="+owner);
                        if(!Wire.PKG.equals(owner))WindowBackendConflict.install(nativeHooks,loader,owner,delegated,this::note);
                        else installBackend(loader);
                    }catch(Throwable unavailable){note("WINDOW_STARTUP_UNAVAILABLE "+FrameworkAccess.reason(unavailable));}
                }
                return chain.proceed();
            });
            if(!nativeHooks.deoptimize(caller))throw new IllegalStateException("WMS caller deoptimize");
            note("WINDOW_STARTUP_READY");
        }catch(Throwable unavailable){
            if(startup!=null)try{startup.unhook();}catch(Throwable ignored){}
            note("WINDOW_STARTUP_UNAVAILABLE "+FrameworkAccess.reason(unavailable));
        }
    }
    private void installBackend(ClassLoader loader){
        List<Hooks.HookHandle> handles = new ArrayList<>();
        WindowAudioContinuation audioBridge=null;
        var protection=ProductFeatures.windowProtection();
        try {
            FrameworkAccess a = new FrameworkAccess(loader);
            WindowEngine engine = new WindowEngine(a, this::note, protection);
            // Resolve the mandatory input, launch and viewport paths before registering the backend.
            Class<?> window=Class.forName("com.android.server.wm.WindowState",false,loader);
            Class<?> transition=Class.forName("com.android.server.wm.Transition",false,loader);
            Class<?> fragment=Class.forName("com.android.server.wm.TaskFragment",false,loader);
            var touch=a.method(window,"canReceiveTouchInput");
            var flags=a.method(window,"canAffectSystemUiFlags");
            var resumable=a.method(fragment,"canBeResumed",a.activity);
            for(var predicate:List.of(touch,flags,resumable))
                if(predicate.getReturnType()!=boolean.class||java.lang.reflect.Modifier.isStatic(predicate.getModifiers()))
                    throw new NoSuchMethodException(predicate.toString());
            Class<?> starter=Class.forName("com.android.server.wm.ActivityStarter",false,loader);
            var sourceRecord=a.field(starter,"mSourceRecord");
            var lastStarted=a.field(starter,"mLastStartActivityRecord");
            var realCallingUid=a.field(starter,"mRealCallingUid");
            var activityIntent=a.field(a.activity,"intent");
            if(sourceRecord.getType()!=a.activity||lastStarted.getType()!=a.activity
                ||realCallingUid.getType()!=int.class||activityIntent.getType()!=android.content.Intent.class)
                throw new NoSuchFieldException("ActivityStarter launch identity");
            var startResult=WindowServerTargets.startResult(loader,starter,a.activity,transition,a.task);
            var viewport=ServerViewport.prepare(a,engine);
            engine.installCleanupGuard(nativeHooks,loader,handles);
            WindowContinuation.install(nativeHooks,a,engine,handles,this::note);
            audioBridge=WindowAudioContinuation.install(nativeHooks,a,handles,this::note);
            engine.audioContinuation(audioBridge);
            handles.add(nativeHooks.hook(a.systemReady).intercept(chain -> {
                Object result = chain.proceed(); note("WMS_READY_SEEN"); engine.attach(chain.getThisObject()); return result;
            }));
            handles.add(nativeHooks.hook(a.prepare).intercept(chain -> {
                Object result = chain.proceed(); engine.prepared(chain.getThisObject()); return result;
            }));
            handles.add(nativeHooks.hook(a.changed).intercept(chain -> {
                Object result = chain.proceed(); engine.configurationChanged(chain.getThisObject()); return result;
            }));
            handles.add(nativeHooks.hook(a.freeform).intercept(chain -> {
                if (engine.owns(chain.getThisObject())) { engine.bounds(chain.getThisObject(), (Rect) chain.getArg(0)); return null; }
                return chain.proceed();
            }));
            handles.add(nativeHooks.hook(a.recentVisible).intercept(chain -> {
                if(engine.hideRecent(chain.getArg(0)))return false;
                return chain.proceed();
            }));
            handles.add(nativeHooks.hook(a.systemBars).intercept(chain -> {
                if((Boolean)chain.getArg(3)&&engine.preserveImmersive(chain.getThisObject(),chain.getArg(0))){
                    return chain.proceed(new Object[]{chain.getArg(0),chain.getArg(1),chain.getArg(2),false});
                }
                return chain.proceed();
            }));
            handles.add(nativeHooks.hook(a.method(a.task,"moveTaskToBack",a.task)).intercept(chain->{
                if(engine.backToClose(chain.getThisObject()))return true;
                return chain.proceed();
            }));
            boolean priorityHookReady=false;
            if(a.overlayVisibilityChanged!=null)try{
                handles.add(nativeHooks.hook(a.overlayVisibilityChanged).intercept(chain->{
                    Object result=chain.proceed();engine.priorityWindowsChanged();return result;
                }));
                priorityHookReady=true;note("SYSTEM_PRIORITY_HOOK_READY");
            }catch(Exception | LinkageError error){note("SYSTEM_PRIORITY_HOOK_UNAVAILABLE "+FrameworkAccess.reason(error));}
            else note("SYSTEM_PRIORITY_HOOK_UNAVAILABLE native-list");
            try{
                java.lang.reflect.Method drawn=a.method(window,"finishDrawing",android.view.SurfaceControl.Transaction.class,int.class);
                if(drawn.getReturnType()!=boolean.class)throw new NoSuchMethodException("finishDrawing(Transaction,int)");
                handles.add(nativeHooks.hook(drawn).intercept(chain->{
                    engine.drawingTransaction(chain.getThisObject(),(android.view.SurfaceControl.Transaction)chain.getArg(0),(Integer)chain.getArg(1));
                    Object result=chain.proceed();engine.drawingFinished(chain.getThisObject(),(Integer)chain.getArg(1));return result;
                }));
                note("TASK_COVER_DRAW_HOOK_READY");
            }catch(Exception | LinkageError e){note("TASK_COVER_DRAW_HOOK_UNAVAILABLE "+FrameworkAccess.reason(e));}
            handles.add(nativeHooks.hook(touch).intercept(chain->{
                // Owned-task gate, then the entry gate for tasks behind a normal window.
                if(engine.blockContentTouch(chain.getThisObject())||engine.blockBackgroundTouch(chain.getThisObject()))return false;
                return chain.proceed();
            }));
            // Mini tasks must stay nonfocusable for native Home/recents task
            // selection. Preflight the native fragment resume path separately;
            // window key eligibility is not task focus eligibility.
            try{
                java.lang.reflect.Method keys=a.method(window,"canReceiveKeys",boolean.class);
                if(keys.getReturnType()!=boolean.class)throw new NoSuchMethodException("canReceiveKeys(boolean)");
                java.lang.reflect.Method resume=a.method(fragment,"resumeTopActivity",a.activity,android.app.ActivityOptions.class,boolean.class);
                if(resume.getReturnType()!=boolean.class)throw new NoSuchMethodException("resumeTopActivity(ActivityRecord,ActivityOptions,boolean)");
                handles.add(nativeHooks.hook(keys).intercept(chain->{
                    if(engine.blockContentTouch(chain.getThisObject()))return false;
                    return chain.proceed();
                }));
                engine.visibleResumeReady();note("VISIBLE_MULTI_RESUME_READY nonfocusableMini=true");
            }catch(Exception | LinkageError e){note("VISIBLE_MULTI_RESUME_UNAVAILABLE "+FrameworkAccess.reason(e));}
            // Input sinks are separate surfaces, not WindowStates. Alpha zero and
            // setFocusable(false) do not stop a parked task's sink intercepting touches.
            // Preserve native calculation first so reactivation restores native input.
            try{
                Class<?> sink=Class.forName("com.android.server.wm.ActivityRecordInputSink",false,loader);
                java.lang.reflect.Field record=a.field(sink,"mActivityRecord");
                java.lang.reflect.Method wrapper=a.method(sink,"getInputWindowHandleWrapper",boolean.class);
                java.lang.reflect.Method inputConfig=a.method(wrapper.getReturnType(),"setInputConfigMasked",int.class,int.class);
                handles.add(nativeHooks.hook(wrapper).intercept(chain->{
                    Object result=chain.proceed();
                    if(engine.blockContentTouch(record.get(chain.getThisObject())))
                        // NOT_TOUCHABLE=8, verified against the target framework's native sink.
                        inputConfig.invoke(result,8,8);
                    return result;
                }));
                note("PARKED_INPUT_SINK_HOOK_READY");
            }catch(Exception | LinkageError e){note("PARKED_INPUT_SINK_HOOK_UNAVAILABLE "+FrameworkAccess.reason(e));}
            // SunOS WindowState.canAffectSystemUiFlags excludes popup windows. The
            // native frame here is logical (0,0), so it must not color the real bars.
            handles.add(nativeHooks.hook(flags).intercept(chain->{
                if(!engine.idle()&&engine.owns(a.call(chain.getThisObject(),"getTask")))return false;
                return chain.proceed();
            }));
            handles.add(nativeHooks.hook(resumable).intercept(chain->{
                boolean nativeResult=(Boolean)chain.proceed();
                return nativeResult||engine.keepVisibleResumed(chain.getThisObject(),chain.getArg(0));
            }));
            // SunOS ActivityRecord uses isFocusableOrPopUpView in BOTH lifecycle
            // decisions. Keep task/input focus native, but admit only a live,
            // visible owned mini at these two lifecycle predicates.
            List<Hooks.HookHandle> lifecycleHooks=new ArrayList<>();
            try{
                java.lang.reflect.Method resume=a.method(a.activity,"shouldBeResumed",a.activity);
                java.lang.reflect.Method pause=a.method(a.activity,"shouldPauseActivity",a.activity);
                for(java.lang.reflect.Method check:new java.lang.reflect.Method[]{resume,pause,
                    a.method(a.activity,"shouldMakeActive",a.activity),a.method(a.activity,"canResumeByCompat")})
                    if(check.getReturnType()!=boolean.class)throw new NoSuchMethodException("mini lifecycle boolean predicate");
                a.method(a.activity,"getTaskFragment");
                var callers=List.of(a.method(a.activity,"makeActiveIfNeeded",a.activity),
                    a.method(a.activity,"shouldResumeActivity",a.activity),
                    a.method(a.activity,"relaunchActivityLocked",boolean.class,int.class));
                lifecycleHooks.add(nativeHooks.hook(resume).intercept(chain->{
                    boolean nativeResult=(Boolean)chain.proceed();
                    return nativeResult||engine.shouldResumeMiniActivity(chain.getThisObject(),chain.getArg(0));
                }));
                lifecycleHooks.add(nativeHooks.hook(pause).intercept(chain->{
                    boolean nativeResult=(Boolean)chain.proceed();
                    return nativeResult&&!engine.retainMiniActivity(chain.getThisObject(),chain.getArg(0));
                }));
                // The target ART may inline these small predicates into native
                // visibility/relaunch callers. Interpret those callers so the
                // paired hooks also apply to previously compiled framework code.
                for(var caller:callers)
                    note("MINI_LIFECYCLE_DEOPT method="+caller.getName()+" result="+nativeHooks.deoptimize(caller));
                handles.addAll(lifecycleHooks);note("MINI_LIFECYCLE_READY resumeAndPause=true taskFocus=false");
            }catch(Throwable e){
                handles.removeAll(lifecycleHooks);
                Hooks.rollback(lifecycleHooks);
                note("MINI_LIFECYCLE_UNAVAILABLE "+FrameworkAccess.reason(e));
            }
            handles.add(nativeHooks.hook(a.method(transition,"onTransactionReady",int.class,android.view.SurfaceControl.Transaction.class))
                .intercept(chain->{
                    engine.transitionReady(chain.getThisObject());return chain.proceed();
                }));
            handles.add(nativeHooks.hook(a.method(transition,"buildFinishTransaction",android.view.SurfaceControl.Transaction.class,
                Class.forName("android.window.TransitionInfo",false,loader),java.lang.reflect.Array.newInstance(a.dc,0).getClass()))
                .intercept(chain->{
                    Object result=chain.proceed();
                    engine.transitionBuilt(chain.getThisObject(),chain.getArg(1),(android.view.SurfaceControl.Transaction)chain.getArg(0));
                    return result;
                }));
            handles.add(nativeHooks.hook(a.method(transition,"collect",a.wc)).intercept(chain->{
                engine.displayTransitionCollecting(chain.getThisObject(),chain.getArg(0));
                Object result=chain.proceed();engine.collected(chain.getThisObject(),chain.getArg(0));return result;
            }));
            handles.add(nativeHooks.hook(a.method(a.task,"moveTaskToBackInner",a.task,transition)).intercept(chain->{
                engine.beforeBackInner(chain.getThisObject(),chain.getArg(1));
                Object result=chain.proceed();engine.afterBackInner(chain.getThisObject());return result;
            }));
            handles.add(nativeHooks.hook(a.requestTransition).intercept(chain->{
                engine.requesting(chain.getArg(0),chain.getArg(1));return chain.proceed();
            }));
            // The target framework asks this before creating predictive-back leashes.
            // Suppress only an owned root's remote preview; keep internal app callbacks.
            // This is optional so a missing preview API cannot disable window management.
            try{
                Class<?> adapter=Class.forName("android.window.BackAnimationAdapter",false,loader);
                handles.add(nativeHooks.hook(a.method(adapter,"isAnimatable",int.class))
                    .intercept(chain->{
                        if(engine.suppressLinkedBackPreview())return false;
                        return chain.proceed();
                    }));
            }catch(Exception | LinkageError e){note("LINKED_BACK_PREVIEW_HOOK_UNAVAILABLE "+FrameworkAccess.reason(e));}
            LinkedBack.install(nativeHooks,a,engine,handles,this::note);
            // SunOS forces resizability at the system level. Scope that behavior
            // to acquired tasks and the current preflight candidate; keep app
            // manifests and the system-wide developer setting untouched.
            List<Hooks.HookHandle> resizeHooks=new ArrayList<>();
            try{
                java.lang.reflect.Method taskResize=WindowServerTargets.taskResize(a.task);
                java.lang.reflect.Method activityResize=a.method(a.activity,"isResizeable");
                if(taskResize.getReturnType()!=boolean.class||activityResize.getReturnType()!=boolean.class)
                    throw new NoSuchMethodException("scoped resize signatures");
                resizeHooks.add(nativeHooks.hook(taskResize).intercept(chain->{
                    if(engine.mayAllowResize()&&engine.allowResize(chain.getThisObject()))return true;
                    return chain.proceed();
                }));
                resizeHooks.add(nativeHooks.hook(activityResize).intercept(chain->{
                    if(engine.mayAllowResize()&&engine.allowResize(a.call(chain.getThisObject(),"getTask")))return true;
                    return chain.proceed();
                }));
                handles.addAll(resizeHooks);note("SCOPED_RESIZE_HOOK_READY hooks="+resizeHooks.size());
            }catch(Throwable e){
                handles.removeAll(resizeHooks);
                Hooks.rollback(resizeHooks);
                note("SCOPED_RESIZE_HOOK_UNAVAILABLE "+FrameworkAccess.reason(e));
            }
            // Early display geometry changes must be hidden before native rotation snapshots.
            // Optional: a different framework disables only this extra observation point.
            try{
                handles.add(nativeHooks.hook(a.method(a.dc,"onRequestedOverrideConfigurationChanged",android.content.res.Configuration.class))
                    .intercept(chain->{
                        engine.displayConfigurationChanging(chain.getThisObject(),(android.content.res.Configuration)chain.getArg(0));
                        return chain.proceed();
                    }));
                note("ROTATION_VISIBILITY_HOOK_READY");
            }catch(Exception | LinkageError e){note("ROTATION_VISIBILITY_HOOK_UNAVAILABLE "+FrameworkAccess.reason(e));}
            viewport.install(nativeHooks,handles);
            if(priorityHookReady)engine.audioWindowHooksReady();
            try{
                handles.add(nativeHooks.hook(a.method(a.activity,"setRequestedOrientation",int.class))
                    .intercept(chain->{
                        Object result=chain.proceed();engine.orientationRequested(chain.getThisObject(),(Integer)chain.getArg(0));return result;
                    }));
            }catch(Exception | LinkageError error){note("APP_ORIENTATION_OBSERVER_UNAVAILABLE "+FrameworkAccess.reason(error));}
            // Diagnostics are optional: missing diagnostic callbacks must not disable windows.
            try{
                handles.add(nativeHooks.hook(a.method(a.activity,"finishRelaunching")).intercept(chain->{
                    Object result=chain.proceed();engine.trace.state("SERVER_FINISH_RELAUNCH",chain.getThisObject());return result;
                }));
            }catch(Exception | LinkageError e){note("ENTRY_LAYOUT_CALLBACK_UNAVAILABLE "+FrameworkAccess.reason(e));}
            try{
                handles.add(nativeHooks.hook(a.method(a.activity,"activityResumedLocked",android.os.IBinder.class,boolean.class)).intercept(chain->{
                    Object result=chain.proceed();
                    android.os.IBinder token=(android.os.IBinder)chain.getArg(0);
                    engine.trace.resumed(token);engine.appResumed(token);return result;
                }));
            }catch(Exception | LinkageError e){note("ACTIVITY_RESUME_OBSERVER_UNAVAILABLE "+FrameworkAccess.reason(e));}
            ShareWindow.install(nativeHooks,a,engine,handles,this::note);
            // Optional exact-PendingIntent attribution. Missing members affect explicit jumps only.
            java.lang.reflect.Field[] launchOrigin=new java.lang.reflect.Field[2];
            try{
                Class<?> requestType=Class.forName("com.android.server.wm.ActivityStarter$Request",false,loader);
                var request=a.field(starter,"mRequest");
                var origin=a.field(requestType,"originatingPendingIntent");
                if(request.getType()!=requestType)throw new NoSuchFieldException("ActivityStarter request");
                android.app.PendingIntent.class.getDeclaredMethod("getTarget");
                launchOrigin[0]=request;launchOrigin[1]=origin;
                engine.launchRoutingReady();note("WINDOW_LAUNCH_IDENTITY_READY");
            }catch(Exception | LinkageError error){note("WINDOW_LAUNCH_IDENTITY_UNAVAILABLE "+FrameworkAccess.reason(error));}
            WindowLauncherLaunch launcherLaunch=WindowLauncherLaunch.install(nativeHooks,a,engine,handles,this::note);
            handles.add(nativeHooks.hook(startResult)
                .intercept(chain->{
                    Object ticket=null;
                    int code=(Integer)chain.getArg(2);
                    Object shortcutTicket=null;
                    if(code>=0&&code<=3&&launchOrigin[0]!=null&&launchOrigin[1]!=null)try{
                        Object request=launchOrigin[0].get(chain.getThisObject());
                        shortcutTicket=engine.shortcutLaunchTicket(request==null?null:launchOrigin[1].get(request),sourceRecord.get(chain.getThisObject()));
                    }catch(Exception error){note("WINDOW_LAUNCH_OBSERVE_FAILED "+FrameworkAccess.reason(error));}
                    if(shortcutTicket==null&&launcherLaunch!=null)try{
                        launcherLaunch.beforeStartResult(chain.getThisObject(),chain.getArg(0),lastStarted.get(chain.getThisObject()),
                            (android.app.ActivityOptions)chain.getArg(1),code,realCallingUid.getInt(chain.getThisObject()));
                    }catch(Exception error){note("LAUNCHER_MINI_NATIVE "+FrameworkAccess.reason(error));}
                    if(code>=0&&code<=3){
                        try{
                            android.content.Intent intent=(android.content.Intent)activityIntent.get(chain.getArg(0));
                            if(shortcutTicket==null){
                                WindowEngine.LaunchAttempt attempt=engine.launchAttempt.get();
                                if(attempt!=null&&attempt.request==chain.getArg(0)&&attempt.ticket!=null){ticket=attempt.ticket;attempt.consumed=true;}
                                else ticket=engine.activityStarting(sourceRecord.get(chain.getThisObject()),chain.getArg(0),lastStarted.get(chain.getThisObject()),intent==null?0:intent.getFlags(),realCallingUid.getInt(chain.getThisObject()));
                            }
                        }catch(Exception e){note("HANDOFF_OBSERVE_FAILED "+FrameworkAccess.reason(e));}
                    }
                    boolean success=false;
                    try{
                        Object result=chain.proceed();success=result!=null;
                        // START_RETURN_INTENT_TO_CALLER (1) did not launch or deliver an activity.
                        if(success&&(code==0||code==2||code==3))try{
                            engine.screenshotEditorStarted(chain.getArg(0),lastStarted.get(chain.getThisObject()),result,
                                realCallingUid.getInt(chain.getThisObject()));
                        }catch(Exception e){note("SCREENSHOT_EDITOR_OBSERVE_FAILED "+FrameworkAccess.reason(e));}
                        if(success&&shortcutTicket!=null)try{
                            Object started=lastStarted.get(chain.getThisObject());
                            // Reused singleTask starts can return an existing task while
                            // the incoming request record itself was never attached.
                            if((started==null||a.call(started,"getTask")==null)&&a.task.isInstance(result))
                                started=a.call(result,"topRunningActivity");
                            engine.shortcutActivityStarted(shortcutTicket,started);
                        }catch(Exception e){note("SHORTCUT_OBSERVE_FAILED "+FrameworkAccess.reason(e));}
                        return result;
                    }finally{
                        try{engine.activityStartResult(ticket,success);}
                        catch(RuntimeException | LinkageError failure){note("HANDOFF_RESULT_FAILED "+FrameworkAccess.reason(failure));}
                    }
                }));
            engine.preflightReady();
            // WMS.main runs before AudioService: observe AAudio gains from player birth, not a guessed late baseline.
            // Process-owned; also used by app volume when the window backend is unavailable.
            engine.windowPlayback(ProductFeatures.windowPlayback(nativeHooks,loader,this::note));
            if(!dev.local.sunwindowdemo.core.ModuleIdentity.CURRENT.standalone())
                engine.cornerBars.install(nativeHooks,loader,handles,this::note);
            note("HOOKS_READY count="+handles.size()+" version="+BuildConfig.VERSION_NAME+"; system scopes only");
        } catch (Throwable e) {
            if(audioBridge!=null)try{audioBridge.close();}catch(RuntimeException | LinkageError ignored){}
            Hooks.rollback(handles);
            try{protection.close();}catch(RuntimeException | LinkageError ignored){}
            note("DISABLED signature-preflight " + FrameworkAccess.reason(e));
        }
    }
    private void note(String message) {
        try { android.util.Log.i("SunWindowDemo5", message); } catch (Throwable ignored) { }
        try { nativeHooks.log(4, "SunWindowDemo5", message); } catch (Throwable ignored) { }
    }
}
