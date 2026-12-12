package dev.local.sunwindowdemo.features.bluetooth;

import java.io.BufferedOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** vivo TWS GAIA control and battery reports over the bonded accessory's SDP service. */
final class VivoEarbuds {
    static final UUID SERVICE = UUID.fromString("00000837-d102-11e1-9b23-00025b00a5a5");
    private static final int CORE = 0x000a;
    private static final int VIVO = 0x001b;
    private static final int GET_VERSION = 0x0300;
    private static final int GET_BATTERY = 0x0207;
    private static final int GET_MODE = 0x0230;
    private static final int SET_MODE = 0x0130;

    private VivoEarbuds() {}

    // Standard TWS 5, firmware 2.10.5. ANC and transparency retain independent presets.
    enum Effect {
        AUTO(EarbudControl.Mode.ANC, 3, "自动调节"),
        LIGHT(EarbudControl.Mode.ANC, 1, "轻度降噪"),
        NORMAL(EarbudControl.Mode.ANC, 0, "常规降噪"),
        DEEP(EarbudControl.Mode.ANC, 2, "通用"),
        PLANE(EarbudControl.Mode.ANC, 5, "飞机"),
        METRO(EarbudControl.Mode.ANC, 6, "地铁"),
        BUS(EarbudControl.Mode.ANC, 7, "公交"),
        STANDARD(EarbudControl.Mode.TRANSPARENCY, 1, "标准通透"),
        VOICE(EarbudControl.Mode.TRANSPARENCY, 2, "人声增强");

        final EarbudControl.Mode mode;
        final int code;
        final String title;

        Effect(EarbudControl.Mode mode, int code, String title) {
            this.mode = mode;
            this.code = code;
            this.title = title;
        }

        EarbudControl.NoiseSetting setting() {
            return new EarbudControl.NoiseSetting(mode, null, this);
        }
    }

    private static boolean usesModeV4(EarbudModel model) {
        return model == EarbudModel.VIVO_TWS_4 || model == EarbudModel.VIVO_TWS_5
                || model == EarbudModel.VIVO_TWS_5_VARIANT;
    }

    static EarbudControl.Result run(InputStream input, OutputStream output, EarbudModel model,
                                    EarbudControl.NoiseSetting desired, boolean readMode, boolean readBattery,
                                    BooleanSupplier active) throws IOException {
        // TWS 5 can ignore split RFCOMM writes. send() flushes after each complete frame.
        Exchange link = new Exchange(input, model == EarbudModel.VIVO_TWS_5
                ? new BufferedOutputStream(output, 64) : output);
        byte[] version = link.query(4, CORE, GET_VERSION, new byte[0]);
        if (version.length < 2 || version[0] != 0 || !active.getAsBoolean()) {
            return failure(desired, readMode, "VIVO_HANDSHAKE");
        }
        int modeVersion = usesModeV4(model) ? 4 : 3;
        byte[] modeQuery = modeVersion == 4 ? new byte[]{0} : new byte[0];
        EarbudControl.NoiseSetting confirmed = null;
        String error = "";
        String stage = "VIVO_BATTERY";

        if (readMode && active.getAsBoolean()) {
            stage = "VIVO_READ_MODE";
            try {
                byte[] current = link.query(modeVersion, VIVO, GET_MODE, modeQuery);
                confirmed = decodeSetting(current, model);
                if (desired != null && !desired.matches(confirmed) && active.getAsBoolean()) {
                    byte[] change = modePayload(current, model, desired);
                    if (change == null) {
                        error = EarbudControl.UNCONFIRMED;
                    } else {
                        stage = "VIVO_WRITE_MODE";
                        byte[] reply = link.query(modeVersion, VIVO, SET_MODE, change);
                        if (reply.length >= 3 && reply[0] == 0 && reply[1] == 3 && reply[2] == 0) {
                            error = "\u8bf7\u5148\u6234\u4e0a\u8033\u673a";
                        }
                        stage = "VIVO_VERIFY_MODE";
                        confirmed = decodeSetting(link.query(modeVersion, VIVO, GET_MODE, modeQuery), model);
                        if (!desired.matches(confirmed) && error.isEmpty()) error = EarbudControl.UNCONFIRMED;
                    }
                } else if (confirmed == null) {
                    error = EarbudControl.MODE_UNAVAILABLE;
                }
            } catch (IOException unavailable) {
                error = desired == null ? EarbudControl.MODE_UNAVAILABLE : EarbudControl.UNCONFIRMED;
            }
        }

        EarbudControl.Battery battery = null;
        if (readBattery && active.getAsBoolean()) {
            try {
                battery = decodeBattery(link.query(4, VIVO, GET_BATTERY, new byte[0]));
            } catch (IOException unavailable) { }
        }
        return new EarbudControl.Result(new EarbudControl.Snapshot(battery, confirmed), error, stage);
    }

    private static EarbudControl.Result failure(EarbudControl.NoiseSetting desired, boolean readMode, String stage) {
        return new EarbudControl.Result(null,
                desired != null ? EarbudControl.UNCONFIRMED : readMode ? EarbudControl.MODE_UNAVAILABLE : "", stage);
    }

    static EarbudControl.Battery decodeBattery(byte[] payload) {
        if (payload.length != 5 || payload[0] != 0) return null;
        int flags = payload[4] & 255;
        return new EarbudControl.Battery(charge(payload[1], flags, 1), charge(payload[3], flags, 4),
                charge(payload[2], flags, 2));
    }

    private static BluetoothPanel.Charge charge(byte raw, int flags, int bit) {
        int level = raw & 255;
        return level <= 100 ? new BluetoothPanel.Charge(level, (flags & bit) != 0) : null;
    }

    static EarbudControl.NoiseSetting decodeSetting(byte[] payload, EarbudModel model) {
        var mode = decodeMode(payload, model);
        if (mode == null) return null;
        if (model == EarbudModel.VIVO_TWS_5 && payload.length == 4) {
            for (Effect effect : Effect.values()) {
                if (effect.mode == mode && payload[mode == EarbudControl.Mode.ANC ? 2 : 3] == effect.code) {
                    return effect.setting();
                }
            }
        }
        return new EarbudControl.NoiseSetting(mode);
    }

    private static EarbudControl.Mode decodeMode(byte[] payload, EarbudModel model) {
        if (!validSettings(payload)) return null;
        return switch (payload[1]) {
            case 0 -> EarbudControl.Mode.ANC;
            case 1 -> EarbudControl.Mode.OFF;
            case 2 -> EarbudControl.Mode.TRANSPARENCY;
            case 4 -> model.supports(EarbudControl.Mode.ADAPTIVE) ? EarbudControl.Mode.ADAPTIVE : null;
            default -> null;
        };
    }

    static byte[] modePayload(byte[] current, EarbudModel model, EarbudControl.NoiseSetting desired) {
        if (decodeMode(current, model) == null || !model.supportsSetting(desired)) return null;
        int length = current.length - 1;
        if (model == EarbudModel.VIVO_TWS_3E && length != 2
                || model == EarbudModel.VIVO_AIR3_PRO && length != 3
                || usesModeV4(model) && length < 3) return null;
        byte[] next = Arrays.copyOfRange(current, 1, current.length);
        if (desired.effect() != null) {
            if (length != 3) return null;
            next[desired.mode() == EarbudControl.Mode.ANC ? 1 : 2] = (byte) desired.effect().code;
        }
        next[0] = switch (desired.mode()) {
            case ANC -> 0;
            case OFF -> 1;
            case TRANSPARENCY -> 2;
            case ADAPTIVE -> 4;
        };
        return next;
    }

    private static boolean validSettings(byte[] payload) {
        return (payload.length == 3 || payload.length == 4 || payload.length == 8) && payload[0] == 0;
    }

    private record Frame(int vendor, int command, byte[] payload) {}

    private static final class Exchange {
        private final InputStream input;
        private final OutputStream output;

        Exchange(InputStream input, OutputStream output) {
            this.input = input;
            this.output = output;
        }

        byte[] query(int version, int vendor, int command, byte[] payload) throws IOException {
            send(version, vendor, command, payload);
            for (int i = 0; i < 32; i++) {
                Frame frame = read();
                if (frame.vendor() == vendor && frame.command() == (command | 0x8000)) return frame.payload();
                if (frame.vendor() == VIVO && frame.command() == 0x4003) {
                    send(3, VIVO, 0xc003, new byte[]{0});
                }
            }
            throw new IOException("Missing GAIA reply");
        }

        private void send(int version, int vendor, int command, byte[] payload) throws IOException {
            output.write(new byte[]{(byte) 0xff, (byte) version, 0, (byte) payload.length,
                    (byte) (vendor >>> 8), (byte) vendor, (byte) (command >>> 8), (byte) command});
            output.write(payload);
            output.flush();
        }

        private Frame read() throws IOException {
            int marker = readByte();
            if (marker != 0xff) throw new IOException("Unexpected GAIA frame");
            int version = readByte();
            int flags = readByte();
            int length = readByte();
            int checksum = marker ^ version ^ flags ^ length;
            if ((flags & ~3) != 0) throw new IOException("Unexpected GAIA flags");
            if ((flags & 2) != 0) {
                int low = readByte();
                checksum ^= low;
                length = (length << 8) | low;
            }
            if (length > 512) throw new IOException("Unexpected GAIA payload length");
            byte[] body = input.readNBytes(4 + length);
            if (body.length != 4 + length) throw new EOFException();
            if ((flags & 1) != 0) {
                for (byte value : body) checksum ^= value & 255;
                if (readByte() != checksum) throw new IOException("Invalid GAIA checksum");
            }
            int vendor = (body[0] & 255) << 8 | body[1] & 255;
            int command = (body[2] & 255) << 8 | body[3] & 255;
            return new Frame(vendor, command, Arrays.copyOfRange(body, 4, body.length));
        }

        private int readByte() throws IOException {
            int value = input.read();
            if (value < 0) throw new EOFException();
            return value;
        }
    }
}
