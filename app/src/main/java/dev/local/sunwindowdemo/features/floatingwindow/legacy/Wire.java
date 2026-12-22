package dev.local.sunwindowdemo;

import android.app.*;
import android.content.*;
import android.os.*;
import java.util.UUID;

final class Wire {
    static final String PKG = dev.local.sunwindowdemo.core.ModuleIdentity.CURRENT.packageName();
    static final String COMMAND = HostProtocol.COMMAND, RESULT = PKG + ".RESULT";
    static final String PERMISSION = PKG + ".CONTROL";
    static final int PROTOCOL = HostProtocol.VERSION;
    static final Binder LEASE = new Binder();
    static final String CHANNEL = PKG + ".frames.v16";
    static final int MESSAGE = IBinder.FIRST_CALL_TRANSACTION;
    static final int PREPARE_BACK=MESSAGE+1,CANCEL_BACK=MESSAGE+2,FINISH_BACK=MESSAGE+3,PREPARE_SWIPE=MESSAGE+4;
    static final int CORNER_BAR_CLAIM=MESSAGE+5;
    private static volatile IBinder endpoint;
    private static volatile java.util.function.Consumer<Intent> listener;
    private static Intent pendingFrame;
    private static boolean framePosted;
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final Binder FRAMES = new Binder(){
        @Override protected boolean onTransact(int code,Parcel data,Parcel reply,int flags) throws RemoteException {
            if(code!=MESSAGE)return super.onTransact(code,data,reply,flags);
            if(Binder.getCallingUid()!=1000)return false;
            data.enforceInterface(CHANNEL);
            Intent frame=Intent.CREATOR.createFromParcel(data);data.enforceNoDataAvail();
            if(frame.getIntExtra("protocol",0)!=PROTOCOL)return false;
            synchronized(Wire.class){
                if(listener==null)return false;
                pendingFrame=frame;
                if(!framePosted){
                    framePosted=main.post(Wire::deliverFrame);
                    if(!framePosted){pendingFrame=null;return false;}
                }
            }
            return true;
        }
    };
    private static void deliverFrame(){
        Intent frame;
        java.util.function.Consumer<Intent> sink;
        synchronized(Wire.class){frame=pendingFrame;pendingFrame=null;framePosted=false;sink=listener;}
        if(sink!=null&&frame!=null)sink.accept(frame);
    }
    static synchronized void listen(java.util.function.Consumer<Intent> sink){
        if(listener!=sink){pendingFrame=null;endpoint=null;listener=sink;}
    }
    // Called only after the RESULT sender UID and protocol have been checked.
    static void acceptBackend(Intent i){Bundle b=i.getExtras();if(b!=null)endpoint=b.getBinder("controlChannel");}
    static boolean transmit(IBinder target,Intent i){
        if(target==null)return false;
        Parcel data=Parcel.obtain();
        try{data.writeInterfaceToken(CHANNEL);i.writeToParcel(data,0);return target.transact(MESSAGE,data,null,IBinder.FLAG_ONEWAY);}
        catch(RemoteException e){return false;}finally{data.recycle();}
    }
    static String token() { return "sunwindow5:" + UUID.randomUUID(); }
    static boolean validToken(String value) {
        return HostProtocol.validToken(value);
    }
    static boolean allowedPackage(String value) {
        return dev.local.sunwindowdemo.contracts.PackageNames.platformName(value);
    }
    static void send(Context context, String op, String pkg, int taskId, String token, boolean landscape) {
        Intent i = new Intent(COMMAND).setPackage("android").putExtra("protocol", PROTOCOL)
            .putExtra("op", op).putExtra("package", pkg).putExtra("taskId", taskId)
            .putExtra("token", token).putExtra("landscape", landscape).putExtra("hideRecents",new Config(context).hideRecents());
        sendRequest(context,i);
    }
    static Intent intentRequest(Context context,String pkg,Intent original,ResultReceiver reply){
        if(!allowedPackage(pkg)||original==null||!pkg.equals(original.getPackage()))throw new IllegalArgumentException("suggestion target");
        Intent target=new Intent(original).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        ActivityOptions options=ActivityOptions.makeBasic();
        // This capability is created only by an explicit suggestion-button click.
        options.setPendingIntentCreatorBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS);
        PendingIntent launch=PendingIntent.getActivity(context,UUID.randomUUID().hashCode(),target,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_ONE_SHOT,options.toBundle());
        Intent request=new Intent(COMMAND).setPackage("android").putExtra("protocol",PROTOCOL).putExtra("op","OPEN")
            .putExtra("package",pkg).putExtra("taskId",-1).putExtra("token",token())
            .putExtra("hideRecents",new Config(context).hideRecents()).putExtra("shortcutLaunch",launch).putExtra("shortcutUser",android.os.Process.myUserHandle());
        request.putExtra("openReply",reply);prepareRequest(context,request);return request;
    }
    static void openShortcut(Context context,String pkg,PendingIntent launch,ResultReceiver reply,boolean returnToMain){
        openShortcut(context,pkg,launch,reply,null,-1,returnToMain,-1);
    }
    static void openContact(Context context,String pkg,PendingIntent launch,String sourceToken,int sourceTask,ResultReceiver reply){
        openContact(context,pkg,launch,sourceToken,sourceTask,reply,-1);
    }
    static void openContact(Context context,String pkg,PendingIntent launch,String sourceToken,int sourceTask,ResultReceiver reply,long retryAfter){
        openShortcut(context,pkg,launch,reply,sourceToken,sourceTask,false,retryAfter);
    }
    private static void openShortcut(Context context,String pkg,PendingIntent launch,ResultReceiver reply,String sourceToken,int sourceTask,boolean returnToMain,long retryAfter){
        if(!allowedPackage(pkg)||launch==null||!launch.isActivity())throw new IllegalArgumentException("shortcut activity");
        Intent request=new Intent(COMMAND).setPackage("android").putExtra("protocol",PROTOCOL).putExtra("op","OPEN")
            .putExtra("package",pkg).putExtra("taskId",-1).putExtra("token",token())
            .putExtra("hideRecents",new Config(context).hideRecents()).putExtra("shortcutLaunch",launch)
            .putExtra("shortcutUser",android.os.Process.myUserHandle()).putExtra("openReply",reply).putExtra("explicitWindow",true);
        if(sourceToken!=null){
            request.putExtra("contactToken",sourceToken).putExtra("contactTask",sourceTask);
            if(retryAfter>=0)request.putExtra("contactRetryAfter",retryAfter);
        }
        if(returnToMain)request.putExtra("shortcutReturnMain",true);
        sendRequest(context,request);
    }
    static void openApp(Context context,String pkg,boolean wakeStep){
        sendRequest(context,new Intent(COMMAND).setPackage("android").putExtra("protocol",PROTOCOL).putExtra("op","OPEN")
            .putExtra("package",pkg).putExtra("taskId",-1).putExtra("token",token())
            .putExtra("wakeStep",wakeStep).putExtra("hideRecents",new Config(context).hideRecents()));
    }
    /** Complete all local validation before entering the broadcast transport. */
    static Intent notificationRequest(Context context,String pkg,PendingIntent launch,Intent fill,ResultReceiver reply){
        if(!allowedPackage(pkg)||launch==null||!launch.isActivity())throw new IllegalArgumentException("notification activity");
        Intent request=new Intent(COMMAND).setPackage("android").putExtra("protocol",PROTOCOL).putExtra("op","OPEN")
            .putExtra("package",pkg).putExtra("taskId",-1).putExtra("token",token())
            .putExtra("hideRecents",new Config(context).hideRecents()).putExtra("shortcutLaunch",launch)
            .putExtra("shortcutUser",launch.getCreatorUserHandle()).putExtra("openReply",reply).putExtra("notificationLaunch",true);
        if(fill!=null)request.putExtra("launchFillIn",new Intent(fill));
        prepareRequest(context,request);
        return request;
    }
    static void inputDigits(Context context,String digits,int delay,ResultReceiver receiver){
        Intent request=new Intent(COMMAND).setPackage("android").putExtra("protocol",PROTOCOL).putExtra("op","OTP_INPUT")
            .putExtra("token",token()).putExtra("digits",digits).putExtra("delay",delay).putExtra("inputReply",receiver);
        sendRequest(context,request);
    }
    private static void sendRequest(Context context,Intent i){
        prepareRequest(context,i);
        sendPrepared(context,i);
    }
    private static void prepareRequest(Context context,Intent i){
        Config config=new Config(context);
        i.putStringArrayListExtra("windowExcludedPackages",new java.util.ArrayList<>(config.windowExcludedPackages()));
        if(BackBridge.PACKAGE.equals(context.getPackageName())){
            SystemUiHost host=SystemUiHost.live;
            i.putExtra("hostReady",host!=null&&host.ready()).putExtra("lastTouch",SystemUiHost.lastTouch)
                .putExtra("contactPackages",host==null?0:host.contactPackages())
                .putExtra("landscapeShareWindow",config.enabled()&&config.landscapeShareWindow())
                .putExtra("endOnClose",config.endOnClose()).putExtra("keepEdgeAwake",config.enabled()&&config.keepEdgeAwake())
                .putExtra("windowDim",config.windowDim()).putExtra("autoMinimizeOnOpen",config.autoMinimizeOnOpen());
            CornerGesture.Area area=host==null?null:host.cornerBarArea();
            if(area!=null)i.putExtra("cornerBarWidth",area.width()).putExtra("cornerBarHeight",area.height())
                .putExtra("cornerBarHeat",area.heat());
        }
        Bundle b = new Bundle(); b.putBinder("lease", LEASE); if(listener!=null)b.putBinder("frameChannel",FRAMES); i.putExtras(b);
    }
    static void sendPrepared(Context context,Intent i){
        context.sendBroadcast(i, null, BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle());
    }
    static void send(Context c, String op) { send(c, op, PKG, -1, null, false); }
    static void cornerBarClaim(int device,long down){
        IBinder target=endpoint;if(target==null)return;
        Parcel data=Parcel.obtain();
        try{
            data.writeInterfaceToken(CHANNEL);data.writeStrongBinder(LEASE);data.writeInt(device);data.writeLong(down);
            target.transact(CORNER_BAR_CLAIM,data,null,IBinder.FLAG_ONEWAY);
        }catch(RemoteException|RuntimeException ignored){}finally{data.recycle();}
    }
    static void requestStatus(Context context,String requestId){
        if(requestId==null||requestId.isEmpty()||requestId.length()>128)throw new IllegalArgumentException("status request id");
        sendRequest(context,new Intent(COMMAND).setPackage("android").putExtra("protocol",PROTOCOL)
            .putExtra("op","STATUS").putExtra("package",PKG).putExtra("requestId",requestId));
    }
    static boolean prepareBack(int task,String pkg,String token,BackVisual.Pose pose,android.view.SurfaceControl leash){
        IBinder sink=endpoint;if(sink==null)return false;
        Parcel data=Parcel.obtain(),reply=Parcel.obtain();
        try{data.writeInterfaceToken(CHANNEL);data.writeInt(task);data.writeString(pkg);data.writeString(token);
            data.writeTypedObject(pose==null?null:pose.bounds(),0);data.writeFloat(pose==null?0:pose.radius());
            data.writeTypedObject(leash,0);
            if(!sink.transact(PREPARE_BACK,data,reply,0))return false;
            reply.readException();return reply.readBoolean();
        }catch(Exception e){return false;}finally{data.recycle();reply.recycle();}
    }
    /** Swipe-up handoff: masks the still-animating task at its Launcher card bounds. */
    static boolean prepareSwipe(int task,String pkg,String token,android.graphics.RectF card,float radius){
        IBinder sink=endpoint;if(sink==null)return false;
        Parcel data=Parcel.obtain(),reply=Parcel.obtain();
        try{data.writeInterfaceToken(CHANNEL);data.writeInt(task);data.writeString(pkg);data.writeString(token);
            data.writeTypedObject(card,0);data.writeFloat(radius);
            if(!sink.transact(PREPARE_SWIPE,data,reply,0))return false;
            reply.readException();return reply.readBoolean();
        }catch(Exception e){return false;}finally{data.recycle();reply.recycle();}
    }
    static void swipeMini(Context c,String pkg,int task,String token){
        sendRequest(c,new Intent(COMMAND).setPackage("android").putExtra("protocol",PROTOCOL).putExtra("op","GESTURE")
            .putExtra("package",pkg).putExtra("taskId",task).putExtra("token",token).putExtra("predictiveEntry",true)
            .putExtra("landing","mini").putExtra("hideRecents",new Config(c).hideRecents()));
    }
    static void cancelBack(String token){
        IBinder sink=endpoint;if(sink==null)return;Parcel data=Parcel.obtain();
        try{data.writeInterfaceToken(CHANNEL);data.writeString(token);sink.transact(CANCEL_BACK,data,null,IBinder.FLAG_ONEWAY);}
        catch(Exception ignored){}finally{data.recycle();}
    }
    static android.view.SurfaceControl.Transaction finishBack(String token){
        IBinder sink=endpoint;if(sink==null)return null;
        Parcel data=Parcel.obtain(),reply=Parcel.obtain();
        try{data.writeInterfaceToken(CHANNEL);data.writeString(token);
            if(!sink.transact(FINISH_BACK,data,reply,0))return null;
            reply.readException();return reply.readTypedObject(android.view.SurfaceControl.Transaction.CREATOR);
        }catch(Exception e){return null;}finally{data.recycle();reply.recycle();}
    }
    static void back(Context c,String pkg,int task,String token){
        sendRequest(c,new Intent(COMMAND).setPackage("android").putExtra("protocol",PROTOCOL).putExtra("op","GESTURE")
            .putExtra("package",pkg).putExtra("taskId",task).putExtra("token",token).putExtra("predictiveEntry",true)
            .putExtra("hideRecents",new Config(c).hideRecents()));
    }
    static void control(Context c,String op,String token,float value,float x,float y) { control(c,op,token,-1,value,x,y); }
    static void control(Context c,String op,String token,int taskId,float value,float x,float y) {
        control(c,op,token,taskId,value,x,y,0);
    }
    static void control(Context c,String op,String token,int taskId,float value,float x,float y,long resizeGesture) {
        Intent i=new Intent(COMMAND).setPackage("android").putExtra("protocol",PROTOCOL)
            .putExtra("op",op).putExtra("token",token).putExtra("taskId",taskId).putExtra("scale",value).putExtra("x",x).putExtra("y",y);
        if(resizeGesture!=0)i.putExtra("resizeGesture",resizeGesture);
        if(transmit(endpoint,i))return;
        endpoint=null;
        c.sendBroadcast(i,null,BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle());
    }
    static boolean contactSurface(String token,int task,android.view.SurfaceControl surface,int width,int height,boolean shown) {
        Intent request=new Intent(COMMAND).putExtra("protocol",PROTOCOL).putExtra("op","CONTACT_SURFACE")
            .putExtra("token",token).putExtra("taskId",task).putExtra("contactSurface",surface)
            .putExtra("contactWidth",width).putExtra("contactHeight",height).putExtra("contactShown",shown);
        Bundle extras=new Bundle();extras.putBinder("lease",LEASE);request.putExtras(extras);
        return transmit(endpoint,request);
    }
    static void clearLegacyNotification(Context c) {
        // Upgrade cleanup only; recovery remains available in the module's developer tools.
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.cancel(5);
        nm.deleteNotificationChannel("test");
    }
}
