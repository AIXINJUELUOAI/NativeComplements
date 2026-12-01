package dev.local.sunwindowdemo.features.appvolume;

import android.graphics.*;
import android.graphics.drawable.*;
import dev.local.sunwindowdemo.features.iconlayers.IconAssets;
import dev.local.sunwindowdemo.features.iconlayers.ImportedIcon;
import java.util.Map;
import java.util.Set;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class SideAppMixerIconsTest {
    private Object original;
    private java.lang.reflect.Field snapshot;
    @Before public void save() throws Exception {
        snapshot=IconAssets.class.getDeclaredField("snapshot");snapshot.setAccessible(true);original=snapshot.get(null);
    }
    @After public void restore() throws Exception { snapshot.set(null,original); }
    private void artwork(Map<String,IconAssets.Entry> entries) throws Exception {
        var type=Class.forName(IconAssets.class.getName()+"$Snapshot");
        var constructor=type.getDeclaredConstructor(Map.class,Map.class,String.class,int.class,int.class,Set.class);
        constructor.setAccessible(true);snapshot.set(null,constructor.newInstance(entries,Map.of(),"test",0,0,Set.of()));
    }
    @Test public void importedArtworkFollowsEffectiveModuleSelectionAndFallsBackToOriginal() throws Exception {
        var context=RuntimeEnvironment.getApplication();
        var app=new MediaPlayers.App("10123:example.app","Example",new ColorDrawable(Color.RED));
        artwork(Map.of());assertTrue(SideAppMixerView.appIcon(context,app) instanceof ColorDrawable);
        Bitmap bg=Bitmap.createBitmap(64,64,Bitmap.Config.ARGB_8888);bg.eraseColor(Color.GREEN);
        Bitmap fg=Bitmap.createBitmap(64,64,Bitmap.Config.ARGB_8888);
        artwork(Map.of("example.app",new IconAssets.Entry(bg,fg,null,null,true,false,false)));
        assertTrue(SideAppMixerView.appIcon(context,app) instanceof ImportedIcon);
        artwork(Map.of("example.app",new IconAssets.Entry(bg,fg,null,null,false,false,true)));
        assertTrue(SideAppMixerView.appIcon(context,app) instanceof ColorDrawable);
        artwork(Map.of());assertTrue(SideAppMixerView.appIcon(context,app) instanceof ColorDrawable);
    }
    @Test public void squareNativeIconUsesSystemAdaptiveShapeAndRestoresCanvasClip() {
        Bitmap pixels=Bitmap.createBitmap(100,100,Bitmap.Config.ARGB_8888);
        Canvas canvas=new Canvas(pixels);
        var mask=new AdaptiveIconDrawable(new ColorDrawable(Color.BLACK),null);
        SideAppMixerView.drawIcon(canvas,new ColorDrawable(Color.RED),mask,10,10,80);
        assertEquals(Color.RED,pixels.getPixel(50,50));assertEquals(Color.TRANSPARENT,pixels.getPixel(10,10));
        canvas.drawColor(Color.BLUE);assertEquals(Color.BLUE,pixels.getPixel(0,0));
    }
}
