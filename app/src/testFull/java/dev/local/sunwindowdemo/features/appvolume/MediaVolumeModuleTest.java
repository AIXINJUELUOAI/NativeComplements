package dev.local.sunwindowdemo.features.appvolume;

import org.junit.Test;
import static org.junit.Assert.*;

public class MediaVolumeModuleTest {
    private static class Sheet {
        private static void Components(Object scope, Object layout, Object modifier, Object composer, int changes, int defaults) {}
        public static void BottomBar(Object scope, Object layout, Object modifier, Object composer, int changes) {}
        public void Unknown(Object scope, Object layout, Object modifier, Object composer, int changes) {}
    }
    @Test public void sourceAndOptimizedSectionsKeepComposerInTheSamePosition()throws Exception {
        Class<?> arg=Object.class;
        assertEquals(6,MediaVolumeModule.section(Sheet.class,"Components",arg,arg,arg,arg).getParameterCount());
        assertEquals(5,MediaVolumeModule.section(Sheet.class,"BottomBar",arg,arg,arg,arg).getParameterCount());
        assertThrows(NoSuchMethodException.class,()->MediaVolumeModule.section(Sheet.class,"Unknown",arg,arg,arg,arg));
    }
}
