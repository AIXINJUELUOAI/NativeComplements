package dev.local.sunwindowdemo.features.shade;

import android.os.Bundle;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;
import static org.robolectric.util.ReflectionHelpers.ClassParameter.from;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class NativeQsVolumeSliderTest {
    public interface Content { Object invoke(Object composer,Object flags) throws Throwable; }
    public static class Composer {
        final List<String> events=new ArrayList<>();
        final List<Boolean> rows=new ArrayList<>();
        public void startReplaceGroup(int key) {}
        public void endReplaceGroup() {}
    }
    public static class StateBox {
        Object value;
        public Object getValue(){return value;}
    }
    public static Object lambda(int key,boolean tracked,Object body){return body;}
    public static void paired(Content first,Content second,boolean row,Composer composer,int flags)throws Throwable{
        composer.rows.add(row);first.invoke(composer,0);second.invoke(composer,0);
    }
    private final Object unit=new Object();
    private final Composer composer=new Composer();
    private final StateBox state=new StateBox();
    private final QsSliderPreferences prefs=new QsSliderPreferences();
    private final Content brightness=(c,f)->{((Composer)c).events.add("brightness");return unit;};
    private final Content tiles=(c,f)->{((Composer)c).events.add("four-row-grid");return unit;};
    private final Content media=(c,f)->{((Composer)c).events.add("media");return unit;};
    private final Content volume=(c,f)->{((Composer)c).events.add("volume");return unit;};
    private NativeQsVolumeSlider slider;
    private Method paired;
    @Before public void prepare()throws Exception{
        slider=new NativeQsVolumeSlider(null,prefs);
        ReflectionHelpers.setField(slider,"function2",Content.class);
        ReflectionHelpers.setField(slider,"function2Invoke",Content.class.getMethod("invoke",Object.class,Object.class));
        ReflectionHelpers.setField(slider,"composableLambda",getClass().getMethod("lambda",int.class,boolean.class,Object.class));
        ReflectionHelpers.setField(slider,"unit",unit);
        ReflectionHelpers.setField(slider,"volumeContent",volume);
        ReflectionHelpers.setField(slider,"startGroup",Composer.class.getMethod("startReplaceGroup",int.class));
        ReflectionHelpers.setField(slider,"endGroup",Composer.class.getMethod("endReplaceGroup"));
        ReflectionHelpers.setField(slider,"compositionState",state);
        ReflectionHelpers.setField(slider,"stateGet",StateBox.class.getMethod("getValue"));
        paired=getClass().getMethod("paired",Content.class,Content.class,boolean.class,Composer.class,int.class);
        configure(1,true,false,false);
    }
    private void configure(int visibility,boolean bottom,boolean enabled,boolean separate)throws Exception{
        var config=new Bundle();config.putInt("qs_brightness_visibility",visibility);
        config.putInt("qs_brightness_bottom",bottom?1:0);config.putInt("qs_slider_layout",separate?1:0);prefs.load(config);
        var type=Class.forName(NativeQsVolumeSlider.class.getName()+"$State");
        var ctor=type.getDeclaredConstructor(boolean.class,int.class,int.class,int.class,int.class);ctor.setAccessible(true);
        state.value=ctor.newInstance(enabled,0,15,5,0);
    }
    private Object[] nativeArgs(boolean mediaInRow){return new Object[]{brightness,tiles,media,mediaInRow,composer,54};}
    private void draw(Object[] args)throws Throwable{
        composer.events.clear();composer.rows.clear();
        for(int i=0;i<3;i++)((Content)args[i]).invoke(composer,0);
    }
    @Test public void expandedBottomEmitsGridThenSlidersAndPreservesNativeMediaBranch()throws Throwable{
        var args=slider.expandedLayoutArgs(nativeArgs(true),paired);draw(args);
        assertEquals(List.of("four-row-grid","brightness","media"),composer.events);
        assertEquals(List.of(false),composer.rows); // One Column inside the native tile Box, even with media in a Row.
        assertEquals(true,args[3]);assertSame(media,args[2]);assertEquals(0,args[5]);
        assertTrue((Boolean)ReflectionHelpers.callInstanceMethod(slider,"isSliderContent",from(Object.class,ReflectionHelpers.getField(slider,"lastWrappedBrightness"))));
    }
    @Test public void recomposeToggleAndDisableRestoreOriginalSlotsWithoutDuplicateGrid()throws Throwable{
        var args=slider.expandedLayoutArgs(nativeArgs(false),paired);
        for(int i=0;i<3;i++){args=slider.expandedLayoutArgs(args,paired);draw(args);assertEquals(List.of("four-row-grid","brightness","media"),composer.events);}
        configure(1,false,false,false);args=slider.expandedLayoutArgs(args,paired);draw(args);
        assertSame(tiles,args[1]);assertEquals(List.of("brightness","four-row-grid","media"),composer.events);
        configure(1,true,false,false);args=slider.expandedLayoutArgs(args,paired);draw(args);
        assertEquals(List.of("four-row-grid","brightness","media"),composer.events);
        configure(0,false,false,false);args=slider.expandedLayoutArgs(args,paired);
        assertSame(brightness,args[0]);assertSame(tiles,args[1]);assertSame(media,args[2]);
        var untouched=slider.expandedLayoutArgs(nativeArgs(false),paired);
        assertEquals(54,untouched[5]);
    }
    @Test public void pairedAndSeparateVolumeStayWithBrightnessAfterGridAndHiddenBrightnessStaysHidden()throws Throwable{
        configure(1,true,true,false);var args=slider.expandedLayoutArgs(nativeArgs(false),paired);draw(args);
        assertEquals(List.of("four-row-grid","brightness","volume","media"),composer.events);
        assertEquals(List.of(false,true),composer.rows);
        configure(1,true,true,true);args=slider.expandedLayoutArgs(args,paired);draw(args);
        assertEquals(List.of("four-row-grid","brightness","volume","media"),composer.events);
        assertEquals(List.of(false),composer.rows);
        configure(2,true,true,true);args=slider.expandedLayoutArgs(args,paired);draw(args);
        assertEquals(List.of("volume","four-row-grid","media"),composer.events);
    }
}
