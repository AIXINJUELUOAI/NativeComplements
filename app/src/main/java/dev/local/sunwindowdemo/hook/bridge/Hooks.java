package dev.local.sunwindowdemo.hook.bridge;

import java.lang.reflect.Executable;
import java.util.ArrayList;
import java.util.List;

/** Android adapter API. All interceptions are protective unless explicitly marked otherwise. */
public interface Hooks {
    interface Chain {
        Object getThisObject();
        List<Object> getArgs();
        Object getArg(int index);
        Object proceed() throws Throwable;
        Object proceed(Object[] args) throws Throwable;
    }
    @FunctionalInterface interface Hooker { Object intercept(Chain chain) throws Throwable; }
    @FunctionalInterface interface HookHandle { void unhook(); }

    boolean deoptimize(Executable target);
    void log(int priority, String tag, String message, Throwable error);
    default void log(int priority, String tag, String message) { log(priority, tag, message, null); }
    HookHandle register(Executable target, Integer priority, boolean propagate, Hooker callback);

    default Request hook(Executable target) { return new Request(this, target); }
    default Group group() { return new Group(this); }

    final class Request {
        private final Hooks owner;
        private final Executable target;
        private Integer priority;
        private boolean propagate;
        private Request(Hooks owner, Executable target) { this.owner = owner; this.target = target; }
        public Request setPriority(int value) { priority = value; return this; }
        public Request propagate() { propagate = true; return this; }
        public HookHandle intercept(Hooker callback) { return owner.register(target, priority, propagate, callback); }
    }

    /** For local lists owned by an installation attempt, including partially installed optional groups. */
    static void rollback(List<HookHandle> handles) {
        for (int i = handles.size() - 1; i >= 0; i--) {
            try { handles.get(i).unhook(); } catch (Throwable ignored) { /* still release the others */ }
        }
        handles.clear();
    }

    /** A child only hands its handles to its parent after successful installation. */
    final class Group implements Hooks, AutoCloseable {
        private final Hooks parent;
        private final List<HookHandle> handles = new ArrayList<>();
        private boolean finished;
        private Group(Hooks parent) { this.parent = parent; }
        @Override public boolean deoptimize(Executable target) { return parent.deoptimize(target); }
        @Override public void log(int priority, String tag, String message, Throwable error) {
            parent.log(priority, tag, message, error);
        }
        @Override public HookHandle register(Executable target, Integer priority, boolean propagate, Hooker callback) {
            if (finished) throw new IllegalStateException("Hook group closed");
            Hooks root = parent;
            while (root instanceof Group group) {
                if (group.finished) throw new IllegalStateException("Parent hook group closed");
                root = group.parent;
            }
            HookHandle handle = root.register(target, priority, propagate, callback);
            handles.add(handle);
            return handle;
        }
        public void commit() {
            if (finished) throw new IllegalStateException("Hook group closed");
            if (parent instanceof Group group) {
                if (group.finished) throw new IllegalStateException("Parent hook group closed");
                group.handles.addAll(handles);
            }
            handles.clear();
            finished = true;
        }
        @Override public void close() {
            if (finished) return;
            finished = true;
            rollback(handles);
        }
    }
}
