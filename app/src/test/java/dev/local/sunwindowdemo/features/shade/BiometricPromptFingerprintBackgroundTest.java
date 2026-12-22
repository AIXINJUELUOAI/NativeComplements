package dev.local.sunwindowdemo.features.shade;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.widget.ImageView;
import io.github.libxposed.api.XposedInterface;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class BiometricPromptFingerprintBackgroundTest {
    private static final int FINGERPRINT=501,FACE=502,ICON=77;
    private static final String JSON="{\"w\":80,\"h\":80,\"layers\":["
            +"{\"nm\":\".onPrimary\",\"ind\":1,\"shapes\":[{\"ty\":\"gr\",\"nm\":\"Top\"}]},"
            +"{\"nm\":\".red200\",\"ind\":2,\"shapes\":[{\"ty\":\"gr\",\"nm\":\"Top!\"}]},"
            +"{\"nm\":\".red200\",\"ind\":3,\"shapes\":[{\"ty\":\"gr\",\"nm\":\"Group 2\"},{\"ty\":\"st\",\"nm\":\"Stroke 1\"}]},"
            +"{\"nm\":\".primary\",\"ind\":4,\"shapes\":[{\"ty\":\"gr\",\"nm\":\"Group 2\"}]}]}";
    public static class Composition { Rect bounds=new Rect(0,0,80,80); }
    public static class Model { long layerId; Model(long id){layerId=id;} }
    public static class Transform {
        final Matrix matrix=new Matrix();
        public Matrix getMatrix(){return matrix;}
    }
    public static class Layer {
        final Model layerModel;
        final Transform transform=new Transform();
        Layer(long id){layerModel=new Model(id);if(id==3)transform.matrix.setScale(.975f,.975f,40,40);}
    }
    public static class Root {
        boolean clipToCompositionBounds=true;
        final List<Layer> layers=List.of(new Layer(1),new Layer(2),new Layer(3),new Layer(4));
    }
    public static class AnimationDrawable extends Drawable {
        boolean clipToCompositionBounds=true;
        Composition composition;
        Root compositionLayer;
        @Override public void draw(Canvas canvas){}
        @Override public void setAlpha(int alpha){}
        @Override public void setColorFilter(ColorFilter color){}
        @Override public int getOpacity(){return PixelFormat.TRANSLUCENT;}
    }
    public static class AnimationView extends ImageView {
        final AnimationDrawable image=new AnimationDrawable();
        int nativeAnimationCalls;
        AnimationView(Context context){super(context);setImageDrawable(image);}
        public void setAnimation(int resource){nativeAnimationCalls++;}
        public void setComposition(Composition composition){image.composition=composition;image.compositionLayer=new Root();}
        public void setClipToCompositionBounds(boolean value){image.clipToCompositionBounds=value;if(image.compositionLayer!=null)image.compositionLayer.clipToCompositionBounds=value;}
    }
    public static class PromptView extends AnimationView { PromptView(Context context){super(context);} }
    private final Map<Executable,XposedInterface.Hooker> hooks=new HashMap<>();
    private final double[] scale={1.25};
    private BiometricPromptFingerprintBackground background;
    private Context context;
    @Before public void setUp() {
        var app=RuntimeEnvironment.getApplication();var base=app.getResources();
        var res=new Resources(base.getAssets(),base.getDisplayMetrics(),base.getConfiguration()) {
            @Override public int getIdentifier(String name,String type,String pkg){return name.equals("biometric_icon")&&pkg.equals(ShadeStore.SYSTEM_UI)?ICON:super.getIdentifier(name,type,pkg);}
            @Override public String getResourcePackageName(int id){return id==FINGERPRINT||id==FACE?ShadeStore.SYSTEM_UI:super.getResourcePackageName(id);}
            @Override public String getResourceEntryName(int id){return id==FINGERPRINT?"fingerprint_dialogue_fingerprint_to_error_lottie":id==FACE?"face_dialogue_idle":super.getResourceEntryName(id);}
            @Override public InputStream openRawResource(int id){return id==FINGERPRINT?new ByteArrayInputStream(JSON.getBytes(StandardCharsets.UTF_8)):super.openRawResource(id);}
        };
        context=new ContextWrapper(app){@Override public Resources getResources(){return res;}};
        var loader=new ClassLoader(getClass().getClassLoader()){
            @Override public Class<?> loadClass(String name)throws ClassNotFoundException{return switch(name){
                case "com.android.systemui.biometrics.BiometricPromptLottieViewWrapper"->PromptView.class;
                case "com.airbnb.lottie.LottieAnimationView"->AnimationView.class;
                case "com.airbnb.lottie.LottieDrawable"->AnimationDrawable.class;
                case "com.airbnb.lottie.model.layer.BaseLayer"->Layer.class;
                case "com.airbnb.lottie.LottieComposition"->Composition.class;
                default->super.loadClass(name);
            };}
        };
        var module=(XposedInterface)Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{XposedInterface.class},(p,m,a)->{
            if(!m.getName().equals("hook"))throw new AssertionError(m);
            var executable=(Executable)a[0];
            return Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{XposedInterface.HookBuilder.class},(bp,bm,ba)->{
                if(bm.getName().equals("setExceptionMode"))return bp;
                if(bm.getName().equals("intercept")){
                    hooks.put(executable,(XposedInterface.Hooker)ba[0]);
                    return new XposedInterface.HookHandle(){public Executable getExecutable(){return executable;}public void unhook(){hooks.remove(executable);}};
                }
                throw new AssertionError(bm);
            });
        });
        var notes=new ArrayList<String>();background=new BiometricPromptFingerprintBackground(()->scale[0]);
        background.install(new dev.local.sunwindowdemo.hook.bridge.LibXposedHooks(module),loader,notes::add);
        assertEquals(List.of("BIOMETRIC_FINGERPRINT_BACKGROUND_READY"),notes);
    }
    private Object call(Class<?> owner,String name,Object self,Class<?>[] types,Object...args)throws Throwable{
        Method method=owner.getMethod(name,types);
        var chain=(XposedInterface.Chain)Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{XposedInterface.Chain.class},(p,m,a)->switch(m.getName()){
            case "getThisObject"->self;case "getArg"->args[(int)a[0]];
            case "proceed"->method.invoke(self,args);default->throw new AssertionError(m);
        });
        return hooks.get(method).intercept(chain);
    }
    private void animation(AnimationView view,int resource)throws Throwable{
        call(AnimationView.class,"setAnimation",view,new Class[]{int.class},resource);
        call(AnimationView.class,"setComposition",view,new Class[]{Composition.class},new Composition());
        call(AnimationDrawable.class,"draw",view.image,new Class[]{Canvas.class},new Canvas());
    }
    private Matrix matrix(Transform transform)throws Throwable{return (Matrix)call(Transform.class,"getMatrix",transform,new Class[]{});}
    private float xScale(Matrix matrix){float[] values=new float[9];matrix.getValues(values);return values[Matrix.MSCALE_X];}
    @Test public void onlyBackgroundAndErrorRingFollowLockscreenRatio()throws Throwable{
        assertEquals(Set.of(3L,4L),BiometricPromptFingerprintBackground.parse(JSON).backgrounds());
        var view=new PromptView(context);view.setId(ICON);view.layout(0,0,100,100);animation(view,FINGERPRINT);
        var layers=view.image.compositionLayer.layers;
        assertEquals(1f,xScale(matrix(layers.get(0).transform)),.0001f);
        assertEquals(1f,xScale(matrix(layers.get(1).transform)),.0001f);
        assertEquals(.975f*1.25f,xScale(matrix(layers.get(2).transform)),.0001f);
        var scaled=matrix(layers.get(3).transform);assertEquals(1.25f,xScale(scaled),.0001f);
        float[] center={40,40};scaled.mapPoints(center);assertArrayEquals(new float[]{40,40},center,.0001f);
        assertEquals(1f,xScale(layers.get(3).transform.matrix),0);
        assertEquals(100,view.getWidth());assertEquals(1f,view.getScaleX(),0);assertEquals(1,view.nativeAnimationCalls);
        assertTrue(background.requiresUnclip(view));assertFalse(view.image.clipToCompositionBounds);assertFalse(view.image.compositionLayer.clipToCompositionBounds);
    }
    @Test public void nativeFaceAndUnownedViewsArePreservedAndResetRestoresClipping()throws Throwable{
        var view=new PromptView(context);view.setId(ICON);animation(view,FINGERPRINT);
        scale[0]=1;background.refresh();assertTrue(view.image.clipToCompositionBounds);assertFalse(background.requiresUnclip(view));
        assertEquals(1f,xScale(matrix(view.image.compositionLayer.layers.get(3).transform)),0);
        scale[0]=1.25;animation(view,FINGERPRINT);animation(view,FACE);
        assertTrue(view.image.clipToCompositionBounds);assertFalse(background.requiresUnclip(view));
        assertEquals(1f,xScale(matrix(view.image.compositionLayer.layers.get(3).transform)),0);
        var other=new AnimationView(context);other.setId(ICON);animation(other,FINGERPRINT);
        assertEquals(1f,xScale(matrix(other.image.compositionLayer.layers.get(3).transform)),0);assertTrue(other.image.clipToCompositionBounds);
        assertNull(BiometricPromptFingerprintBackground.parse("{}"));
    }
    @Test public void densityScaledAnimationKeepsCircleCenteredOnNativeFingerprint()throws Throwable{
        var view=new PromptView(context);view.setId(ICON);animation(view,FINGERPRINT);
        // Real asset: position (40,40), anchor (40.25,40.25), parsed at density 3.
        view.image.composition.bounds=new Rect(0,0,240,240);
        var layer=view.image.compositionLayer.layers.get(3);
        layer.transform.matrix.setTranslate(-.75f,-.75f);
        var foreground=view.image.compositionLayer.layers.get(0).transform;
        foreground.matrix.setTranslate(61.977f,47.25f);
        var stockForeground=new Matrix(foreground.matrix);
        call(AnimationDrawable.class,"draw",view.image,new Class[]{Canvas.class},new Canvas());
        float[] center={120.75f,120.75f};matrix(layer.transform).mapPoints(center);
        assertArrayEquals(new float[]{120,120},center,.0001f);
        assertEquals(stockForeground,matrix(foreground));
        scale[0]=1;background.refresh();
        assertEquals(layer.transform.matrix,matrix(layer.transform));
    }
}
