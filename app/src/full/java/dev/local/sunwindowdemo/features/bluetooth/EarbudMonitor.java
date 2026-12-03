package dev.local.sunwindowdemo.features.bluetooth;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** One expanded OPPO card owns one channel. All commands are serialized; only the reader blocks on input. */
final class EarbudMonitor implements AutoCloseable {
    static final long FALLBACK_MS = 10_000;
    private final BluetoothDevice device;
    private final EarbudModel model;
    private final Handler main;
    private final BooleanSupplier active;
    private final Consumer<EarbudControl.Result> result;
    private final SharedPreferences storage;
    private final String storageKey;
    private final AncCalibration calibration = new AncCalibration();
    private final ScheduledThreadPoolExecutor worker = new ScheduledThreadPoolExecutor(1);
    private final AtomicBoolean busy = new AtomicBoolean(true);
    private volatile boolean closed;
    private volatile BluetoothSocket socket;
    private volatile EarbudControl.Exchange link;
    private volatile boolean identified;
    private volatile long revision;
    private EarbudControl.NoiseSetting noise;

    EarbudMonitor(Context context, Handler main, BluetoothDevice device, EarbudModel model,
                  BooleanSupplier active, Consumer<EarbudControl.Result> result) {
        this.device = device; this.model = model; this.main = main; this.active = active; this.result = result;
        storage = context.getSharedPreferences("nc-anc-calibration-v1", Context.MODE_PRIVATE);
        storageKey = model.name() + ":oppo-v1";
        worker.setRemoveOnCancelPolicy(true);
        execute(() -> {
            calibration.restore(storage.getString(storageKey, ""), model);
            connect();
        });
        worker.scheduleWithFixedDelay(() -> {
            if (!alive() || !busy.compareAndSet(false, true)) return;
            if (link == null) connect();
            else readOrWrite(null, true, true);
        }, FALLBACK_MS, FALLBACK_MS, TimeUnit.MILLISECONDS);
    }

    boolean busy() { return busy.get(); }

    boolean change(EarbudControl.NoiseSetting desired) {
        if (!alive() || link == null || !identified || !model.supportsSetting(desired)
                || !busy.compareAndSet(false, true)) return false;
        revision++;
        execute(() -> readOrWrite(desired, true, false));
        return true;
    }

    private boolean alive() { return !closed && active.getAsBoolean(); }

    private void connect() {
        if (!alive()) { busy.set(false); return; }
        BluetoothSocket opening = null;
        Runnable timeout = null;
        try {
            if (EarbudModel.identify(device) != model || model.vivo || model.noise == EarbudModel.Noise.NONE) {
                throw new IOException("Accessory identity changed");
            }
            var service = EarbudControl.SERVICE;
            var uuids = device.getUuids();
            if (uuids != null && Arrays.stream(uuids).noneMatch(id -> EarbudControl.SERVICE.equals(id.getUuid()))
                    && Arrays.stream(uuids).anyMatch(id -> EarbudControl.SECOND_SERVICE.equals(id.getUuid()))) {
                service = EarbudControl.SECOND_SERVICE;
            }
            opening = device.createRfcommSocketToServiceRecord(service);
            socket = opening;
            if (!alive()) throw new IOException("Closed");
            BluetoothSocket pending = opening;
            timeout = () -> closeSocket(pending);
            main.postDelayed(timeout, EarbudControl.TIMEOUT_MS);
            opening.connect();
            main.removeCallbacks(timeout);
            if (!alive()) throw new IOException("Closed");
            var channel = new EarbudControl.Exchange(opening.getInputStream(), opening.getOutputStream());
            link = channel;
            channel.listen(frame -> event(channel, frame), failure -> execute(() -> failed(channel)));
            byte[] capabilities = channel.query(0x0100);
            if (capabilities.length <= 2 || capabilities[0] != 0 || (capabilities[2] & 1) == 0
                    || !EarbudControl.hasProduct(channel.query(0x0103), model)) {
                throw new IOException("Accessory capability unavailable");
            }
            identified = true;
            readOrWrite(null, true, true);
        } catch (IOException | RuntimeException error) {
            failed(link);
        } finally {
            if (timeout != null) main.removeCallbacks(timeout);
            if (closed) closeSocket(opening);
        }
    }

    private void readOrWrite(EarbudControl.NoiseSetting desired, boolean readMode, boolean readBattery) {
        var channel = link;
        if (!alive() || channel == null) { busy.set(false); return; }
        revision++;
        String error = "";
        EarbudControl.Battery battery = null;
        try {
            if (desired != null) {
                // The pre-write read also prevents an old UI/notification state from training a false transition.
                var before = channel.readMode(model);
                if (before == null) throw new IOException("Missing pre-write state");
                calibration.beginWrite();
                byte[] ack = channel.query(0x0404, EarbudControl.oppoSetPayload(model, desired));
                // Some buds deliver the state event just after the write acknowledgement.
                // Keep calibration open for that event, then independently read the actual state.
                if (ack.length > 0 && ack[0] == 0) calibration.awaitNotification(250);
                noise = channel.readMode(model);
                boolean confirmed = ack.length > 0 && ack[0] == 0 && desired.matches(noise);
                calibration.finishWrite(before, noise, confirmed);
                storage.edit().putString(storageKey, calibration.save()).apply();
                if (!confirmed) error = ack.length > 0 && ack[0] == 0x0e ? "请先戴上耳机" : EarbudControl.UNCONFIRMED;
            } else if (readMode) {
                noise = channel.readMode(model);
                if (noise == null) error = EarbudControl.MODE_UNAVAILABLE;
            }
            if (readBattery) battery = EarbudControl.decodeBattery(channel.query(0x0106));
            busy.set(false);
            deliver(new EarbudControl.Result(new EarbudControl.Snapshot(battery, noise), error, "MONITOR_READ"), revision);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            failed(channel);
        } catch (IOException | RuntimeException failure) { failed(channel); }
    }

    private void event(EarbudControl.Exchange channel, EarbudControl.Exchange.Frame frame) {
        if (!alive() || link != channel || !identified) return;
        var updated = calibration.event(frame.command(), frame.payload());
        if (updated == null) return;
        long seen = revision;
        execute(() -> {
            if (link != channel || busy.get() || seen != revision) return;
            noise = updated;
            deliver(new EarbudControl.Result(new EarbudControl.Snapshot(null, noise), "", "NOTIFICATION"), seen);
        });
    }

    private void failed(EarbudControl.Exchange channel) {
        if (channel != link) return;
        link = null; identified = false; revision++;
        closeSocket(socket); socket = null;
        calibration.disconnected(); noise = null; busy.set(false);
        deliver(new EarbudControl.Result(null, EarbudControl.MODE_UNAVAILABLE, "MONITOR_DISCONNECTED"), revision);
    }

    private void deliver(EarbudControl.Result value, long seen) {
        main.post(() -> { if (alive() && seen == revision) result.accept(value); });
    }

    private void execute(Runnable action) {
        if (closed) return;
        try { worker.execute(action); } catch (RejectedExecutionException ignored) { }
    }

    private static void closeSocket(BluetoothSocket socket) {
        if (socket != null) try { socket.close(); } catch (IOException ignored) { }
    }

    @Override public void close() {
        closed = true; revision++; identified = false;
        closeSocket(socket);
        worker.shutdownNow();
    }
}
