package dev.local.sunwindowdemo;

import android.content.ComponentName;
import android.content.pm.ShortcutInfo;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=35)
public class PaymentShortcutsTest {
    @Test public void onlyExactPublishedPackageAndIdMatch()throws Exception{
        var target=PaymentShortcuts.target("wechat-scan");assertNotNull(target);
        var context=RuntimeEnvironment.getApplication().createPackageContext("android",0);
        var foreign=new ShortcutInfo.Builder(context,"launch_type_scan_qrcode").setShortLabel("扫一扫")
            .setActivity(new ComponentName("android","android.Main")).build();
        assertNull(PaymentShortcuts.find(target,List.of(foreign)));
        assertNull(PaymentShortcuts.find(target,null));assertNull(PaymentShortcuts.target("wifi"));
        assertEquals(16,QuickActionCatalog.WINDOW_ACTIONS.size());
        assertSame(QuickActionCatalog.find("wifi"),QuickActionCatalog.findWindow("wifi"));
        assertNotNull(QuickActionCatalog.fromKey("quick:alipay-pay"));
        assertNotNull(QuickActionCatalog.fromKey("quick:mute"));
    }
}
