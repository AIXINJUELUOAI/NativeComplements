package dev.local.sunwindowdemo;

import android.app.*;
import android.content.*;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.hardware.camera2.CameraManager;
import android.hardware.display.DisplayManager;
import android.media.*;
import android.net.Uri;
import android.os.*;
import android.provider.Telephony;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.view.*;
import android.widget.*;
import dev.local.sunwindowdemo.features.suggestions.SuggestionRules;
import dev.local.sunwindowdemo.features.suggestions.SuggestionStore;
import dev.local.sunwindowdemo.features.suggestions.SuggestionTones;
import java.util.*;
import java.util.concurrent.*;

/** Event-driven independent SystemUI host. Private content stays in bounded, short-lived memory. */
// Permissions belong to the already privileged SystemUI host (archived manifest checked).
// The bright lock intentionally lasts until SCREEN_OFF/lock/disable, rather than a fixed timeout.
@android.annotation.SuppressLint({"MissingPermission","WakelockTimeout"})
final class SuggestionHost implements ComponentCallbacks,AutoCloseable {
    private final Context context;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private Context windowContext,moduleContext;
    private WindowManager wm;
    private ClipboardManager clipboard;
    private CameraManager cameras;
    private AudioManager audio;
    private BluetoothHeadsetVolume headsetVolume;
    private PowerManager.WakeLock awakeLock;
    private Bundle settings=new Bundle();
    private View view;
    private SuggestionDrag drag;
    private final Set<String> litCameras=new HashSet<>();
    private boolean registered,closed,systemOverlay=true,audioConnected,bluetoothUsed,chooser;
    private boolean torchDismissed,rotationRestoring;
    private final SuggestionRules.Attempt inputAttempt=new SuggestionRules.Attempt();
    private final dev.local.sunwindowdemo.foundation.LatestOperation opening=new dev.local.sunwindowdemo.foundation.LatestOperation();
    @FunctionalInterface interface LaunchTarget {
        dev.local.sunwindowdemo.contracts.WindowLauncher bind(Context context, Handler handler, Intent target);
    }
    @FunctionalInterface interface DigitInput {
        void send(Context context, String digits, int delay, ResultReceiver reply);
    }
    private final LaunchTarget windows;
    private final DigitInput input;
    private final Binder rotationLease=new Binder();
    void publishRotationSettings(){
        Bundle extras=new Bundle();extras.putBinder("lease",rotationLease);
        BroadcastOptions options=BroadcastOptions.makeBasic().setShareIdentityEnabled(true);
        for(String launcher:dev.local.sunwindowdemo.core.LauncherTargets.targets(context))
            context.sendBroadcast(new Intent(LauncherRotationSuggestion.CONFIG).setPackage(launcher)
                .putExtras(extras).putExtra("enabled",!closed&&wm!=null&&enabled("rotate")),null,
                options.toBundle());
    }
    private void restoreRotation(){
        Runnable restore=rotationRestore;rotationClick=null;rotationRestore=null;
        if(restore==null)return;rotationRestoring=true;
        try{restore.run();}finally{rotationRestoring=false;}
    }
    private Runnable rotationClick,rotationRestore;
    private String lastTorchCamera,requestedTorchCamera;
    private Boolean requestedTorchMode;
    private int imeTop=Integer.MAX_VALUE,renderGeneration;
    private int clipboardHash;
    private long clipboardTimestamp;
    private String code,smsBody,mapText,displayedSmsBody;
    private long displayedSmsUntil;
    private long codeUntil,contentUntil,torchUntil,bluetoothUntil,awakeUntil;
    private BluetoothHeadsetVolume.Hint headsetVolumeHint;
    private long headsetVolumeUntil;
    private SuggestionRules.Link link;
    private List<String> maps=List.of();
    private final Map<String,Notice> notices=new LinkedHashMap<>();
    private record Notice(NotificationListenerService source,String key,String body,long received) {}
    private final Runnable expire=()->{prune();render();};
    private final Runnable retry=this::loadSettings;
    private final dev.local.sunwindowdemo.foundation.CoalescedRead settingsReads=
            new dev.local.sunwindowdemo.foundation.CoalescedRead(this::readSettings);
    private final ClipboardManager.OnPrimaryClipChangedListener clipListener=this::clipboardChanged;
    private final BroadcastReceiver receiver=new BroadcastReceiver(){
        @Override public void onReceive(Context c,Intent intent){
            String action=intent.getAction();
            if(SuggestionStore.CHANGED.equals(action)||SuggestionStore.SMS.equals(action)){
                try{if(getSentFromUid()!=context.getPackageManager().getApplicationInfo(dev.local.sunwindowdemo.core.ModuleIdentity.CURRENT.packageName(),0).uid)return;}catch(Exception e){return;}
                if(SuggestionStore.CHANGED.equals(action))loadSettings();else sms(intent.getStringExtra("body"));
            }else if(SuggestionStore.AWAKE.equals(action)){
                long time=intent.getLongExtra("time",0);
                if(getSentFromUid()==1000&&enabled("awake")&&!locked()&&SystemClock.uptimeMillis()-time>=0
                        &&SystemClock.uptimeMillis()-time<2000&&(awakeLock==null||!awakeLock.isHeld())){awakeUntil=offerUntil();render();}
            }else if(Intent.ACTION_SCREEN_OFF.equals(action)){rotationClick=null;rotationRestore=null;awakeUntil=0;clearHeadsetVolume();releaseAwake();removeView();chooser=false;}
            else render();
        }
    };
    private final CameraManager.TorchCallback torchCallback=new CameraManager.TorchCallback(){
        @Override public void onTorchModeChanged(String camera,boolean enabled){
            boolean changed=litCameras.contains(camera)!=enabled;
            if(enabled){litCameras.add(camera);lastTorchCamera=camera;}else litCameras.remove(camera);
            if(camera.equals(requestedTorchCamera)&&requestedTorchMode!=null&&requestedTorchMode==enabled){requestedTorchCamera=null;requestedTorchMode=null;}
            if(changed){torchDismissed=false;torchUntil=enabled?0:offerUntil();}
            render();
        }
        @Override public void onTorchModeUnavailable(String camera){litCameras.remove(camera);render();}
    };
    private final AudioDeviceCallback audioCallback=new AudioDeviceCallback(){
        @Override public void onAudioDevicesAdded(AudioDeviceInfo[] devices){updateAudio();}
        @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] devices){updateAudio();}
    };

    SuggestionHost(Context c,LaunchTarget windows,DigitInput input){
        this.windows=windows;this.input=input;
        context=c.getApplicationContext();main.post(this::initialize);
    }
    private void initialize(){
        if(closed)return;
        try{
            Context display=context.createDisplayContext(context.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY));
            windowContext=new android.view.ContextThemeWrapper(display.createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,null),android.R.style.Theme_DeviceDefault_DayNight);
            moduleContext=context.createPackageContext(dev.local.sunwindowdemo.core.ModuleIdentity.CURRENT.packageName(),0);wm=windowContext.getSystemService(WindowManager.class);
            drag=new SuggestionDrag(windowContext,wm);
            SystemUiOverlay.trust(new WindowManager.LayoutParams());
            clipboard=context.getSystemService(ClipboardManager.class);cameras=context.getSystemService(CameraManager.class);audio=context.getSystemService(AudioManager.class);
            awakeLock=context.getSystemService(PowerManager.class).newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK,"NativeComplements:SuggestionAwake");awakeLock.setReferenceCounted(false);
            IntentFilter filter=new IntentFilter(SuggestionStore.CHANGED);filter.addAction(SuggestionStore.SMS);
            filter.addAction(SuggestionStore.AWAKE);
            filter.addAction(Intent.ACTION_SCREEN_OFF);filter.addAction(Intent.ACTION_USER_PRESENT);filter.addAction(Intent.ACTION_SCREEN_ON);
            context.registerReceiver(receiver,filter,null,main,Context.RECEIVER_EXPORTED);registered=true;
            context.registerComponentCallbacks(this);
            clipboard.addPrimaryClipChangedListener(clipListener);
            try{cameras.registerTorchCallback(torchCallback,main);}catch(RuntimeException e){status("TORCH_UNAVAILABLE");}
            try{audio.registerAudioDeviceCallback(audioCallback,main);updateAudio();}catch(RuntimeException e){status("AUDIO_UNAVAILABLE");}
            loadSettings();
        }catch(Exception | LinkageError e){
            close();
            RotationDiagnostics.update("host","初始化失败: "+e.getClass().getSimpleName());
            status("INIT_UNAVAILABLE");
        }
    }
    private void status(String value){
        if(value.endsWith("FAILED")||value.endsWith("UNAVAILABLE"))dev.local.sunwindowdemo.features.diagnostics.Diagnostics.event(context,"systemui","operation_failed");
        android.util.Log.i("NativeComplements","SUGGESTIONS_"+value);
    }
    private boolean enabled(String feature){return settings.getBoolean("enabled")&&settings.getBoolean(feature);}
    private void loadSettings(){
        if(closed)return;main.removeCallbacks(retry);
        settingsReads.request();
    }
    private void readSettings(dev.local.sunwindowdemo.foundation.CoalescedRead.Ticket ticket){
        worker.execute(()->{
            long retryDelay=5000;
            try{
                // A stopped module process keeps the last stored snapshot (including enabled); retries back off to 60s.
                var snapshot=dev.local.sunwindowdemo.core.HostSnapshot.open(context,"suggestions");
                var read=snapshot.read(()->context.getContentResolver().call(Uri.parse("content://"+SuggestionStore.AUTHORITY),"read",null,null));
                if(read.report())status("SETTINGS "+read.summary());
                long delay=read.live()?0:snapshot.retryDelay(3000);
                if(delay>0)retryDelay=delay;
                Bundle next=read.config();
                if(next==null)throw new IllegalStateException();
                main.post(()->{
                    if(!ticket.finish())return;
                    if(delay>0)main.postDelayed(retry,delay);
                    long delta=(next.getInt("duration",60)-settings.getInt("duration",60))*1000L;
                    long time=now();
                    codeUntil=SuggestionRules.adjustUntil(codeUntil,time,delta);contentUntil=SuggestionRules.adjustUntil(contentUntil,time,delta);
                    torchUntil=SuggestionRules.adjustUntil(torchUntil,time,delta);bluetoothUntil=SuggestionRules.adjustUntil(bluetoothUntil,time,delta);awakeUntil=SuggestionRules.adjustUntil(awakeUntil,time,delta);
                    headsetVolumeUntil=SuggestionRules.adjustUntil(headsetVolumeUntil,time,delta);
                    boolean offerBluetooth=next.getBoolean("enabled")&&next.getBoolean("bluetooth")&&(!enabled("bluetooth")
                        ||!Objects.equals(settings.getString("bluetooth_app"),next.getString("bluetooth_app")));
                    settings=next;
                    configureHeadsetVolume();
                    RotationDiagnostics.update("settings","已读取: enabled="+settings.getBoolean("enabled")+", rotate="+settings.getBoolean("rotate"));
                    if(offerBluetooth&&audioConnected){bluetoothUsed=false;bluetoothUntil=offerUntil();}
                    if(!enabled("otp")){code=null;smsBody=null;displayedSmsBody=null;notices.clear();}
                    if(!enabled("awake")){awakeUntil=0;releaseAwake();}
                    if(!enabled("rotate"))restoreRotation();
                    publishRotationSettings();
                    if(!settings.getBoolean("enabled")){link=null;mapText=null;clipboardTimestamp=0;}
                    if(!enabled("links"))link=null;if(!enabled("maps"))mapText=null;
                    render();
                });
            }catch(Exception | LinkageError e){
                long delay=retryDelay;
                main.post(()->{
                    if(!ticket.finish())return;
                    main.postDelayed(retry,delay);
                    RotationDiagnostics.update("settings","读取失败: "+e.getClass().getSimpleName());
                    settings=new Bundle();configureHeadsetVolume();awakeUntil=0;releaseAwake();removeView();restoreRotation();publishRotationSettings();
                });
            }
        });
    }
    void environment(boolean overlay,int keyboardTop){
        if(closed)return;
        if(systemOverlay==overlay&&imeTop==keyboardTop)return;
        systemOverlay=overlay;imeTop=keyboardTop;render();
    }
    private void updateAudio(){
        boolean connected=false;
        try{for(AudioDeviceInfo device:audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)){
            int type=device.getType();
            if(type==AudioDeviceInfo.TYPE_BLUETOOTH_A2DP||type==AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                    ||type==AudioDeviceInfo.TYPE_BLE_HEADSET||type==AudioDeviceInfo.TYPE_BLE_SPEAKER
                    ||type==AudioDeviceInfo.TYPE_HEARING_AID)connected=true;
        }}catch(RuntimeException ignored){}
        if(connected!=audioConnected){audioConnected=connected;bluetoothUsed=false;bluetoothUntil=connected?offerUntil():0;}render();
    }
    private void configureHeadsetVolume() {
        if (!enabled("headset_volume")) {
            clearHeadsetVolume();
            if (headsetVolume != null) headsetVolume.configure(0, 0);
            return;
        }
        try {
            if (headsetVolume == null && audio != null) {
                headsetVolume = new BluetoothHeadsetVolume(context, audio, main, this::offerHeadsetVolume);
            }
            if (headsetVolume != null) headsetVolume.configure(settings.getInt("headset_volume_percent", 10), settings.getInt("headset_volume_limit", 0));
        } catch (RuntimeException unavailable) {
            status("HEADSET_VOLUME_UNAVAILABLE");
        }
    }
    private void offerHeadsetVolume(BluetoothHeadsetVolume.Hint hint) {
        if (closed || !enabled("headset_volume")) return;
        if (hint == null || locked()) {
            if (headsetVolumeHint == null) return;
            clearHeadsetVolume();
        } else {
            headsetVolumeHint = hint;
            headsetVolumeUntil = offerUntil();
        }
        render();
    }
    private void clearHeadsetVolume() {
        headsetVolumeHint = null;
        headsetVolumeUntil = 0;
    }
    private void clipboardChanged(){
        if(closed||!settings.getBoolean("enabled")||locked())return;
        try{
            ClipData clip=clipboard.getPrimaryClip();if(clip==null||clip.getItemCount()!=1)return;
            ClipData.Item item=clip.getItemAt(0);CharSequence text=item.getText();
            String value=SuggestionRules.bounded(text!=null?text.toString():item.getUri()!=null?item.getUri().toString():"");
            long timestamp=clip.getDescription().getTimestamp();
            if(value.isEmpty()||timestamp==clipboardTimestamp&&value.hashCode()==clipboardHash)return;
            clipboardTimestamp=timestamp;clipboardHash=value.hashCode();
            String extracted=enabled("otp")?SuggestionRules.otp(value,true):null;
            if(extracted!=null){if(!extracted.equals(code))smsBody=null;code=extracted;codeUntil=offerUntil();}
            else if(smsBody==null){code=null;codeUntil=0;}
            link=enabled("links")?SuggestionRules.link(value):null;
            mapText=enabled("maps")&&link==null&&extracted==null?SuggestionRules.address(value):null;
            contentUntil=offerUntil();chooser=false;render();
        }catch(RuntimeException e){status("CLIPBOARD_UNAVAILABLE");}
    }
    private static long now(){return SystemClock.elapsedRealtime();}
    private long offerUntil(){return SuggestionRules.offerUntil(now(),settings.getInt("duration",60));}
    private boolean locked(){return !context.getSystemService(PowerManager.class).isInteractive()||context.getSystemService(KeyguardManager.class).isKeyguardLocked();}
    private void sms(String body){
        if(!enabled("otp"))return;
        String value=SuggestionRules.bounded(body),extracted=SuggestionRules.otp(value,false);
        if(extracted==null)return;code=extracted;smsBody=value;codeUntil=offerUntil();render();
    }
    void notification(NotificationListenerService source,StatusBarNotification sbn){
        if(closed||!enabled("otp")||!enabled("hide_sms")||sbn==null)return;
        try{
            if(!sbn.getUser().equals(android.os.Process.myUserHandle())
                    ||!Objects.equals(sbn.getPackageName(),Telephony.Sms.getDefaultSmsPackage(context)))return;
            Notification n=sbn.getNotification();if((n.flags&Notification.FLAG_GROUP_SUMMARY)!=0)return;
            Parcelable[] messages=n.extras.getParcelableArray(Notification.EXTRA_MESSAGES);
            CharSequence text;
            if(messages!=null){
                if(messages.length!=1)return;
                if(!(messages[0] instanceof Bundle message))return;
                text=message.getCharSequence("text");
            }else{
                if(n.extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)!=null)return;
                text=n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT);
                if(text==null)text=n.extras.getCharSequence(Notification.EXTRA_TEXT);
            }
            String body=SuggestionRules.bounded(text==null?null:text.toString());
            if(SuggestionRules.otp(body,false)==null)return;
            notices.put(sbn.getKey(),new Notice(source,sbn.getKey(),body,now()));
            while(notices.size()>12)notices.remove(notices.keySet().iterator().next());
            hideMatchedNotice();main.postDelayed(expire,60000);
        }catch(RuntimeException ignored){/* Keep the original notification on every uncertain path. */}
    }
    void notificationRemoved(String key){notices.remove(key);}
    private void hideMatchedNotice(){
        if(!enabled("hide_sms")||displayedSmsBody==null||displayedSmsUntil<=now())return;
        for(Notice notice:new ArrayList<>(notices.values())){
            if(now()-notice.received>60000){notices.remove(notice.key);continue;}
            // Exact whole-message association, never just a matching code or a clipboard candidate.
            if(SuggestionRules.matchesSms(displayedSmsBody,notice.body)){
                try{notice.source.cancelNotification(notice.key);notices.remove(notice.key);}catch(RuntimeException ignored){}
            }
        }
    }
    private void prune(){
        if(headsetVolumeUntil<=now())clearHeadsetVolume();
        if(codeUntil<=now()){code=null;smsBody=null;}
        if(displayedSmsUntil<=now())displayedSmsBody=null;
        if(contentUntil<=now()){link=null;mapText=null;chooser=false;}
        notices.values().removeIf(n->now()-n.received>60000);
    }
    private int dp(float value){return Math.round(value*windowContext.getResources().getDisplayMetrics().density);}
    private int color(int attr,int fallback){
        android.util.TypedValue v=new android.util.TypedValue();
        try{if(windowContext.getTheme().resolveAttribute(attr,v,true))return v.resourceId!=0?windowContext.getColor(v.resourceId):v.data;}catch(RuntimeException ignored){}return fallback;
    }
    private Drawable circle(int color){GradientDrawable bg=new GradientDrawable();bg.setShape(GradientDrawable.OVAL);bg.setColor(color);return bg;}
    private int surface(){return color(android.R.attr.colorBackground,0xfff6f3fa);}
    private boolean night(){return (windowContext.getResources().getConfiguration().uiMode&Configuration.UI_MODE_NIGHT_MASK)==Configuration.UI_MODE_NIGHT_YES;}
    /** Same tonal circle and glyph colour as the in-app suggestion rows. */
    private void paint(ImageView button,int tone){
        int padding=button.getPaddingLeft();
        button.setBackground(buttonBackground(circle(SuggestionTones.container(surface(),tone))));
        button.setPadding(padding,padding,padding,padding);
        button.setImageTintList(ColorStateList.valueOf(tone));
    }
    private Drawable background(){GradientDrawable bg=new GradientDrawable();bg.setColor(surface());bg.setCornerRadius(dp(28));return bg;}
    private Drawable icon(String pkg){
        try{return AppCatalog.normalized(windowContext,context.getPackageManager().getApplicationIcon(pkg));}catch(Exception e){return null;}
    }
    private Drawable glyph(String name){
        try{int id=moduleContext.getResources().getIdentifier(name,"drawable",dev.local.sunwindowdemo.core.ModuleIdentity.CURRENT.packageName());Drawable d=moduleContext.getDrawable(id).mutate();d.setTint(switch(name){case "ic_suggestion_torch","ic_suggestion_awake"->0xff302600;case "ic_suggestion_torch_off"->Color.WHITE;case "ic_suggestion_otp"->Color.WHITE;default->color(android.R.attr.colorAccent,0xff6750a4);});return d;}catch(RuntimeException e){return context.getDrawable(android.R.drawable.ic_menu_compass);}
    }
    private boolean installed(String pkg){try{return context.getPackageManager().getLaunchIntentForPackage(pkg)!=null;}catch(RuntimeException e){return false;}}
    private List<String> mapApps(){
        ArrayList<String> result=new ArrayList<>();
        for(String pkg:new String[]{"com.autonavi.minimap","com.baidu.BaiduMap","com.tencent.map","com.google.android.apps.maps"})if(installed(pkg))result.add(pkg);
        Intent geo=new Intent(Intent.ACTION_VIEW,Uri.parse("geo:0,0?q=place"));
        for(android.content.pm.ResolveInfo info:context.getPackageManager().queryIntentActivities(geo,0)){
            String pkg=info.activityInfo.packageName;if(!result.contains(pkg)&&installed(pkg))result.add(pkg);
        }
        return List.copyOf(result);
    }
    private int buttonSize(){return Math.max(32,Math.min(80,settings.getInt("size",48)));}
    // Image content scales with the visible diameter; only the minimum touch target stays 48dp.
    private int buttonPadding(float iconRatio){int size=buttonSize();return Math.round((dp(Math.max(48,size))-dp(size*iconRatio))/2f);}
    private Drawable buttonBackground(Drawable drawable){int inset=dp((Math.max(48,buttonSize())-buttonSize())/2f);return inset==0?drawable:new InsetDrawable(drawable,inset);}
    private ImageView addButton(LinearLayout row,Drawable drawable,String description,Runnable click,Runnable dismiss){
        ImageView button=new ImageView(windowContext);button.setImageDrawable(drawable);button.setScaleType(ImageView.ScaleType.FIT_CENTER);
        button.setBackground(buttonBackground(circle(surface())));int pad=buttonPadding(.625f);button.setPadding(pad,pad,pad,pad);button.setElevation(dp(4));
        button.setContentDescription(description);button.setFocusable(false);button.setClickable(true);
        button.setOnClickListener(v->{v.performHapticFeedback(HapticFeedbackConstants.CONFIRM);click.run();});
        if(drag!=null)drag.attach(button,()->{dismiss.run();render();});
        int touch=dp(Math.max(48,buttonSize()));
        WindowMetrics metrics=wm.getCurrentWindowMetrics();
        android.graphics.Insets bars=metrics.getWindowInsets().getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()|WindowInsets.Type.displayCutout());
        int columns=Math.max(1,(metrics.getBounds().width()-bars.left-bars.right-dp(30))/(touch+dp(10)));
        LinearLayout line=row.getChildCount()==0?null:(LinearLayout)row.getChildAt(row.getChildCount()-1);
        if(line==null||line.getChildCount()>=columns){line=new LinearLayout(windowContext);line.setClipChildren(false);line.setClipToPadding(false);row.addView(line);}
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(touch,touch);p.setMargins(dp(5),dp(5),dp(5),dp(5));line.addView(button,p);return button;
    }
    /** The app icon itself occupies the functional button's visible diameter, without a second circle. */
    private ImageView addAppButton(LinearLayout row,Drawable drawable,String description,Runnable click,Runnable dismiss){
        ImageView button=addButton(row,drawable,description,click,dismiss);
        button.setBackground(null);button.setElevation(0);
        int pad=buttonPadding(1f);button.setPadding(pad,pad,pad,pad);return button;
    }
    boolean rotationSuggestion(Runnable click,Runnable restore){
        if(click==null){rotationClick=null;rotationRestore=null;render();return false;}
        // A configured lockscreen suppression is a handled proposal, not a host failure.
        if(!closed&&wm!=null&&enabled("rotate")&&locked()){
            rotationClick=null;rotationRestore=null;removeView();return true;
        }
        String refusal=SuggestionRules.rotationRefusal(rotationRestoring,closed,wm!=null,enabled("rotate"),systemOverlay,chooser);
        if(refusal==null&&locked())refusal="锁屏或息屏";
        if(refusal!=null){RotationDiagnostics.update("host",refusal);return false;}
        RotationDiagnostics.update("host","正在接管SystemUI旋转建议");
        dev.local.sunwindowdemo.features.diagnostics.Diagnostics.event(context,"systemui","rotation_proposed");
        rotationClick=click;rotationRestore=restore;render();
        if(view!=null){dev.local.sunwindowdemo.features.diagnostics.Diagnostics.event(context,"systemui","rotation_shown");return true;}
        dev.local.sunwindowdemo.features.diagnostics.Diagnostics.event(context,"systemui","operation_failed");
        rotationClick=null;rotationRestore=null;return false;
    }
    private void rotateScreen(){
        Runnable click=rotationClick;rotationClick=null;rotationRestore=null;
        if(click!=null&&enabled("rotate")&&!locked()){
            dev.local.sunwindowdemo.features.diagnostics.Diagnostics.event(context,"systemui","rotation_clicked");
            try{click.run();}catch(RuntimeException failure){status("ROTATE_FAILED");}
        }
        render();
    }
    private void render(){
        try{renderContent();}catch(RuntimeException failure){removeView();status("RENDER_UNAVAILABLE");}
    }
    private void renderContent(){
        if(closed||wm==null)return;prune();main.removeCallbacks(expire);
        if(code!=null)main.postDelayed(expire,Math.max(1,codeUntil-now()));
        if(link!=null||mapText!=null)main.postDelayed(expire,Math.max(1,contentUntil-now()));
        if(displayedSmsUntil>now())main.postDelayed(expire,displayedSmsUntil-now());
        for(Notice notice:notices.values())main.postDelayed(expire,Math.max(1,notice.received+60000-now()));
        if(torchUntil>now())main.postDelayed(expire,torchUntil-now());
        if(bluetoothUntil>now())main.postDelayed(expire,bluetoothUntil-now());
        if(awakeUntil>now())main.postDelayed(expire,awakeUntil-now());
        if(headsetVolumeUntil>now())main.postDelayed(expire,headsetVolumeUntil-now());
        removeView();if(locked()){rotationClick=null;rotationRestore=null;awakeUntil=0;releaseAwake();return;}
        if(!settings.getBoolean("enabled")||systemOverlay)return;
        LinearLayout row=new LinearLayout(windowContext);row.setOrientation(LinearLayout.VERTICAL);row.setGravity(settings.getBoolean("right")?Gravity.RIGHT:Gravity.LEFT);row.setClipChildren(false);row.setClipToPadding(false);row.setPadding(dp(9),dp(9),dp(9),dp(9));
        if(chooser&&mapText!=null){
            row.setOrientation(LinearLayout.VERTICAL);row.setBackground(background());
            for(String pkg:maps){
                LinearLayout item=new LinearLayout(windowContext);item.setGravity(Gravity.CENTER_VERTICAL);item.setPadding(dp(14),dp(10),dp(14),dp(10));
                ImageView image=new ImageView(windowContext);image.setImageDrawable(icon(pkg));item.addView(image,new LinearLayout.LayoutParams(dp(30),dp(30)));
                TextView label=new TextView(windowContext);try{label.setText(context.getPackageManager().getApplicationLabel(context.getPackageManager().getApplicationInfo(pkg,0)));}catch(Exception e){label.setText(pkg);}
                label.setTextColor(color(android.R.attr.textColorPrimary,Color.BLACK));label.setTextSize(14);label.setPadding(dp(12),0,0,0);item.addView(label);
                item.setOnClickListener(v->{v.performHapticFeedback(HapticFeedbackConstants.CONFIRM);openMap(pkg);});row.addView(item,new LinearLayout.LayoutParams(dp(228),dp(50)));
            }
        }else{
            boolean torchOn=!litCameras.isEmpty();
            if(enabled("torch")&&(torchOn?!torchDismissed:torchUntil>now())){
                ImageView torch=addButton(row,glyph(torchOn?"ic_suggestion_torch":"ic_suggestion_torch_off"),torchOn?"关闭手电筒":"打开手电筒",this::toggleTorch,()->{torchDismissed=true;torchUntil=0;});
                paint(torch,SuggestionTones.tone(night(),SuggestionTones.TORCH_LIGHT,SuggestionTones.TORCH_DARK));
                torch.setEnabled(requestedTorchMode==null);torch.setAlpha(requestedTorchMode==null?1:.5f);
            }
            if(enabled("awake")&&awakeUntil>now()){
                ImageView awake=addButton(row,glyph("ic_suggestion_awake"),"本次保持屏幕常亮",()->{
                if(locked())return;
                try{awakeLock.acquire();awakeUntil=0;render();}catch(RuntimeException e){Toast.makeText(context,"常亮暂不可用",Toast.LENGTH_SHORT).show();}
                },()->awakeUntil=0);
                paint(awake,SuggestionTones.tone(night(),SuggestionTones.AWAKE_LIGHT,SuggestionTones.AWAKE_DARK));
            }
            String bluetooth=settings.getString("bluetooth_app","");
            if(enabled("bluetooth")&&audioConnected&&!bluetoothUsed&&bluetoothUntil>now()&&installed(bluetooth))addAppButton(row,icon(bluetooth),"打开蓝牙目标应用",()->{
                Intent launch=context.getPackageManager().getLaunchIntentForPackage(bluetooth);open(launch,bluetooth,()->{bluetoothUsed=true;render();});
            },()->bluetoothUsed=true);
            if (enabled("headset_volume") && headsetVolumeHint != null) {
                String icon = headsetVolumeHint.reduced() ? "ic_suggestion_headphones_down" : "ic_suggestion_headphones";
                ImageView headphones = addButton(row, glyph(icon), headsetVolumeHint.description(),
                        () -> { clearHeadsetVolume(); render(); }, this::clearHeadsetVolume);
                paint(headphones, SuggestionTones.tone(night(), SuggestionTones.BLUETOOTH_LIGHT, SuggestionTones.BLUETOOTH_DARK));
            }
            if(enabled("otp")&&code!=null&&!inputAttempt.running()){
                ImageView otp=addButton(row,glyph("ic_suggestion_otp"),inputAttempt.running()?"正在逐位填入验证码":"逐位填入验证码",this::input,()->{code=null;smsBody=null;displayedSmsBody=null;displayedSmsUntil=0;});
                paint(otp,SuggestionTones.tone(night(),SuggestionTones.OTP_LIGHT,SuggestionTones.OTP_DARK));
                otp.setEnabled(!inputAttempt.running());otp.setAlpha(inputAttempt.running()?.5f:1);
                int generation=renderGeneration;
                row.getViewTreeObserver().addOnDrawListener(new android.view.ViewTreeObserver.OnDrawListener(){
                    boolean scheduled;
                    public void onDraw(){if(scheduled)return;scheduled=true;main.post(()->{
                        if(row.getViewTreeObserver().isAlive())row.getViewTreeObserver().removeOnDrawListener(this);
                        if(generation==renderGeneration&&view==row&&otp.isShown()){
                            if(smsBody!=null){displayedSmsBody=smsBody;displayedSmsUntil=Math.min(codeUntil,now()+60000);main.postDelayed(expire,Math.max(1,displayedSmsUntil-now()));}
                            hideMatchedNotice();
                        }
                    });}
                });
            }
            if(enabled("links")&&link!=null&&installed(link.packageName())){
                SuggestionRules.Link target=link;
                addAppButton(row,icon(target.packageName()),target.token()?"打开应用识别分享口令":"打开分享链接",()->{
                    Intent launch=target.token()?context.getPackageManager().getLaunchIntentForPackage(target.packageName()):new Intent(Intent.ACTION_VIEW,Uri.parse(target.value())).setPackage(target.packageName());
                    open(launch,target.packageName(),()->{if(Objects.equals(link,target))link=null;render();});
                },()->link=null);
            }
            if(enabled("maps")&&mapText!=null){
                maps=mapApps();if(!maps.isEmpty()){
                    if(maps.size()==1){
                        addAppButton(row,icon(maps.get(0)),"用地图搜索地点",()->openMap(maps.get(0)),()->{mapText=null;chooser=false;});
                    }else{
                        ImageView map=addButton(row,glyph("ic_suggestion_navigation"),"用地图搜索地点",()->{chooser=true;render();},()->{mapText=null;chooser=false;});
                        paint(map,SuggestionTones.tone(night(),SuggestionTones.MAP_LIGHT,SuggestionTones.MAP_DARK));
                    }
                }
            }
            if(enabled("rotate")&&rotationClick!=null){
                // A fixed rotation symbol does not guess the native proposal's direction.
                ImageView rotate=addButton(row,glyph("ic_suggestion_rotate"),"旋转屏幕",this::rotateScreen,
                    ()->{rotationClick=null;rotationRestore=null;});
                paint(rotate,SuggestionTones.tone(night(),SuggestionTones.ROTATE_LIGHT,SuggestionTones.ROTATE_DARK));
            }
        }
        if(row.getChildCount()==0)return;
        row.setOnTouchListener((v,e)->{if(e.getActionMasked()==MotionEvent.ACTION_OUTSIDE&&chooser){chooser=false;render();}return false;});
        WindowManager.LayoutParams p=new WindowManager.LayoutParams(-2,-2,WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE|WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL|WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH|WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,PixelFormat.TRANSLUCENT);
        p.gravity=Gravity.BOTTOM|(settings.getBoolean("right")?Gravity.RIGHT:Gravity.LEFT);p.setFitInsetsTypes(0);p.windowAnimations=0;p.setTitle("NativeComplements-suggestions");SystemUiOverlay.trust(p);
        WindowMetrics metrics=wm.getCurrentWindowMetrics();android.graphics.Rect bounds=metrics.getBounds();
        android.graphics.Insets bars=metrics.getWindowInsets().getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()|WindowInsets.Type.displayCutout());
        p.x=(settings.getBoolean("right")?bars.right:bars.left)+dp(6);
        p.y=Math.max(bars.bottom,imeTop==Integer.MAX_VALUE?0:Math.max(0,bounds.bottom-imeTop))+dp(48);
        try{view=row;wm.addView(row,p);if(rotationClick!=null)RotationDiagnostics.update("window","模块旋转按钮窗口已添加");}
        catch(RuntimeException e){view=null;RotationDiagnostics.update("window","窗口添加失败: "+e.getClass().getSimpleName());status("OVERLAY_UNAVAILABLE");}
    }
    private void open(Intent intent,String pkg,Runnable completed){
        if(closed||intent==null||locked()||opening.running())return;
        try{
            Intent launch=new Intent(intent).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if(launch.resolveActivity(context.getPackageManager())==null)throw new IllegalStateException();
            if(settings.getBoolean("window")){
                var attempt=opening.begin();
                attempt.attach(windows.bind(context,main,launch).open(pkg,result->{
                    if(closed||!attempt.finish())return;
                    switch(result.status()){
                        case HANDLED -> {chooser=false;completed.run();}
                        case UNAVAILABLE -> Toast.makeText(context,"请开启小窗控制，或关闭建议中的小窗打开",Toast.LENGTH_SHORT).show();
                        case TIMED_OUT -> {Toast.makeText(context,"打开超时，请重试",Toast.LENGTH_SHORT).show();render();}
                        default -> {Toast.makeText(context,"打开未完成，请重试",Toast.LENGTH_SHORT).show();render();}
                    }
                }));
            }else {context.startActivity(launch);chooser=false;completed.run();}
        }catch(Exception e){opening.close();Toast.makeText(context,"目标应用暂不支持此入口",Toast.LENGTH_SHORT).show();}
    }
    private void openMap(String pkg){
        if(mapText==null)return;
        String text=mapText,owner=SuggestionRules.mapOwner(text),url=SuggestionRules.firstUrl(text);
        Intent target;
        if(url!=null&&owner!=null){
            // Preserve short links and coordinates for the map app which understands them.
            target=new Intent(Intent.ACTION_VIEW,Uri.parse(url)).setPackage(pkg);
            if(!owner.equals(pkg)&&target.resolveActivity(context.getPackageManager())==null){
                Toast.makeText(context,"请使用分享链接对应的地图应用",Toast.LENGTH_SHORT).show();return;
            }
        }else target=new Intent(Intent.ACTION_VIEW,Uri.parse("geo:0,0?q="+Uri.encode(text))).setPackage(pkg);
        open(target,pkg,()->{if(Objects.equals(mapText,text))mapText=null;chooser=false;render();});
    }
    private void input(){
        if(closed||inputAttempt.running()||code==null||codeUntil<=now()||locked())return;
        String digits=code;int generation=inputAttempt.begin();render();
        ResultReceiver reply=new ResultReceiver(main){
            @Override protected void onReceiveResult(int result,Bundle data){
                if(!inputAttempt.complete(closed,generation))return;
                if(result==1&&Objects.equals(code,digits)){code=null;smsBody=null;}
                else if(result!=1)Toast.makeText(context,"输入已停止，请确认目标输入框与键盘",Toast.LENGTH_SHORT).show();render();
            }
        };
        try{input.send(context,digits,settings.getInt("delay",100),reply);}
        catch(RuntimeException | LinkageError uncertain){
            // Transport failure cannot establish that no digits were sent. Keep the existing
            // timeout and admit a late reply; never submit the input automatically again.
            status("INPUT_UNAVAILABLE");
        }
        main.postDelayed(()->{if(inputAttempt.timeout(closed,generation)){render();Toast.makeText(context,"输入服务未响应，请检查模块后端",Toast.LENGTH_SHORT).show();}},12000);
    }
    private void toggleTorch(){
        if(requestedTorchMode!=null)return;
        boolean on=litCameras.isEmpty();String camera=on?lastTorchCamera:litCameras.iterator().next();if(camera==null)return;
        try{
            requestedTorchCamera=camera;requestedTorchMode=on;torchDismissed=false;
            cameras.setTorchMode(camera,on);render();
            main.postDelayed(()->{if(camera.equals(requestedTorchCamera)){requestedTorchCamera=null;requestedTorchMode=null;render();}},1500);
        }catch(Exception e){requestedTorchCamera=null;requestedTorchMode=null;Toast.makeText(context,"手电筒暂不可操作",Toast.LENGTH_SHORT).show();render();}
    }
    private void releaseAwake(){if(awakeLock!=null&&awakeLock.isHeld())try{awakeLock.release();}catch(RuntimeException ignored){}}
    private void removeView(){
        if(drag!=null)drag.cancel();
        renderGeneration++;
        if(view!=null){try{wm.removeViewImmediate(view);}catch(RuntimeException ignored){}view=null;}
    }
    @Override public void onConfigurationChanged(Configuration config){render();}
    @Override public void onLowMemory(){}
    private static void release(Runnable cleanup){
        try{cleanup.run();}catch(RuntimeException | LinkageError ignored){}
    }
    @Override public void close(){
        if(closed)return;
        closed=true;settingsReads.close();release(opening::close);inputAttempt.cancel();
        release(this::restoreRotation);release(this::publishRotationSettings);releaseAwake();release(this::removeView);
        if(headsetVolume!=null)release(headsetVolume::close);
        if(audio!=null)release(()->audio.unregisterAudioDeviceCallback(audioCallback));
        if(cameras!=null)release(()->cameras.unregisterTorchCallback(torchCallback));
        if(clipboard!=null)release(()->clipboard.removePrimaryClipChangedListener(clipListener));
        if(registered){
            release(()->context.unregisterComponentCallbacks(this));
            release(()->context.unregisterReceiver(receiver));
        }
        main.removeCallbacksAndMessages(null);worker.shutdownNow();
        code=null;smsBody=null;displayedSmsBody=null;link=null;mapText=null;notices.clear();
    }
}
