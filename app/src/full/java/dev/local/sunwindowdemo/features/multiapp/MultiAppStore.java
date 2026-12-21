package dev.local.sunwindowdemo.features.multiapp;

import android.util.AtomicFile;
import dev.local.sunwindowdemo.contracts.PackageNames;
import dev.local.sunwindowdemo.core.ModuleIdentity;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import static dev.local.sunwindowdemo.features.multiapp.MultiAppControl.Install;
import static dev.local.sunwindowdemo.features.multiapp.MultiAppControl.Instance;
import static dev.local.sunwindowdemo.features.multiapp.MultiAppControl.PackageRemoval;

/** Stores provenance and display preferences, never an authoritative installed state. */
final class MultiAppStore {
    private record Key(long serial, String pkg) {}
    private final AtomicFile file;
    private final Set<Long> ownedProfiles = new HashSet<>();
    private final Map<Key, Instance> numbers = new HashMap<>();
    private boolean numbered = true;
    private boolean badgeStyleSelected;

    MultiAppStore(long owner) throws IOException, JSONException {
        this(owner, ModuleIdentity.CURRENT.systemFile("nativecomplements-multiapp-" + owner + ".json"));
    }

    MultiAppStore(long owner, File record) throws IOException, JSONException {
        file = new AtomicFile(record);
        JSONObject data;
        try {
            data = new JSONObject(new String(file.readFully(), StandardCharsets.UTF_8));
        } catch (FileNotFoundException absent) {
            if (file.getBaseFile().exists()) throw absent;
            return;
        }
        if (data.getInt("version") != 1 || data.getLong("owner") != owner) throw new IOException("multiapp ownership");
        badgeStyleSelected = data.optBoolean("badgeStyleSelected");
        // Legacy stores wrote the old default even if the user had never selected a style.
        if (badgeStyleSelected) numbered = data.getBoolean("numbered");
        JSONArray profiles = data.getJSONArray("profiles");
        for (int i = 0; i < profiles.length(); i++) {
            long serial = profiles.getLong(i);
            if (serial < 0 || serial == owner || !ownedProfiles.add(serial)) throw new IOException("multiapp profile");
        }
        JSONArray apps = data.getJSONArray("apps");
        for (int i = 0; i < apps.length(); i++) {
            JSONObject row = apps.getJSONObject(i);
            var install = new Install(row.getString("pkg"), row.getLong("serial"), row.getInt("uid"), row.getLong("installed"));
            int number = row.getInt("number");
            if (!owns(install.serial()) || !PackageNames.platformName(install.pkg())
                    || install.uid() < 0 || install.installed() <= 0 || number < 2
                    || numbers.putIfAbsent(key(install), new Instance(install, number)) != null) {
                throw new IOException("multiapp instance");
            }
        }
    }

    boolean owns(long serial) { return ownedProfiles.contains(serial); }

    void own(long serial) { ownedProfiles.add(serial); }

    void releaseProfile(long serial) {
        if (ownedProfiles.remove(serial)) numbers.keySet().removeIf(key -> key.serial() == serial);
    }

    boolean numbered() { return numbered; }

    void setNumbered(boolean value) {
        numbered = value;
        badgeStyleSelected = true;
    }

    Instance instance(Install current) {
        var saved = numbers.get(key(current));
        return saved != null && current.equals(saved.install()) ? saved : new Instance(current, 0);
    }

    Install managedRemoval(PackageRemoval event) {
        var saved = numbers.get(new Key(event.serial(), event.pkg()));
        return saved != null && owns(event.serial()) && event.matches(saved.install()) ? saved.install() : null;
    }

    void record(Instance instance) { numbers.put(key(instance.install()), instance); }

    void forget(Install current) {
        if (instance(current).managed()) numbers.remove(key(current));
    }

    private static Key key(Install install) { return new Key(install.serial(), install.pkg()); }

    void save(long owner) throws IOException, JSONException {
        var rows = new JSONArray();
        for (var instance : numbers.values()) {
            var app = instance.install();
            rows.put(new JSONObject().put("pkg", app.pkg()).put("serial", app.serial())
                    .put("uid", app.uid()).put("installed", app.installed()).put("number", instance.number()));
        }
        byte[] expected = new JSONObject().put("version", 1).put("owner", owner).put("numbered", numbered)
                .put("badgeStyleSelected", badgeStyleSelected)
                .put("profiles", new JSONArray(ownedProfiles)).put("apps", rows).toString().getBytes(StandardCharsets.UTF_8);
        var output = file.startWrite();
        try { output.write(expected); }
        catch (IOException | RuntimeException failure) { file.failWrite(output); throw failure; }
        file.finishWrite(output);
        if (!Arrays.equals(expected, file.readFully())) throw new IOException("multiapp commit");
    }
}
