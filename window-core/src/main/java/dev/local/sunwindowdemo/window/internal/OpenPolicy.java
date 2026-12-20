package dev.local.sunwindowdemo.window.internal;

import dev.local.sunwindowdemo.contracts.WindowLauncher.*;

public final class OpenPolicy {
    private OpenPolicy() {}

    public static Result reply(boolean handled, boolean superseded, boolean dispatched, int taskId) {
        if (superseded) return new Result(Status.SUPERSEDED, -1);
        if (handled) return new Result(Status.HANDLED, -1);
        if (dispatched) return new Result(Status.FAILED_AFTER_DISPATCH, taskId);
        return new Result(Status.REJECTED, -1);
    }
}
