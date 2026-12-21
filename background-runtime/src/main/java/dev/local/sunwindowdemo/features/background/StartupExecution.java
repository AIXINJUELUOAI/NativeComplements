package dev.local.sunwindowdemo.features.background;

/** Applies a decision using only the continuations and stop capability supplied by the adapter. */
public final class StartupExecution {
    @FunctionalInterface
    public interface NativeCall<T, E extends Throwable> { T run() throws E; }

    @FunctionalInterface
    public interface PackageStop { StopReceipt stop(StartupControl.Identity app); }

    /** Native return confirms invocation, not process death or service cleanup. */
    public enum StopReceipt { NOT_ISSUED, NATIVE_RETURNED, OUTCOME_UNKNOWN }

    private StartupExecution() {}

    public static <T, E extends Throwable> T launch(StartupControl.Mode decision, NativeCall<T, E> proceed, T refused)
            throws E {
        return decision == StartupControl.Mode.DENY ? refused : proceed.run();
    }

    public static <T, E extends Throwable> T protect(boolean keepRunning, NativeCall<T, E> restrict, T preserved) throws E {
        return keepRunning ? preserved : restrict.run();
    }

    public static StopReceipt stopAfterRemoval(StartupControl control,
            StartupControl.Dismissal dismissal, PackageStop port) {
        return control.takeDismissal(dismissal) ? port.stop(dismissal.app()) : StopReceipt.NOT_ISSUED;
    }
}
