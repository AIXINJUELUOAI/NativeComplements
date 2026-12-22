package dev.local.sunwindowdemo.features.background;

import android.util.AtomicFile;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;

/** Device-protected stop records only. Never persists pending launches or process IDs. */
final class StartupStops {
    private final AtomicFile file;

    StartupStops(File directory) {
        file = new AtomicFile(new File(directory, "startup_stops.json"));
    }

    Set<StartupControl.Stop> read() throws IOException, JSONException {
        if (!file.getBaseFile().exists() && !new File(file.getBaseFile() + ".bak").exists()) return Set.of();
        try (var input = file.openRead()) {
            byte[] bytes = input.readNBytes(1 << 20);
            if (input.read() != -1) throw new IOException("startup stop records exceed the limit");
            Set<StartupControl.Stop> stops = new HashSet<>();
            var data = new JSONArray(new String(bytes, StandardCharsets.UTF_8));
            for (int i = 0; i < data.length(); i++) {
                var row = data.getJSONArray(i);
                int uid = row.getInt(1);
                int user = row.optInt(5, 0);
                long serial = row.optLong(6, 0);
                if (StartupUserAccess.userId(uid) != user || user < 0 || serial < 0) continue;
                var app = new StartupControl.Identity(row.getString(0), uid, row.getLong(2), new StartupControl.User(user, serial));
                stops.add(new StartupControl.Stop(app, StartupControl.Kind.valueOf(row.getString(3)), row.getString(4)));
            }
            return stops;
        }
    }

    void write(Set<StartupControl.Stop> stops) throws IOException {
        var data = new JSONArray();
        for (var stop : stops) {
            var app = stop.app();
            data.put(new JSONArray().put(app.pkg()).put(app.uid()).put(app.installed())
                    .put(stop.kind().name()).put(stop.name()).put(app.user().id()).put(app.user().serial()));
        }
        File root = file.getBaseFile().getParentFile();
        if (root != null && !root.isDirectory() && !root.mkdirs() && !root.isDirectory())
            throw new IOException("startup stops directory");
        FileOutputStream out = file.startWrite();
        try {
            out.write(data.toString().getBytes(StandardCharsets.UTF_8));
            file.finishWrite(out);
        } catch (IOException | RuntimeException error) {
            file.failWrite(out);
            throw error;
        }
    }
}
