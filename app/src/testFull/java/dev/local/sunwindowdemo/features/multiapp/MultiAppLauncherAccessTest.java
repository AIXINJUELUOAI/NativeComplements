package dev.local.sunwindowdemo.features.multiapp;

import android.content.ComponentName;
import android.content.Context;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.UserHandle;
import android.view.View;
import java.util.function.Predicate;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, manifest = Config.NONE)
public class MultiAppLauncherAccessTest {
    @Test public void byteAndIntHoldersSelectOnlyThePersonalDrawer() throws Exception {
        var legacy = MultiAppLauncherAccess.Drawer.resolve(Drawer.class, IntHolder.class);
        var pixel = MultiAppLauncherAccess.Drawer.resolve(Drawer.class, ByteHolder.class);
        assertTrue(legacy.personal(new IntHolder(0)));
        assertTrue(pixel.personal(new ByteHolder((byte) 0)));
        for (byte page : new byte[]{1, 2, 3, -1}) {
            assertFalse(legacy.personal(new IntHolder(page)));
            assertFalse(pixel.personal(new ByteHolder(page)));
        }
        assertThrows(NoSuchMethodException.class, () -> MultiAppLauncherAccess.Drawer.resolve(Drawer.class, WrongHolder.class));
    }

    @Test public void pixelBadgeUsesTheRealArgumentOrderAndPreservesCustomAndOtherBadges() throws Exception {
        var pixel = MultiAppLauncherAccess.Badge.resolve(PixelRow.class, PixelIcon.class, PixelBitmap.class, IconShape.class);
        var legacy = MultiAppLauncherAccess.Badge.resolve(LegacyRow.class, LegacyIcon.class, LegacyBitmap.class, IconShape.class);
        assertEquals(0, legacy.contextArgument());
        assertEquals(Context.class, legacy.newIcon().getParameterTypes()[0]);
        assertEquals(1, pixel.contextArgument());
        assertEquals(Context.class, pixel.newIcon().getParameterTypes()[1]);
        var bitmap = new PixelBitmap();
        assertTrue(pixel.nativeClone(bitmap));
        bitmap.badgeInfo = new PixelBitmap();
        assertFalse(pixel.nativeClone(bitmap));
        bitmap.badgeInfo = null;
        bitmap.type = BadgeType.WORK;
        assertFalse(pixel.nativeClone(bitmap));
        bitmap.type = null;
        assertFalse(pixel.nativeClone(bitmap));
    }

    @Test public void bothModelsRefreshTheExactPackageAndUserThroughNativeCallbacks() throws Exception {
        var legacy = MultiAppLauncherAccess.Model.resolve(LegacyState.class, Model.class);
        var pixel = MultiAppLauncherAccess.Model.resolve(PixelState.class, Model.class);
        var item = MultiAppLauncherAccess.Item.resolve(Row.class);
        var user = UserHandle.getUserHandleForUid(1_112_000);
        var row = new Row(user);
        assertSame(user, item.user().get(row));
        assertEquals("example.app", ((ComponentName) item.component().invoke(row)).getPackageName());
        for (var access : new MultiAppLauncherAccess.Model[]{legacy, pixel}) {
            var commands = (Callbacks) access.commands(RuntimeEnvironment.getApplication());
            access.packageChanged().invoke(commands, "example.app", user);
            assertEquals(1, commands.changes);
            assertEquals("example.app", commands.pkg);
            assertSame(user, commands.user);
        }
    }

    static final class Drawer { void rebindAdapters(boolean force) {} }
    record IntHolder(int mType) { void setup(View recycler, Predicate<?> matcher) {} }
    record ByteHolder(byte mType) { void setup(View recycler, Predicate<?> matcher) {} }
    record WrongHolder(long mType) { void setup(View recycler, Predicate<?> matcher) {} }
    record Row(UserHandle user) {
        ComponentName getTargetComponent() { return new ComponentName("example.app", "example.app.Main"); }
    }
    enum BadgeType { CLONE, WORK }
    static final class IconShape {}
    static final class LegacyBitmap {
        LegacyBitmap badgeInfo;
        Drawable getBadgeDrawable(Context context, int flags) { return new ColorDrawable(); }
        BadgeType getBadgeType() { return BadgeType.CLONE; }
        ColorDrawable newIcon(Context context, int flags, IconShape shape) { return new ColorDrawable(); }
    }
    static final class PixelBitmap {
        PixelBitmap badgeInfo;
        BadgeType type = BadgeType.CLONE;
        Drawable getBadgeDrawable(int flags, Context context) { return new ColorDrawable(); }
        BadgeType getBadgeType() { return type; }
        ColorDrawable newIcon(Context context, int flags, IconShape shape) { return new ColorDrawable(); }
    }
    static final class LegacyRow {
        LegacyBitmap bitmap;
        ColorDrawable newIcon(Context context, int flags) { return new ColorDrawable(); }
    }
    static final class PixelRow {
        PixelBitmap bitmap;
        ColorDrawable newIcon(int flags, Context context) { return new ColorDrawable(); }
    }
    static final class LegacyIcon { void setStandardIcon(LegacyRow row) {} }
    static final class PixelIcon { void setStandardIcon(PixelRow row) {} }
    static final class LegacyState {
        static LegacyState getInstance(Context context) { return new LegacyState(); }
        Model getModel() { return new Model(); }
    }
    static final class PixelState {
        final Model model = new Model();
        static final class Companion {
            static PixelState getInstance(Context context) { return new PixelState(); }
        }
    }
    static final class Model { Callbacks newModelCallbacks() { return new Callbacks(); } }
    static final class Callbacks {
        int changes;
        String pkg;
        UserHandle user;
        void onPackageChanged(String pkg, UserHandle user) {
            this.pkg = pkg;
            this.user = user;
            changes++;
        }
    }
}
