package dev.local.sunwindowdemo.features.shade;

import android.graphics.RenderNode;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.View;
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
import static org.robolectric.util.ReflectionHelpers.ClassParameter.from;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class LockscreenFingerprintLayersTest {
    private LockscreenFingerprintLayers layers;
    private XposedInterface.Hooker properties;
    private XposedInterface.Hooker parentClipping;
    private FrameLayout parent,entry;
    private ImageView foreground,background;
    private View touch;
    private GradientDrawable blur;

    @Before public void setUp() {
        layers=ReflectionHelpers.callConstructor(LockscreenFingerprintLayers.class);
        var context=RuntimeEnvironment.getApplication();
        parent=new FrameLayout(context);parent.setClipChildren(true);
        entry=new FrameLayout(context);entry.setId(101);entry.setClipChildren(true);
        parent.addView(entry,new FrameLayout.LayoutParams(100,100));
        foreground=new ImageView(context);foreground.setId(102);foreground.setImageAlpha(192);
        foreground.setImageDrawable(new GradientDrawable());
        foreground.setImageState(new int[]{android.R.attr.state_middle}, false);
        background=new ImageView(context);background.setId(103);background.setImageAlpha(128);
        touch=new View(context);
        entry.addView(background,new FrameLayout.LayoutParams(-1,-1));
        entry.addView(foreground,new FrameLayout.LayoutParams(-1,-1));
        entry.addView(touch,new FrameLayout.LayoutParams(-1,-1));
        blur=new GradientDrawable();background.setBackground(blur);
        // Same corner-radius rule as the archived SystemUI background layout listener.
        background.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->blur.setCornerRadius(Math.min(r-l,b-t)/2f));
        layout(100);
        ReflectionHelpers.setField(layers,"entryId",101);
        ReflectionHelpers.setField(layers,"foregroundId",102);
        ReflectionHelpers.setField(layers,"backgroundId",103);
        var module=(XposedInterface)Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{XposedInterface.class},(p,m,a)->{
            if(m.getName().equals("deoptimize"))return true;
            if(!m.getName().equals("hook"))throw new AssertionError(m);
            String method=((java.lang.reflect.Method)a[0]).getName();
            assertTrue(method.equals("setDisplayListProperties")||method.equals("setClipChildren"));
            return Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{XposedInterface.HookBuilder.class},(bp,bm,ba)->{
                if(bm.getName().equals("setExceptionMode"))return bp;
                if(bm.getName().equals("intercept")){
                    if(method.equals("setDisplayListProperties"))properties=(XposedInterface.Hooker)ba[0];
                    else parentClipping=(XposedInterface.Hooker)ba[0];
                    return new XposedInterface.HookHandle(){
                        public java.lang.reflect.Executable getExecutable(){return (java.lang.reflect.Executable)a[0];}
                        public void unhook(){}
                    };
                }
                throw new AssertionError(bm);
            });
        });
        ReflectionHelpers.callInstanceMethod(layers,"installSizeHook",from(dev.local.sunwindowdemo.hook.bridge.Hooks.class,
                new dev.local.sunwindowdemo.hook.bridge.LibXposedHooks(module)));
        assertNotNull(properties);ReflectionHelpers.setField(layers,"available",true);
        ReflectionHelpers.callInstanceMethod(layers,"trackEntry",from(android.view.ViewGroup.class,entry));
    }
    private void layout(int size) {
        entry.forceLayout(); // Explicitly run the next layout pass without an attached ViewRootImpl.
        entry.measure(View.MeasureSpec.makeMeasureSpec(size,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(size,View.MeasureSpec.EXACTLY));
        entry.layout(0,0,size,size);
    }
    private void configure(int size,boolean hideBackground,boolean hideForeground) {
        var config=new Bundle();config.putInt("udfpsSize",size);
        config.putBoolean("hideUdfpsBackground",hideBackground);config.putBoolean("hideUdfpsForeground",hideForeground);
        ReflectionHelpers.callInstanceMethod(layers,"applySettings",from(Bundle.class,config),from(boolean.class,true));
        layout(entry.getWidth());
    }
    private RenderNode record(View view) throws Throwable {
        RenderNode node=ReflectionHelpers.getField(view,"mRenderNode");
        var chain=(XposedInterface.Chain)Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{XposedInterface.Chain.class},(p,m,a)->switch(m.getName()){
            case "getThisObject"->view;
            case "getArg"->node;
            case "proceed"->ReflectionHelpers.callInstanceMethod(view,"setDisplayListProperties",from(RenderNode.class,node));
            default->throw new AssertionError(m);
        });
        properties.intercept(chain);return node;
    }
    @Test public void onlyBackgroundBoundsAndNativeCornersGrowAt125Percent() {
        configure(125,false,false);
        assertEquals(125,background.getWidth());assertEquals(125,background.getHeight());
        assertEquals(62.5f,blur.getCornerRadius(),0);
        assertEquals(100,entry.getWidth());assertEquals(100,foreground.getWidth());assertEquals(100,touch.getWidth());
        assertEquals(1f,foreground.getScaleX(),0);assertEquals(192,foreground.getImageAlpha());
        assertTrue(parent.getClipChildren());
    }
    @Test public void nativePressRedrawCannotRestoreSquareClipping() throws Throwable {
        configure(125,false,false);
        RenderNode node=ReflectionHelpers.getField(entry,"mRenderNode");
        ReflectionHelpers.callInstanceMethod(entry,"setDisplayListProperties",from(RenderNode.class,node));
        assertTrue(node.getClipToBounds()); // The framework overwrites the former one-time override.
        assertFalse(record(entry).getClipToBounds());
        var other=new FrameLayout(entry.getContext());parent.addView(other);
        assertTrue(record(other).getClipToBounds());
        configure(100,false,false);assertTrue(record(entry).getClipToBounds());
    }
    @Test public void parentClippingChangesCannotClipEnlargedBackgroundBetweenRedraws() throws Throwable {
        configure(125,false,false);record(entry);
        var other=new FrameLayout(entry.getContext());parent.addView(other);record(other);
        parent.setClipChildren(false);
        var chain=(XposedInterface.Chain)Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{XposedInterface.Chain.class},(p,m,a)->switch(m.getName()){
            case "getThisObject"->parent;case "getArg"->true;
            case "proceed"->{parent.setClipChildren(true);yield null;}
            default->throw new AssertionError(m);
        });
        parentClipping.intercept(chain);
        RenderNode own=ReflectionHelpers.getField(entry,"mRenderNode"),nativeOther=ReflectionHelpers.getField(other,"mRenderNode");
        assertFalse(own.getClipToBounds());assertTrue(nativeOther.getClipToBounds());assertTrue(parent.getClipChildren());
        configure(100,false,false);parent.setClipChildren(false);parentClipping.intercept(chain);
        assertTrue(own.getClipToBounds());
    }
    @Test public void hideResetAndNativeBoundsChangePreserveOriginalLayers() {
        configure(125,false,false);layout(160);layout(160);
        assertEquals(200,background.getWidth());assertEquals(160,foreground.getWidth());assertEquals(160,touch.getWidth());
        configure(125,true,false);assertEquals(160,background.getWidth());assertTrue(entry.getClipChildren());
        assertEquals(0,background.getImageAlpha());assertEquals(192,foreground.getImageAlpha());
        assertEquals(0f, entry.getZ(), 0f);
        configure(100,false,false);assertEquals(160,background.getWidth());assertEquals(128,background.getImageAlpha());
        configure(125,false,true);assertEquals(160,background.getWidth());assertTrue(entry.getClipChildren());
    }
    @Test public void normalLockIconStaysVisibleAndRegainsItsNativeSize() {
        configure(150,false,false);
        assertEquals(150,background.getWidth());
        foreground.setImageState(new int[]{android.R.attr.state_first}, false);
        configure(150,false,true);
        assertEquals(entry.getWidth(),background.getWidth());
        assertEquals(192,foreground.getImageAlpha());
        assertEquals(128,background.getImageAlpha());
    }
    @Test public void notificationAuthenticationUsesSameBackgroundSizeWithoutChangingForegroundOrTouch() {
        ReflectionHelpers.setField(layers,"alternateEntryId",104);
        // SystemUI assigns this ID after the shared DeviceEntryIconView constructor returns.
        entry.setId(104);
        configure(125,false,false);
        assertEquals(125,background.getWidth());assertEquals(62.5f,blur.getCornerRadius(),0);
        assertEquals(100,foreground.getWidth());assertEquals(100,touch.getWidth());
        assertEquals(1f,foreground.getScaleX(),0);assertEquals(192,foreground.getImageAlpha());
        configure(150,false,false);assertEquals(150,background.getWidth());
        configure(100,false,false);assertEquals(100,background.getWidth());assertTrue(entry.getClipChildren());
        entry.setId(105);configure(125,false,false);
        assertEquals(100,background.getWidth());
    }
    @Test public void notificationUnlockFadeDoesNotUseSensorSizedAlphaLayer() throws Throwable {
        ReflectionHelpers.setField(layers,"alternateEntryId",104);entry.setId(104);
        entry.setAlpha(.5f);
        RenderNode nativeNode=record(entry);
        assertTrue(nativeNode.hasOverlappingRendering());
        assertEquals(.5f,nativeNode.getAlpha(),0);
        configure(125,false,false);
        for(float alpha:new float[]{0,.25f,.5f,.75f,1,.5f,0}) {
            entry.setAlpha(alpha);
            var node=record(entry);
            assertFalse(node.hasOverlappingRendering());assertFalse(node.getClipToBounds());
            assertEquals(alpha,node.getAlpha(),0);
            assertEquals(125,background.getWidth());assertEquals(100,foreground.getWidth());assertEquals(100,touch.getWidth());
        }
        var sibling=new FrameLayout(entry.getContext());parent.addView(sibling);sibling.setAlpha(.5f);
        assertTrue(record(sibling).hasOverlappingRendering());
        configure(100,false,false);assertTrue(record(entry).hasOverlappingRendering());
        configure(125,false,false);assertFalse(record(entry).hasOverlappingRendering());
        configure(125,true,false);assertTrue(record(entry).hasOverlappingRendering());
    }
}
