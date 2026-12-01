package dev.local.sunwindowdemo;

import android.content.Context;
import android.content.res.Configuration;
import android.os.IBinder;
import android.view.SurfaceControl;
import android.view.SurfaceControlViewHost;
import android.view.View;
import android.view.WindowManager;

/** A windowless contact view. WM owns input; the session owns its surface pose. */
final class ContactSurface implements AutoCloseable {
    final SurfaceControl surface;
    private final SurfaceControlViewHost host;

    @android.annotation.SuppressLint("BlockedPrivateApi")
    ContactSurface(Context context,View view,int width,int height)throws Exception {
        SurfaceControl.Builder builder=new SurfaceControl.Builder().setName(ContactSwitchBar.TITLE).setHidden(true);
        var container=SurfaceControl.Builder.class.getDeclaredMethod("setContainerLayer");container.setAccessible(true);container.invoke(builder);
        surface=builder.build();
        SurfaceControlViewHost created=null;
        try {
            Class<?> manager=Class.forName("android.view.WindowlessWindowManager");
            java.lang.reflect.Constructor<?> ctor;
            try{ctor=manager.getDeclaredConstructor(Configuration.class,SurfaceControl.class,android.window.InputTransferToken.class);}
            catch(NoSuchMethodException older){ctor=manager.getDeclaredConstructor(Configuration.class,SurfaceControl.class,IBinder.class);}
            ctor.setAccessible(true);
            Object windows=ctor.newInstance(context.getResources().getConfiguration(),surface,null);
            var hostCtor=SurfaceControlViewHost.class.getDeclaredConstructor(Context.class,android.view.Display.class,manager,String.class);
            hostCtor.setAccessible(true);created=(SurfaceControlViewHost)hostCtor.newInstance(context,context.getDisplay(),windows,"NativeComplements-contacts");
            WindowManager.LayoutParams params=ContactSwitchBar.windowParams(new android.graphics.Rect(0,0,width,height));
            params.flags|=WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            var set=SurfaceControlViewHost.class.getDeclaredMethod("setView",View.class,WindowManager.LayoutParams.class);set.setAccessible(true);
            set.invoke(created,view,params);host=created;
        }catch(Exception|LinkageError error){
            if(created!=null)created.release();
            try(var tx=new SurfaceControl.Transaction()){tx.setVisibility(surface,false).reparent(surface,null).apply();}surface.release();throw error;
        }
    }
    void hide(){if(surface.isValid())try(var tx=new SurfaceControl.Transaction()){tx.setVisibility(surface,false).apply();}}
    @Override public void close(){
        try{
            if(surface.isValid())try(var tx=new SurfaceControl.Transaction()){tx.setVisibility(surface,false).reparent(surface,null).apply();}
        }finally{try{host.release();}finally{surface.release();}}
    }
}
