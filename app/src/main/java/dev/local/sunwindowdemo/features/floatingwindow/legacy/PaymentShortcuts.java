package dev.local.sunwindowdemo;

import android.app.PendingIntent;
import android.content.Context;
import android.content.pm.LauncherApps;
import android.content.pm.ShortcutInfo;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Process;
import android.os.ResultReceiver;
import android.view.Gravity;
import java.util.List;
import java.util.Map;

/** Only app-published, enabled shortcuts for the current user enter the existing window launch flow. */
public final class PaymentShortcuts {
    record Target(String action,String pkg,String shortcut) {}
    static final List<Target> TARGETS=List.of(
        new Target("wechat-pay","com.tencent.mm","launch_type_offline_wallet"),
        new Target("wechat-scan","com.tencent.mm","launch_type_scan_qrcode"),
        new Target("alipay-pay","com.eg.android.AlipayGphone","1002"),
        new Target("alipay-scan","com.eg.android.AlipayGphone","1001"));
    private static volatile Map<String,Drawable.ConstantState> icons=Map.of();
    static Target target(String action){return TARGETS.stream().filter(t->t.action.equals(action)).findFirst().orElse(null);}
    static ShortcutInfo find(Target target,List<ShortcutInfo> shortcuts){
        if(target==null||shortcuts==null)return null;
        for(ShortcutInfo info:shortcuts)if(info!=null&&target.pkg.equals(info.getPackage())&&target.shortcut.equals(info.getId())
            &&Process.myUserHandle().equals(info.getUserHandle())&&info.isEnabled())return info;
        return null;
    }
    private static ShortcutInfo published(LauncherApps launcher,Target target){
        var query=new LauncherApps.ShortcutQuery().setPackage(target.pkg).setShortcutIds(List.of(target.shortcut))
            .setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST|LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC|LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED);
        return find(target,launcher.getShortcuts(query,Process.myUserHandle()));
    }
    static Map<String,Drawable.ConstantState> loadIcons(Context context){
        var next=new java.util.HashMap<String,Drawable.ConstantState>();
        LauncherApps launcher=context.getSystemService(LauncherApps.class);
        for(Target target:TARGETS)try{
            ShortcutInfo info=published(launcher,target);
            Drawable icon=info==null?null:launcher.getShortcutIconDrawable(info,context.getResources().getDisplayMetrics().densityDpi);
            Drawable.ConstantState state=icon==null?null:icon.getConstantState();
            if(state!=null)next.put(target.action,state);
        }catch(RuntimeException unavailable){}
        return Map.copyOf(next);
    }
    static void publishIcons(Map<String,Drawable.ConstantState> next){icons=next;}
    static Drawable icon(Context context,Target target){
        var state=icons.get(target.action);
        if(state!=null)return state.newDrawable(context.getResources()).mutate();
        try{
            var app=AppCatalog.icon(context,target.pkg,context.getPackageManager().getApplicationIcon(target.pkg));
            Context module=Wire.PKG.equals(context.getPackageName())?context:context.createPackageContext(Wire.PKG,0);
            var glyph=module.getDrawable(target.action.endsWith("scan")?R.drawable.ic_quick_scan:R.drawable.ic_quick_wallet).mutate();
            glyph.setTint(Color.WHITE);
            var disc=new GradientDrawable();disc.setShape(GradientDrawable.OVAL);
            disc.setColor(target.pkg.equals("com.tencent.mm")?0xff07b75b:0xff1677ff);
            var badge=new LayerDrawable(new Drawable[]{disc,new InsetDrawable(glyph,.15f)});
            var layers=new LayerDrawable(new Drawable[]{app,badge});
            int size=Math.round(18*context.getResources().getDisplayMetrics().density);
            layers.setLayerSize(1,size,size);layers.setLayerGravity(1,Gravity.BOTTOM|Gravity.RIGHT);
            return layers;
        }catch(Exception unavailable){return context.getDrawable(android.R.drawable.sym_def_app_icon);}
    }
    public static void open(Context context,String action,ResultReceiver reply){
        Target target=target(action);if(target==null)throw new IllegalArgumentException("payment shortcut");
        LauncherApps launcher=context.getSystemService(LauncherApps.class);
        ShortcutInfo shortcut=published(launcher,target);
        if(shortcut==null)throw new IllegalStateException("当前应用未提供此快捷入口");
        PendingIntent launch=launcher.getShortcutIntent(shortcut.getPackage(),shortcut.getId(),null,shortcut.getUserHandle());
        if(launch==null||!launch.isActivity())throw new IllegalStateException("快捷入口暂不可用");
        Wire.openShortcut(context,target.pkg,launch,reply,"wechat-pay".equals(target.action));
    }
}
