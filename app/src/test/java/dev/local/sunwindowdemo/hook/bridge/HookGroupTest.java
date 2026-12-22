package dev.local.sunwindowdemo.hook.bridge;

import java.lang.reflect.Executable;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class HookGroupTest {
    @Test public void rollsBackChildrenOnceInReverseOrderEvenIfOneThrows() throws Exception {
        var removed = new ArrayList<Integer>();
        Hooks root = new Hooks() {
            @Override public boolean deoptimize(Executable e) { return true; }
            @Override public void log(int p, String t, String m, Throwable e) {}
            @Override public HookHandle register(Executable e, Integer p, boolean propagate, Hooker hooker) {
                assertFalse(propagate);
                if (p == 4) throw new IllegalStateException();
                return () -> { removed.add(p); if (p == 2) throw new LinkageError(); };
            }
        };
        var target = Object.class.getMethod("toString");
        try (var parent = root.group()) {
            parent.hook(target).setPriority(1).intercept(Hooks.Chain::proceed);
            try (var child = parent.group()) {
                child.hook(target).setPriority(2).intercept(Hooks.Chain::proceed);
                child.commit();
            }
            try (var optional = parent.group()) {
                optional.hook(target).setPriority(3).intercept(Hooks.Chain::proceed);
            }
            assertEquals(List.of(3), removed);
            assertThrows(IllegalStateException.class, () -> parent.hook(target).setPriority(4).intercept(Hooks.Chain::proceed));
        }
        assertEquals(List.of(3, 2, 1), removed);
        try (var other = root.group()) {
            other.hook(target).setPriority(5).intercept(Hooks.Chain::proceed);
            other.commit();
        }
        assertEquals(List.of(3, 2, 1), removed);
    }
}
