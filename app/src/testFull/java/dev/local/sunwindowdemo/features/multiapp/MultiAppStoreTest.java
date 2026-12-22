package dev.local.sunwindowdemo.features.multiapp;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

import static dev.local.sunwindowdemo.features.multiapp.MultiAppControl.Install;
import static dev.local.sunwindowdemo.features.multiapp.MultiAppControl.Instance;
import static dev.local.sunwindowdemo.features.multiapp.MultiAppControl.PackageRemoval;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, manifest = Config.NONE)
public class MultiAppStoreTest {
    @Rule public final TemporaryFolder directory = new TemporaryFolder();

    @Test public void savedNumberAuthorizesOnlyTheExactInstallation() throws Exception {
        File record = new File(directory.getRoot(), "instances.json");
        var store = new MultiAppStore(1, record);
        store.own(15);
        var first = new Install("example.cloned", 15, 1011200, 700);
        var other = new Install("example.other", 15, 1011300, 900);
        store.record(new Instance(first, 2));
        store.record(new Instance(other, 2));
        store.save(1);

        var restored = new MultiAppStore(1, record);
        assertTrue(restored.numbered());
        assertTrue(restored.owns(15));
        assertFalse(restored.owns(16));
        assertEquals(2, restored.instance(first).number());
        assertFalse(restored.instance(new Install(first.pkg(), 16, first.uid(), first.installed())).managed());
        var reinstalled = new Install(first.pkg(), first.serial(), first.uid(), 800);
        assertFalse(restored.instance(reinstalled).managed());
        restored.forget(reinstalled);
        assertTrue(restored.instance(first).managed());
        restored.forget(first);
        restored.save(1);
        var loaded = new MultiAppStore(1, record);
        assertFalse(loaded.instance(first).managed());
        assertTrue(loaded.instance(other).managed());
        assertThrows(IOException.class, () -> new MultiAppStore(2, record));
    }

    @Test public void newAndLegacyDefaultsAreNumberedAndNewChoicesAreRemembered() throws Exception {
        File record = new File(directory.getRoot(), "style.json");
        assertTrue(new MultiAppStore(1, record).numbered());
        Files.writeString(record.toPath(), """
                {"version":1,"owner":1,"numbered":false,"profiles":[],"apps":[]}
                """);
        var store = new MultiAppStore(1, record);
        assertTrue(store.numbered());
        store.setNumbered(false);
        store.save(1);
        assertFalse(new MultiAppStore(1, record).numbered());
    }

    @Test public void releasingOneProfileLeavesOtherProfilesAndTheirNumbersIntact() throws Exception {
        File record = new File(directory.getRoot(), "profiles.json");
        var store = new MultiAppStore(1, record);
        var first = new Install("example.cloned", 15, 1011200, 700);
        var second = new Install("example.cloned", 20, 1111200, 900);
        store.own(15);
        store.own(20);
        store.record(new Instance(first, 2));
        store.record(new Instance(second, 3));
        store.releaseProfile(15);
        store.save(1);

        var restored = new MultiAppStore(1, record);
        assertFalse(restored.owns(15));
        assertFalse(restored.instance(first).managed());
        assertTrue(restored.owns(20));
        assertEquals(3, restored.instance(second).number());
    }

    @Test public void externalRemovalRequiresOwnedProvenanceAndCanOnlyConsumeItOnce() throws Exception {
        File record = new File(directory.getRoot(), "removals.json");
        var store = new MultiAppStore(1, record);
        var managed = new Install("example.cloned", 21, 1112000, 700);
        var other = new Install("example.cloned", 22, 1212000, 800);
        store.own(21);
        store.own(22);
        store.record(new Instance(managed, 2));
        store.record(new Instance(other, 3));
        var event = new PackageRemoval(managed.pkg(), 11, 21, 1112000);
        assertEquals(managed, store.managedRemoval(event));
        assertNull(store.managedRemoval(new PackageRemoval(managed.pkg(), 12, 22, 1112000)));
        assertNull(store.managedRemoval(new PackageRemoval(managed.pkg(), 11, 21, 1112001)));
        assertNull(store.managedRemoval(new PackageRemoval("example.external", 11, 21, 1112000)));

        store.forget(managed);
        store.save(1);
        var restored = new MultiAppStore(1, record);
        assertNull(restored.managedRemoval(event));
        assertTrue(restored.owns(21));
        assertEquals(3, restored.instance(other).number());
    }
}
