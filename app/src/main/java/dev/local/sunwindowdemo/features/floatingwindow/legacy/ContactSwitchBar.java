package dev.local.sunwindowdemo;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.os.*;
import android.service.notification.StatusBarNotification;
import android.view.*;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.*;
import androidx.core.view.OneShotPreDrawListener;
import java.util.*;
import java.util.concurrent.Executors;

/** Recent notification conversations, attached only to a live normal-window lease. */
final class ContactSwitchBar {
    static final String TITLE="NativeComplements-contacts";
    record Chat(String key,String pkg,String conversation,String name,PendingIntent pending,int uid,Drawable avatar,byte[] thumbnail,boolean published) {
        ContactCache.Entry cached(){return new ContactCache.Entry(pkg,uid,conversation,name,thumbnail);}
        boolean canOpen(){return pending!=null||published;}
        // A previous metadata query is not a verdict on the next user-initiated resolution.
        boolean canRequestOpen(){return pending!=null||conversation!=null;}
        Chat withPublishedShortcut(){return new Chat(key,pkg,conversation,name,null,uid,avatar,thumbnail,true);}
    }
    private record Dismissed(String pkg,int uid,String conversation,String name) {
        boolean matches(Chat chat){return uid==chat.uid&&pkg.equals(chat.pkg)&&sameConversation(conversation,name,chat.conversation,chat.name);}
    }
    private static final class Swipe {
        final Chat chat;
        final View item;
        final long downTime;
        final float x,y,alpha;
        boolean dragged,downward,removing;
        ValueAnimator animation;
        Swipe(Chat chat,View item,MotionEvent down){
            this.chat=chat;this.item=item;alpha=item.getAlpha();downTime=down.getDownTime();x=down.getRawX();y=down.getRawY();
        }
        void reset(){item.setTranslationY(0);item.setAlpha(alpha);}
    }
    private final SystemUiHost host;
    private final Context context;
    private final WindowManager wm;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final java.util.concurrent.ExecutorService worker=Executors.newSingleThreadExecutor(r->new Thread(r,"NcContactIcons"));
    private final LinkedHashMap<String,Chat> chats=new LinkedHashMap<>();
    private final Map<Dismissed,Long> dismissed=new HashMap<>();
    private final ContactCache cache;
    private final int touchSlop,dismissDistance;
    private Swipe swipe;
    private Boolean cacheSetting;
    private int cacheGeneration;
    private boolean cacheLoaded;
    private int revalidationRound;
    private boolean retriedFailedOpen;
    private static final long[] REVALIDATION_DELAYS={1000,3000,10000};
    private final Runnable revalidateCache=this::revalidateCache;
    private final Runnable flushCache=this::writeCache;
    private volatile int packageMask;
    private final Rect bounds=new Rect();
    private Intent frame;
    private long frameSequence,received;
    private String spaceToken;
    private int spaceTask=-1;
    private float requestedSpace;
    private View view;
    private ContactSurface surface;
    private int sourceWidth,sourceHeight,renderedTask=-1;
    private boolean surfaceShown;
    private List<Chat> rendered=List.of();
    private String renderedToken;
    private int renderedNight=-1,itemsRevision;
    private boolean interactive;
    private long lastClick;
    private final Runnable finishCachedOpen=()->openingCached=false;
    private boolean openingCached;
    private int openGeneration;
    private boolean closed,seeded;
    private long lastNoticeLog;
    private String lastState;
    private final Runnable expire=()->{hide();frame=null;};
    ContactSwitchBar(SystemUiHost host){
        this.host=host;context=host.createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,null);
        wm=context.getSystemService(WindowManager.class);cache=new ContactCache(host);
        touchSlop=ViewConfiguration.get(context).getScaledTouchSlop();dismissDistance=Math.max(touchSlop,dp(32));
    }
    static boolean wanted(String pkg){return "com.tencent.mm".equals(pkg)||"com.tencent.mobileqq".equals(pkg);}
    static int packageBit(String pkg){return "com.tencent.mm".equals(pkg)?1:"com.tencent.mobileqq".equals(pkg)?2:0;}
    int cachedPackages(){return host.contactSwitchConfigured()?packageMask:0;}
    private void publishPackages(){
        int mask=0;
        for(Chat chat:chats.values())mask|=packageBit(chat.pkg);
        if(mask!=packageMask){packageMask=mask;Wire.send(host,"STATUS");}
    }
    private void updateCacheSetting(boolean enabled){
        if(closed||!host.contactSettingsReady()||Boolean.valueOf(enabled).equals(cacheSetting)
            ||enabled&&!context.getSystemService(UserManager.class).isUserUnlocked())return;
        cacheSetting=enabled;cacheLoaded=false;int generation=++cacheGeneration;
        main.removeCallbacks(revalidateCache);revalidationRound=0;retriedFailedOpen=false;cancelCachedOpen();
        main.removeCallbacks(flushCache);
        if(!enabled){worker.execute(()->cache.write(List.of()));return;}
        worker.execute(()->{
            var restored=new LinkedHashMap<String,Chat>();
            for(var entry:cache.read()){
                String key="cached:"+restored.size();
                restored.put(key,new Chat(key,entry.pkg(),entry.conversation(),entry.name(),null,
                    entry.uid(),cache.avatar(entry.avatar()),entry.avatar(),cache.published(entry)));
            }
            main.post(()->{
                if(closed||generation!=cacheGeneration||!host.contactSwitchConfigured())return;
                mergeRestored(restored);
                cacheLoaded=true;logRecovery();scheduleRevalidation();scheduleCacheWrite();publishPackages();refresh();
            });
        });
    }
    private void logRecovery(){
        int restored=0,available=0,noShortcut=0;
        for(Chat chat:chats.values())if(chat.pending==null){restored++;if(chat.published)available++;if(chat.conversation==null)noShortcut++;}
        android.util.Log.i("NcContacts","restore count="+restored+" available="+available+" noShortcut="+noShortcut+" retry="+revalidationRound);
    }
    private void scheduleRevalidation(){
        main.removeCallbacks(revalidateCache);
        if(!closed&&cacheLoaded&&Boolean.TRUE.equals(cacheSetting)&&revalidationRound<REVALIDATION_DELAYS.length
            &&chats.values().stream().anyMatch(chat->chat.pending==null&&!chat.published&&chat.conversation!=null))
            main.postDelayed(revalidateCache,REVALIDATION_DELAYS[revalidationRound]);
    }
    private void revalidateCache(){
        if(closed||!Boolean.TRUE.equals(cacheSetting)||!host.contactSwitchConfigured()
            ||!context.getSystemService(UserManager.class).isUserUnlocked()||revalidationRound>=REVALIDATION_DELAYS.length)return;
        int generation=cacheGeneration;revalidationRound++;
        var candidates=chats.values().stream().filter(chat->chat.pending==null&&!chat.published&&chat.conversation!=null).toList();
        if(candidates.isEmpty())return;
        worker.execute(()->{
            var results=new LinkedHashMap<Chat,Boolean>();
            // Query metadata only: resolving several shortcut intents can alias the same PendingIntent.
            for(Chat chat:candidates)results.put(chat,cache.published(chat.cached()));
            main.post(()->{
                if(!host.contactSwitchConfigured()||!applyRevalidation(generation,results))return;
                logRecovery();scheduleRevalidation();publishPackages();refresh();
            });
        });
    }
    boolean applyRevalidation(int generation,Map<Chat,Boolean> results){
        if(closed||generation!=cacheGeneration||!Boolean.TRUE.equals(cacheSetting))return false;
        for(var result:results.entrySet()){
            Chat chat=result.getKey();
            // A new message or icon update owns a newer Chat; never overwrite its live entry.
            if(openingCached||chats.get(chat.key)!=chat||!Boolean.TRUE.equals(result.getValue()))continue;
            chats.put(chat.key,chat.withPublishedShortcut());
        }
        return true;
    }
    private void scheduleCacheWrite(){
        if(!cacheLoaded||!Boolean.TRUE.equals(cacheSetting))return;
        main.removeCallbacks(flushCache);main.postDelayed(flushCache,250);
    }
    private void writeCache(){
        var snapshot=chats.values().stream().map(Chat::cached).toList();
        worker.execute(()->cache.write(snapshot));
    }
    private void trim(){
        while(chats.size()>ContactCache.LIMIT)chats.remove(chats.keySet().iterator().next());
    }
    private static boolean sameIdentity(Chat first,Chat second){
        return first.uid==second.uid&&first.pkg.equals(second.pkg)
            &&sameConversation(first.conversation,first.name,second.conversation,second.name);
    }
    private boolean suppressed(Chat chat,long postTime){
        // The native collection also replays older active notifications (possibly under another key).
        return dismissed.entrySet().stream().anyMatch(row->postTime<=row.getValue()&&row.getKey().matches(chat));
    }
    private void mergeRestored(LinkedHashMap<String,Chat> restored){
        restored.values().removeIf(old->suppressed(old,Long.MIN_VALUE)||chats.values().stream().anyMatch(live->sameIdentity(old,live)));
        restored.putAll(chats);
        chats.clear();chats.putAll(restored);trim();
    }
    void packageRemoved(String pkg){
        if(!wanted(pkg))return;
        dismissed.keySet().removeIf(row->row.pkg.equals(pkg));
        // Invalidate a disk restore already queued for the main thread.
        cacheGeneration++;cacheSetting=null;cacheLoaded=false;
        main.removeCallbacks(revalidateCache);cancelCachedOpen();
        main.removeCallbacks(flushCache);
        chats.values().removeIf(chat->chat.pkg.equals(pkg));
        publishPackages();refresh();
    }
    static boolean eligible(StatusBarNotification notice){
        if(notice==null||!wanted(notice.getPackageName())||!android.os.Process.myUserHandle().equals(notice.getUser())
                ||!notice.getUser().equals(UserHandle.getUserHandleForUid(notice.getUid()))||(notice.getNotification().flags&Notification.FLAG_GROUP_SUMMARY)!=0)return false;
        Notification n=notice.getNotification();if(n.fullScreenIntent!=null||Notification.CATEGORY_CALL.equals(n.category)||Notification.CATEGORY_ALARM.equals(n.category))return false;PendingIntent pi=n.contentIntent;
        if(pi==null||!pi.isActivity()||pi.getCreatorUid()!=notice.getUid()||!notice.getPackageName().equals(pi.getCreatorPackage()))return false;
        String title=conversationName(n);
        if(title==null)return false;
        boolean modern=n.getShortcutId()!=null&&!n.getShortcutId().isBlank()
            ||"android.app.Notification$MessagingStyle".equals(n.extras.getString(Notification.EXTRA_TEMPLATE));
        return modern||Notification.CATEGORY_MESSAGE.equals(n.category)||conversationAvatar(n)!=null;
    }
    static String conversationName(Notification n){
        if(n==null||n.extras==null||(n.flags&(Notification.FLAG_ONGOING_EVENT|Notification.FLAG_FOREGROUND_SERVICE))!=0)return null;
        CharSequence raw=n.extras.getCharSequence("android.conversationTitle");
        if(raw==null||raw.toString().isBlank())raw=n.extras.getCharSequence(Notification.EXTRA_TITLE);
        if(raw==null)return null;
        String name=raw.toString().strip().replaceFirst("\\s*[（(\\[]\\s*\\d+\\s*(?:条(?:新)?消息|条|条未读消息|未读)?\\s*[）)\\]]$", "").strip();
        if(name.isEmpty()||name.length()>160)return null;
        if(Set.of("QQ","微信","WeChat","手机QQ","腾讯QQ","QQ轻聊版","服务通知","系统消息","通知","QQ团队","微信团队","微信支付","QQ支付","支付助手","登录通知","登录提醒","下线通知","离线通知","账号安全","帐号安全","新消息").contains(name))return null;
        if(name.endsWith("登录提醒")||name.endsWith("登录通知")||name.endsWith("下线通知")||name.endsWith("支付通知"))return null;
        if(Notification.CATEGORY_SERVICE.equals(n.category)||Notification.CATEGORY_PROGRESS.equals(n.category)||Notification.CATEGORY_TRANSPORT.equals(n.category))return null;
        return name;
    }
    static Icon conversationAvatar(Notification n){
        Icon icon=n.getLargeIcon();if(icon!=null)return icon;
        Object raw=n.extras==null?null:n.extras.get(Notification.EXTRA_LARGE_ICON);
        if(raw instanceof Icon value)return value;if(raw instanceof Bitmap value)return Icon.createWithBitmap(value);
        var bundles=n.extras==null?null:n.extras.getParcelableArray("android.messages");
        if(bundles!=null){var messages=Notification.MessagingStyle.Message.getMessagesFromBundleArray(bundles);for(int i=messages.size()-1;i>=0;i--){var person=messages.get(i).getSenderPerson();if(person!=null&&person.getIcon()!=null)return person.getIcon();}}
        return n.largeIcon==null?null:Icon.createWithBitmap(n.largeIcon);
    }
    void notification(StatusBarNotification notice){
        if(closed||!host.contactSwitchConfigured())return;
        boolean accepted=eligible(notice);
        if(wanted(notice==null?null:notice.getPackageName())&&SystemClock.elapsedRealtime()-lastNoticeLog>1000){
            lastNoticeLog=SystemClock.elapsedRealtime();Notification n=notice.getNotification();PendingIntent pi=n.contentIntent;
            // Fixed booleans only: no sender, title, body, package strings or PendingIntent contents.
            android.util.Log.i("NcContacts","notice accepted="+(accepted?1:0)+" activity="+(pi!=null&&pi.isActivity()?1:0)
                +" creator="+(pi!=null&&pi.getCreatorUid()==notice.getUid()&&notice.getPackageName().equals(pi.getCreatorPackage())?1:0)
                +" shortcut="+(n.getShortcutId()!=null?1:0)+" message="+(Notification.CATEGORY_MESSAGE.equals(n.category)?1:0)
                +" summary="+((n.flags&Notification.FLAG_GROUP_SUMMARY)!=0?1:0));
        }
        if(!accepted)return;
        Notification n=notice.getNotification();String key=notice.getKey();
        String name=conversationName(n);
        String conversation=n.getShortcutId();
        if(conversation!=null&&conversation.isBlank())conversation=null;
        var incoming=new Chat(key,notice.getPackageName(),conversation,name,n.contentIntent,notice.getUid(),null,null,false);
        if(suppressed(incoming,notice.getPostTime()))return;
        Chat previous=chats.values().stream().filter(old->sameIdentity(old,incoming)).findFirst().orElse(null);
        var chat=previous==null?incoming:new Chat(key,incoming.pkg,conversation,name,n.contentIntent,incoming.uid,previous.avatar,previous.thumbnail,false);
        chats.values().removeIf(old->sameIdentity(old,chat));
        chats.remove(key);
        chats.put(key,chat);trim();scheduleCacheWrite();
        publishPackages();
        refresh();
        Icon avatar=conversationAvatar(n);
        if(avatar!=null)worker.execute(()->{
            Drawable image=null;try{if(avatar!=null)image=avatar.loadDrawable(context);}catch(RuntimeException ignored){}
            Drawable loaded=image;
            byte[] thumbnail=ContactCache.thumbnail(loaded);
            main.post(()->{
                if(closed||loaded==null||chats.get(key)!=chat)return;
                chats.put(key,new Chat(chat.key,chat.pkg,chat.conversation,chat.name,chat.pending,chat.uid,loaded,thumbnail,false));
                scheduleCacheWrite();refresh();
            });
        });
    }
    static boolean sameConversation(String shortcut,String name,String otherShortcut,String otherName){
        if(shortcut!=null&&otherShortcut!=null)return shortcut.equals(otherShortcut);
        return name.equals(otherName);
    }
    void removed(StatusBarNotification notice){ /* A cleared notification may retain a valid conversation PendingIntent. */ }
    void update(Intent status){
        // Match WindowControls: Binder updates can arrive before an older STATUS broadcast.
        long sequence=status.getLongExtra("sequence",0);
        if(status.getIntExtra("protocol",0)!=Wire.PROTOCOL||sequence<=frameSequence)return;
        frameSequence=sequence;
        frame=new Intent(status);received=SystemClock.elapsedRealtime();
        main.removeCallbacks(expire);main.postDelayed(expire,1500);refresh();
    }
    private boolean current(){
        return host.contactSwitchInteractive()&&frame!=null&&SystemClock.elapsedRealtime()-received>=0&&SystemClock.elapsedRealtime()-received<1500
            &&normalFrame(frame)&&!frame.getBooleanExtra("contactsIme",false)&&frame.getFloatExtra("contactsProgress",0)>=.999f;
    }
    static boolean normalFrame(Intent frame){return frameBlockMask(frame)==0;}
    static boolean displayFrame(Intent frame){
        if(frame==null||!frame.hasExtra("companionVisible"))return normalFrame(frame);
        int blocked=frameBlockMask(frame)&~(8|16|32|64|128);
        return blocked==0&&frame.getBooleanExtra("companionVisible",false)
            &&("normal".equals(frame.getStringExtra("frame"))
                ||frame.getBooleanExtra("transitioning",false)&&frame.getBooleanExtra("transitionHandle",false));
    }
    private static int frameBlockMask(Intent frame){
        if(frame==null)return 1;
        return (frame.getIntExtra("protocol",0)!=Wire.PROTOCOL?2:0)|(!"active".equals(frame.getStringExtra("state"))?4:0)
            |(!"normal".equals(frame.getStringExtra("frame"))?8:0)|(!frame.getBooleanExtra("presented",false)?16:0)
            |(frame.getBooleanExtra("transitioning",false)?32:0)|(frame.getBooleanExtra("fullTransition",false)?64:0)
            |(frame.getBooleanExtra("inputPending",false)?128:0)|(!Wire.validToken(frame.getStringExtra("token"))?256:0)
            |(frame.getIntExtra("taskId",-1)<=0?512:0)|(!wanted(frame.getStringExtra("package"))?1024:0);
    }
    void refresh(){
        boolean configured=host.contactSwitchConfigured();
        updateCacheSetting(configured);
        boolean closing=!configured&&view!=null&&host.contactSwitchBlockMask()==0&&displayFrame(frame)
            &&frame.getFloatExtra("contactsProgress",0)>0;
        if(closed||!configured&&!closing){main.removeCallbacks(expire);hide();chats.clear();packageMask=0;seeded=false;return;}
        if(configured&&!seeded){seeded=true;seeded=ContactNotifications.seed();}
        if(!closing&&!host.contactSwitchAllowed()){state(1);hide();return;}
        if(frame==null||SystemClock.elapsedRealtime()-received<0
            ||SystemClock.elapsedRealtime()-received>=1500||!displayFrame(frame)){
            state(host.contactSwitchAllowed()?2:1);
            if(frame!=null&&(frameBlockMask(frame)&~(8|16|32|64|128))==0)park();else hide();return;
        }
        String pkg=frame.getStringExtra("package");var list=new ArrayList<Chat>();
        for(Chat chat:chats.values())if(pkg.equals(chat.pkg))list.add(chat);
        Collections.reverse(list);if(list.isEmpty()){state(seeded?4:3);hide();return;}
        Rect screen=wm.getCurrentWindowMetrics().getBounds();
        Intent pose=new Intent(frame);
        if(frame.hasExtra("companionVisible"))pose.putExtra("x",frame.getFloatExtra("companionX",Float.NaN))
            .putExtra("y",frame.getFloatExtra("companionY",Float.NaN)).putExtra("width",frame.getFloatExtra("companionWidth",Float.NaN))
            .putExtra("height",frame.getFloatExtra("companionHeight",Float.NaN));
        boolean side=screen.width()>screen.height();
        float windowScale=windowScale(frame,pose);
        // Layout once at normal size; the server scales the complete surface with the task.
        float normalScale=frame.getFloatExtra("normalScale",0);
        int normalWidth=Math.round(frame.getIntExtra("logicalW",0)*normalScale);
        int normalHeight=Math.round(frame.getIntExtra("logicalH",0)*normalScale);
        if(normalWidth<=0||normalHeight<=0){hide();return;}
        int baseWidth=side?dp(ContactLayout.ROW_DP):normalWidth,baseHeight=side?normalHeight:dp(ContactLayout.ROW_DP);
        int width=side?Math.round(baseWidth*windowScale):Math.min(screen.width(),Math.round(pose.getFloatExtra("width",Float.NaN)));
        int height=side?Math.round(pose.getFloatExtra("height",0)):Math.round(baseHeight*windowScale);
        int task=frame.getIntExtra("taskId",-1);
        int safeBottom=frame.getIntExtra("safeBottom",0);
        int bottomInset=safeBottom>screen.top&&safeBottom<=screen.bottom?screen.bottom-safeBottom:dp(28);
        int gap=dp((side?ContactLayout.SIDE_GAP_DP:ContactLayout.PORTRAIT_GAP_DP)*windowScale);
        Rect placement=side?sideCardBounds(pose,width,height,gap,screen,!pose.getBooleanExtra("handleLeft",true))
            :cardBounds(pose,width,height,gap,screen,bottomInset);
        int count=Math.min(Math.min(4,list.size()),Math.max(1,(side?baseHeight-dp(16):baseWidth-dp(16))/dp(side?54:52)));
        int night=context.getResources().getConfiguration().uiMode&android.content.res.Configuration.UI_MODE_NIGHT_MASK;
        List<Chat> next=List.copyOf(list.subList(0,count));
        if(renderedNight==night&&view instanceof LinearLayout row&&row.getOrientation()==(side?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL)&&sourceWidth==baseWidth&&sourceHeight==baseHeight&&renderedTask==task&&Objects.equals(renderedToken,frame.getStringExtra("token"))){
            updateItems(row,next,side,night,baseWidth,baseHeight);
            view.setVisibility(View.VISIBLE);
            if(!surfaceShown)surfaceShown=Wire.contactSurface(renderedToken,renderedTask,null,0,0,true);
            if(surfaceShown)requestSpace(closing?0:dp(ContactLayout.SPACE_DP));
            updateBounds(placement);
            if(view!=null&&updateInteraction())state(0);return;
        }
        removeView();
        var row=new LinearLayout(context);row.setOrientation(side?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);row.setGravity(Gravity.CENTER);
        int gutter=side?0:dp(12);
        row.setPadding(gutter,side?dp(8):0,gutter,side?dp(8):0);
        var bg=new GradientDrawable();bg.setColor(night==android.content.res.Configuration.UI_MODE_NIGHT_YES?0xff202023:Color.WHITE);row.setBackground(bg);
        updateItems(row,next,side,night,baseWidth,baseHeight);
        view=row;
        try{
            surface=new ContactSurface(context,row,baseWidth,baseHeight);sourceWidth=baseWidth;sourceHeight=baseHeight;
            renderedNight=night;renderedToken=frame.getStringExtra("token");renderedTask=task;
            if(!Wire.contactSurface(renderedToken,renderedTask,surface.surface,baseWidth,baseHeight,true))throw new IllegalStateException("contact channel unavailable");
            surfaceShown=true;requestSpace(closing?0:dp(ContactLayout.SPACE_DP));updateBounds(placement);updateInteraction();state(0);
        }catch(Exception|LinkageError failure){android.util.Log.w("NcContacts","surface host failed",failure);state(6);hide();}
    }
    private void updateItems(LinearLayout row,List<Chat> next,boolean side,int night,int width,int height){
        boolean changedOrder=next.size()!=rendered.size(),changedItems=changedOrder;
        for(int i=0;!changedOrder&&i<next.size();i++){
            changedOrder=!next.get(i).key.equals(rendered.get(i).key);
            changedItems|=next.get(i)!=rendered.get(i);
        }
        if(!changedItems)return;
        // Phone rows contain at most four children; match the existing views by notification key.
        var previous=new HashMap<String,LinearLayout>();
        for(int i=0;i<rendered.size();i++)previous.put(rendered.get(i).key,(LinearLayout)row.getChildAt(i));
        if(changedOrder)cancelSwipe();
        boolean animate=changedOrder&&!side&&row==view&&row.isAttachedToWindow()&&row.isLaidOut()
            &&portraitLease()&&ValueAnimator.areAnimatorsEnabled();
        var starts=new IdentityHashMap<View,Float>();
        if(changedOrder){
            itemsRevision++;
            for(var item:previous.values()){
                if(animate)starts.put(item,item.getX());
                item.animate().cancel();item.setTranslationX(0);
            }
            var keys=new HashSet<String>();for(Chat chat:next)keys.add(chat.key);
            for(int i=rendered.size()-1;i>=0;i--)if(!keys.contains(rendered.get(i).key))row.removeViewAt(i);
        }
        int cellWidth=side?width:ContactLayout.portraitCellWidth(width-2*row.getPaddingLeft(),next.size(),dp(56));
        for(int i=0;i<next.size();i++){
            Chat chat=next.get(i);
            LinearLayout item=previous.get(chat.key);
            if(!changedOrder&&chat==rendered.get(i))continue;
            if(item==null)item=createItem(side,night);
            else if(swipe!=null&&swipe.item==item&&(!sameIdentity(chat,swipe.chat)||chat.canOpen()!=swipe.chat.canOpen()))cancelSwipe();
            var icon=(ImageView)item.getChildAt(0);
            icon.setImageDrawable(chat.avatar==null?context.getDrawable(android.R.drawable.sym_def_app_icon):chat.avatar);
            ((TextView)item.getChildAt(1)).setText(chat.name);
            item.setContentDescription(chat.name);bindItem(item,chat,!side);
            if(row.getChildAt(i)!=item){
                if(item.getParent()==row)row.removeView(item);
                row.addView(item,i,side?new LinearLayout.LayoutParams(cellWidth,0,1f):new LinearLayout.LayoutParams(cellWidth,height));
            }else if(item.getLayoutParams().width!=cellWidth){
                var params=item.getLayoutParams();params.width=cellWidth;item.setLayoutParams(params);
            }
        }
        rendered=next;
        if(animate){
            int revision=itemsRevision;
            OneShotPreDrawListener.add(row,()->{
                if(view!=row||revision!=itemsRevision||!portraitLease())return;
                float entry=dp(row.getLayoutDirection()==View.LAYOUT_DIRECTION_RTL?-12:12);
                for(int i=0;i<row.getChildCount();i++){
                    View item=row.getChildAt(i);Float start=starts.get(item);
                    item.setTranslationX(start==null?entry:start-item.getLeft());
                    if(item.getTranslationX()!=0)item.animate().translationX(0).setDuration(160)
                        .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
                }
            });
        }
    }
    private LinearLayout createItem(boolean side,int night){
        boolean dark=night==android.content.res.Configuration.UI_MODE_NIGHT_YES;
        var item=new LinearLayout(context);item.setOrientation(LinearLayout.VERTICAL);item.setGravity(Gravity.CENTER);item.setPadding(dp(4),0,dp(4),0);
        var icon=new ImageView(context);icon.setScaleType(ImageView.ScaleType.CENTER_CROP);
        var mask=new GradientDrawable();mask.setShape(GradientDrawable.OVAL);mask.setColor(Color.WHITE);icon.setBackground(mask);icon.setClipToOutline(true);
        int avatar=dp(36);
        item.addView(icon,new LinearLayout.LayoutParams(avatar,avatar));
        var name=new TextView(context);name.setTextColor(context.getColor(dark?android.R.color.system_neutral1_50:android.R.color.system_neutral1_900));
        name.setTextSize(side?10:11);name.setIncludeFontPadding(false);name.setSingleLine();
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);name.setGravity(Gravity.CENTER);
        var label=new LinearLayout.LayoutParams(side?dp(46):LinearLayout.LayoutParams.MATCH_PARENT,LinearLayout.LayoutParams.WRAP_CONTENT);
        label.topMargin=dp(side?3:4);item.addView(name,label);
        return item;
    }
    private void bindItem(View item,Chat chat,boolean portrait){
        boolean canOpen=chat.canRequestOpen();
        item.setOnClickListener(canOpen?v->open(chat):null);
        item.setClickable(canOpen);
        item.setEnabled(canOpen||portrait);
        if(swipe==null||swipe.item!=item)item.setAlpha(chat.canOpen()?1f:.65f);
        if(portrait){
            item.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            item.setAccessibilityDelegate(new View.AccessibilityDelegate(){
                @Override public void onInitializeAccessibilityNodeInfo(View v,AccessibilityNodeInfo info){
                    super.onInitializeAccessibilityNodeInfo(v,info);
                    if(v.getParent()==view&&dismissible(chat)){
                        info.setDismissable(true);info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_DISMISS);
                    }
                }
                @Override public boolean performAccessibilityAction(View v,int action,Bundle args){
                    return action==AccessibilityNodeInfo.ACTION_DISMISS?v.getParent()==view&&dismiss(chat):super.performAccessibilityAction(v,action,args);
                }
            });
        }
    }
    private boolean portraitLease(){
        return interactive&&current()&&!bounds.isEmpty()&&view instanceof LinearLayout row
            &&row.getOrientation()==LinearLayout.HORIZONTAL&&renderedTask==frame.getIntExtra("taskId",-1)
            &&Objects.equals(renderedToken,frame.getStringExtra("token"));
    }
    private boolean dismissible(Chat chat){
        Chat latest=chats.get(chat.key);
        return latest!=null&&sameIdentity(chat,latest)&&portraitLease()&&chat.pkg.equals(frame.getStringExtra("package"));
    }
    private boolean dismiss(Chat chat){
        if(!dismissible(chat))return false;
        Chat removed=chats.remove(chat.key);
        dismissed.merge(new Dismissed(removed.pkg,removed.uid,removed.conversation,removed.name),System.currentTimeMillis(),Math::max);
        if(cacheLoaded&&Boolean.TRUE.equals(cacheSetting)){main.removeCallbacks(flushCache);writeCache();}
        publishPackages();refresh();
        return true;
    }
    private boolean updateInteraction(){
        boolean next=current()&&!bounds.isEmpty();
        if(!next)cancelSwipe();
        if(interactive!=next){interactive=next;host.contactSwitchChanged();}return true;
    }
    static WindowManager.LayoutParams windowParams(Rect placement){
        var p=new WindowManager.LayoutParams(placement.width(),placement.height(),WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE|WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL|WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,PixelFormat.TRANSLUCENT);
        p.gravity=Gravity.TOP|Gravity.LEFT;p.x=placement.left;p.y=placement.top;p.setFitInsetsTypes(0);p.setTitle(TITLE);
        p.layoutInDisplayCutoutMode=WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;p.windowAnimations=0;
        SystemUiHost.trust(p);
        return p;
    }
    private void state(int reason){
        String value="state reason="+reason+" cached="+chats.size()+" seeded="+(seeded?1:0)
            +" host="+host.contactSwitchBlockMask()+" frame="+frameBlockMask(frame);
        if(value.equals(lastState))return;lastState=value;
        android.util.Log.i("NcContacts",value);
    }
    static Rect cardBounds(Intent frame,int width,int height,int gap,Rect screen,int bottomInset){
        // STATUS width/height are already physical; its scale is not applied a second time.
        float x=frame.getFloatExtra("x",Float.NaN),y=frame.getFloatExtra("y",Float.NaN),w=frame.getFloatExtra("width",Float.NaN),h=frame.getFloatExtra("height",Float.NaN);
        if(!Float.isFinite(x)||!Float.isFinite(y)||!Float.isFinite(w)||!Float.isFinite(h)||w<=0||h<=0)return null;
        if(width<=0||height<=0||width>screen.width())return null;
        int left=Math.max(screen.left,Math.min(screen.right-width,Math.round(x+(w-width)/2))),top=Math.round(y+h)+gap;
        if(left<screen.left||top<screen.top||left+width>screen.right||top+height>screen.bottom-bottomInset)return null;
        return new Rect(left,top,left+width,top+height);
    }
    static Rect sideCardBounds(Intent frame,int width,int height,int gap,Rect screen,boolean contactsLeft){
        float x=frame.getFloatExtra("x",Float.NaN),y=frame.getFloatExtra("y",Float.NaN),w=frame.getFloatExtra("width",Float.NaN),h=frame.getFloatExtra("height",Float.NaN);
        if(!Float.isFinite(x)||!Float.isFinite(y)||!Float.isFinite(w)||!Float.isFinite(h)||w<=0||h<=0||width<=0||height<=0||height>screen.height())return null;
        int left=contactsLeft?Math.round(x)-gap-width:Math.round(x+w)+gap;
        int top=Math.max(screen.top,Math.min(screen.bottom-height,Math.round(y+(h-height)/2)));
        return left<screen.left||left+width>screen.right?null:new Rect(left,top,left+width,top+height);
    }
    private void updateBounds(Rect placement){
        if(placement==null){if(bounds.isEmpty())return;bounds.setEmpty();}
        else{if(bounds.equals(placement))return;bounds.set(placement);}
        host.contactSwitchChanged();
    }

    private void open(Chat chat){
        if(!chat.canRequestOpen()||openingCached||!current()||!chat.pkg.equals(frame.getStringExtra("package"))||chats.get(chat.key)!=chat
            ||SystemClock.elapsedRealtime()-lastClick<500)return;
        String token=frame.getStringExtra("token");int task=frame.getIntExtra("taskId",-1);
        lastClick=SystemClock.elapsedRealtime();
        if(chat.pending!=null){
            if(chat.pending.getCreatorUid()!=chat.uid||!chat.pkg.equals(chat.pending.getCreatorPackage()))return;
            int opening=++openGeneration;
            Wire.openContact(host,chat.pkg,chat.pending,token,task,new ResultReceiver(main){
                @Override protected void onReceiveResult(int resultCode,Bundle data){
                    if(opening!=openGeneration||!contactSendCanceled(resultCode,data)||!matchesWindow(token,task))return;
                    Chat latest=chats.get(chat.key);
                    if(latest==null||latest.pending!=chat.pending||!sameIdentity(chat,latest))return;
                    // Drop this canceled capability, not the row. Only an app-published shortcut can replace it.
                    Chat retry=new Chat(latest.key,latest.pkg,latest.conversation,latest.name,null,latest.uid,latest.avatar,latest.thumbnail,false);
                    chats.put(retry.key,retry);refresh();
                    if(retry.canRequestOpen())openShortcut(retry,token,task,data.getLong("contactRetryAfter"));
                    else Toast.makeText(context,"暂时无法打开此会话",Toast.LENGTH_SHORT).show();
                }
            });
            return;
        }
        openShortcut(chat,token,task,-1);
    }
    static boolean contactSendCanceled(int resultCode,Bundle data){
        return resultCode==0&&data!=null&&data.getLong("contactRetryAfter",-1)>=0
            &&!data.getBoolean("dispatched")&&!data.getBoolean("superseded");
    }
    private boolean matchesWindow(String token,int task){
        return !closed&&current()&&token.equals(frame.getStringExtra("token"))&&task==frame.getIntExtra("taskId",-1);
    }
    private void openShortcut(Chat chat,String token,int task,long retryAfter){
        // LauncherApps can update the same PendingIntent when shortcuts differ only in extras.
        // Obtain just the requested one and wait for its dispatch before resolving another.
        openingCached=true;int opening=++openGeneration,generation=cacheGeneration;
        worker.execute(()->{
            PendingIntent launch=cache.resolve(chat.cached());
            main.post(()->{
                if(opening!=openGeneration)return;
                if(generation!=cacheGeneration||!matchesWindow(token,task)||chats.get(chat.key)!=chat){finishCachedOpen.run();return;}
                if(launch==null){
                    chats.put(chat.key,new Chat(chat.key,chat.pkg,chat.conversation,chat.name,null,chat.uid,chat.avatar,chat.thumbnail,false));
                    if(!retriedFailedOpen){retriedFailedOpen=true;revalidationRound=0;}
                    finishCachedOpen.run();scheduleRevalidation();refresh();
                    Toast.makeText(context,"暂时无法打开此会话",Toast.LENGTH_SHORT).show();return;
                }
                main.postDelayed(finishCachedOpen,LaunchCoverFlow.TIMEOUT_MS+2000);
                Wire.openContact(host,chat.pkg,launch,token,task,new ResultReceiver(main){
                    @Override protected void onReceiveResult(int resultCode,Bundle data){
                        if(opening!=openGeneration)return;
                        main.removeCallbacks(finishCachedOpen);finishCachedOpen.run();
                    }
                },retryAfter);
            });
        });
    }
    private void cancelCachedOpen(){
        openGeneration++;main.removeCallbacks(finishCachedOpen);openingCached=false;
    }
    int[] protectedRects(){return !interactive||bounds.isEmpty()?new int[0]:new int[]{bounds.left,bounds.top,bounds.right,bounds.bottom};}
    Rect inputBounds(int task,String token){
        return interactive&&task==renderedTask&&Objects.equals(token,renderedToken)?new Rect(bounds):new Rect();
    }
    boolean dispatchTouch(MotionEvent screenEvent){
        int action=screenEvent.getActionMasked();
        if(!interactive||view==null||bounds.isEmpty()||!current()){cancelSwipe();return false;}
        if(swipe!=null&&swipe.removing)return true;
        if(action==MotionEvent.ACTION_DOWN)cancelSwipe();
        MotionEvent local=MotionEvent.obtain(screenEvent);
        try{
            local.offsetLocation(screenEvent.getRawX()-screenEvent.getX()-bounds.left,
                screenEvent.getRawY()-screenEvent.getY()-bounds.top);
            Matrix scale=new Matrix();
            scale.setScale((float)sourceWidth/bounds.width(),(float)sourceHeight/bounds.height());
            local.transform(scale);
            if(action==MotionEvent.ACTION_DOWN&&portraitLease()&&view instanceof LinearLayout row){
                for(int i=row.getChildCount()-1;i>=0;i--){
                    View item=row.getChildAt(i);
                    if(local.getX()>=item.getX()&&local.getX()<item.getX()+item.getWidth()&&local.getY()>=item.getTop()&&local.getY()<item.getBottom()){
                        swipe=new Swipe(rendered.get(i),item,screenEvent);break;
                    }
                }
            }
            Swipe active=swipe;
            if(active!=null&&action!=MotionEvent.ACTION_DOWN){
                if(active.animation!=null)return true;
                if(active.downTime!=screenEvent.getDownTime()||!portraitLease()){
                    cancelSwipe();return true;
                }
                if(action==MotionEvent.ACTION_CANCEL||screenEvent.getPointerCount()!=1){
                    if(active.downward)settleSwipe(active,false);else cancelSwipe();
                    return true;
                }
                float dx=Math.abs(screenEvent.getRawX()-active.x),dy=screenEvent.getRawY()-active.y;
                if(!active.dragged&&Math.max(dx,Math.abs(dy))>touchSlop){
                    // Lock the first direction beyond slop; even an in-cell drag cancels the tap.
                    active.dragged=true;active.downward=dy>dx;
                    local.setAction(MotionEvent.ACTION_CANCEL);view.dispatchTouchEvent(local);
                }
                if(active.downward){
                    // The view lives in a scaled, cropped surface; convert screen travel to its local pixels.
                    active.item.setTranslationY(Math.min(sourceHeight,Math.max(0,dy)*sourceHeight/bounds.height()));
                }
                if(action==MotionEvent.ACTION_UP){
                    if(active.downward)settleSwipe(active,dy>=dismissDistance&&dy>dx);
                    else swipe=null;
                }
                if(active.dragged)return true;
            }
            return view.dispatchTouchEvent(local)||swipe!=null;
        }finally{local.recycle();}
    }
    private void settleSwipe(Swipe active,boolean remove){
        active.removing=remove;
        if(!ValueAnimator.areAnimatorsEnabled()){finishSwipe(active);return;}
        float fromY=active.item.getTranslationY(),toY=remove?sourceHeight:0;
        var animation=ValueAnimator.ofFloat(0,1);active.animation=animation;
        animation.setDuration(150);
        animation.setInterpolator(new android.view.animation.DecelerateInterpolator());
        animation.addUpdateListener(a->{
            float progress=a.getAnimatedFraction();
            active.item.setTranslationY(fromY+(toY-fromY)*progress);
            if(remove)active.item.setAlpha(active.alpha*(1-progress));
        });
        animation.addListener(new AnimatorListenerAdapter(){
            @Override public void onAnimationEnd(Animator a){finishSwipe(active);}
        });
        animation.start();
    }
    private void finishSwipe(Swipe active){
        if(swipe!=active)return;
        swipe=null;
        if(active.removing&&active.item.getParent()==view&&dismiss(active.chat))return;
        active.reset();
    }
    private void cancelSwipe(){
        Swipe active=swipe;swipe=null;
        if(active==null)return;
        if(active.animation!=null)active.animation.cancel();
        if(active.dragged){active.reset();return;}
        if(view==null)return;
        MotionEvent cancel=MotionEvent.obtain(active.downTime,SystemClock.uptimeMillis(),MotionEvent.ACTION_CANCEL,0,0,0);
        try{view.dispatchTouchEvent(cancel);}finally{cancel.recycle();}
    }
    private void park(){
        if(view==null)return;
        cancelSwipe();view.setVisibility(View.INVISIBLE);interactive=false;bounds.setEmpty();
        if(surface!=null)surface.hide();
        if(surfaceShown){Wire.contactSurface(renderedToken,renderedTask,null,0,0,false);surfaceShown=false;}host.contactSwitchChanged();
    }
    private void requestSpace(float value){
        if(frame==null||!Wire.validToken(frame.getStringExtra("token")))return;
        String token=frame.getStringExtra("token");int task=frame.getIntExtra("taskId",-1);
        if(task<=0)return;
        if(!Objects.equals(spaceToken,token)||spaceTask!=task){
            if(requestedSpace>0&&spaceToken!=null)Wire.control(host,"CONTACTS",spaceToken,spaceTask,0,0,0);
            spaceToken=token;spaceTask=task;requestedSpace=-1;
        }
        if(requestedSpace==value)return;
        requestedSpace=value;Wire.control(host,"CONTACTS",token,task,value,0,0);
    }
    static float windowScale(Intent frame,Intent pose){
        float baseline=frame.getIntExtra("logicalW",0)*frame.getFloatExtra("normalScale",0);
        float scale=baseline>0?pose.getFloatExtra("width",0)/baseline:1;
        return Float.isFinite(scale)&&scale>0?Math.max(.05f,Math.min(3,scale)):1;
    }
    void hide(){
        if(requestedSpace>0&&spaceToken!=null)Wire.control(host,"CONTACTS",spaceToken,spaceTask,0,0,0);
        requestedSpace=0;removeView();
    }
    private void removeView(){
        cancelSwipe();boolean hadView=view!=null;
        if(renderedToken!=null)Wire.contactSurface(renderedToken,renderedTask,null,0,0,false);
        if(surface!=null){surface.close();surface=null;}
        view=null;rendered=List.of();renderedToken=null;renderedNight=-1;interactive=false;
        sourceWidth=sourceHeight=0;renderedTask=-1;surfaceShown=false;bounds.setEmpty();
        if(hadView)host.contactSwitchChanged();
    }
    void close(){
        if(cacheLoaded&&host.contactSwitchConfigured())writeCache();
        closed=true;cacheGeneration++;cancelCachedOpen();main.removeCallbacksAndMessages(null);worker.shutdown();hide();chats.clear();dismissed.clear();frame=null;
    }
    private int dp(float n){return Math.round(n*context.getResources().getDisplayMetrics().density);}
}
