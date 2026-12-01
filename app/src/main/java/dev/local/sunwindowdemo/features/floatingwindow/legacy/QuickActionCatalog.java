package dev.local.sunwindowdemo;

import android.content.Context;
import android.graphics.drawable.Drawable;
import java.util.List;

/** The fixed catalog of actions that can be mixed into the application shortcut list. */
public final class QuickActionCatalog {
    record Action(String id, String label, int icon) {}

    static final String PREFIX = "quick:";
    private static final Action CURRENT_WINDOW=new Action("current","应用小窗",R.drawable.ic_quick_current);
    private static final List<Action> PRIMARY_WINDOW_ACTIONS = List.of(
        new Action("wechat-pay", "微信收付款", R.drawable.ic_quick_wallet),
        new Action("wechat-scan", "微信扫一扫", R.drawable.ic_quick_scan),
        new Action("alipay-pay", "支付宝付款码", R.drawable.ic_quick_wallet),
        new Action("alipay-scan", "支付宝扫一扫", R.drawable.ic_quick_scan),
        CURRENT_WINDOW
    );

    public static final List<Action> ACTIONS = List.of(
        new Action("dnd", "免打扰", R.drawable.ic_game_do_not_disturb_on),
        new Action("wifi", "Wi-Fi", R.drawable.ic_game_wifi),
        new Action("rotation", "旋转锁定", R.drawable.ic_game_screen_rotation),
        new Action("mute", "静音", R.drawable.ic_game_volume_off),
        new Action("screenshot", "截屏", R.drawable.ic_game_screenshot),
        new Action("record", "录屏", R.drawable.ic_game_screen_record),
        new Action("flashlight", "手电筒", R.drawable.ic_qs_flashlight),
        new Action("airplane", "飞行模式", R.drawable.ic_qs_airplane),
        CURRENT_WINDOW,
        new Action("autobrightness", "自动亮度", R.drawable.ic_game_brightness_6),
        new Action("batterysaver", "省电模式", R.drawable.ic_qs_battery_saver),
        new Action("darkmode", "深色模式", R.drawable.ic_qs_dark_mode)
    );
    public static final List<Action> WINDOW_ACTIONS = java.util.stream.Stream.concat(
        PRIMARY_WINDOW_ACTIONS.stream(),ACTIONS.stream().filter(action->!"current".equals(action.id()))).toList();

    public static Action findWindow(String id) {
        for(Action action:WINDOW_ACTIONS)if(action.id().equals(id))return action;
        return null;
    }

    private QuickActionCatalog() {}

    static int shortcutColor(Context context,boolean background){
        boolean dark=(context.getResources().getConfiguration().uiMode
            &android.content.res.Configuration.UI_MODE_NIGHT_MASK)==android.content.res.Configuration.UI_MODE_NIGHT_YES;
        return context.getColor(background
            ?(dark?android.R.color.system_accent1_800:android.R.color.system_accent1_100)
            :(dark?android.R.color.system_accent1_100:android.R.color.system_accent1_700));
    }

    public static Action find(String id) {
        for (Action action : ACTIONS) if (action.id().equals(id)) return action;
        return null;
    }

    static Action fromKey(String key) {
        if (key == null || !key.startsWith(PREFIX)) return null;
        return findWindow(key.substring(PREFIX.length()));
    }

    static boolean validKey(String key) { return fromKey(key) != null; }

    static String key(String id) { return PREFIX + id; }

    public static Drawable icon(Context c, Action action) {
        PaymentShortcuts.Target payment=PaymentShortcuts.target(action.id());
        if(payment!=null)return PaymentShortcuts.icon(c,payment);
        try {
            Context module = Wire.PKG.equals(c.getPackageName()) ? c : c.createPackageContext(Wire.PKG, 0);
            return module.getDrawable(action.icon());
        } catch (Exception unavailable) {
            return null;
        }
    }

    static AppList.QuickEntry entry(Context c, Action action) {
        return new AppList.QuickEntry(action.id(), action.label(), icon(c, action));
    }

    static List<AppList.QuickEntry> entries(Context c) {
        return WINDOW_ACTIONS.stream().map(action -> entry(c, action)).toList();
    }

    /** Id and label pairs for settings screens outside this package. */
    public static List<String[]> described() {
        return ACTIONS.stream().map(action -> new String[] {action.id(), action.label()}).toList();
    }
}
