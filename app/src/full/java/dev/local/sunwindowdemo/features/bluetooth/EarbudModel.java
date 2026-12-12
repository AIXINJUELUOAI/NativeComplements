package dev.local.sunwindowdemo.features.bluetooth;

import android.bluetooth.BluetoothDevice;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Map;

enum EarbudModel {
    UNKNOWN,
    SYSTEM_TWS,
    OPPO_X(0x061410, Noise.EARLY_X),
    OPPO_FREE2(0x062010, Noise.EARLY),
    OPPO_AIR2_PRO(0x063810, Noise.EARLY),
    OPPO_X2(0x063c10, Noise.STANDARD),
    OPPO_FREE2I(0x064010, Noise.EARLY),
    OPPO_BUDS2(0x064810, Noise.NONE),
    OPPO_AIR3(0x064c10, Noise.NONE),
    OPPO_AIR3_PRO(0x065c10, Noise.STANDARD),
    OPPO_FREE3(0x066010, Noise.STANDARD),
    OPPO_X3I(0x066810, Noise.STANDARD),
    OPPO_AIR3I(0x067010, Noise.NONE),
    OPPO_X3(0x067410, Noise.STANDARD),
    OPPO_AIR4_PRO(0x067c10, Noise.STANDARD),
    OPPO_BUDS2_PRO(0x068010, Noise.NONE),
    OPPO_FREE4(0x068c10, Noise.ADAPTIVE),
    OPPO_AIR4(0x069010, Noise.EARLY),
    OPPO_AIR4I(0x069850, Noise.NONE),
    OPPO_BUDS3_PRO_PLUS(0x06a010, Noise.EARLY),
    OPPO_BUDS3(0x06a450, Noise.NONE),
    OPPO_BUDS3_PRO(0x06a850, Noise.NONE),
    OPPO_AIR4_NEW(0x06b050, Noise.NONE),
    OPPO_CLIP(0x06b810, Noise.NONE),
    OPPO_X3S(0x06bc10, Noise.ADAPTIVE),
    OPPO_FREE4_DYNAUDIO(0x06c010, Noise.ADAPTIVE),
    OPPO_AIR5_PRO(0x06c410, Noise.STANDARD),
    OPPO_AIR5S(0x06c810, Noise.STANDARD),
    OPPO_AIR5(0x06d810, Noise.STANDARD),
    OPPO_CLIP2(0x06e010, Noise.NONE),
    OPPO_AIR5S_STAR(0x06e810, Noise.STANDARD),
    OPPO_X4(0x06ec10, Noise.ADAPTIVE),
    OPPO_AIR4S(0x06f010, Noise.EARLY),
    VIVO_AIR3_PRO(Noise.STANDARD),
    VIVO_TWS_3E(Noise.STANDARD),
    VIVO_TWS_4(Noise.ADAPTIVE),
    VIVO_TWS_5(Noise.STANDARD),
    VIVO_TWS_5_VARIANT(Noise.ADAPTIVE);

    enum Noise { NONE, EARLY_X, EARLY, STANDARD, ADAPTIVE }

    private static final Map<String, EarbudModel> OPPO = Map.ofEntries(
            Map.entry("encox", OPPO_X), Map.entry("encofree2", OPPO_FREE2),
            Map.entry("encoair2pro", OPPO_AIR2_PRO), Map.entry("encox2", OPPO_X2),
            Map.entry("encofree2i", OPPO_FREE2I), Map.entry("encobuds2", OPPO_BUDS2),
            Map.entry("encoair3", OPPO_AIR3), Map.entry("encoair3pro", OPPO_AIR3_PRO),
            Map.entry("encofree3", OPPO_FREE3), Map.entry("encox3i", OPPO_X3I),
            Map.entry("encoair3i", OPPO_AIR3I), Map.entry("encox3", OPPO_X3),
            Map.entry("encoair4pro", OPPO_AIR4_PRO), Map.entry("air4pro", OPPO_AIR4_PRO),
            Map.entry("encobuds2pro", OPPO_BUDS2_PRO), Map.entry("encofree4", OPPO_FREE4),
            Map.entry("encoair4", OPPO_AIR4), Map.entry("encoair4i", OPPO_AIR4I),
            Map.entry("encobuds3pro+", OPPO_BUDS3_PRO_PLUS), Map.entry("encobuds3", OPPO_BUDS3),
            Map.entry("encobuds3pro", OPPO_BUDS3_PRO), Map.entry("encoair4新声版", OPPO_AIR4_NEW),
            Map.entry("encoclip", OPPO_CLIP), Map.entry("encox3s", OPPO_X3S),
            Map.entry("encofree4丹拿版", OPPO_FREE4_DYNAUDIO), Map.entry("encoair5pro", OPPO_AIR5_PRO),
            Map.entry("encoair5s", OPPO_AIR5S), Map.entry("encoair5", OPPO_AIR5),
            Map.entry("encoclip2", OPPO_CLIP2), Map.entry("encoair5s星光版", OPPO_AIR5S_STAR),
            Map.entry("encox4", OPPO_X4), Map.entry("encoair4s", OPPO_AIR4S));

    final int oppoProduct;
    final boolean vivo;
    final Noise noise;

    EarbudModel() {
        this(0, false, Noise.NONE);
    }

    EarbudModel(int oppoProduct, Noise noise) {
        this(oppoProduct, false, noise);
    }

    EarbudModel(Noise noise) {
        this(0, true, noise);
    }

    EarbudModel(int oppoProduct, boolean vivo, Noise noise) {
        this.oppoProduct = oppoProduct;
        this.vivo = vivo;
        this.noise = noise;
    }

    boolean hasVendorBattery() {
        return oppoProduct != 0 || vivo;
    }

    boolean supports(EarbudControl.Mode mode) {
        return mode == null || noise != Noise.NONE && (mode != EarbudControl.Mode.ADAPTIVE || noise == Noise.ADAPTIVE);
    }

    List<EarbudControl.Strength> strengths() {
        return switch (this) {
            case OPPO_X -> List.of(EarbudControl.Strength.LIGHT, EarbudControl.Strength.DEEP);
            case OPPO_AIR5S, OPPO_AIR5S_STAR -> List.of(EarbudControl.Strength.LIGHT,
                    EarbudControl.Strength.DEEP, EarbudControl.Strength.SMART);
            case OPPO_X2, OPPO_AIR3_PRO, OPPO_FREE3, OPPO_X3I, OPPO_X3, OPPO_AIR4_PRO,
                    OPPO_FREE4, OPPO_FREE4_DYNAUDIO, OPPO_X3S, OPPO_AIR5_PRO, OPPO_AIR5, OPPO_X4 ->
                    List.of(EarbudControl.Strength.LIGHT, EarbudControl.Strength.MEDIUM,
                            EarbudControl.Strength.DEEP, EarbudControl.Strength.SMART);
            default -> List.of();
        };
    }

    boolean supportsSetting(EarbudControl.NoiseSetting setting) {
        if (setting != null && setting.effect() != null) {
            return this == VIVO_TWS_5 && setting.strength() == null && setting.effect().mode == setting.mode();
        }
        return setting == null || supports(setting.mode()) && (setting.strength() == null
                || setting.mode() == EarbudControl.Mode.ANC && strengths().contains(setting.strength()));
    }

    static EarbudModel identify(BluetoothDevice device) {
        try {
            if (device.getBondState() != BluetoothDevice.BOND_BONDED) return UNKNOWN;
            EarbudModel model = fromName(device.getName());
            return model == UNKNOWN ? fromName(device.getAlias()) : model;
        } catch (RuntimeException unavailable) {
            return UNKNOWN;
        }
    }

    static EarbudModel fromName(String name) {
        if (name == null) return UNKNOWN;
        String key = Normalizer.normalize(name, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}+]", "");
        if (key.startsWith("oppo")) key = key.substring(4);
        EarbudModel oppo = OPPO.get(key);
        if (oppo != null) return oppo;
        return switch (key) {
            case "vivotwsair3pro" -> VIVO_AIR3_PRO;
            case "vivotws3e" -> VIVO_TWS_3E;
            case "vivotws4", "vivotws4hifi" -> VIVO_TWS_4;
            case "vivotws5" -> VIVO_TWS_5;
            case "vivotws5hifi", "vivotws5pro" -> VIVO_TWS_5_VARIANT;
            case "vivotws2", "vivotws2e", "vivotws3", "vivotws3pro", "vivotws5e",
                    "vivotwsair", "vivotwsair2", "vivotwsair3",
                    "pixelbuds", "pixelbudsaseries", "pixelbuds2a", "pixelbudspro", "pixelbudspro2",
                    "xiaomibuds3", "xiaomibuds3tpro", "xiaomibuds4", "xiaomibuds4pro",
                    "xiaomibuds5", "xiaomibuds5pro", "xiaomibuds5prowifi", "xiaomibuds5prowifi版", "xiaomibuds6",
                    "redmibuds4", "redmibuds4active", "redmibuds4lite", "redmibuds4pro",
                    "redmibuds5", "redmibuds5a", "redmibuds5pro", "redmibuds6", "redmibuds6active",
                    "redmibuds6lite", "redmibuds6青春版", "redmibuds6play", "redmibuds6pro", "redmibuds7", "redmibuds7pro",
                    "redmibuds8", "redmibuds8pro" -> SYSTEM_TWS;
            default -> UNKNOWN;
        };
    }
}
