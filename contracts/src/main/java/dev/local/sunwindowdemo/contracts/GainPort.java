package dev.local.sunwindowdemo.contracts;

/** Synchronous native write. Preserve the original return value and failure unchanged. */
@FunctionalInterface
public interface GainPort<T> {
    T run(float volume) throws Throwable;
}
