package dev.local.sunwindowdemo;

import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.view.MotionEvent;

/** Product-owned companions. The window product has no optional host dependencies. */
interface HostExtras extends AutoCloseable {
    void startCompanions();
    void startBarrage();
    void closeBarrage();
    void notification(NotificationListenerService source, StatusBarNotification notification);
    void notificationRemoved(StatusBarNotification notification);
    default boolean suppressBarrageHeadsUp(StatusBarNotification notification){return false;}
    boolean rotationSuggestion(Runnable click, Runnable restore);
    void publishRotationSettings();
    boolean blocksEdgeTouch(float x, float y);
    default int gameHandleInput(MotionEvent event,Runnable claim){return GameHandleSwipe.PASS;}
    default boolean gameBackGestureBlocked(MotionEvent event,int leftEdgePx,int rightEdgePx,boolean handleObserved){return false;}
    void environment(String foreground, boolean fullscreen, boolean systemFocus, String overlayTitle, boolean keyboard,
                     boolean screenshotVisible, boolean panelShown, boolean openWaitShown, int imeTop, String actualForeground);
    void edgeEnvironment(boolean systemOverlay, boolean keyboard);
    void protectedRects(int[] rectangles);
    @Override void close();
}
