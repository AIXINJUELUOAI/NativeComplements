package dev.local.sunwindowdemo;

import dev.local.sunwindowdemo.hook.bridge.Hooks;
import dev.local.sunwindowdemo.window.runtime.WindowRouting;
import android.app.ActivityOptions;
import android.content.Intent;
import android.graphics.Rect;
import android.os.Bundle;
import java.lang.reflect.Method;
import java.util.function.Consumer;

/** Optional early native routing: keep the real Intent, grants, result chain and start verdict. */
final class ShareWindow {
    record NativeLaunch(Object request,Object source,Object target,ActivityOptions options,int callerUid) {}
    static boolean inheritSourceMode(FrameworkAccess a,WindowEngine engine,NativeLaunch launch,boolean nativeResult,
            Object display,Object area,Object source,Object target)throws Exception{
        if(!nativeResult||launch==null||source!=launch.source||target==null||target!=launch.target)return nativeResult;
        if(a.call(target,"getDisplayContent")!=display||a.call(target,"getTaskDisplayArea")!=area
            ||a.call(a.call(source,"getTask"),"getTaskDisplayArea")!=area)return nativeResult;
        return !engine.keepNativeFullscreen(launch.request,source,target,launch.options,launch.callerUid);
    }
    // Runs inside system_server; the optional hook preflights this exact API37 member.
    @android.annotation.SuppressLint({"BlockedPrivateApi","SoonBlockedPrivateApi"})
    static ActivityOptions launchOptions(ActivityOptions original,Rect bounds)throws Exception{
        ActivityOptions copy=original==null?ActivityOptions.makeBasic():(ActivityOptions)
            ActivityOptions.class.getDeclaredMethod("fromBundle",Bundle.class).invoke(null,original.toBundle());
        ActivityOptions.class.getDeclaredMethod("setLaunchWindowingMode",int.class).invoke(copy,5);
        copy.setLaunchBounds(new Rect(bounds));return copy;
    }
    // Also runs only in system_server after install() preflights these API37 members.
    @android.annotation.SuppressLint({"BlockedPrivateApi","SoonBlockedPrivateApi"})
    static ActivityOptions installerOptions(ActivityOptions original)throws Exception{
        ActivityOptions copy=original==null?ActivityOptions.makeBasic():(ActivityOptions)
            ActivityOptions.class.getDeclaredMethod("fromBundle",Bundle.class).invoke(null,original.toBundle());
        ActivityOptions.class.getDeclaredMethod("setLaunchWindowingMode",int.class).invoke(copy,1);
        copy.setLaunchBounds(null);
        ActivityOptions.class.getDeclaredMethod("setLaunchTaskId",int.class).invoke(copy,-1);
        ActivityOptions.class.getDeclaredMethod("setLaunchRootTask",Class.forName("android.window.WindowContainerToken")).invoke(copy,new Object[]{null});
        ActivityOptions.class.getDeclaredMethod("setLaunchTaskFragmentToken",android.os.IBinder.class).invoke(copy,new Object[]{null});
        return copy;
    }
    /** Automatic sharing must not override an explicit task/fragment destination. */
    @android.annotation.SuppressLint({"BlockedPrivateApi","SoonBlockedPrivateApi"})
    static boolean explicitTask(ActivityOptions options)throws Exception{
        return options!=null&&((Integer)ActivityOptions.class.getDeclaredMethod("getLaunchTaskId").invoke(options)>=0
            ||ActivityOptions.class.getDeclaredMethod("getLaunchRootTask").invoke(options)!=null
            ||ActivityOptions.class.getDeclaredMethod("getLaunchTaskFragmentToken").invoke(options)!=null);
    }
    /** Only a real share sheet, not a chooser wrapping a picker, installer, or VIEW. */
    static boolean shareChooserIntent(Intent intent){
        if(intent==null||!Intent.ACTION_CHOOSER.equals(intent.getAction()))return false;
        int separateTask=Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_MULTIPLE_TASK|Intent.FLAG_ACTIVITY_NEW_DOCUMENT
            |Intent.FLAG_ACTIVITY_CLEAR_TASK|Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_TASK_ON_HOME
            |Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT|Intent.FLAG_ACTIVITY_REORDER_TO_FRONT|Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED;
        if((intent.getFlags()&separateTask)!=0)return false;
        Intent shared=intent.getParcelableExtra(Intent.EXTRA_INTENT,Intent.class);
        return shared!=null&&WindowRouting.sendsContent(shared.getAction());
    }
    static boolean installerIntent(Intent intent){
        return intent!=null&&WindowRouting.installer(intent.getAction(),intent.getType());
    }
    static boolean nativeFullscreenIntent(Intent intent){
        return intent!=null&&WindowRouting.fullscreen(intent.getAction(),intent.getType());
    }
    static boolean eligibleIntent(Intent intent,boolean chooser){
        return intent!=null&&WindowRouting.eligible(intent.getAction(),intent.getType(),
            intent.hasCategory(Intent.CATEGORY_HOME),intent.getScheme());
    }
    static void install(Hooks module,FrameworkAccess a,WindowEngine engine,java.util.List<Hooks.HookHandle> installed,Consumer<String> log){
        java.util.List<Hooks.HookHandle> handles=new java.util.ArrayList<>();
        try{
            ClassLoader loader=a.task.getClassLoader();
            Class<?> starter=Class.forName("com.android.server.wm.ActivityStarter",false,loader);
            WindowServerTargets.StartUnchecked target=WindowServerTargets.startUnchecked(loader,starter);
            Method method=target.method();
            java.lang.reflect.Field realCaller=a.field(starter,"mRealCallingUid");
            final int taskIndex=target.task(),realCallingUidIndex=target.realCallingUid(),argumentCount=target.count();
            java.lang.reflect.Field optionsField=a.field(starter,"mOptions");
            final ThreadLocal<NativeLaunch> nativeLaunch=new ThreadLocal<>();
            Class<?> modifier=Class.forName("com.android.server.wm.TaskLaunchParamsModifier",false,loader);
            Method inherit=a.method(modifier,"canInheritWindowingModeFromSource",a.dc,a.tda,a.activity,a.task);
            if(inherit.getReturnType()!=boolean.class)throw new NoSuchMethodException("native source window mode");
            Class<?> params=Class.forName("com.android.server.wm.LaunchParamsController$LaunchParams",false,loader);
            Class<?> requestType=Class.forName("com.android.server.wm.ActivityStarter$Request",false,loader);
            Class<?>[] calculateTypes={a.task,android.content.pm.ActivityInfo.WindowLayout.class,a.activity,a.activity,
                ActivityOptions.class,requestType,int.class,params,params};
            Method launchParams=a.method(starter,"computeLaunchParams",a.activity,a.activity,a.task);
            a.field(starter,"mLastStartActivityRecord");
            a.method(a.activity,"isResolverOrDelegateActivity");
            a.method(android.content.pm.PackageManager.class,"getPermissionControllerPackageName");
            a.method(ActivityOptions.class,"fromBundle",Bundle.class);
            a.method(ActivityOptions.class,"getLaunchWindowingMode");a.method(ActivityOptions.class,"setLaunchWindowingMode",int.class);
            a.method(ActivityOptions.class,"setLaunchTaskId",int.class);a.method(ActivityOptions.class,"getLaunchTaskId");
            a.method(ActivityOptions.class,"setLaunchRootTask",Class.forName("android.window.WindowContainerToken",false,loader));
            a.method(ActivityOptions.class,"getLaunchRootTask");a.method(ActivityOptions.class,"getLaunchTaskFragmentToken");
            a.method(ActivityOptions.class,"setLaunchTaskFragmentToken",android.os.IBinder.class);
            java.lang.reflect.Field starting=a.field(starter,"mStartActivity");
            Method targetTask=a.method(starter,"computeTargetTask");
            if(targetTask.getReturnType()!=a.task)throw new NoSuchMethodException("handoff target task");
            Method reusable=a.method(starter,"resolveReusableTask",boolean.class);
            if(reusable.getReturnType()!=a.task)throw new NoSuchMethodException("handoff reusable task");
            for(String name:new String[]{"calculate","onCalculate"})
                if(!module.deoptimize(a.method(modifier,name,calculateTypes)))throw new IllegalStateException("native inheritance caller deopt "+name);
            // Task is assigned here; the native resume/client launch has not run yet.
            try{
                Method taskStart=a.method(a.task,"startActivityLocked",a.activity,a.task,boolean.class,boolean.class,ActivityOptions.class,a.activity);
                handles.add(module.hook(taskStart).intercept(chain->{
                    engine.beforeNativeResume(chain.getArg(0));return chain.proceed();
                }));
                log.accept("LAUNCH_CHAIN_EARLY_HOOK_READY");
            }catch(Exception | LinkageError error){log.accept("LAUNCH_CHAIN_EARLY_HOOK_UNAVAILABLE "+FrameworkAccess.reason(error));}
            handles.add(module.hook(inherit).intercept(chain->{
                boolean result=(Boolean)chain.proceed();
                try{
                    boolean kept=inheritSourceMode(a,engine,nativeLaunch.get(),result,chain.getArg(0),chain.getArg(1),chain.getArg(2),chain.getArg(3));
                    if(result&&!kept)log.accept("NATIVE_FULLSCREEN_KEEP target="+a.field(chain.getArg(3),"mTaskId"));
                    return kept;
                }catch(Exception|LinkageError unknown){return result;}
            }));
            handles.add(module.hook(launchParams).intercept(chain->{
                try{
                    NativeLaunch scope=nativeLaunch.get();
                    if(scope!=null&&scope.request==chain.getArg(0)&&scope.source==chain.getArg(1))
                        nativeLaunch.set(new NativeLaunch(scope.request,scope.source,chain.getArg(2),scope.options,scope.callerUid));
                    engine.shareTarget(chain.getArg(0),chain.getArg(2));
                    ActivityOptions kept=engine.ownedLaunchOptions(chain.getArg(0),chain.getArg(1),chain.getArg(2),
                        (ActivityOptions)optionsField.get(chain.getThisObject()));
                    if(kept!=null)optionsField.set(chain.getThisObject(),kept);
                }catch(Exception error){log.accept("OWNED_LAUNCH_NATIVE "+FrameworkAccess.reason(error));}
                return chain.proceed();
            }));
            handles.add(module.hook(reusable).intercept(chain->{
                Object result=chain.proceed();WindowEngine.ShareLaunch selected=engine.shareLaunch.get();
                // Shared affinities must not move the caller's fullscreen task into freeform.
                return selected!=null&&starting.get(chain.getThisObject())==selected.request()&&result==selected.sourceTask()?null:result;
            }));
            handles.add(module.hook(targetTask).intercept(chain->{
                WindowEngine.ShareLaunch selected=engine.shareLaunch.get();
                // Use native setNewTask without injecting NEW_TASK into the Intent:
                // that flag would cancel startActivityForResult before task selection.
                if(selected!=null&&starting.get(chain.getThisObject())==selected.request())return null;
                return chain.proceed();
            }));
            handles.add(module.hook(method).intercept(chain->{
                WindowEngine.NativeForeground previousForeground=engine.launchForeground.get();
                NativeLaunch previousNative=nativeLaunch.get();
                WindowEngine.LaunchAttempt previousAttempt=engine.launchAttempt.get();
                android.content.Intent launchIntent=(android.content.Intent)a.field(chain.getArg(0),"intent");
                WindowEngine.LaunchAttempt attempt=new WindowEngine.LaunchAttempt(chain.getArg(0),chain.getArg(1),realCaller.getInt(chain.getThisObject()),launchIntent==null?0:launchIntent.getFlags());
                engine.launchAttempt.set(attempt);
                try{
                nativeLaunch.remove();
                try{engine.launchForeground.set(engine.nativeForeground());}
                catch(Exception|LinkageError error){engine.launchForeground.remove();log.accept("WINDOW_FOREGROUND_SNAPSHOT_FAILED "+FrameworkAccess.reason(error));}
                WindowEngine.ShareLaunch selected=null;
                if(chain.getArg(taskIndex)==null&&chain.getArg(taskIndex+1)==null){
                    try{
                        int realCallingUid=(Integer)chain.getArg(realCallingUidIndex);
                        selected=engine.prepareInstaller(chain.getArg(0),chain.getArg(1),(ActivityOptions)chain.getArg(5),realCallingUid);
                        if(selected==null)selected=engine.prepareShare(chain.getArg(0),chain.getArg(1),(ActivityOptions)chain.getArg(5),realCallingUid);
                    }
                    catch(Exception error){log.accept("SHARE_WINDOW_NATIVE "+FrameworkAccess.reason(error));}
                }
                if(selected==null){
                    nativeLaunch.set(new NativeLaunch(chain.getArg(0),chain.getArg(1),null,(ActivityOptions)chain.getArg(5),(Integer)chain.getArg(realCallingUidIndex)));
                    return chain.proceed();
                }
                Object[] args=new Object[argumentCount];for(int i=0;i<args.length;i++)args[i]=chain.getArg(i);args[5]=selected.options();
                WindowEngine.ShareLaunch previous=engine.shareLaunch.get();engine.shareLaunch.set(selected);
                try{return chain.proceed(args);}
                finally{
                    try{engine.shareFinished(selected,chain.getThisObject());}
                    catch(RuntimeException | LinkageError failed){log.accept("SHARE_WINDOW_CLEANUP_FAILED");}
                    finally{if(previous==null)engine.shareLaunch.remove();else engine.shareLaunch.set(previous);}
                }
                }finally{
                    try{if(!attempt.consumed&&attempt.ticket!=null)engine.activityStartResult(attempt.ticket,false);}
                    catch(RuntimeException | LinkageError failed){log.accept("SHARE_WINDOW_ABORT_FAILED");}
                    finally{
                        if(previousAttempt==null)engine.launchAttempt.remove();else engine.launchAttempt.set(previousAttempt);
                        if(previousNative==null)nativeLaunch.remove();else nativeLaunch.set(previousNative);
                        if(previousForeground==null)engine.launchForeground.remove();else engine.launchForeground.set(previousForeground);
                    }
                }
            }));
            installed.addAll(handles);
            log.accept("SHARE_WINDOW_READY inter-app source/result/URI chain preserved");
        }catch(Throwable error){
            installed.removeAll(handles);
            Hooks.rollback(handles);
            log.accept("SHARE_WINDOW_UNAVAILABLE "+FrameworkAccess.reason(error));
        }
    }
}
