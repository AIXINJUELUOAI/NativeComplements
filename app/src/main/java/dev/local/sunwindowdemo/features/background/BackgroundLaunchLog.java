package dev.local.sunwindowdemo.features.background;

import android.content.Context;
import android.os.Bundle;
import android.util.AtomicFile;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Set;
import java.util.regex.Pattern;

/** Structured launch decisions and observations, independent of logcat or manual recording. */
public final class BackgroundLaunchLog {
    static final String REPORT = "launch_events", READ = "read_launch_events", EVENTS = "events";
    public static final String HEADER = "wall_ms\troute\tresult\tsource_uid\ttarget_package\ttarget_uid\tcomponent\tprocess\tpid\n";
    static final int MAX_BATCH_EVENTS = 32, MAX_EVENTS = 256;
    private static final int MAX_NAME = 255;
    // 3 names, 2 route/result tokens (up to 32 each), 3 ints, 1 long, and separators.
    private static final int MAX_ROW_BYTES = 3 * MAX_NAME + 2 * 32 + 3 * 11 + 19 + 9;
    private static final int MAX_FILE_BYTES = MAX_EVENTS * MAX_ROW_BYTES;
    private static final Pattern PACKAGE = Pattern.compile("[a-zA-Z0-9_]+(?:\\.[a-zA-Z0-9_]+)*");
    private static final Pattern COMPONENT = Pattern.compile(PACKAGE.pattern() + "/[a-zA-Z0-9_.$]+");
    private static final Pattern PROCESS = Pattern.compile("(?:[a-zA-Z0-9_.$]*:)?[a-zA-Z0-9_.$]+");
    private static final Set<String> ROUTES = Set.of("BOOT_LOCKED", "BOOT", "BROADCAST", "STARTED_SERVICE",
        "BOUND_SERVICE", "PROVIDER", "ACTIVITY", "OTHER", "JOB", "ALARM", "ACCOUNT", "SYNC", "NFC_HCE", "NOTIFICATION_LISTENER",
        "ACCOUNT_FEATURES", "ACCOUNT_TOKEN", "ACCOUNT_ADD", "ACCOUNT_LABEL", "ACCOUNT_LOGIN", "ACCOUNT_OTHER", "ACCOUNT_UNKNOWN", "ACCOUNT_WARM",
        "BROADCAST_TIME", "BROADCAST_WIDGET", "BROADCAST_PACKAGE", "BROADCAST_STATE",
        "SYNC_PERIODIC", "SYNC_AUTOMATIC", "SYNC_PROBE", "COMPANION", "COMPANION_PRIMARY", "COMPANION_SECONDARY",
        "COMPANION_PRESENCE", "COMPANION_ACTION", "COMPANION_REBIND",
        "SERVICE_RESTART");
    private static final Set<String> RESULTS = Set.of("BLOCKED_OFF", "BLOCKED_COLD", "BLOCKED_BACKGROUND", "BLOCKED_STALE", "ALLOWED_ON",
        "ALLOWED_NATIVE", "ALLOWED_ROLE", "ALLOWED_UNKNOWN", "ALLOWED_UNREADY", "PROCESS_STARTED", "DELIVERED", "ALLOWED_ACCOUNT_UI",
        "ALLOWED_ACCOUNT_PRIVILEGED", "ALLOWED_ACCOUNT_VISIBLE", "ALLOWED_ACCOUNT_NOT_VISIBLE", "BLOCKED_ACCOUNT_RATE");

    private BackgroundLaunchLog() {}

    static Bundle event(String route, String result, int sourceUid, String targetPackage,
                        int targetUid, String component, String process, int pid, long when) {
        Bundle row = new Bundle();
        row.putString("route", route);
        row.putString("result", result);
        row.putInt("source_uid", sourceUid);
        row.putString("target_package", targetPackage);
        row.putInt("target_uid", targetUid);
        row.putString("component", component);
        row.putString("process", process);
        row.putInt("pid", pid);
        row.putLong("wall_ms", when);
        return row;
    }

    /** Synchronous best effort: the host must batch and call only off AM locks. */
    static boolean report(Context context, ArrayList<Bundle> events) {
        if (context == null || events == null || events.isEmpty() || events.size() > MAX_BATCH_EVENTS) return false;
        try {
            ArrayList<String> rows = new ArrayList<>(events.size());
            for (Bundle event : events) {
                if (event == null) continue;
                String route = event.getString("route"), result = event.getString("result");
                long when = event.getLong("wall_ms");
                int sourceUid = event.getInt("source_uid", -1), targetUid = event.getInt("target_uid", -1);
                int pid = event.getInt("pid", -1);
                if (!allowed(route, result) || when <= 0 || sourceUid < -1 || targetUid < -1 || pid < -1) continue;
                rows.add(String.join("\t", Long.toString(when), route, result, Integer.toString(sourceUid),
                        name(event.getString("target_package"), PACKAGE), Integer.toString(targetUid),
                        name(event.getString("component"), COMPONENT), name(event.getString("process"), PROCESS),
                        Integer.toString(pid)));
            }
            if (rows.isEmpty()) return true;
            Bundle ack = context.getContentResolver().call(BackgroundStore.URI, REPORT, String.join("\n", rows), null);
            return ack != null && ack.getBoolean("saved");
        } catch (RuntimeException ignored) { return false; }
    }

    private static boolean allowed(String route, String result) {
        return route != null && result != null && ROUTES.contains(route) && RESULTS.contains(result);
    }

    private static String name(String value, Pattern pattern) { return validName(value, pattern) ? value : ""; }

    private static boolean validName(String value, Pattern pattern) {
        return value != null && value.length() <= MAX_NAME && (value.isEmpty() || pattern.matcher(value).matches());
    }

    private static boolean validId(String value) {
        int id = Integer.parseInt(value);
        return id >= -1 && value.equals(Integer.toString(id));
    }

    private static boolean validRow(String row) {
        if (row.length() >= MAX_ROW_BYTES) return false;
        String[] fields = row.split("\t", 10);
        if (fields.length != 9 || !allowed(fields[1], fields[2])) return false;
        try {
            long when = Long.parseLong(fields[0]);
            return when > 0 && fields[0].equals(Long.toString(when)) && validId(fields[3])
                    && validName(fields[4], PACKAGE) && validId(fields[5]) && validName(fields[6], COMPONENT)
                    && validName(fields[7], PROCESS) && validId(fields[8]);
        } catch (NumberFormatException invalid) { return false; }
    }

    private static AtomicFile file(Context context) {
        return new AtomicFile(new File(context.createDeviceProtectedStorageContext().getNoBackupFilesDir(),
                "background-launches-v1.tsv"));
    }

    private static ArrayList<String> load(AtomicFile file) throws IOException {
        ArrayList<String> rows = new ArrayList<>();
        try (FileInputStream input = file.openRead()) {
            byte[] bytes = input.readNBytes(MAX_FILE_BYTES + 1);
            if (bytes.length <= MAX_FILE_BYTES) {
                String[] stored = new String(bytes, StandardCharsets.US_ASCII).split("\n", MAX_EVENTS + 1);
                if (stored.length <= MAX_EVENTS) {
                    for (String row : stored) if (validRow(row)) rows.add(row);
                }
            }
        } catch (FileNotFoundException absent) { /* No committed log yet. */ }
        return rows;
    }

    // ponytail: one atomic rewrite per host batch (at most 256 rows); no database or worker here.
    static synchronized boolean append(Context context, String batch) {
        if (batch == null || batch.length() > MAX_BATCH_EVENTS * MAX_ROW_BYTES) throw new IllegalArgumentException("launch batch");
        String[] incoming = batch.split("\n", MAX_BATCH_EVENTS + 1);
        if (incoming.length > MAX_BATCH_EVENTS) throw new IllegalArgumentException("launch batch");
        for (String row : incoming) {
            if (!validRow(row)) throw new IllegalArgumentException("launch event");
        }
        AtomicFile target = file(context);
        try {
            ArrayList<String> rows = load(target);
            for (String row : incoming) rows.add(row);
            String contents = String.join("\n", rows.subList(Math.max(0, rows.size() - MAX_EVENTS), rows.size()));
            FileOutputStream output = target.startWrite();
            try {
                output.write(contents.getBytes(StandardCharsets.US_ASCII));
                target.finishWrite(output);
                return true;
            } catch (IOException failure) { target.failWrite(output); }
        } catch (IOException ignored) { /* A diagnostic write cannot affect the platform decision. */ }
        return false;
    }

    /** App-internal export shortcut; cross-process reads are UID-gated in BackgroundProvider. */
    public static synchronized String snapshot(Context context) {
        try { return String.join("\n", load(file(context))); }
        catch (IOException | RuntimeException unavailable) { return ""; }
    }

    public static synchronized void clear(Context context) throws IOException {
        AtomicFile target = file(context);
        target.delete();
        if (target.getBaseFile().exists()) throw new IOException("Cannot delete launch diagnostics");
    }

    public static boolean hasEvents(Context context) {
        try { return file(context).getBaseFile().length() > 0; }
        catch (RuntimeException unavailable) { return false; }
    }
}
