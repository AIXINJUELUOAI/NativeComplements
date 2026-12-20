package dev.local.sunwindowdemo.contracts;

import dev.local.sunwindowdemo.foundation.Operation;
import java.util.function.Consumer;

/** An app launcher or a launcher bound to a single user-selected target. Owner thread only. */
@FunctionalInterface
public interface WindowLauncher {
    enum Status {
        SUBMITTED, HANDLED, UNAVAILABLE, REJECTED, FAILED_AFTER_DISPATCH, SUPERSEDED, TIMED_OUT
    }
    /** HANDLED includes native opening and reuse. Only REJECTED permits a native resend. */
    record Result(Status status, int taskId) {}

    /** Completion can be synchronous. Closing only cancels observation, never a dispatched launch. */
    Operation open(String packageName, Consumer<Result> completion);
}
