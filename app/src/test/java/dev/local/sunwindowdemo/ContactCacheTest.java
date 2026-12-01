package dev.local.sunwindowdemo;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.graphics.drawable.ColorDrawable;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class ContactCacheTest {
    private static final String QQ="com.tencent.mobileqq";
    private static final int UID=12345;
    private final Context context=RuntimeEnvironment.getApplication();

    private void install(long time){
        var info=new PackageInfo();
        info.packageName=QQ;info.firstInstallTime=time;
        info.applicationInfo=new ApplicationInfo();
        info.applicationInfo.packageName=QQ;info.applicationInfo.uid=UID;info.applicationInfo.enabled=true;
        Shadows.shadowOf(context.getPackageManager()).installPackage(info);
    }

    @Test public void recoversOnlyTheLatestSixteenEntriesWithTheSameInstallIdentity(){
        install(1000);
        var entries=new ArrayList<ContactCache.Entry>();
        byte[] avatar=ContactCache.thumbnail(new ColorDrawable(0xff885522));
        assertNotNull(avatar);
        for(int i=0;i<20;i++)entries.add(new ContactCache.Entry(QQ,UID,"conversation-"+i,"Contact "+i,avatar));
        var cache=new ContactCache(context);cache.write(entries);
        var restored=new ContactCache(context).read();
        assertEquals(16,restored.size());
        assertEquals("Contact 4",restored.get(0).name());
        assertEquals("conversation-19",restored.get(15).conversation());
        assertArrayEquals(avatar,restored.get(15).avatar());
        install(2000);
        assertTrue(cache.read().isEmpty());
    }

    @Test public void clearingRemovesHistoryAndLegacyEntriesDoNotGetAnotherLaunchEntry(){
        install(1000);
        var cache=new ContactCache(context);
        cache.write(List.of(new ContactCache.Entry(QQ,UID,null,"Contact",null),
            new ContactCache.Entry("example.other",UID,"external","Other",null)));
        var restored=new ContactCache(context).read();
        assertEquals(1,restored.size());
        assertNull(cache.resolve(restored.get(0)));
        cache.write(List.of());
        assertTrue(new ContactCache(context).read().isEmpty());
    }
}
