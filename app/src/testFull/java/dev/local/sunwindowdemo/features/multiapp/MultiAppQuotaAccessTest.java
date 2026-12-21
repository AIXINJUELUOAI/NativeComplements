package dev.local.sunwindowdemo.features.multiapp;

import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class MultiAppQuotaAccessTest {
    @Test public void raisesBothCloneQuotasWithoutChangingOtherUserTypes() throws ReflectiveOperationException {
        var limits = new MultiAppQuotaAccess.BuilderLimits(Builder.class);
        var clone = new Builder(1, 3, 1);
        var work = new Builder(1, 1, 1);

        limits.apply(Map.of(MultiAppPlatform.CLONE, clone, "android.os.usertype.profile.MANAGED", work), ignored -> {});

        assertLimits(clone, 15, 15);
        assertLimits(work, 1, 1);
    }

    @Test public void preservesLargerQuotasAndNativeDisablement() throws ReflectiveOperationException {
        var limits = new MultiAppQuotaAccess.BuilderLimits(Builder.class);
        var largeQuota = new Builder(1, 20, 2);
        var disabled = new Builder(0, 3, 1);
        var zeroDevice = new Builder(1, 0, 1);
        var zeroParent = new Builder(1, 3, 0);
        for (var clone : new Builder[]{largeQuota, disabled, zeroDevice, zeroParent}) {
            limits.apply(Map.of(MultiAppPlatform.CLONE, clone), ignored -> {});
        }

        assertLimits(largeQuota, 20, 15);
        assertLimits(disabled, 3, 1);
        assertEquals(0, disabled.mEnabled);
        assertLimits(zeroDevice, 0, 1);
        assertLimits(zeroParent, 3, 0);
    }

    private static void assertLimits(Builder builder, int device, int parent) {
        assertEquals(device, builder.mMaxAllowed);
        assertEquals(parent, builder.mMaxAllowedPerParent);
    }

    private static final class Builder {
        private int mEnabled;
        private int mMaxAllowed;
        private int mMaxAllowedPerParent;

        Builder(int enabled, int device, int parent) {
            mEnabled = enabled;
            mMaxAllowed = device;
            mMaxAllowedPerParent = parent;
        }
    }
}
