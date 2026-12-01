package dev.local.sunwindowdemo.features.minusone;

import android.appwidget.AppWidgetHost;
import android.appwidget.AppWidgetHostView;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProviderInfo;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.os.Bundle;
import android.os.Looper;
import android.os.Parcel;
import android.util.SizeF;
import android.view.ViewGroup;
import android.widget.RemoteViews;
import android.widget.TextView;
import java.time.Duration;
import java.util.Map;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.RealObject;
import org.robolectric.shadows.ShadowAppWidgetHost;
import org.robolectric.shadows.ShadowAppWidgetManager;
import org.robolectric.shadows.ShadowAppWidgetHostView;
import org.robolectric.shadows.ShadowLog;
import dev.local.sunwindowdemo.features.diagnostics.DiagnosticsStore;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.util.reflector.Direct;
import org.robolectric.util.reflector.ForType;
import static org.junit.Assert.*;
import static org.robolectric.util.ReflectionHelpers.ClassParameter.from;
import static org.robolectric.util.reflector.Reflector.reflector;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,qualifiers="420dpi",shadows={MinusOneWidgetRestoreTest.Manager.class,MinusOneWidgetRestoreTest.Host.class,MinusOneWidgetRestoreTest.NativeView.class})
public class MinusOneWidgetRestoreTest {
    @ForType(AppWidgetHostView.class)
    interface NativeViewApi {
        @Direct void setAppWidget(int id,AppWidgetProviderInfo info);
        @Direct void updateAppWidget(RemoteViews views);
        @Direct int getAppWidgetId();
        @Direct AppWidgetProviderInfo getAppWidgetInfo();
    }
    @Implements(AppWidgetHostView.class)
    public static class NativeView extends ShadowAppWidgetHostView {
        @RealObject AppWidgetHostView real;
        @Implementation protected void setAppWidget(int id,AppWidgetProviderInfo info){reflector(NativeViewApi.class,real).setAppWidget(id,info);}
        @Implementation protected void updateAppWidget(RemoteViews views){reflector(NativeViewApi.class,real).updateAppWidget(views);}
        @Implementation protected int getAppWidgetId(){return reflector(NativeViewApi.class,real).getAppWidgetId();}
        @Implementation protected AppWidgetProviderInfo getAppWidgetInfo(){return reflector(NativeViewApi.class,real).getAppWidgetInfo();}
    }
    @Implements(AppWidgetManager.class)
    public static class Manager extends ShadowAppWidgetManager {
        static int updates;
        static boolean failNext;
        @Implementation protected void updateAppWidgetOptions(int id,Bundle options) {
            if(failNext){failNext=false;throw new IllegalStateException("service restarting");}
            super.updateAppWidgetOptions(id,options);updates++;
        }
    }
    @Implements(AppWidgetHost.class)
    public static class Host extends ShadowAppWidgetHost {
        @RealObject AppWidgetHost real;
        @Implementation protected AppWidgetHostView createView(Context context,int id,AppWidgetProviderInfo info) {
            var view=ReflectionHelpers.<AppWidgetHostView>callInstanceMethod(real,"onCreateView",
                    from(Context.class,context),from(int.class,id),from(AppWidgetProviderInfo.class,info));
            view.setAppWidget(id,info);return view;
        }
    }
    private ActivityController<MinusOneActivity> controller;
    private MinusOneActivity activity;
    private AppWidgetManager manager;
    private AppWidgetProviderInfo info;

    @Before public void setUp() {
        var app=RuntimeEnvironment.getApplication();
        MinusOneSettings.preferences(app).edit().clear().commit();Manager.updates=0;Manager.failNext=false;
        info=new AppWidgetProviderInfo();info.provider=new ComponentName(app.getPackageName(),"TestClock");
        var provider=new ActivityInfo();provider.applicationInfo=app.getApplicationInfo();
        provider.packageName=app.getPackageName();provider.name="TestClock";provider.nonLocalizedLabel="Clock";
        ReflectionHelpers.setField(info,"providerInfo",provider);
        controller=Robolectric.buildActivity(MinusOneActivity.class).create().start().resume().visible();
        activity=controller.get();
        manager=AppWidgetManager.getInstance(activity);
    }
    @After public void close(){controller.close();}
    private AppWidgetHostView unlaidWidget() {
        Shadows.shadowOf(manager).addBoundWidget(77,info);
        AppWidgetHost host=ReflectionHelpers.getField(activity,"host");
        return host.createView(activity,77,info);
    }
    private AppWidgetHostView widget() {
        var view=unlaidWidget();
        activity.setContentView(view,new ViewGroup.LayoutParams(439,217));
        view.layout(0,0,439,217);return view;
    }
    private void publish(AppWidgetHostView view){ReflectionHelpers.<Runnable>getField(view,"updateSize").run();}

    @Test public void readsLiveHostCallbacksFromEitherServiceAbi() throws ReflectiveOperationException {
        class StockHost {
            private Object mCallbacks = new Object();
            private Object getCallbacks() { return mCallbacks; }
        }
        class LegacyHost { private Object callbacks = new Object(); }
        var stock = new StockHost();
        var legacy = new LegacyHost();
        var stockAccess = MinusOneWidgetRefresh.hostCallbacks(StockHost.class, Object.class);
        var legacyAccess = MinusOneWidgetRefresh.hostCallbacks(LegacyHost.class, Object.class);
        assertSame(stock.mCallbacks, stockAccess.get(stock));
        assertSame(legacy.callbacks, legacyAccess.get(legacy));
        stock.mCallbacks = null;
        legacy.callbacks = null;
        assertNull(stockAccess.get(stock));
        assertNull(legacyAccess.get(legacy));
    }

    @Test public void optedInDiagnosticsReportGeometryWithoutWidgetTextOrLabels() {
        var view=widget();
        var content=new RemoteViews("android",android.R.layout.simple_list_item_1);
        content.setTextViewText(android.R.id.text1,"PRIVATE_WIDGET_CONTENT");
        ReflectionHelpers.setStaticField(DiagnosticsStore.class,"recording",true);
        try {
            view.updateAppWidget(content);
            ReflectionHelpers.callInstanceMethod(view,"noteState",from(String.class,"resume"),from(boolean.class,true));
            var notes=ShadowLog.getLogsForTag("NativeComplements").stream().filter(item->item.msg.startsWith("MINUS_ONE_WIDGET ")).toList();
            assertFalse(notes.isEmpty());
            assertTrue(notes.stream().anyMatch(item->item.msg.contains("id=77")&&item.msg.contains("px=439x217")));
            assertTrue(notes.stream().noneMatch(item->item.msg.contains("PRIVATE_WIDGET_CONTENT")));
        } finally { ReflectionHelpers.setStaticField(DiagnosticsStore.class,"recording",false); }
    }

    @Test public void cachedResponsiveViewsSelectSquareLayoutAfterFirstMeasurement() {
        var strip=new RemoteViews("android",android.R.layout.simple_list_item_1);
        strip.setTextViewText(android.R.id.text1,"strip");
        var flower=new RemoteViews("android",android.R.layout.simple_list_item_1);
        flower.setTextViewText(android.R.id.text1,"flower");
        var views=new RemoteViews(Map.of(new SizeF(160,48),strip,new SizeF(100,100),flower));
        var parcel=Parcel.obtain();views.writeToParcel(parcel,0);parcel.setDataPosition(0);
        var cached=RemoteViews.CREATOR.createFromParcel(parcel);parcel.recycle();
        var view=unlaidWidget();view.updateAppWidget(cached);
        assertEquals("strip",((TextView)view.findViewById(android.R.id.text1)).getText().toString());
        float density=view.getResources().getDisplayMetrics().density;
        int width=Math.round(110*density),height=Math.round(130*density);
        activity.setContentView(view,new ViewGroup.LayoutParams(width,height));
        view.measure(android.view.View.MeasureSpec.makeMeasureSpec(width,android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(height,android.view.View.MeasureSpec.EXACTLY));
        view.layout(0,0,width,height);
        assertEquals("flower",((TextView)view.findViewById(android.R.id.text1)).getText().toString());
    }

    @Test public void providerGetsExactContentSizeAndHomeCategory() {
        var view=widget();publish(view);
        var options=manager.getAppWidgetOptions(77);
        float density=view.getResources().getDisplayMetrics().density;
        var sizes=options.getParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES,SizeF.class);
        assertEquals(new SizeF(439/density,217/density),sizes.get(0));
        assertEquals((int)(439/density),options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH));
        assertEquals(AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN,options.getInt(AppWidgetManager.OPTION_APPWIDGET_HOST_CATEGORY));
        publish(view);assertEquals(1,Manager.updates);
    }
    @Test public void providerResetResendsSizeWithoutRequiringLayoutChange() {
        var view=widget();publish(view);assertEquals(1,Manager.updates);
        view.setAppWidget(77,info);publish(view);
        assertEquals(2,Manager.updates);
    }
    @Test public void reattachmentRestartsSizeDeliveryCancelledByDetachment() {
        var view=widget();
        var parent=(ViewGroup)view.getParent();parent.removeView(view);
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(150));
        assertEquals(0,Manager.updates);
        parent.addView(view);
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(150));
        assertEquals(1,Manager.updates);
    }
    @Test public void failedSizeDeliveryCanRetryWithoutResizing() {
        var view=widget();Manager.failNext=true;publish(view);
        assertEquals(0,Manager.updates);
        publish(view);assertEquals(1,Manager.updates);
    }
    @Test public void missingContentCanRetryItsMeasuredOptionsWhenFeedIsReopened() {
        var view=widget();
        publish(view);publish(view);
        assertEquals(1,Manager.updates);
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(30));
        publish(view);
        assertEquals(2,Manager.updates);
    }
    @Test public void aVisibleFeedKeepsItsWidgetHostWhenActivityLosesFocus() {
        controller.pause();
        assertSame(activity,ReflectionHelpers.getStaticField(MinusOneActivity.class,"listeningActivity"));
        controller.resume();
    }
    @Test public void lateProviderReplacesPlaceholderAndPreservesSavedPlacement() {
        var prefs=MinusOneSettings.preferences(activity);
        prefs.edit().putString("widgets","78").putString("widget_slots","78,1,2,2,2").commit();
        controller.pause().resume();
        Map<Integer,android.view.View> views=ReflectionHelpers.getField(activity,"widgetViews");
        assertFalse(views.get(78) instanceof ResizableWidgetFrame);
        Shadows.shadowOf(manager).addBoundWidget(78,info);
        AppWidgetHost host=ReflectionHelpers.getField(activity,"host");
        ReflectionHelpers.callInstanceMethod(host,"onProvidersChanged");
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertTrue(views.get(78) instanceof ResizableWidgetFrame);
        assertEquals("78,1,2,2,2",prefs.getString("widget_slots",""));
    }
}
