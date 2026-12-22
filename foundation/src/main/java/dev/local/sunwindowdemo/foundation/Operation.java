package dev.local.sunwindowdemo.foundation;

/** Owner-thread cancellation of an observation. Committed platform work is unaffected. */
@FunctionalInterface
public interface Operation extends AutoCloseable {
    Operation NONE = () -> {};
    @Override void close();
}
