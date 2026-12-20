package dev.local.sunwindowdemo.hook.bridge;

import io.github.libxposed.api.XposedInterface;
import java.lang.reflect.Executable;
import java.util.List;

/** The only mapping of Hook invocation and error modes to libxposed API 101. */
public final class LibXposedHooks implements Hooks {
    private final XposedInterface framework;
    public LibXposedHooks(XposedInterface framework) { this.framework = framework; }

    @Override public boolean deoptimize(Executable target) { return framework.deoptimize(target); }
    @Override public void log(int priority, String tag, String message, Throwable error) {
        if (error == null) framework.log(priority, tag, message);
        else framework.log(priority, tag, message, error);
    }
    @Override public HookHandle register(Executable target, Integer priority, boolean propagate, Hooker callback) {
        var builder = framework.hook(target);
        if (priority != null) builder = builder.setPriority(priority);
        var handle = builder.setExceptionMode(propagate ? XposedInterface.ExceptionMode.PASSTHROUGH
                : XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> callback.intercept(new Invocation(chain)));
        return handle::unhook;
    }

    /** Invocation-local view. No argument copies, catches, retries, or thread switching. */
    private record Invocation(XposedInterface.Chain nativeCall) implements Chain {
        @Override public Object getThisObject() { return nativeCall.getThisObject(); }
        @Override public List<Object> getArgs() { return nativeCall.getArgs(); }
        @Override public Object getArg(int index) { return nativeCall.getArg(index); }
        @Override public Object proceed() throws Throwable { return nativeCall.proceed(); }
        @Override public Object proceed(Object[] args) throws Throwable { return nativeCall.proceed(args); }
    }
}
