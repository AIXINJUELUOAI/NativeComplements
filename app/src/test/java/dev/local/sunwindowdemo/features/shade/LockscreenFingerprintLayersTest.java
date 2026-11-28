package dev.local.sunwindowdemo.features.shade;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.os.Bundle;
import android.widget.FrameLayout;
import android.widget.ImageView;
import io.github.libxposed.api.XposedInterface;
import java.lang.reflect.Proxy;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class LockscreenFingerprintLayersTest {
    private LockscreenFingerprintLayers layers;
    private XposedInterface.Hooker draw;
    private FrameLayout entry;
    private ImageView foreground, background;

    @Before public void setUp() {
        layers=ReflectionHelpers.callConstructor(LockscreenFingerprintLayers.class);
        var context=RuntimeEnvironment.getApplication();
        entry=new FrameLayout(context);entry.setId(101);entry.setClipChildren(true);
        foreground=new ImageView(context);foreground.setId(102);foreground.setImageAlpha(192);
        background=new ImageView(context);background.setId(103);background.setImageAlpha(128);
        entry.addView(background,new FrameLayout.LayoutParams(100,100));
        entry.addView(foreground,new FrameLayout.LayoutParams(100,100));
        entry.layout(0,0,100,100);
        background.layout(0,0,100,100);foreground.layout(0,0,100,100);
        ReflectionHelpers.setField(layers,"entryId",101);
        ReflectionHelpers.setField(layers,"foregroundId",102);
        ReflectionHelpers.setField(layers,"backgroundId",103);
        var module=(XposedInterface)Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{XposedInterface.class},(p,m,a)->{
            if(!m.getName().equals("hook"))throw new AssertionError(m);
            return Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{XposedInterface.HookBuilder.class},(bp,bm,ba)->{
                if(bm.getName().equals("setExceptionMode"))return bp;
                if(bm.getName().equals("intercept")){draw=(XposedInterface.Hooker)ba[0];return null;}
                throw new AssertionError(bm);
            });
        });
        ReflectionHelpers.callInstanceMethod(layers,"installSizeHook",ReflectionHelpers.ClassParameter.from(XposedInterface.class,module));
        assertNotNull(draw);
        ReflectionHelpers.setField(layers,"available",true);
        ReflectionHelpers.callInstanceMethod(layers,"trackEntry",ReflectionHelpers.ClassParameter.from(android.view.ViewGroup.class,entry));
    }

    private void configure(int size,boolean hideBackground,boolean hideForeground) {
        var config=new Bundle();config.putInt("udfpsSize",size);
        config.putBoolean("hideUdfpsBackground",hideBackground);config.putBoolean("hideUdfpsForeground",hideForeground);
        ReflectionHelpers.callInstanceMethod(layers,"applySettings",ReflectionHelpers.ClassParameter.from(Bundle.class,config),
                ReflectionHelpers.ClassParameter.from(boolean.class,true));
    }

    private void draw(ImageView image,float expected,boolean fail) throws Throwable {
        var canvas=new Canvas(Bitmap.createBitmap(100,100,Bitmap.Config.ARGB_8888));
        canvas.translate(7,9);
        var before=new Matrix();canvas.getMatrix(before);
        var chain=(XposedInterface.Chain)Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{XposedInterface.Chain.class},(p,m,a)->{
            return switch(m.getName()) {
                case "getThisObject"->image;
                case "getArg"->canvas;
                case "proceed"->{
                    var matrix=new Matrix();canvas.getMatrix(matrix);var values=new float[9];matrix.getValues(values);
                    assertEquals(expected,values[Matrix.MSCALE_X],0.001f);
                    assertEquals(expected,values[Matrix.MSCALE_Y],0.001f);
                    if(fail)throw new IllegalStateException("native draw");
                    yield null;
                }
                default->throw new AssertionError(m);
            };
        });
        if(fail)assertThrows(IllegalStateException.class,()->draw.intercept(chain));
        else draw.intercept(chain);
        var after=new Matrix();canvas.getMatrix(after);assertEquals(before,after);
    }

    @Test public void onlyBackgroundScalesAndNativeDrawingFailureRestoresCanvas() throws Throwable {
        configure(200,false,false);
        draw(background,2f,false);draw(foreground,1f,false);draw(background,2f,true);
        assertEquals(100,entry.getWidth());assertEquals(100,foreground.getWidth());
        assertEquals(1f,foreground.getScaleX(),0);assertEquals(1f,foreground.getScaleY(),0);
        assertEquals(192,foreground.getImageAlpha());assertFalse(entry.getClipChildren());
    }

    @Test public void hidingBackgroundAndResettingSizeRestoreNativeClipping() throws Throwable {
        configure(150,false,false);draw(background,1.5f,false);draw(foreground,1f,false);
        configure(150,true,false);draw(background,1f,false);draw(foreground,1f,false);
        assertEquals(0,background.getImageAlpha());assertEquals(192,foreground.getImageAlpha());
        assertTrue(entry.getClipChildren());
        configure(100,false,false);draw(background,1f,false);draw(foreground,1f,false);
        assertEquals(128,background.getImageAlpha());assertTrue(entry.getClipChildren());
        configure(200,false,true);draw(foreground,1f,false);assertTrue(entry.getClipChildren());
    }
}
