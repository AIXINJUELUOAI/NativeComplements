package dev.local.sunwindowdemo;

import android.app.PendingIntent;
import android.content.Context;
import android.content.pm.LauncherApps;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Process;
import android.util.AtomicFile;
import android.util.Base64;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Stores display metadata for the current user in SystemUI's credential-encrypted no-backup folder. */
final class ContactCache {
    static final int LIMIT=16;
    private static final int IMAGE_SIZE=64, MAX_AVATAR=20_000, MAX_FILE=500_000;
    record Entry(String pkg,int uid,String conversation,String name,byte[] avatar) {}
    private final Context context;

    ContactCache(Context context){
        Context credential=null;
        try{
            credential=(Context)Context.class.getMethod("createCredentialProtectedStorageContext").invoke(context);
        }catch(ReflectiveOperationException|RuntimeException unavailable){ /* Never fall back to device-encrypted storage. */ }
        this.context=credential;
    }

    private AtomicFile file() throws IOException {
        if(context==null)throw new IOException("Credential storage unavailable");
        return new AtomicFile(new File(context.getNoBackupFilesDir(),"nc-contact-shortcuts-v1.json"));
    }

    List<Entry> read(){
        var entries=new ArrayList<Entry>();
        try(var input=file().openRead()){
            byte[] bytes=input.readNBytes(MAX_FILE+1);
            if(bytes.length>MAX_FILE)return List.of();
            var rows=new JSONArray(new String(bytes,StandardCharsets.UTF_8));
            for(int i=Math.max(0,rows.length()-LIMIT);i<rows.length();i++){
                JSONObject row=rows.optJSONObject(i);
                if(row==null)continue;
                String pkg=row.optString("pkg"),name=row.optString("name"),id=row.optString("shortcut");
                int uid=row.optInt("uid",-1);
                long installed=installedAt(pkg,uid);
                if(installed<=0||installed!=row.optLong("installed")||name.isBlank()||name.length()>160||id.length()>256)continue;
                byte[] avatar=null;String encoded=row.optString("avatar");
                if(!encoded.isEmpty()&&encoded.length()<=(MAX_AVATAR+2)/3*4)
                    try{avatar=Base64.decode(encoded,Base64.NO_WRAP);}catch(IllegalArgumentException ignored){}
                entries.add(new Entry(pkg,uid,id.isBlank()?null:id,name,avatar));
            }
        }catch(IOException|JSONException|RuntimeException unavailable){return List.of();}
        return entries;
    }

    void write(List<Entry> entries){
        AtomicFile cache=null;FileOutputStream output=null;
        try{
            cache=file();
            var rows=new JSONArray();
            for(int i=Math.max(0,entries.size()-LIMIT);i<entries.size();i++){
                Entry item=entries.get(i);
                long installed=installedAt(item.pkg,item.uid);
                if(installed<=0)continue;
                var row=new JSONObject().put("pkg",item.pkg).put("uid",item.uid).put("installed",installed)
                    .put("name",item.name);
                if(item.conversation!=null&&item.conversation.length()<=256)row.put("shortcut",item.conversation);
                if(item.avatar!=null&&item.avatar.length<=MAX_AVATAR)row.put("avatar",Base64.encodeToString(item.avatar,Base64.NO_WRAP));
                rows.put(row);
            }
            if(rows.length()==0){cache.delete();return;}
            output=cache.startWrite();
            output.write(rows.toString().getBytes(StandardCharsets.UTF_8));
            cache.finishWrite(output);
        }catch(IOException|JSONException|RuntimeException unavailable){
            if(cache!=null&&output!=null)cache.failWrite(output);
        }
    }

    private long installedAt(String pkg,int uid){
        if(!ContactSwitchBar.wanted(pkg)||uid<0||!Process.myUserHandle().equals(android.os.UserHandle.getUserHandleForUid(uid)))return 0;
        try{
            PackageInfo info=context.getPackageManager().getPackageInfo(pkg,0);
            return info.applicationInfo!=null&&info.applicationInfo.uid==uid?info.firstInstallTime:0;
        }catch(PackageManager.NameNotFoundException|RuntimeException unavailable){return 0;}
    }

    boolean published(Entry item){
        if(item.conversation==null||installedAt(item.pkg,item.uid)<=0)return false;
        try{
            LauncherApps launcher=context.getSystemService(LauncherApps.class);
            var user=Process.myUserHandle();
            var query=new LauncherApps.ShortcutQuery().setPackage(item.pkg).setShortcutIds(List.of(item.conversation))
                .setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC|LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED
                    |LauncherApps.ShortcutQuery.FLAG_MATCH_CACHED);
            var shortcuts=launcher.getShortcuts(query,user);
            if(shortcuts==null)return false;
            for(var shortcut:shortcuts){
                if(shortcut.isEnabled()&&Boolean.TRUE.equals(android.content.pm.ShortcutInfo.class.getMethod("isLongLived").invoke(shortcut))&&item.pkg.equals(shortcut.getPackage())
                    &&item.conversation.equals(shortcut.getId())&&user.equals(shortcut.getUserHandle()))return true;
            }
        }catch(ReflectiveOperationException|RuntimeException unavailable){return false;}
        return false;
    }

    PendingIntent resolve(Entry item){
        if(!published(item))return null;
        try{
            var user=Process.myUserHandle();
            PendingIntent launch=context.getSystemService(LauncherApps.class).getShortcutIntent(item.pkg,item.conversation,null,user);
            if(launch!=null&&launch.isActivity()&&item.uid==launch.getCreatorUid()
                &&item.pkg.equals(launch.getCreatorPackage())&&user.equals(launch.getCreatorUserHandle()))return launch;
        }catch(RuntimeException unavailable){return null;}
        return null;
    }

    static byte[] thumbnail(Drawable source){
        if(source==null)return null;
        Rect bounds=new Rect(source.getBounds());
        Bitmap copy=Bitmap.createBitmap(IMAGE_SIZE,IMAGE_SIZE,Bitmap.Config.ARGB_8888);
        try{
            source.setBounds(0,0,IMAGE_SIZE,IMAGE_SIZE);
            source.draw(new Canvas(copy));
            var data=new ByteArrayOutputStream();
            return copy.compress(Bitmap.CompressFormat.PNG,100,data)&&data.size()<=MAX_AVATAR?data.toByteArray():null;
        }catch(RuntimeException unavailable){return null;}
        finally{source.setBounds(bounds);copy.recycle();}
    }

    Drawable avatar(byte[] bytes){
        if(bytes==null||bytes.length>MAX_AVATAR)return null;
        var options=new BitmapFactory.Options();options.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(bytes,0,bytes.length,options);
        if(options.outWidth!=IMAGE_SIZE||options.outHeight!=IMAGE_SIZE)return null;
        options.inJustDecodeBounds=false;
        Bitmap bitmap=BitmapFactory.decodeByteArray(bytes,0,bytes.length,options);
        return bitmap==null?null:new BitmapDrawable(context.getResources(),bitmap);
    }
}
