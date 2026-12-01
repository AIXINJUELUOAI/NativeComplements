package dev.local.sunwindowdemo;

import android.app.Activity;
import android.content.*;
import android.graphics.Region;
import android.os.Bundle;
import android.view.*;
import android.widget.FrameLayout;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class WindowControlsTest {
    private Intent frame(long sequence, String mode, boolean transition, boolean pending) {
        return new Intent().putExtra("protocol",Wire.PROTOCOL).putExtra("sequence",sequence)
            .putExtra("state","active").putExtra("presented",true).putExtra("taskId",10)
            .putExtra("token","sunwindow5:11111111-1111-1111-1111-111111111111")
            .putExtra("frame",mode).putExtra("transitioning",transition).putExtra("inputPending",pending)
            .putExtra("x",100f).putExtra("y",200f).putExtra("width",200f).putExtra("height",300f)
            .putExtra("scale",.5f).putExtra("logicalW",400).putExtra("logicalH",600);
    }
    private void layout(View root) {
        root.measure(View.MeasureSpec.makeMeasureSpec(1000,View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1800,View.MeasureSpec.EXACTLY));
        root.layout(0,0,1000,1800);
    }
    @Test public void oneWindowKeepsCompactInputRegionsAndSuppressesTransitionTouches() {
        var activity=Robolectric.buildActivity(Activity.class).setup();
        Context context=new ContextWrapper(activity.get()) {
            @Override public Context createWindowContext(int type, Bundle options){return this;}
        };
        WindowControls controls=new WindowControls(context);
        try {
            controls.update(frame(1,"mini",false,false));
            FrameLayout root=ReflectionHelpers.getField(controls,"controlsRoot");
            assertNotNull(root);assertEquals(7,root.getChildCount());layout(root);
            Region region=new Region();controls.fillTouchRegion(region);
            assertTrue(region.toString()+" child="+root.getChildAt(0).getLeft()+","+root.getChildAt(0).getTop()
                +","+root.getChildAt(0).getRight()+","+root.getChildAt(0).getBottom(),region.contains(150,250));
            assertFalse(region.contains(400,700));
            controls.update(frame(2,"normal",true,false));layout(root);
            controls.fillTouchRegion(region);assertTrue(region.isEmpty());
            assertSame(root,ReflectionHelpers.getField(controls,"controlsRoot"));
            controls.update(frame(3,"normal",true,true));layout(root);
            controls.fillTouchRegion(region);assertTrue(region.contains(150,250));
            controls.systemOverlay(true);layout(root);controls.fillTouchRegion(region);assertTrue(region.isEmpty());
            controls.systemOverlay(false);layout(root);controls.fillTouchRegion(region);assertFalse(region.isEmpty());
            controls.update(frame(4,"normal",false,false));layout(root);
            controls.fillTouchRegion(region);assertFalse(region.contains(150,250));
            assertSame(root,ReflectionHelpers.getField(controls,"controlsRoot"));
            controls.hide();assertNull(ReflectionHelpers.getField(controls,"controlsRoot"));
        } finally {controls.hide();activity.pause().stop().destroy();}
    }
    @Test @Config(sdk=35,qualifiers="w1000dp-h700dp-land")
    public void landscapeHandleHitAreaAndGestureMirror() {
        var activity=Robolectric.buildActivity(Activity.class).setup();
        Context context=new ContextWrapper(activity.get()) {
            @Override public Context createWindowContext(int type,Bundle options){return this;}
        };
        WindowControls controls=new WindowControls(context);
        try{
            long sequence=0;
            for(boolean left:new boolean[]{false,true}){
                controls.update(frame(++sequence,"normal",false,false).putExtra("handleLeft",left)
                    .putExtra("handleOffset",-3f).putExtra("nativeHandle",true));
                FrameLayout root=ReflectionHelpers.getField(controls,"controlsRoot");
                layout(root);
                View bar=root.getChildAt(5);
                assertTrue(left?bar.getRight()<=100:bar.getLeft()>=300);
                assertTrue(bar.getWidth()>0);
                int outward=left?-120:120;
                var down=MotionEvent.obtain(100,100,MotionEvent.ACTION_DOWN,20,20,0);
                var pull=MotionEvent.obtain(100,120,MotionEvent.ACTION_MOVE,20+outward,20,0);
                var push=MotionEvent.obtain(100,130,MotionEvent.ACTION_MOVE,20-outward,20,0);
                var cancel=MotionEvent.obtain(100,140,MotionEvent.ACTION_CANCEL,20,20,0);
                try{
                    assertTrue(bar.dispatchTouchEvent(down));
                    bar.dispatchTouchEvent(pull);
                    assertEquals("full",ReflectionHelpers.getField(controls,"scaleZone"));
                    bar.dispatchTouchEvent(push);
                    assertEquals("mini",ReflectionHelpers.getField(controls,"scaleZone"));
                    bar.dispatchTouchEvent(cancel);
                }finally{down.recycle();pull.recycle();push.recycle();cancel.recycle();}
            }
        }finally{controls.hide();activity.pause().stop().destroy();}
    }
    @Test @Config(sdk=35,qualifiers="w700dp-h1000dp-port")
    public void portraitHandlePreviewsTheCapButSendsTheSameReleaseScale(){
        var activity=Robolectric.buildActivity(Activity.class).setup();
        java.util.ArrayList<Intent> controlsSent=new java.util.ArrayList<>();
        Context context=new ContextWrapper(activity.get()){
            @Override public Context createWindowContext(int type,Bundle options){return this;}
            @Override public void sendBroadcast(Intent intent,String permission,Bundle options){controlsSent.add(intent);}
        };
        WindowControls controls=new WindowControls(context);
        try{
            controls.update(frame(1,"normal",false,false).putExtra("normalScale",.5f));
            FrameLayout root=ReflectionHelpers.getField(controls,"controlsRoot");layout(root);
            View bar=root.getChildAt(5);
            var down=MotionEvent.obtain(100,100,MotionEvent.ACTION_DOWN,20,20,0);
            var move=MotionEvent.obtain(100,120,MotionEvent.ACTION_MOVE,20,220,0);
            var up=MotionEvent.obtain(100,140,MotionEvent.ACTION_UP,20,220,0);
            try{
                assertTrue(bar.dispatchTouchEvent(down));bar.dispatchTouchEvent(move);
                assertEquals(.575f,(float)ReflectionHelpers.<Float>getField(controls,"scale"),.001f);
                assertEquals("full",ReflectionHelpers.getField(controls,"scaleZone"));
                ReflectionHelpers.callInstanceMethod(controls,"flushMotion");
                bar.dispatchTouchEvent(up);
                assertEquals(2,controlsSent.size());
                assertEquals("RESIZE",controlsSent.get(0).getStringExtra("op"));
                assertEquals("END_RESIZE",controlsSent.get(1).getStringExtra("op"));
                assertEquals(.64f,controlsSent.get(0).getFloatExtra("scale",0),.001f);
                assertEquals(.64f,controlsSent.get(1).getFloatExtra("scale",0),.001f);
            }finally{down.recycle();move.recycle();up.recycle();}
        }finally{controls.hide();activity.pause().stop().destroy();}
    }
    @Test public void moveAfterTransitionRejectedDownDoesNotBeginMiniDrag() {
        var activity=Robolectric.buildActivity(Activity.class).setup();
        Context context=new ContextWrapper(activity.get()) {
            @Override public Context createWindowContext(int type,Bundle options){return this;}
        };
        WindowControls controls=new WindowControls(context);
        try{
            controls.update(frame(1,"mini",true,true));
            FrameLayout root=ReflectionHelpers.getField(controls,"controlsRoot");
            View mini=root.getChildAt(0);
            var down=MotionEvent.obtain(100,100,MotionEvent.ACTION_DOWN,20,20,0);
            var move=MotionEvent.obtain(100,120,MotionEvent.ACTION_MOVE,220,20,0);
            try{
                mini.dispatchTouchEvent(down);
                controls.update(frame(2,"mini",false,false));
                mini.dispatchTouchEvent(move);
                assertNull(ReflectionHelpers.getField(controls,"miniDragBase"));
            }finally{down.recycle();move.recycle();}
        }finally{controls.hide();activity.pause().stop().destroy();}
    }
}
