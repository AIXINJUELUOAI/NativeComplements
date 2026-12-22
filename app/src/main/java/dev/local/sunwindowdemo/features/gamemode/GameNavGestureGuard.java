package dev.local.sunwindowdemo.features.gamemode;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Insets;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Display;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowMetrics;
import java.util.function.Consumer;

/** Triple-swipe guard inside Launcher3/Quickstep before any bottom input consumer can pilfer. */
public final class GameNavGestureGuard {
    private static final String SYSTEM_UI = "com.android.systemui";
    private static final long LEASE_TIMEOUT_MS = 3000L;
    private static final GameGestureGuardPolicy POLICY = new GameGestureGuardPolicy();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static volatile boolean active;
    private static volatile long seenAt;
    private static Context boundContext;
    private static BroadcastReceiver receiver;

    private static final Runnable EXPIRE = () -> {
        if (active && SystemClock.uptimeMillis() - seenAt >= LEASE_TIMEOUT_MS - 100L) {
            clearState();
        }
    };

    private GameNavGestureGuard() {}

    public static void connect(Context context) {
        disconnect();
        if (context == null) return;
        Context app = context.getApplicationContext();
        boundContext = app;
        IntentFilter filter = new IntentFilter(GameModeStore.GESTURE_GUARD_STATE);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent intent) {
                if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                    clearState();
                    return;
                }
                try {
                    int sysUiUid = app.getPackageManager().getApplicationInfo(SYSTEM_UI, 0).uid;
                    if (getSentFromUid() != sysUiUid) return;
                    boolean next = intent.getBooleanExtra("active", false);
                    if (!next) {
                        clearState();
                        return;
                    }
                    seenAt = SystemClock.uptimeMillis();
                    active = true;
                    MAIN.removeCallbacks(EXPIRE);
                    MAIN.postDelayed(EXPIRE, LEASE_TIMEOUT_MS);
                } catch (Exception unavailable) {
                    clearState();
                }
            }
        };
        app.registerReceiver(receiver, filter, null, MAIN, Context.RECEIVER_EXPORTED);
    }

    public static void disconnect() {
        clearState();
        if (boundContext != null && receiver != null) {
            try { boundContext.unregisterReceiver(receiver); } catch (RuntimeException ignored) { }
        }
        boundContext = null;
        receiver = null;
    }

    public static boolean shouldBlock(MotionEvent event, int displayId, Context context) {
        if (!active || event == null || context == null || displayId != Display.DEFAULT_DISPLAY) return false;
        if (SystemClock.uptimeMillis() - seenAt >= LEASE_TIMEOUT_MS) {
            clearState();
            return false;
        }
        boolean finger = event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)
                && event.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER;
        GameGestureGuardPolicy.Edge edge = null;
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            if (!finger || event.getPointerCount() != 1) return false;
            edge = inBottomBand(context, event.getRawY()) ? GameGestureGuardPolicy.Edge.BOTTOM_NAV : null;
        }
        float density = context.getResources().getDisplayMetrics().density;
        float slop = ViewConfiguration.get(context).getScaledTouchSlop();
        float threshold = Math.max(slop, 24f * density);
        return POLICY.onTouch(edge, event.getActionMasked(), event.getDeviceId(),
                event.getDownTime(), event.getEventTime(), event.getPointerCount(),
                finger, event.getRawX(), event.getRawY(), slop, threshold);
    }

    private static boolean inBottomBand(Context context, float rawY) {
        WindowManager wm = context.getSystemService(WindowManager.class);
        if (wm == null) return false;
        WindowMetrics metrics = wm.getCurrentWindowMetrics();
        Rect bounds = metrics.getBounds();
        Insets insets = metrics.getWindowInsets().getInsetsIgnoringVisibility(
                WindowInsets.Type.mandatorySystemGestures() | WindowInsets.Type.navigationBars());
        float density = context.getResources().getDisplayMetrics().density;
        int band = Math.max(Math.round(48f * density), insets.bottom);
        return rawY >= bounds.bottom - band;
    }

    private static void clearState() {
        active = false;
        POLICY.reset();
        MAIN.removeCallbacks(EXPIRE);
    }

    @SuppressWarnings("unused")
    public static void logReady(Consumer<String> note) {
        note.accept("GAME_NAV_GUARD_READY");
    }
}
