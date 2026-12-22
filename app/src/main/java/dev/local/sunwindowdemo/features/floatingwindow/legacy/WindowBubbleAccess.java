package dev.local.sunwindowdemo;

import dev.local.sunwindowdemo.core.ReflectiveAccess;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/** Native bubble ownership evidence for the two ordinary-task launch adapters. */
final class WindowBubbleAccess {
    private WindowBubbleAccess() {}

    private record Options(Method bubble, Method organizer) {}

    private static final ClassValue<Options> OPTIONS = new ClassValue<>() {
        @Override protected Options computeValue(Class<?> type) {
            try { return resolveOptions(type); }
            catch (ReflectiveOperationException absent) { throw new IllegalStateException("bubble options", absent); }
        }
    };
    private static final ClassValue<Field> TASK = new ClassValue<>() {
        @Override protected Field computeValue(Class<?> type) {
            try {
                Field flag;
                try { flag = ReflectiveAccess.field(type, "mLaunchNextToBubble"); }
                catch (NoSuchFieldException removed) { flag = ReflectiveAccess.field(type, "mRemoveWithTaskOrganizer"); }
                if (flag.getType() != boolean.class || Modifier.isStatic(flag.getModifiers())) {
                    throw new NoSuchFieldException("bubble task flag");
                }
                return flag;
            } catch (NoSuchFieldException absent) { throw new IllegalStateException("bubble task", absent); }
        }
    };

    static void preflightOptions(Class<?> options) { OPTIONS.get(options); }

    private static Options resolveOptions(Class<?> options) throws ReflectiveOperationException {
        try {
            return new Options(booleanGetter(options, "getLaunchNextToBubble"), null);
        } catch (NoSuchMethodException absent) {
            // If only the legacy getter disappeared, its field still carries an independent request.
            try {
                ReflectiveAccess.field(options, "mLaunchNextToBubble");
                throw new IllegalStateException("bubble adjacency getter missing");
            } catch (NoSuchFieldException removed) {
                return new Options(booleanGetter(options, "getLaunchedFromBubble"),
                        booleanGetter(options, "getRemoveWithTaskOranizer"));
            }
        }
    }

    static boolean requested(Object options) throws ReflectiveOperationException {
        var target = OPTIONS.get(options.getClass());
        return (Boolean) target.bubble().invoke(options)
                || (target.organizer() != null && (Boolean) target.organizer().invoke(options));
    }

    static boolean task(FrameworkAccess access, Object task, Object top) throws Exception {
        // Without adjacency, Shell's task-view launch still carries organizer ownership.
        return top == null || access.bool(top, "getLaunchedFromBubble") || TASK.get(task.getClass()).getBoolean(task);
    }

    private static Method booleanGetter(Class<?> type, String name) throws NoSuchMethodException {
        var getter = ReflectiveAccess.method(type, name);
        if (getter.getReturnType() != boolean.class || Modifier.isStatic(getter.getModifiers())) {
            throw new IllegalStateException("bubble option " + name);
        }
        return getter;
    }
}
