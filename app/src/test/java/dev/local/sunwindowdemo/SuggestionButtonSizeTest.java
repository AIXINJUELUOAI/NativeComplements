package dev.local.sunwindowdemo;

import android.app.Activity;
import android.os.Bundle;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.graphics.drawable.ColorDrawable;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36)
public class SuggestionButtonSizeTest {
    @Test public void keyboardTransitionsKeepSuggestionTouchWindowAboveComposer() throws Exception {
        try (var controller = Robolectric.buildActivity(Activity.class).setup()) {
            Activity activity = controller.get();
            org.robolectric.Shadows.shadowOf(activity.getSystemService(android.os.PowerManager.class)).setIsInteractive(true);
            org.robolectric.Shadows.shadowOf(activity.getSystemService(android.app.KeyguardManager.class)).setKeyguardLocked(false);
            SuggestionHost host = new SuggestionHost(activity,SystemUiLaunchers::suggestion,Wire::inputDigits);
            try {
                var wm = activity.getSystemService(android.view.WindowManager.class);
                org.robolectric.util.ReflectionHelpers.setField(host, "systemOverlay", false);
                org.robolectric.util.ReflectionHelpers.setField(host, "windowContext", activity);
                org.robolectric.util.ReflectionHelpers.setField(host, "wm", wm);
                Bundle settings = new Bundle();
                settings.putBoolean("enabled", true); settings.putBoolean("torch", true);
                org.robolectric.util.ReflectionHelpers.setField(host, "settings", settings);
                java.util.Set<String> lit = org.robolectric.util.ReflectionHelpers.getField(host, "litCameras");
                lit.add("camera");
                int bottom = wm.getCurrentWindowMetrics().getBounds().bottom;
                int composer = Math.round(42 * activity.getResources().getDisplayMetrics().density);
                var render = SuggestionHost.class.getDeclaredMethod("renderContent"); render.setAccessible(true);
                for (boolean right : new boolean[]{false, true}) {
                    settings.putBoolean("right", right);
                    for (int keyboardTop : new int[]{Integer.MAX_VALUE, bottom - 300, Integer.MAX_VALUE}) {
                        org.robolectric.util.ReflectionHelpers.setField(host, "imeTop", keyboardTop);
                        render.invoke(host);
                        android.view.View view = org.robolectric.util.ReflectionHelpers.getField(host, "view");
                        assertNotNull(view);
                        var params = (android.view.WindowManager.LayoutParams) view.getLayoutParams();
                        int base = keyboardTop == Integer.MAX_VALUE ? bottom : keyboardTop;
                        assertTrue("entire touch window must clear input row", bottom - params.y <= base - composer);
                        assertEquals(right ? android.view.Gravity.RIGHT : android.view.Gravity.LEFT,
                            params.gravity & android.view.Gravity.HORIZONTAL_GRAVITY_MASK);
                    }
                }
            } finally { host.close(); }
        }
    }

    @Test public void iconsAndContainersScaleWhileTouchTargetsStayAccessible() throws Exception {
        try(var controller=Robolectric.buildActivity(Activity.class).setup()) {
            Activity activity=controller.get();
            SuggestionHost host=new SuggestionHost(activity,SystemUiLaunchers::suggestion,Wire::inputDigits);
            try {
                org.robolectric.util.ReflectionHelpers.setField(host,"windowContext",activity);
                org.robolectric.util.ReflectionHelpers.setField(host,"wm",activity.getSystemService(android.view.WindowManager.class));
                Bundle settings=new Bundle();
                org.robolectric.util.ReflectionHelpers.setField(host,"settings",settings);
                float density=activity.getResources().getDisplayMetrics().density;
                for(int size:new int[]{32,48,80}) {
                    settings.putInt("size",size);
                    for(String name:new String[]{"addButton","addAppButton"}) {
                        var method=SuggestionHost.class.getDeclaredMethod(name,LinearLayout.class,android.graphics.drawable.Drawable.class,String.class,Runnable.class,Runnable.class);
                        method.setAccessible(true);
                        ImageView button=(ImageView)method.invoke(host,new LinearLayout(activity),new ColorDrawable(0xff123456),"test",(Runnable)()->{},(Runnable)()->{});
                        if(name.equals("addButton")) {
                            var paint=SuggestionHost.class.getDeclaredMethod("paint",ImageView.class,int.class);
                            paint.setAccessible(true);paint.invoke(host,button,0xff00639b);
                        }
                        int touch=Math.round(Math.max(48,size)*density);
                        assertEquals(touch,button.getLayoutParams().width);
                        assertEquals(touch,button.getLayoutParams().height);
                        float ratio=name.equals("addButton")?.625f:1f;
                        assertEquals(Math.round(size*ratio*density),touch-button.getPaddingLeft()-button.getPaddingRight(),1);
                        if(name.equals("addButton")) {
                            assertNotNull(button.getBackground());
                            button.getBackground().setBounds(0,0,touch,touch);
                            android.graphics.Rect padding=new android.graphics.Rect();
                            button.getBackground().getPadding(padding);
                            assertEquals(Math.round(size*density),touch-padding.left-padding.right,1);
                        } else {
                            assertNull(button.getBackground());
                            assertEquals(0f,button.getElevation(),0f);
                            assertEquals(Math.round(size*density),touch-button.getPaddingLeft()-button.getPaddingRight(),1);
                        }
                        assertEquals(ImageView.ScaleType.FIT_CENTER,button.getScaleType());
                        assertEquals("test",button.getContentDescription());
                        assertTrue(button.isClickable());
                    }
                }
            } finally {host.close();}
        }
    }
}
