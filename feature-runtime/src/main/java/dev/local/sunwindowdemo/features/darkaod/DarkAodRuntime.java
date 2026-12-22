package dev.local.sunwindowdemo.features.darkaod;

import dev.local.sunwindowdemo.contracts.DeadlinePort;
import dev.local.sunwindowdemo.feature.internal.DarkAodPolicy;
import dev.local.sunwindowdemo.foundation.LatestOperation;
import java.util.function.LongSupplier;

/** Main-thread session. Only a change in absolute deadline can replace the alarm. */
public final class DarkAodRuntime {
    private final DarkAodPolicy policy = new DarkAodPolicy();
    private final LatestOperation alarm = new LatestOperation();
    private final DeadlinePort timer;
    private final LongSupplier elapsed;
    private final Runnable invalidate;
    private long scheduled = -1;

    public DarkAodRuntime(DeadlinePort timer, LongSupplier elapsed, Runnable invalidate) {
        this.timer = timer;
        this.elapsed = elapsed;
        this.invalidate = invalidate;
    }

    public static boolean valid(float low, float high) { return DarkAodPolicy.valid(low, high); }
    public void configure(boolean enabled, float low, float high) {
        policy.configure(enabled, low, high);
        schedule();
    }
    public void sample(float lux) { policy.sample(lux, elapsed.getAsLong()); }
    public boolean isDark() { return policy.isDark(); }
    public void reset() {
        policy.reset();
        scheduled = -1;
        alarm.close();
    }
    public void schedule() {
        long next = policy.deadline();
        if (next == scheduled) return;
        scheduled = next;
        if (next < 0) { alarm.close(); return; }
        var ticket = alarm.begin();
        if (!ticket.current()) return;
        try {
            ticket.attach(timer.schedule(next, () -> {
                if (!ticket.current()) return;
                scheduled = -1;
                ticket.finish();
                policy.tick(elapsed.getAsLong());
                invalidate.run();
            }));
        } catch (RuntimeException failure) {
            if (ticket.current()) {
                scheduled = -1;
                ticket.close();
            }
            throw failure;
        }
    }

    public static boolean pause(boolean dark, String current, String requested, Boolean near, boolean owned) {
        return dark && "DOZE_AOD".equals(requested)
                && (("DOZE_AOD".equals(current) || "DOZE_PULSE_DONE".equals(current)) && Boolean.FALSE.equals(near)
                    || "DOZE_AOD_PAUSING".equals(current) || "DOZE_AOD_PAUSED".equals(current)
                    || owned && "DOZE_PULSE_DONE".equals(current));
    }

    public static boolean restore(boolean owned, boolean dark, String state, Boolean near) {
        return owned && !dark && Boolean.FALSE.equals(near)
                && ("DOZE_AOD_PAUSING".equals(state) || "DOZE_AOD_PAUSED".equals(state));
    }
}
