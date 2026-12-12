package dev.local.sunwindowdemo.features.bluetooth;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.os.Handler;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Bounded accessory queries and writes for a connected, bonded headset. */
final class EarbudControl {
    static final UUID SERVICE = UUID.fromString("0000079a-d102-11e1-9b23-00025b00a5a5");
    static final UUID SECOND_SERVICE = UUID.fromString("00001107-d102-11e1-9b23-00025b00a5a5");
    static final int TIMEOUT_MS = 3200;
    static final String UNCONFIRMED = "耳机未确认切换";

    static final String MODE_UNAVAILABLE = "暂未读取耳机档位";

    enum Mode {
        OFF("关闭"), TRANSPARENCY("通透"), ANC("降噪"), ADAPTIVE("自适应");

        final String title;

        Mode(String title) {
            this.title = title;
        }
    }

    enum Strength {
        LIGHT("轻度", 0x40), MEDIUM("中度", 0x20), DEEP("深度", 0x10), SMART("智能", 0x80);

        final String title;
        final int oppoMask;

        Strength(String title, int oppoMask) {
            this.title = title;
            this.oppoMask = oppoMask;
        }
    }

    record NoiseSetting(Mode mode, Strength strength, VivoEarbuds.Effect effect) {
        NoiseSetting(Mode mode, Strength strength) {
            this(mode, strength, null);
        }

        NoiseSetting(Mode mode) {
            this(mode, null);
        }

        boolean matches(NoiseSetting actual) {
            return actual != null && actual.mode == mode
                    && (strength == null || actual.strength == strength)
                    && (effect == null || actual.effect == effect);
        }
    }

    record Battery(BluetoothPanel.Charge left, BluetoothPanel.Charge box, BluetoothPanel.Charge right) {}
    record Snapshot(Battery battery, NoiseSetting noise) {}
    record Result(Snapshot snapshot, String error, String stage) {}

    static boolean canChangeMode(NoiseSetting current, boolean busy, String error) {
        return current != null && !busy && error.isEmpty();
    }

    private final Handler main;
    private final java.util.concurrent.Executor executor = Executors.newSingleThreadExecutor();

    EarbudControl(Handler main) {
        this.main = main;
    }

    Request request(BluetoothDevice device, EarbudModel model, NoiseSetting desired, boolean readMode, boolean readBattery,
                    BooleanSupplier active, Consumer<Result> complete) {
        var job = new Request();
        executor.execute(() -> {
            main.postDelayed(job.timeout, TIMEOUT_MS);
            Result result = unavailable(job, desired, readMode);
            try {
                if (!job.cancelled && active.getAsBoolean()) result = run(job, device, model, desired, readMode, readBattery, active);
            } catch (IOException | RuntimeException unavailable) {
                result = unavailable(job, desired, readMode);
            }
            Result completed = result;
            main.post(() -> {
                main.removeCallbacks(job.timeout);
                if (!job.cancelled) complete.accept(completed);
            });
        });
        return job;
    }

    private static Result unavailable(Request job, NoiseSetting desired, boolean readMode) {
        return new Result(null, desired != null ? UNCONFIRMED : readMode ? MODE_UNAVAILABLE : "",
                job.stage);
    }

    static final class Request {
        private String stage = "DEVICE";
        private volatile boolean cancelled;
        private boolean timedOut;
        private BluetoothSocket socket;
        private final Runnable timeout = () -> closeSocket(true);

        synchronized boolean setSocket(BluetoothSocket socket) {
            if (cancelled || timedOut) return false;
            this.socket = socket;
            return true;
        }

        void cancel() {
            cancelled = true;
            closeSocket(false);
        }

        private void closeSocket(boolean timeout) {
            BluetoothSocket closing;
            synchronized (this) {
                if (timeout) timedOut = true;
                closing = socket;
                socket = null;
            }
            if (closing == null) return;
            try {
                closing.close();
            } catch (IOException ignored) { }
        }

        synchronized boolean active() {
            return !cancelled && !timedOut;
        }
    }

    private static Result run(Request job, BluetoothDevice device, EarbudModel model, NoiseSetting desired, boolean readMode,
                              boolean readBattery, BooleanSupplier active) throws IOException {
        if (!model.hasVendorBattery() || !model.supportsSetting(desired) || EarbudModel.identify(device) != model) {
            return unavailable(job, desired, readMode);
        }
        job.stage = "CONNECT";
        UUID selected = SERVICE;
        var uuids = device.getUuids();
        if (model.vivo) {
            if (uuids == null || Arrays.stream(uuids).noneMatch(uuid -> VivoEarbuds.SERVICE.equals(uuid.getUuid()))) {
                return unavailable(job, desired, readMode);
            }
            selected = VivoEarbuds.SERVICE;
        } else if (uuids != null && Arrays.stream(uuids).noneMatch(uuid -> SERVICE.equals(uuid.getUuid()))
                && Arrays.stream(uuids).anyMatch(uuid -> SECOND_SERVICE.equals(uuid.getUuid()))) {
            selected = SECOND_SERVICE;
        }
        BluetoothSocket socket = device.createRfcommSocketToServiceRecord(selected);
        if (!job.setSocket(socket)) {
            socket.close();
            return unavailable(job, desired, readMode);
        }
        try {
            try {
                socket.connect();
            } catch (IOException failure) {
                if (model != EarbudModel.VIVO_TWS_5 || !readMode) throw failure;
                return new Result(null, "连接失败，请退出 vivo 耳机 App 后重试", job.stage);
            }
            if (model.vivo) {
                job.stage = "VIVO_LINK";
                return VivoEarbuds.run(socket.getInputStream(), socket.getOutputStream(), model, desired,
                        readMode, readBattery,
                        () -> job.active() && active.getAsBoolean());
            }
            var link = new Exchange(socket.getInputStream(), socket.getOutputStream());
            job.stage = "HANDSHAKE";
            byte[] capabilities = link.query(0x0100);
            if (capabilities.length == 0 || capabilities[0] != 0) return unavailable(job, desired, readMode);
            job.stage = "PRODUCT";
            if (!hasProduct(link.query(0x0103), model)) return unavailable(job, desired, readMode);

            boolean supportsAnc = model.noise != EarbudModel.Noise.NONE && capabilities.length > 2 && (capabilities[2] & 1) != 0;
            NoiseSetting confirmed = null;
            String error = "";
            if (readMode || desired != null) {
                job.stage = "CAPABILITY";
                error = unavailable(job, desired, readMode).error();
                if (supportsAnc && job.active() && active.getAsBoolean()) {
                    byte[] ack = null;
                    if (desired != null) {
                        job.stage = "WRITE";
                        ack = link.query(0x0404, oppoSetPayload(model, desired));
                        if (ack.length > 0 && ack[0] == 0x0e) error = "请先戴上耳机";
                    }
                    job.stage = "READ_MODE";
                    try {
                        confirmed = link.readMode(model);
                    } catch (IOException ignored) { }
                    if (desired == null ? confirmed != null : desired.matches(confirmed) && ack.length > 0 && ack[0] == 0) {
                        error = "";
                    }
                }
            }

            Battery battery = null;
            if (readBattery && job.active() && active.getAsBoolean()) {
                try {
                    battery = decodeBattery(link.query(0x0106));
                } catch (IOException ignored) { }
            }
            return new Result(new Snapshot(battery, confirmed), error, job.stage);
        } finally {
            job.closeSocket(false);
        }
    }

    static boolean hasProduct(byte[] value, EarbudModel model) {
        return value.length >= 4 && value[0] == 0
                && (value[1] & 255 | (value[2] & 255) << 8 | (value[3] & 255) << 16) == model.oppoProduct;
    }

    static Battery decodeBattery(byte[] value) {
        if (value.length < 2 || value[0] != 0 || 2 + 2 * (value[1] & 255) != value.length) return null;
        var charge = new BluetoothPanel.Charge[3];
        for (int i = 2; i < value.length; i += 2) {
            int part = value[i] & 255;
            int level = value[i + 1] & 127;
            // These reports use zero as an unavailable endpoint and 0x7f as unknown.
            if (part >= 1 && part <= 3 && level > 0 && level <= 100) {
                charge[part - 1] = new BluetoothPanel.Charge(level, (value[i + 1] & 128) != 0);
            }
        }
        return new Battery(charge[0], charge[2], charge[1]);
    }

    static int[] oppoSetPayload(EarbudModel model, NoiseSetting desired) {
        if (desired.mode() == Mode.ADAPTIVE) return new int[]{1, 1, 0, 8};
        if (desired.strength() != null) {
            int mask = model.noise == EarbudModel.Noise.EARLY_X
                    ? desired.strength() == Strength.LIGHT ? 4 : 8 : desired.strength().oppoMask;
            return new int[]{1, 1, mask};
        }
        int mask = switch (model.noise) {
            case EARLY_X -> switch (desired.mode()) {
                case OFF -> 1;
                case TRANSPARENCY -> 2;
                default -> 8;
            };
            case EARLY -> switch (desired.mode()) {
                case OFF -> 2;
                case TRANSPARENCY -> 4;
                default -> 1;
            };
            default -> switch (desired.mode()) {
                case OFF -> 1;
                case TRANSPARENCY -> 4;
                default -> 2;
            };
        };
        return new int[]{1, 1, mask};
    }

    static NoiseSetting decodeMode(byte[] value, EarbudModel model) {
        if (value.length < 4 || value.length > 7 || value[0] != 0 || value[1] != 1 || value[2] != 1) return null;
        int mask = 0;
        for (int i = 3; i < value.length; i++) mask |= (value[i] & 255) << ((i - 3) * 8);
        if (model.noise == EarbudModel.Noise.EARLY_X) {
            return switch (mask) {
                case 1 -> new NoiseSetting(Mode.OFF);
                case 2 -> new NoiseSetting(Mode.TRANSPARENCY);
                case 4 -> new NoiseSetting(Mode.ANC, Strength.LIGHT);
                case 8 -> new NoiseSetting(Mode.ANC, Strength.DEEP);
                default -> null;
            };
        }
        if (model.noise == EarbudModel.Noise.EARLY) {
            return switch (mask) {
                case 1 -> new NoiseSetting(Mode.ANC);
                case 2 -> new NoiseSetting(Mode.OFF);
                case 4, 8 -> new NoiseSetting(Mode.TRANSPARENCY);
                default -> null;
            };
        }
        if (model.noise == EarbudModel.Noise.ADAPTIVE && (mask == 0x0800
                || model == EarbudModel.OPPO_X4 && (mask == 0x1000 || mask == 0x2000 || mask == 0x4000))) {
            return new NoiseSetting(Mode.ADAPTIVE);
        }
        for (Strength strength : model.strengths()) {
            if (strength.oppoMask == mask) return new NoiseSetting(Mode.ANC, strength);
        }
        // Air4 Pro reports these basic modes as well as the extended masks below.
        if (model == EarbudModel.OPPO_AIR4_PRO) {
            if (mask == 0x01) return new NoiseSetting(Mode.OFF);
            if (mask == 0x04) return new NoiseSetting(Mode.TRANSPARENCY);
        }
        return switch (mask) {
            case 0x08 -> new NoiseSetting(Mode.OFF);
            case 0x100, 0x200 -> new NoiseSetting(Mode.TRANSPARENCY);
            case 0x02, 0x10, 0x20, 0x40, 0x80 -> new NoiseSetting(Mode.ANC);
            default -> null;
        };
    }

    static final class Exchange {
        record Frame(int command, int token, byte[] payload) {}
        private final InputStream input;
        private final OutputStream output;
        private int sequence;
        private java.util.concurrent.BlockingQueue<Frame> replies;
        private volatile IOException failure;

        Exchange(InputStream input, OutputStream output) {
            this.input = input;
            this.output = output;
        }

        void listen(Consumer<Frame> events, Consumer<IOException> failed) {
            replies = new java.util.concurrent.ArrayBlockingQueue<>(64);
            Thread reader = new Thread(() -> {
                try {
                    for (;;) {
                        Frame frame = read();
                        if (clock(frame)) continue;
                        if ((frame.command() & 0x8000) == 0) events.accept(frame);
                        else if (!replies.offer(frame)) throw new IOException("Accessory reply overflow");
                    }
                } catch (IOException | RuntimeException error) {
                    failure = error instanceof IOException io ? io : new IOException(error);
                    replies.offer(new Frame(-1, -1, new byte[0]));
                    failed.accept(failure);
                }
            }, "NC-ANC-reader");
            reader.setDaemon(true);
            reader.start();
        }

        NoiseSetting readMode(EarbudModel model) throws IOException {
            return decodeMode(query(0x010c, 1, 1), model);
        }

        byte[] query(int command, int... payload) throws IOException {
            int token = command == 0x0106 ? 0xf0 : nextToken();
            send(command, token, payload);
            long until = System.nanoTime() + TIMEOUT_MS * 1_000_000L;
            for (int frames = 0; frames < 32; frames++) {
                Frame frame;
                if (replies == null) frame = read();
                else try {
                    if (failure != null) throw failure;
                    frame = replies.poll(Math.max(0, until - System.nanoTime()), java.util.concurrent.TimeUnit.NANOSECONDS);
                    if (failure != null) throw failure;
                    if (frame == null) throw new IOException("Accessory reply timeout");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt(); throw new IOException(interrupted);
                }
                if (clock(frame)) continue;
                if (frame.command() == (command | 0x8000) && frame.token() == token) return frame.payload();
            }
            throw new IOException("Missing reply");
        }

        private int nextToken() {
            sequence = sequence % 255 + 1;
            if (sequence == 0xf0) sequence++;
            return sequence;
        }

        private Frame read() throws IOException {
            if (readByte() != 0xaa) throw new IOException("Unexpected frame marker");
            int length = readByte();
            if ((length & 128) != 0) length = (length & 127) | readByte() << 7;
            if (length < 7 || length > 512) throw new IOException("Unexpected frame length");
            byte[] body = input.readNBytes(length);
            if (body.length != length) throw new EOFException();
            int size = (body[5] & 255) | (body[6] & 255) << 8;
            if (body[0] != 0 || body[1] != 0 || size != length - 7) throw new IOException("Invalid accessory frame");
            return new Frame((body[2] & 255) | (body[3] & 255) << 8, body[4] & 255, Arrays.copyOfRange(body, 7, length));
        }

        private boolean clock(Frame frame) throws IOException {
            if (frame.command() != 0x0500 || frame.payload().length != 0) return false;
            int seconds = (int) (System.currentTimeMillis() / 1000L);
            send(0x8500, frame.token(), 0, seconds, seconds >>> 8, seconds >>> 16, seconds >>> 24);
            return true;
        }

        private synchronized void send(int command, int token, int... payload) throws IOException {
            byte[] frame = new byte[9 + payload.length];
            frame[0] = (byte) 0xaa;
            frame[1] = (byte) (7 + payload.length);
            frame[4] = (byte) command;
            frame[5] = (byte) (command >> 8);
            frame[6] = (byte) token;
            frame[7] = (byte) payload.length;
            for (int i = 0; i < payload.length; i++) frame[9 + i] = (byte) payload[i];
            output.write(frame);
            output.flush();
        }

        private int readByte() throws IOException {
            int value = input.read();
            if (value < 0) throw new EOFException();
            return value;
        }
    }
}
