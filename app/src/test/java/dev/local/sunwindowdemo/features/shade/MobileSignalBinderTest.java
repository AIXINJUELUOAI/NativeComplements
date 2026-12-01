package dev.local.sunwindowdemo.features.shade;

import android.view.ViewGroup;
import java.lang.reflect.Modifier;
import org.junit.Test;
import static org.junit.Assert.*;

public class MobileSignalBinderTest {
    public static class Model {}
    public static class Logger {}
    public interface ModernStatusBarViewBinding {}
    public static class InstanceBinder {
        public ModernStatusBarViewBinding bind(ViewGroup view,Model model,int location,Logger logger){return null;}
    }
    public static class StaticBinder {
        public static ModernStatusBarViewBinding bind(ViewGroup view,Model model,int location,Logger logger){return null;}
    }
    public static class PixelBinding implements ModernStatusBarViewBinding {}
    public static class PixelBinder {
        public static PixelBinding bind(ViewGroup view,Model model,int location,Logger logger){return null;}
    }
    public static class UnknownBinder {
        public Object bind(ViewGroup view,Model model,int location,Logger logger){return null;}
    }
    public static class OptimizedBinder {
        public static final class bind$2 {}
        public static bind$2 bind(ViewGroup view,Model model,int location,Logger logger){return null;}
    }
    public static class WrongOwnerBinder {
        public static OptimizedBinder.bind$2 bind(ViewGroup view,Model model,int location,Logger logger){return null;}
    }
    public static class NonFinalBinder {
        public static class bind$2 {}
        public static bind$2 bind(ViewGroup view,Model model,int location,Logger logger){return null;}
    }
    @Test public void kotlinStaticAndInstanceBindShareExactArgumentPositions()throws Exception{
        var contract=ModernStatusBarViewBinding.class;
        var instance=MobileSignalBinder.bindMethod(InstanceBinder.class,Model.class,Logger.class,contract);
        var singleton=MobileSignalBinder.bindMethod(StaticBinder.class,Model.class,Logger.class,contract);
        assertFalse(Modifier.isStatic(instance.getModifiers()));assertTrue(Modifier.isStatic(singleton.getModifiers()));
        assertArrayEquals(new Class<?>[]{ViewGroup.class,Model.class,int.class,Logger.class},singleton.getParameterTypes());
        assertEquals(contract,instance.getReturnType());
        assertEquals(PixelBinding.class,MobileSignalBinder.bindMethod(PixelBinder.class,Model.class,Logger.class,contract).getReturnType());
        assertThrows(NoSuchMethodException.class,()->MobileSignalBinder.bindMethod(UnknownBinder.class,Model.class,Logger.class,contract));
    }

    @Test public void absentContractAcceptsOnlyExactFinalOptimizedBinding() throws Exception {
        assertSame(OptimizedBinder.bind$2.class,
                MobileSignalBinder.bindMethod(OptimizedBinder.class, Model.class, Logger.class, null).getReturnType());
        for (Class<?> binder : new Class<?>[]{WrongOwnerBinder.class, NonFinalBinder.class, UnknownBinder.class}) {
            assertThrows(binder.getName(), NoSuchMethodException.class,
                    () -> MobileSignalBinder.bindMethod(binder, Model.class, Logger.class, null));
        }
    }

    @Test public void presentContractDoesNotFallBackToOptimizedBinding() {
        assertThrows(NoSuchMethodException.class, () -> MobileSignalBinder.bindMethod(
                OptimizedBinder.class, Model.class, Logger.class, ModernStatusBarViewBinding.class));
        assertThrows(NoSuchMethodException.class, () -> MobileSignalBinder.bindMethod(
                OptimizedBinder.class, Model.class, Logger.class, OptimizedBinder.bind$2.class));
    }

    @Test public void absentContractRejectsOptimizedBindingFromDifferentLoader() throws Exception {
        String name = OptimizedBinder.class.getName();
        // Define only the binder in the child; its return type still resolves through the parent.
        try (var input = OptimizedBinder.class.getResourceAsStream("/" + name.replace('.', '/') + ".class")) {
            Class<?> binder = new ClassLoader(OptimizedBinder.class.getClassLoader()) {
                Class<?> defineBinder(byte[] bytes) { return defineClass(name, bytes, 0, bytes.length); }
            }.defineBinder(input.readAllBytes());
            assertSame(OptimizedBinder.bind$2.class,
                    binder.getDeclaredMethod("bind", ViewGroup.class, Model.class, int.class, Logger.class).getReturnType());
            assertThrows(NoSuchMethodException.class,
                    () -> MobileSignalBinder.bindMethod(binder, Model.class, Logger.class, null));
        }
    }
}
