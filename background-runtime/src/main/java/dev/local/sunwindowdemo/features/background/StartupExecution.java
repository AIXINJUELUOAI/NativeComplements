package dev.local.sunwindowdemo.features.background;

/** Applies a decision using only the continuations and stop capability supplied by the adapter. */
public final class StartupExecution {
    @FunctionalInterface
    public interface NativeCall<T, E extends Throwable> { T run() throws E; }

    @FunctionalInterface
    public interface PackageStop<E extends Exception> { void stop(StartupControl.Identity app) throws E; }

    private StartupExecution() {}

    public static <T, E extends Throwable> T launch(StartupControl.Mode decision, NativeCall<T, E> proceed, T refused)
            throws E {
        return decision == StartupControl.Mode.DENY ? refused : proceed.run();
    }

    public static <T, E extends Throwable> T protect(boolean keepRunning, NativeCall<T, E> restrict, T preserved) throws E {
        return keepRunning ? preserved : restrict.run();
    }

    public static <E extends Exception> boolean stopAfterRemoval(StartupControl control,
            StartupControl.Dismissal dismissal, PackageStop<E> port) throws E {
        if (!control.takeDismissal(dismissal)) return false;
        port.stop(dismissal.app());
        return true;
    }
}
