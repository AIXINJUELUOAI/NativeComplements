package dev.local.sunwindowdemo;

import android.app.*;
import android.content.*;
import android.os.*;
import android.service.notification.StatusBarNotification;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.LinearLayout;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;
import java.util.LinkedHashMap;
import java.util.List;
import static org.junit.Assert.*;
import static org.robolectric.util.ReflectionHelpers.ClassParameter.from;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class ContactSwitchBarTest {
    @Test public void packageRemovalInvalidatesAnInFlightCacheRestore(){
        var host=org.robolectric.util.ReflectionHelpers.callConstructor(SystemUiHost.class,
            org.robolectric.util.ReflectionHelpers.ClassParameter.from(Context.class,context.createDisplayContext(
                context.getSystemService(android.hardware.display.DisplayManager.class).getDisplay(0))));
        var bar=new ContactSwitchBar(host);
        try{
            org.robolectric.util.ReflectionHelpers.setField(bar,"cacheGeneration",7);
            org.robolectric.util.ReflectionHelpers.setField(bar,"cacheSetting",Boolean.TRUE);
            bar.packageRemoved("com.tencent.mobileqq");
            assertTrue(org.robolectric.util.ReflectionHelpers.<Integer>getField(bar,"cacheGeneration")>7);
            assertFalse(org.robolectric.util.ReflectionHelpers.<Boolean>getField(bar,"cacheLoaded"));
        }finally{bar.close();}
    }
    private ContactSwitchBar recoveryBar(){
        var host=org.robolectric.util.ReflectionHelpers.callConstructor(SystemUiHost.class,
            org.robolectric.util.ReflectionHelpers.ClassParameter.from(Context.class,context.createDisplayContext(
                context.getSystemService(android.hardware.display.DisplayManager.class).getDisplay(0))));
        var config=new dev.local.sunwindowdemo.Config(host);
        config.prefs.edit().putBoolean("enabled",true).putBoolean("contactSwitch",true).commit();
        org.robolectric.util.ReflectionHelpers.setField(host,"config",config);
        var bar=new ContactSwitchBar(host);
        org.robolectric.util.ReflectionHelpers.setField(bar,"cacheSetting",Boolean.TRUE);
        org.robolectric.util.ReflectionHelpers.setField(bar,"seeded",true);
        return bar;
    }
    private java.util.Map<String,ContactSwitchBar.Chat> chats(ContactSwitchBar bar){
        return org.robolectric.util.ReflectionHelpers.getField(bar,"chats");
    }
    private ContactSwitchBar.Chat cached(String shortcut,boolean available){
        return new ContactSwitchBar.Chat("cached:0","com.tencent.mm",shortcut,"Alice",null,android.os.Process.myUid(),null,null,available);
    }
    private void scheduleRecovery(ContactSwitchBar bar){
        org.robolectric.util.ReflectionHelpers.callInstanceMethod(bar,"scheduleRevalidation");
    }
    private void bindItem(ContactSwitchBar bar,View item,ContactSwitchBar.Chat chat,boolean portrait){
        ReflectionHelpers.callInstanceMethod(bar,"bindItem",from(View.class,item),from(ContactSwitchBar.Chat.class,chat),from(boolean.class,portrait));
    }
    private void installContactInput(ContactSwitchBar bar,LinearLayout row,ContactSwitchBar.Chat... entries){
        SystemUiHost host=ReflectionHelpers.getField(bar,"host");
        ReflectionHelpers.setField(host,"settingsReady",true);
        Shadows.shadowOf(host.getSystemService(PowerManager.class)).setIsInteractive(true);
        Shadows.shadowOf(host.getSystemService(KeyguardManager.class)).setKeyguardLocked(false);
        assertEquals("host block mask",0,host.contactSwitchBlockMask());
        assertTrue(host.contactSwitchInteractive());
        String token=Wire.token();
        Intent frame=new Intent().putExtra("protocol",Wire.PROTOCOL).putExtra("state","active").putExtra("frame","normal")
            .putExtra("presented",true).putExtra("token",token).putExtra("taskId",42).putExtra("package","com.tencent.mm")
            .putExtra("contactsProgress",1f);
        ReflectionHelpers.setField(bar,"frame",frame);
        ReflectionHelpers.setField(bar,"received",SystemClock.elapsedRealtime());
        ReflectionHelpers.setField(bar,"view",row);
        ReflectionHelpers.setField(bar,"rendered",List.of(entries));
        ReflectionHelpers.setField(bar,"renderedToken",token);
        ReflectionHelpers.setField(bar,"renderedTask",42);
        ReflectionHelpers.setField(bar,"sourceWidth",200);
        ReflectionHelpers.setField(bar,"sourceHeight",64);
        ReflectionHelpers.setField(bar,"interactive",true);
        ReflectionHelpers.<android.graphics.Rect>getField(bar,"bounds").set(10,20,210,84);
        row.measure(View.MeasureSpec.makeMeasureSpec(200,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(64,View.MeasureSpec.EXACTLY));
        row.layout(0,0,200,64);
    }
    private void touch(ContactSwitchBar bar,long down,int action,float x,float y){
        var screen=MotionEvent.obtain(down,down,action,x,y,0);
        try{bar.dispatchTouch(screen);}finally{screen.recycle();}
    }
    @Test public void portraitSwipeRemovesOnlyItsContactAndRejectsOldNativeAndCacheReplays(){
        var bar=recoveryBar();
        try{
            long now=System.currentTimeMillis();
            var first=notice(message(),1,now-1);
            bar.notification(first);
            var alice=chats(bar).get(first.getKey());
            var bob=new ContactSwitchBar.Chat("cached:1",alice.pkg(),null,"Bob",null,alice.uid(),null,null,false);
            chats(bar).put(bob.key(),bob);
            var actions=new java.util.ArrayList<Integer>();
            var row=new LinearLayout(context);
            row.addView(new View(context){
                @Override public boolean onTouchEvent(MotionEvent event){actions.add(event.getActionMasked());return true;}
            },new LinearLayout.LayoutParams(100,64));
            row.addView(new View(context),new LinearLayout.LayoutParams(100,64));
            installContactInput(bar,row,alice,bob);
            int distance=ReflectionHelpers.getField(bar,"dismissDistance");
            long down=SystemClock.uptimeMillis();
            touch(bar,down,MotionEvent.ACTION_DOWN,30,30);
            touch(bar,down,MotionEvent.ACTION_MOVE,30+distance,30);
            touch(bar,down,MotionEvent.ACTION_UP,30+distance,30+distance+1);
            assertEquals(List.of(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_CANCEL),actions);
            assertSame(alice,chats(bar).get(alice.key()));
            var main=Shadows.shadowOf(Looper.getMainLooper());
            var settle=java.time.Duration.ofMillis(250);
            var selected=row.getChildAt(0);
            actions.clear();
            touch(bar,down,MotionEvent.ACTION_DOWN,30,30);
            touch(bar,down,MotionEvent.ACTION_MOVE,30,30+distance+1);
            assertEquals(Math.min(64,distance+1),selected.getTranslationY(),.001f);
            assertEquals(0,row.getChildAt(1).getTranslationY(),.001f);
            touch(bar,down,MotionEvent.ACTION_CANCEL,30,30+distance+1);
            main.idleFor(settle);
            assertEquals(0,selected.getTranslationY(),.001f);
            assertEquals(List.of(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_CANCEL),actions);
            assertSame(alice,chats(bar).get(alice.key()));
            actions.clear();
            int shortDrag=distance-1;
            touch(bar,down,MotionEvent.ACTION_DOWN,30,30);
            touch(bar,down,MotionEvent.ACTION_MOVE,30,30+shortDrag);
            assertTrue(selected.getTranslationY()>0);
            touch(bar,down,MotionEvent.ACTION_UP,30,30+shortDrag);
            main.idleFor(settle);
            assertEquals(0,selected.getTranslationY(),.001f);
            assertSame(alice,chats(bar).get(alice.key()));
            actions.clear();
            touch(bar,down,MotionEvent.ACTION_DOWN,30,30);
            touch(bar,down,MotionEvent.ACTION_UP,30,30+distance+1);
            assertEquals(List.of(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_CANCEL),actions);
            if(android.animation.ValueAnimator.areAnimatorsEnabled())assertSame(alice,chats(bar).get(alice.key()));
            main.idleFor(settle);
            assertTrue("successfully removed item must not jump back",selected.getTranslationY()>0);
            assertEquals(List.of(bob),List.copyOf(chats(bar).values()));
            bar.notification(first);
            bar.notification(notice(message(),2,now-2));
            var old=cached(null,false);
            var restored=new LinkedHashMap<>(java.util.Map.of(old.key(),old));
            ReflectionHelpers.callInstanceMethod(bar,"mergeRestored",from(LinkedHashMap.class,restored));
            assertEquals(List.of(bob),List.copyOf(chats(bar).values()));
            bar.notification(notice(message(),1,System.currentTimeMillis()+1));
            assertEquals(2,chats(bar).size());
            var fresh=chats(bar).get(alice.key());assertNotNull(fresh);
            bar.notification(first);
            assertEquals(2,chats(bar).size());assertSame(fresh,chats(bar).get(alice.key()));
        }finally{bar.close();}
    }
    @Test public void dismissRetainsTheSameRowAndRemainingViewsUntilTheLastContact(){
        var bar=recoveryBar();
        try{
            Context themed=ReflectionHelpers.getField(bar,"context");
            float density=themed.getResources().getDisplayMetrics().density;
            int width=Math.round(240*density),height=Math.round(64*density);
            int night=themed.getResources().getConfiguration().uiMode&android.content.res.Configuration.UI_MODE_NIGHT_MASK;
            var row=new LinearLayout(context);row.setGravity(android.view.Gravity.CENTER);
            var background=new android.graphics.drawable.ColorDrawable();row.setBackground(background);
            var all=new java.util.ArrayList<ContactSwitchBar.Chat>();
            for(int i=0;i<5;i++){
                var chat=new ContactSwitchBar.Chat("key-"+i,"com.tencent.mm","id-"+i,"Contact "+i,null,android.os.Process.myUid(),null,null,false);
                all.add(chat);chats(bar).put(chat.key(),chat);
            }
            var displayed=List.of(all.get(4),all.get(3),all.get(2),all.get(1));
            ReflectionHelpers.callInstanceMethod(bar,"updateItems",from(LinearLayout.class,row),from(List.class,displayed),
                from(boolean.class,false),from(int.class,night),from(int.class,width),from(int.class,height));
            installContactInput(bar,row,displayed.toArray(ContactSwitchBar.Chat[]::new));
            Intent frame=ReflectionHelpers.getField(bar,"frame");
            frame.putExtra("logicalW",width).putExtra("logicalH",height).putExtra("normalScale",1f)
                .putExtra("x",0f).putExtra("y",0f).putExtra("width",(float)width).putExtra("height",(float)height);
            ReflectionHelpers.setField(bar,"sourceWidth",width);ReflectionHelpers.setField(bar,"sourceHeight",height);
            ReflectionHelpers.setField(bar,"renderedNight",night);ReflectionHelpers.setField(bar,"surfaceShown",true);
            ReflectionHelpers.setField(bar,"spaceToken",frame.getStringExtra("token"));ReflectionHelpers.setField(bar,"spaceTask",42);
            float space=Math.round(ContactLayout.SPACE_DP*density);ReflectionHelpers.setField(bar,"requestedSpace",space);
            var first=row.getChildAt(0);var removed=row.getChildAt(1);var survivor=row.getChildAt(2);
            assertTrue(removed.performAccessibilityAction(AccessibilityNodeInfo.ACTION_DISMISS,null));
            assertSame(row,ReflectionHelpers.getField(bar,"view"));assertSame(background,row.getBackground());
            assertTrue(ReflectionHelpers.getField(bar,"surfaceShown"));
            assertEquals(space,ReflectionHelpers.<Float>getField(bar,"requestedSpace"),0);
            assertSame(first,row.getChildAt(0));assertSame(survivor,row.getChildAt(1));assertNull(removed.getParent());
            assertEquals("Contact 0",row.getChildAt(3).getContentDescription());
            while(!chats(bar).isEmpty()){
                assertTrue(row.getChildAt(0).performAccessibilityAction(AccessibilityNodeInfo.ACTION_DISMISS,null));
                if(!chats(bar).isEmpty())assertSame(row,ReflectionHelpers.getField(bar,"view"));
            }
            assertNull(ReflectionHelpers.getField(bar,"view"));assertEquals(0,ReflectionHelpers.<Float>getField(bar,"requestedSpace"),0);
        }finally{bar.close();}
    }
    @Test public void placeholderCanBeDismissedByAccessibilityOnlyForTheCurrentPortraitLease(){
        var bar=recoveryBar();
        try{
            var old=cached(null,false);chats(bar).put(old.key(),old);
            var row=new LinearLayout(context);var item=new View(context);row.addView(item,new LinearLayout.LayoutParams(100,64));
            installContactInput(bar,row,old);bindItem(bar,item,old,true);
            assertFalse(item.isClickable());assertTrue(item.createAccessibilityNodeInfo().isDismissable());
            int action=AccessibilityNodeInfo.ACTION_DISMISS;
            row.setOrientation(LinearLayout.VERTICAL);
            assertFalse(item.performAccessibilityAction(action,null));
            row.setOrientation(LinearLayout.HORIZONTAL);
            Intent frame=ReflectionHelpers.getField(bar,"frame");
            frame.putExtra("contactsIme",true);assertFalse(item.performAccessibilityAction(action,null));
            frame.putExtra("contactsIme",false);
            var host=ReflectionHelpers.<SystemUiHost>getField(bar,"host");
            ReflectionHelpers.setField(host,"screenshotVisible",true);assertFalse(item.performAccessibilityAction(action,null));
            ReflectionHelpers.setField(host,"screenshotVisible",false);
            String token=frame.getStringExtra("token");
            frame.putExtra("token",Wire.token());assertFalse(item.performAccessibilityAction(action,null));
            frame.putExtra("token",token);
            assertTrue(item.performAccessibilityAction(action,null));assertTrue(chats(bar).isEmpty());
        }finally{bar.close();}
    }
    @Test public void metadataWithoutAnEntryRemainsVisibleButCanRecoverWithANewMessage(){
        var bar=recoveryBar();
        try{
            var old=cached(null,false);chats(bar).put(old.key(),old);
            assertFalse(old.canOpen());assertFalse(old.canRequestOpen());
            org.robolectric.util.ReflectionHelpers.callInstanceMethod(bar,"publishPackages");
            assertEquals(1,bar.cachedPackages());
            bar.notification(notice(message()));
            assertEquals(1,chats(bar).size());
            var live=chats(bar).values().iterator().next();
            assertNotNull(live.pending());assertTrue(live.canOpen());assertEquals(1,bar.cachedPackages());
            assertTrue(bar.applyRevalidation(0,java.util.Map.of(old,false)));
            assertSame(live,chats(bar).values().iterator().next());
        }finally{bar.close();}
    }
    @Test public void aLaterPublishedShortcutRestoresAvailabilityWithoutResolvingIntents(){
        var bar=recoveryBar();
        try{
            var old=cached("alice",false);chats(bar).put(old.key(),old);
            var item=new View(context);
            bindItem(bar,item,old,true);
            assertFalse(old.canOpen());assertTrue(item.isEnabled());assertTrue(item.hasOnClickListeners());
            assertTrue(bar.applyRevalidation(0,java.util.Map.of(old,false)));
            assertSame(old,chats(bar).get(old.key()));
            assertTrue(bar.applyRevalidation(0,java.util.Map.of(old,true)));
            var restored=chats(bar).get(old.key());
            assertTrue(restored.canOpen());assertNull(restored.pending());
            assertEquals("alice",restored.conversation());
        }finally{bar.close();}
    }
    @Test public void revalidationIsBoundedAndDoesNotPollLegacyMetadata(){
        var bar=recoveryBar();
        try{
            org.robolectric.util.ReflectionHelpers.setField(bar,"cacheLoaded",true);
            Handler main=org.robolectric.util.ReflectionHelpers.getField(bar,"main");
            Runnable retry=org.robolectric.util.ReflectionHelpers.getField(bar,"revalidateCache");
            chats(bar).put("cached:0",cached(null,false));scheduleRecovery(bar);assertFalse(main.hasCallbacks(retry));
            chats(bar).put("cached:0",cached("alice",false));scheduleRecovery(bar);assertTrue(main.hasCallbacks(retry));
            org.robolectric.util.ReflectionHelpers.setField(bar,"revalidationRound",3);
            scheduleRecovery(bar);assertFalse(main.hasCallbacks(retry));
        }finally{org.robolectric.util.ReflectionHelpers.setField(bar,"cacheLoaded",false);bar.close();}
    }
    @Test public void disablingCancelsRecoveryEvenBeforeCredentialUnlock(){
        var bar=recoveryBar();
        try{
            SystemUiHost host=org.robolectric.util.ReflectionHelpers.getField(bar,"host");
            org.robolectric.util.ReflectionHelpers.setField(host,"settingsReady",true);
            org.robolectric.util.ReflectionHelpers.setField(bar,"cacheLoaded",true);
            var old=cached("alice",false);chats(bar).put(old.key(),old);scheduleRecovery(bar);
            Handler main=org.robolectric.util.ReflectionHelpers.getField(bar,"main");
            Runnable retry=org.robolectric.util.ReflectionHelpers.getField(bar,"revalidateCache");
            Shadows.shadowOf(context.getSystemService(UserManager.class)).setUserUnlocked(false);
            dev.local.sunwindowdemo.Config config=org.robolectric.util.ReflectionHelpers.getField(host,"config");
            config.prefs.edit().putBoolean("contactSwitch",false).commit();bar.refresh();
            assertFalse(main.hasCallbacks(retry));assertTrue(chats(bar).isEmpty());
            assertFalse(bar.applyRevalidation(0,java.util.Map.of(old,true)));
        }finally{Shadows.shadowOf(context.getSystemService(UserManager.class)).setUserUnlocked(true);bar.close();}
    }
    @Test public void packageRemovalAndCloseCancelRetriesAndRejectOldGeneration(){
        var bar=recoveryBar();
        var old=cached("alice",false);
        try{
            org.robolectric.util.ReflectionHelpers.setField(bar,"cacheLoaded",true);
            chats(bar).put(old.key(),old);scheduleRecovery(bar);
            Handler main=org.robolectric.util.ReflectionHelpers.getField(bar,"main");
            Runnable retry=org.robolectric.util.ReflectionHelpers.getField(bar,"revalidateCache");
            assertTrue(main.hasCallbacks(retry));
            bar.packageRemoved(old.pkg());assertFalse(main.hasCallbacks(retry));
            assertFalse(bar.applyRevalidation(0,java.util.Map.of(old,true)));assertTrue(chats(bar).isEmpty());
        }finally{bar.close();}
        assertFalse(bar.applyRevalidation(1,java.util.Map.of(old,true)));
    }
    @Test public void legacyNotificationIdsDoNotCreateDuplicateConversations(){
        assertTrue(ContactSwitchBar.sameConversation(null,"Alice",null,"Alice"));
        assertTrue(ContactSwitchBar.sameConversation("id","Alice",null,"Alice"));
        assertTrue(ContactSwitchBar.sameConversation("id","Alice","id","Alice updated"));
        assertFalse(ContactSwitchBar.sameConversation("first","Alice","second","Alice"));
    }
    private final Context context=RuntimeEnvironment.getApplication();
    private PendingIntent entry(){
        var pi=PendingIntent.getActivity(context,42,new Intent(context,MainActivity.class),PendingIntent.FLAG_IMMUTABLE);
        Shadows.shadowOf(pi).setCreatorPackage("com.tencent.mm");Shadows.shadowOf(pi).setCreatorUid(android.os.Process.myUid());return pi;
    }
    private Notification message(){return new Notification.Builder(context,"test").setContentTitle("Alice").setCategory(Notification.CATEGORY_MESSAGE).setContentIntent(entry()).build();}
    private StatusBarNotification notice(Notification n){return notice(n,1,0);}
    private StatusBarNotification notice(Notification n,int id,long posted){
        return new StatusBarNotification("com.tencent.mm","com.tencent.mm",id,"chat",android.os.Process.myUid(),0,0,n,android.os.Process.myUserHandle(),posted);
    }
    @Test public void requiresAnIdentifiedMessageAndOriginalActivityEntry(){
        var n=message();assertTrue(ContactSwitchBar.eligible(notice(n)));
        n.category=null;assertFalse(ContactSwitchBar.eligible(notice(n)));
        n=new Notification.Builder(context,"test").setContentTitle("Alice").setShortcutId("alice").setContentIntent(entry()).build();
        assertTrue(ContactSwitchBar.eligible(notice(n)));
        n.extras.putCharSequence(Notification.EXTRA_TITLE,null);assertFalse(ContactSwitchBar.eligible(notice(n)));
        n=message();n.flags|=Notification.FLAG_GROUP_SUMMARY;assertFalse(ContactSwitchBar.eligible(notice(n)));
        n=message();n.fullScreenIntent=entry();assertFalse(ContactSwitchBar.eligible(notice(n)));
        n=message();n.category=Notification.CATEGORY_CALL;assertFalse(ContactSwitchBar.eligible(notice(n)));
    }
    @Test public void legacyAvatarNotificationUsesGroupTitleAndNormalizesUnreadSuffix(){
        var icon=android.graphics.drawable.Icon.createWithBitmap(android.graphics.Bitmap.createBitmap(2,2,android.graphics.Bitmap.Config.ARGB_8888));
        var n=new Notification.Builder(context,"test").setContentTitle("Alice (3条新消息)").setLargeIcon(icon).setContentIntent(entry()).build();
        assertTrue(ContactSwitchBar.eligible(notice(n)));assertEquals("Alice",ContactSwitchBar.conversationName(n));
        n.extras.putCharSequence("android.conversationTitle","研发群（2条消息）");
        assertEquals("研发群",ContactSwitchBar.conversationName(n));assertNotNull(ContactSwitchBar.conversationAvatar(n));
        n.extras.putCharSequence("android.conversationTitle","微信支付");assertFalse(ContactSwitchBar.eligible(notice(n)));
        n.extras.remove("android.conversationTitle");n.extras.putCharSequence(Notification.EXTRA_TITLE,"微信");assertFalse(ContactSwitchBar.eligible(notice(n)));
        n.extras.putCharSequence(Notification.EXTRA_TITLE,"Windows登录提醒");assertFalse(ContactSwitchBar.eligible(notice(n)));
    }
    @Test public void rejectsForeignCreatorsUsersAndNonActivityIntents(){
        var n=message();Shadows.shadowOf(n.contentIntent).setCreatorPackage("example.other");assertFalse(ContactSwitchBar.eligible(notice(n)));
        n=message();Shadows.shadowOf(n.contentIntent).setCreatorUid(android.os.Process.myUid()+1);assertFalse(ContactSwitchBar.eligible(notice(n)));
        n=message();assertFalse(ContactSwitchBar.eligible(new StatusBarNotification("com.tencent.mm","com.tencent.mm",1,"chat",android.os.Process.myUid(),0,0,n,UserHandle.getUserHandleForUid(1000000),0)));
        n=message();n.contentIntent=PendingIntent.getBroadcast(context,43,new Intent("example.REPLY"),PendingIntent.FLAG_IMMUTABLE);assertFalse(ContactSwitchBar.eligible(notice(n)));
    }
    @Test public void canceledLiveEntryWithoutAShortcutKeepsItsRowButDoesNotRelaunch(){
        var bar=recoveryBar();
        try{
            var notification=notice(message());bar.notification(notification);
            var live=chats(bar).get(notification.getKey());
            var row=new LinearLayout(context);installContactInput(bar,row,live);
            ReflectionHelpers.setField(bar,"lastClick",SystemClock.elapsedRealtime()-500);
            var system=Shadows.shadowOf(RuntimeEnvironment.getApplication());
            system.clearBroadcastIntents();
            ReflectionHelpers.callInstanceMethod(bar,"open",from(ContactSwitchBar.Chat.class,live));
            var request=system.getBroadcastIntents().stream().filter(i->i.hasExtra("contactToken")).findFirst().orElseThrow();
            assertSame(live.pending(),request.getParcelableExtra("shortcutLaunch",PendingIntent.class));
            var canceled=new Bundle();canceled.putLong("contactRetryAfter",2);
            request.getParcelableExtra("openReply",ResultReceiver.class).send(0,canceled);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            var inactive=chats(bar).get(live.key());
            assertEquals(live.name(),inactive.name());assertNull(inactive.pending());assertFalse(inactive.canRequestOpen());
            assertEquals(1,system.getBroadcastIntents().stream().filter(i->i.hasExtra("contactToken")).count());
        }finally{bar.close();}
    }
    @Test public void onlyAnExplicitUndispatchedCancellationCanTryTheSameChatShortcut(){
        var canceled=new Bundle();canceled.putLong("contactRetryAfter",5);
        assertTrue(ContactSwitchBar.contactSendCanceled(0,canceled));
        assertFalse(ContactSwitchBar.contactSendCanceled(1,canceled));
        assertFalse(ContactSwitchBar.contactSendCanceled(0,null));
        assertFalse(ContactSwitchBar.contactSendCanceled(0,new Bundle()));
        for(String unsafe:new String[]{"dispatched","superseded"}){
            var later=new Bundle(canceled);later.putBoolean(unsafe,true);
            assertFalse(ContactSwitchBar.contactSendCanceled(0,later));
        }
    }
    @Test public void olderBroadcastCannotReplaceContactInputFrame(){
        var bar=recoveryBar();
        try{
            var current=new Intent().putExtra("protocol",Wire.PROTOCOL).putExtra("sequence",2L).putExtra("frame","normal");
            bar.update(current);
            bar.update(new Intent(current).putExtra("sequence",1L).putExtra("frame","mini"));
            bar.update(new Intent(current).putExtra("sequence",3L).putExtra("protocol",0));
            assertEquals("normal",org.robolectric.util.ReflectionHelpers.<Intent>getField(bar,"frame").getStringExtra("frame"));
            bar.update(new Intent(current).putExtra("sequence",3L).putExtra("frame","mini"));
            assertEquals("mini",org.robolectric.util.ReflectionHelpers.<Intent>getField(bar,"frame").getStringExtra("frame"));
        }finally{bar.close();}
    }
    @Test public void normalWindowLeaseRejectsMiniTransitionsAndMalformedFrames(){
        var frame=new Intent().putExtra("protocol",Wire.PROTOCOL).putExtra("state","active").putExtra("frame","normal")
                .putExtra("presented",true).putExtra("token",Wire.token()).putExtra("taskId",42).putExtra("package","com.tencent.mm");
        assertTrue(ContactSwitchBar.normalFrame(frame));
        for(String flag:new String[]{"transitioning","fullTransition","inputPending"})assertFalse(ContactSwitchBar.normalFrame(new Intent(frame).putExtra(flag,true)));
        assertFalse(ContactSwitchBar.normalFrame(new Intent(frame).putExtra("frame","mini")));
        assertFalse(ContactSwitchBar.normalFrame(new Intent(frame).putExtra("presented",false)));
        assertFalse(ContactSwitchBar.normalFrame(new Intent(frame).putExtra("protocol",0)));
        assertFalse(ContactSwitchBar.normalFrame(new Intent(frame).putExtra("token","bad")));
        assertFalse(ContactSwitchBar.normalFrame(new Intent(frame).putExtra("package","example.other")));
    }
    @Test public void companionCanFollowTransitionWithoutBecomingInteractive(){
        Intent frame=new Intent().putExtra("protocol",Wire.PROTOCOL).putExtra("state","active").putExtra("frame","normal")
            .putExtra("presented",false).putExtra("transitioning",true).putExtra("inputPending",true)
            .putExtra("token",Wire.token()).putExtra("taskId",42).putExtra("package","com.tencent.mm")
            .putExtra("companionVisible",true).putExtra("transitionHandle",true);
        assertTrue(ContactSwitchBar.displayFrame(frame));assertFalse(ContactSwitchBar.normalFrame(frame));
        frame.putExtra("frame","mini");assertTrue(ContactSwitchBar.displayFrame(frame));
        frame.putExtra("transitioning",false);assertFalse(ContactSwitchBar.displayFrame(frame));
        frame.putExtra("frame","normal").putExtra("companionVisible",false);assertFalse(ContactSwitchBar.displayFrame(frame));
        frame.putExtra("companionVisible",true).putExtra("token","bad");assertFalse(ContactSwitchBar.displayFrame(frame));
    }
    @Test public void preferenceDefaultsOffAndPersistsIndependently()throws Exception{
        var previous=dev.local.sunwindowdemo.Config.hostPreferences;
        try{
            dev.local.sunwindowdemo.Config.hostPreferences=null;
            var store=new WindowPreferenceStore(context);store.getPreferences().edit().clear().commit();
            assertFalse(store.read().getContactSwitch());
            store.getClass().getMethod("boolean",String.class,boolean.class).invoke(store,"contactSwitch",true);
            assertTrue(store.read().getContactSwitch());
            store.getClass().getMethod("boolean",String.class,boolean.class).invoke(store,"contactSwitch",false);
            assertFalse(store.read().getContactSwitch());
        }finally{dev.local.sunwindowdemo.Config.hostPreferences=previous;}
    }
    @Test public void physicalStatusBoundsAreNotScaledTwice(){
        var frame=new Intent().putExtra("x",100f).putExtra("y",50f).putExtra("width",400f).putExtra("height",600f).putExtra("scale",.5f);
        var screen=new android.graphics.Rect(0,0,1000,2000);
        assertEquals(new android.graphics.Rect(200,662,400,726),ContactSwitchBar.cardBounds(frame,200,64,12,screen,28));
        frame.putExtra("x",-150f);assertEquals(0,ContactSwitchBar.cardBounds(frame,200,64,12,screen,28).left);
        frame.putExtra("x",950f);assertEquals(800,ContactSwitchBar.cardBounds(frame,200,64,12,screen,28).left);
        frame.putExtra("y",1900f);assertNull(ContactSwitchBar.cardBounds(frame,200,64,12,screen,28));
        frame.putExtra("height",Float.NaN);assertNull(ContactSwitchBar.cardBounds(frame,200,64,12,screen,28));
    }
    @Test public void contactsUseSameTrustedBoundedOverlayAsWindowControls(){
        var bounds=new android.graphics.Rect(20,30,220,94);
        var p=ContactSwitchBar.windowParams(bounds);
        assertEquals(200,p.width);assertEquals(64,p.height);assertEquals(20,p.x);assertEquals(30,p.y);
        assertEquals(android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,p.type);
        assertTrue((p.flags&android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)!=0);
        assertTrue((p.flags&android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)!=0);
        assertTrue((p.flags&android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN)!=0);
        assertEquals(android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS,p.layoutInDisplayCutoutMode);
        assertEquals(0,p.getFitInsetsTypes());assertEquals(0,p.windowAnimations);
        int trusted=org.robolectric.util.ReflectionHelpers.getStaticField(android.view.WindowManager.LayoutParams.class,"PRIVATE_FLAG_TRUSTED_OVERLAY");
        int flags=org.robolectric.util.ReflectionHelpers.getField(p,"privateFlags");assertTrue((flags&trusted)!=0);
        assertEquals("NativeComplements-contacts",p.getTitle());
    }
    @Test public void landscapeContactTouchBoundsFollowEitherSide(){
        var frame=new Intent().putExtra("x",120f).putExtra("y",40f).putExtra("width",400f).putExtra("height",600f);
        var screen=new android.graphics.Rect(0,0,1200,700);
        int gap=ContactLayout.SIDE_GAP_DP;
        assertEquals(new android.graphics.Rect(530,40,594,640),ContactSwitchBar.sideCardBounds(frame,64,600,gap,screen,false));
        assertEquals(new android.graphics.Rect(46,40,110,640),ContactSwitchBar.sideCardBounds(frame,64,600,gap,screen,true));
        frame.putExtra("x",1100f);assertNull(ContactSwitchBar.sideCardBounds(frame,64,256,gap,screen,false));
        frame.putExtra("x",30f);assertNull(ContactSwitchBar.sideCardBounds(frame,64,256,gap,screen,true));
        frame.putExtra("x",Float.NaN);assertNull(ContactSwitchBar.sideCardBounds(frame,64,256,gap,screen,true));
    }

    @Test public void contentAndContactsUseTheSameWindowScale(){
        Intent frame=new Intent().putExtra("logicalW",1000).putExtra("normalScale",.8f);
        assertEquals(.5f,ContactSwitchBar.windowScale(frame,new Intent().putExtra("width",400f)),.001f);
        assertEquals(1.25f,ContactSwitchBar.windowScale(frame,new Intent().putExtra("width",1000f)),.001f);
        assertEquals(1,ContactSwitchBar.windowScale(frame,new Intent().putExtra("width",Float.NaN)),.001f);
    }

}
