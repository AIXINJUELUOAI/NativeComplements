package dev.local.sunwindowdemo;

import android.os.Handler;
import android.os.SystemClock;
import android.view.Display;
import android.view.InputDevice;
import android.view.MotionEvent;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.List;
import java.util.function.Consumer;

/** Gives the confirmed SystemUI corner stream priority over the same native transient-bar request. */
final class CornerBars {
    static final int WAIT_MS=160;
    private record Area(int width,int height,int heat,long until) {}
    record Stream(int device,long down) {}
    private record Touch(Object listener,Stream stream,Area area) {}
    private final ThreadLocal<Touch> tracking=new ThreadLocal<>();
    private final ThreadLocal<Touch> dispatching=new ThreadLocal<>();
    private final ArrayDeque<Stream> confirmed=new ArrayDeque<>();
    private volatile Area area;

    void update(int width,int height,int heat){
        area=width>height&&height>0&&heat>0&&heat<=height/4
            ?new Area(width,height,heat,SystemClock.uptimeMillis()+2250):null;
    }

    synchronized void confirm(int device,long down){
        long age=SystemClock.uptimeMillis()-down;
        if(down<=0||age<0||age>750)return;
        Stream stream=new Stream(device,down);
        if(confirmed.contains(stream))return;
        if(confirmed.size()==4)confirmed.removeFirst();
        confirmed.addLast(stream);
    }

    private synchronized boolean confirmed(Stream stream){return confirmed.contains(stream);}

    boolean defer(Handler handler,Stream stream,Runnable replay){
        if(confirmed(stream))return true;
        return handler.postDelayed(()->{if(!confirmed(stream))replay.run();},WAIT_MS);
    }

    void install(XposedModule module,ClassLoader loader,List<XposedInterface.HookHandle> parent,Consumer<String> log){
        List<XposedInterface.HookHandle> hooks=new ArrayList<>();
        try{
            String wm="com.android.server.wm.";
            Class<?> pointer=Class.forName(wm+"SystemGesturesPointerEventListener",false,loader);
            Class<?> policy=Class.forName(wm+"DisplayPolicy",false,loader);
            Class<?> window=Class.forName(wm+"WindowState",false,loader);
            Class<?> callbacks=Class.forName(wm+"DisplayPolicy$1",false,loader);
            Class<?> callbackType=Class.forName(pointer.getName()+"$Callbacks",false,loader);
            if(!callbackType.isAssignableFrom(callbacks))throw new NoSuchMethodException("display swipe callbacks");
            Method onPointer=member(pointer,"onPointerEvent",void.class,MotionEvent.class);
            Method request=member(policy,"requestTransientBars",void.class,window,boolean.class);
            Method displayId=member(MotionEvent.class,"getDisplayId",int.class);
            Field listener=field(policy,"mSystemGestures",pointer);
            Field screenWidth=field(pointer,"screenWidth",int.class),screenHeight=field(pointer,"screenHeight",int.class);
            Field handler=field(policy,"mHandler",Handler.class),lock=field(policy,"mLock",Object.class);
            Field focused=field(policy,"mFocusedWindow",window);
            hooks.add(module.hook(onPointer).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain->{
                MotionEvent event=(MotionEvent)chain.getArg(0);
                Object owner=chain.getThisObject();
                Touch touch=observe(owner,event,displayId);
                if(touch==null)return chain.proceed();
                dispatching.set(touch);
                try{return chain.proceed();}finally{dispatching.remove();}
            }));
            hooks.add(module.hook(request).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain->{
                Touch touch=dispatching.get();
                Object owner=chain.getThisObject(),target=chain.getArg(0);
                if(touch==null||target==null||listener.get(owner)!=touch.listener()
                    ||screenWidth.getInt(touch.listener())!=touch.area().width()
                    ||screenHeight.getInt(touch.listener())!=touch.area().height())return chain.proceed();
                Object focus=focused.get(owner),wmLock=lock.get(owner);
                if(focus==null)return chain.proceed();
                boolean onBar=(boolean)chain.getArg(1);
                Handler ui=(Handler)handler.get(owner);
                if(!defer(ui,touch.stream(),()->{
                    synchronized(wmLock){
                        if(confirmed(touch.stream()))return;
                        try{
                            if(focused.get(owner)==focus&&screenWidth.getInt(touch.listener())==touch.area().width()
                                &&screenHeight.getInt(touch.listener())==touch.area().height())request.invoke(owner,target,onBar);
                        }catch(ReflectiveOperationException|RuntimeException failure){
                            log.accept("CORNER_BARS_REPLAY_FAILED "+failure.getClass().getSimpleName());
                        }
                    }
                }))return chain.proceed();
                return null;
            }));
            for(String callback:new String[]{"onSwipeFromBottom","onSwipeFromLeft","onSwipeFromRight"})
                if(!module.deoptimize(member(callbacks,callback,void.class)))throw new IllegalStateException(callback);
            parent.addAll(hooks);
            log.accept("CORNER_BARS_READY");
        }catch(Throwable unavailable){
            for(XposedInterface.HookHandle hook:hooks)try{hook.unhook();}catch(Throwable ignored){}
            log.accept("CORNER_BARS_UNAVAILABLE "+unavailable.getClass().getSimpleName());
        }
    }

    private Touch observe(Object listener,MotionEvent event,Method displayId)throws ReflectiveOperationException{
        int action=event.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){
            tracking.remove();
            Area now=area;
            if(now!=null&&SystemClock.uptimeMillis()<=now.until()&&event.getPointerCount()==1
                &&event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)&&event.getToolType(0)==MotionEvent.TOOL_TYPE_FINGER
                &&CornerGesture.startsInCorner(event.getX(),event.getY(),now.width(),now.height(),now.heat())
                &&(int)displayId.invoke(event)==Display.DEFAULT_DISPLAY)
                tracking.set(new Touch(listener,new Stream(event.getDeviceId(),event.getDownTime()),now));
            return null;
        }
        Touch touch=tracking.get();
        if(touch==null||touch.listener()!=listener||touch.stream().device()!=event.getDeviceId()
            ||touch.stream().down()!=event.getDownTime())return null;
        if(event.getPointerCount()!=1||action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL){
            tracking.remove();return null;
        }
        return action==MotionEvent.ACTION_MOVE?touch:null;
    }

    private static Method member(Class<?> owner,String name,Class<?> result,Class<?>... parameters)throws ReflectiveOperationException{
        Method method=owner.getDeclaredMethod(name,parameters);
        if(method.getReturnType()!=result||Modifier.isStatic(method.getModifiers()))throw new NoSuchMethodException(name);
        method.setAccessible(true);return method;
    }
    private static Field field(Class<?> owner,String name,Class<?> type)throws ReflectiveOperationException{
        Field member=owner.getDeclaredField(name);
        if(member.getType()!=type||Modifier.isStatic(member.getModifiers()))throw new NoSuchFieldException(name);
        member.setAccessible(true);return member;
    }
}
