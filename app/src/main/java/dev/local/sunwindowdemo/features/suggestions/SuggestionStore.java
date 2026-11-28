package dev.local.sunwindowdemo.features.suggestions;

import android.app.BroadcastOptions;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.os.Bundle;

public final class SuggestionStore {
    public static final String AUTHORITY="dev.nativecomplements.module.suggestions";
    public static final String CHANGED="dev.nativecomplements.module.SUGGESTIONS_CHANGED";
    public static final String SMS="dev.nativecomplements.module.SUGGESTION_SMS";
    public static final String AWAKE="dev.nativecomplements.module.SUGGESTION_AWAKE";
    public static SharedPreferences preferences(Context c){return c.createDeviceProtectedStorageContext().getSharedPreferences("suggestions",0);}
    public static Bundle read(Context c){
        SharedPreferences p=preferences(c);Bundle b=new Bundle();
        for(String key:new String[]{"enabled","torch","bluetooth","otp","links","maps","awake","hide_sms","window","rotate"})
            b.putBoolean(key,p.getBoolean(key,!key.equals("enabled")&&!key.equals("hide_sms")&&!key.equals("window")));
        b.putInt("delay",Math.max(50,Math.min(500,p.getInt("delay",100))));
        b.putInt("duration",Math.max(5,Math.min(300,p.getInt("duration",60))));
        b.putInt("size",Math.max(32,Math.min(80,p.getInt("size",48))));
        b.putBoolean("headset_volume",p.getBoolean("headset_volume",false));
        int percent=Math.max(1,Math.min(100,p.getInt("headset_volume_percent",10)));
        if(!p.contains("headset_volume_percent")&&p.contains("headset_volume_limit")){
            // Keep the exact legacy step until the user chooses a percentage, including old backups.
            int legacy=Math.max(1,Math.min(150,p.getInt("headset_volume_limit",1)));
            b.putInt("headset_volume_limit",legacy);
            try{
                AudioManager audio=c.getSystemService(AudioManager.class);
                int max=audio==null?0:audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                if(max>0)percent=Math.max(1,Math.min(100,Math.round(legacy*100f/max)));
            }catch(RuntimeException ignored){}
        }
        b.putInt("headset_volume_percent",percent);
        b.putBoolean("right",p.getBoolean("right",true));
        b.putString("bluetooth_app",p.getString("bluetooth_app",""));return b;
    }
    public static void setBoolean(Context c,String key,boolean value){
        if(!java.util.Set.of("enabled","torch","bluetooth","otp","links","maps","awake","hide_sms","window","right","rotate","headset_volume").contains(key))throw new IllegalArgumentException("suggestion setting");
        preferences(c).edit().putBoolean(key,value).apply();changed(c);
    }
    public static void setDelay(Context c,int value){preferences(c).edit().putInt("delay",Math.max(50,Math.min(500,value))).apply();changed(c);}
    public static void setDuration(Context c,int value){preferences(c).edit().putInt("duration",Math.max(5,Math.min(300,value))).apply();changed(c);}
    public static void setSize(Context c,int value){preferences(c).edit().putInt("size",Math.max(32,Math.min(80,value))).apply();changed(c);}
    public static void setHeadsetVolumePercent(Context c,int value){preferences(c).edit().remove("headset_volume_limit").putInt("headset_volume_percent",Math.max(1,Math.min(100,value))).apply();changed(c);}
    public static void setApp(Context c,String pkg){
        if(pkg==null||!pkg.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")||c.getPackageManager().getLaunchIntentForPackage(pkg)==null)throw new IllegalArgumentException("launchable application");
        preferences(c).edit().putString("bluetooth_app",pkg).apply();changed(c);
    }
    private static void changed(Context c){c.sendBroadcast(new Intent(CHANGED).setPackage("com.android.systemui"),null,BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle());}
}
