package dev.local.sunwindowdemo.contracts;

import dev.local.sunwindowdemo.foundation.Operation;

/** Schedule at an absolute elapsed-realtime deadline, in milliseconds, on the session owner. */
@FunctionalInterface
public interface DeadlinePort {
    Operation schedule(long atMillis, Runnable due);
}
