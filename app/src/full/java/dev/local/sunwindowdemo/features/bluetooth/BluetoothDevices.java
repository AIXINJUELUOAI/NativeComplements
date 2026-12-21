package dev.local.sunwindowdemo.features.bluetooth;

import dev.local.sunwindowdemo.hook.bridge.Hooks;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.util.Pair;
import dev.local.sunwindowdemo.features.iconlayers.IconImages;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

import static dev.local.sunwindowdemo.features.bluetooth.BluetoothFooterAccess.field;
import static dev.local.sunwindowdemo.features.bluetooth.BluetoothFooterAccess.method;
import static dev.local.sunwindowdemo.features.bluetooth.BluetoothFooterAccess.proxy;

final class BluetoothDevices {
    interface Listener {
        void changed(Map<BluetoothDevice, Connection> devices, BluetoothDevice newHeadset);
    }

    /** Native connection lifetime and one immutable UI reading of it. */
    record Connection(Tracked owner, BluetoothPanel.Device device) {
        boolean current() { return owner.current; }
        boolean sameConnection(Connection other) { return other != null && owner == other.owner; }
    }

    private static final String SYSTEM_UI = "com.android.systemui.";
    private static final String SETTINGS_LIB = "com.android.settingslib.bluetooth.";
    private static final String[] PARTS = {"LEFT", "CASE", "RIGHT"};
    private final Constructor<?> controllerConstructor;
    private final int trackerParameter;
    private final Class<?> controllerCallback;
    private final Class<?> cachedCallback;
    private final Field connected;
    private final Field cachedDevice;
    private final Method addCallback;
    private final Method removeCallback;
    private final Method aclChanged;
    private final Method profileChanged;
    private final Method registerCached;
    private final Method unregisterCached;
    private final Method isConnected;
    private final Method isActiveDevice;
    private final Method cachedName;
    private final Method cachedIcon;
    private final Method batteryLevel;
    private final Method userId;
    private final Field switching;
    private final Field beforeSwitching;
    private final Class<?> metadataListener;
    private final Method registerMetadata;
    private final Method removeMetadata;
    private final int[] batteryKeys;
    private final int[] chargingKeys;
    private final Method getMetadata;
    private final int splitHeadsetKey;

    private volatile Object userTracker;
    private volatile Handler worker;
    private Context context;
    private Listener listener;
    private Object controller;
    private Object subscription;
    private boolean enabled;
    private final Map<BluetoothDevice, Tracked> devices = new LinkedHashMap<>();
    private boolean hasSnapshot;

    BluetoothDevices(BluetoothFooterAccess access) throws ReflectiveOperationException {
        Class<?> controllerType = access.type(SYSTEM_UI + "statusbar.policy.BluetoothControllerImpl");
        Class<?> tracker = access.type(SYSTEM_UI + "settings.UserTracker");
        Class<?> trackerImpl = access.type(SYSTEM_UI + "settings.UserTrackerImpl");
        Constructor<?>[] constructors = controllerType.getDeclaredConstructors();
        if (constructors.length != 1) throw new NoSuchMethodException(controllerType.getName());
        controllerConstructor = constructors[0];
        controllerConstructor.setAccessible(true);
        trackerParameter = List.of(controllerConstructor.getParameterTypes()).indexOf(tracker);
        if (trackerParameter < 0) throw new NoSuchMethodException("Bluetooth user tracker");
        userId = method(trackerImpl, "getUserId");
        switching = field(trackerImpl, "isUserSwitching");
        beforeSwitching = field(trackerImpl, "isBeforeUserSwitching");

        controllerCallback = access.type(SYSTEM_UI + "statusbar.policy.BluetoothController$Callback");
        connected = field(controllerType, "mConnectedDevices");
        addCallback = method(controllerType, "addCallback", Object.class);
        removeCallback = method(controllerType, "removeCallback", Object.class);
        Class<?> cached = access.type(SETTINGS_LIB + "CachedBluetoothDevice");
        aclChanged = method(controllerType, "onAclConnectionStateChanged", cached, int.class);
        profileChanged = method(controllerType, "onProfileConnectionStateChanged", cached, int.class, int.class);
        cachedDevice = field(cached, "mDevice");
        cachedCallback = access.type(cached.getName() + "$Callback");
        registerCached = method(cached, "registerCallback", Executor.class, cachedCallback);
        unregisterCached = method(cached, "unregisterCallback", cachedCallback);
        isConnected = method(cached, "isConnected");
        Method active = null;
        try {
            active = method(cached, "isActiveDevice", int.class);
        } catch (ReflectiveOperationException | RuntimeException unavailable) { }
        isActiveDevice = active;
        cachedName = method(cached, "getName");
        Method icon = null;
        try {
            // Request SettingsLib's glyph, not CachedBluetoothDevice's decorated icon.
            icon = method(access.type(SETTINGS_LIB + "BluetoothUtils"),
                    "getBtClassDrawableWithDescription", Context.class, cached);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) { }
        cachedIcon = icon;
        batteryLevel = method(BluetoothDevice.class, "getBatteryLevel");

        Class<?> listenerType = null;
        Method add = null;
        Method remove = null;
        int[] levels = new int[PARTS.length];
        int[] charging = new int[PARTS.length];
        try {
            listenerType = Class.forName("android.bluetooth.BluetoothAdapter$OnMetadataChangedListener");
            add = method(BluetoothAdapter.class, "addOnMetadataChangedListener",
                    BluetoothDevice.class, Executor.class, listenerType);
            remove = method(BluetoothAdapter.class, "removeOnMetadataChangedListener", BluetoothDevice.class, listenerType);
            for (int i = 0; i < PARTS.length; i++) {
                levels[i] = field(BluetoothDevice.class, "METADATA_UNTETHERED_" + PARTS[i] + "_BATTERY").getInt(null);
                charging[i] = field(BluetoothDevice.class, "METADATA_UNTETHERED_" + PARTS[i] + "_CHARGING").getInt(null);
            }
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            listenerType = null;
        }
        metadataListener = listenerType;
        registerMetadata = add;
        removeMetadata = remove;
        batteryKeys = levels;
        chargingKeys = charging;
        Method metadata = null;
        int splitKey = -1;
        try {
            splitKey = field(BluetoothDevice.class, "METADATA_IS_UNTETHERED_HEADSET").getInt(null);
            metadata = method(BluetoothDevice.class, "getMetadata", int.class);
        } catch (ReflectiveOperationException | RuntimeException ignored) { }
        getMetadata = metadata;
        splitHeadsetKey = splitKey;
    }

    void install(Hooks module, java.util.function.Consumer<String> note) {
        module.hook(controllerConstructor).intercept(chain -> {
            Object result = chain.proceed();
            Object tracker = chain.getArg(trackerParameter);
            try {
                Object instance = chain.getThisObject();
                synchronized (this) {
                    if (worker == null) {
                        controller = instance;
                        userTracker = tracker;
                    } else worker.post(() -> attach(instance, tracker));
                }
            } catch (RuntimeException error) {
                note.accept("BLUETOOTH_CENTER_CONTROLLER " + error.getClass().getSimpleName());
            }
            return result;
        });
        module.hook(aclChanged).intercept(chain -> {
            Object result = chain.proceed();
            requestRefresh(chain.getThisObject());
            return result;
        });
        module.hook(profileChanged).intercept(chain -> {
            Object result = chain.proceed();
            requestRefresh(chain.getThisObject());
            return result;
        });
    }

    private void requestRefresh(Object source) {
        Handler handler = worker;
        if (handler == null) return;
        handler.post(() -> {
            if (source == controller) refresh();
        });
    }

    synchronized void connect(Context context, Handler worker, Listener listener) {
        this.context = context;
        this.worker = worker;
        this.listener = listener;
        Object initial = controller;
        Object tracker = userTracker;
        if (initial != null) worker.post(() -> attach(initial, tracker));
    }

    boolean isOwner() {
        Object tracker = userTracker;
        if (tracker == null) return false;
        try {
            return (Integer) userId.invoke(tracker) == 0
                    && !switching.getBoolean(tracker) && !beforeSwitching.getBoolean(tracker);
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            return false;
        }
    }

    // Controller state and both kinds of device subscription are confined to the worker.
    private void attach(Object instance, Object tracker) {
        try {
            if (subscription != null) removeCallback.invoke(controller, subscription);
            if (controller != instance) clear();
            controller = instance;
            userTracker = tracker;
            subscription = null;
            subscription = proxy(controllerCallback, (unused, method, args) -> {
                // Both native state callbacks can arrive together for one connection change.
                worker.removeCallbacks(refreshPending);
                worker.post(refreshPending);
                return null;
            });
            addCallback.invoke(controller, subscription);
            refresh();
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            clear();
        }
    }

    void setEnabled(boolean value) {
        if (enabled == value) return;
        enabled = value;
        refresh();
    }

    void refresh() {
        if (!enabled || controller == null || !isOwner()) {
            clear();
            return;
        }
        try {
            var live = new LinkedHashMap<BluetoothDevice, Object>();
            var list = (List<?>) connected.get(controller);
            List<?> snapshot;
            synchronized (list) {
                snapshot = new ArrayList<>(list);
            }
            for (Object cached : snapshot) {
                if (!Boolean.TRUE.equals(isConnected.invoke(cached))) continue;
                BluetoothDevice device = (BluetoothDevice) cachedDevice.get(cached);
                if (device != null) live.put(device, cached);
            }
            // Match by BluetoothDevice across refreshes, even when SettingsLib replaces a cached wrapper.
            var previous = List.copyOf(devices.keySet());
            devices.entrySet().removeIf(entry -> {
                if (live.get(entry.getKey()) == entry.getValue().cached) return false;
                entry.getValue().close();
                return true;
            });
            BluetoothDevice newcomer = null;
            for (var entry : live.entrySet()) {
                BluetoothDevice device = entry.getKey();
                Tracked tracked = devices.get(device);
                if (tracked == null) {
                    tracked = new Tracked(device, entry.getValue());
                    devices.put(device, tracked);
                    tracked.open();
                }
                if (hasSnapshot && !previous.contains(device) && tracked.audioHeadset) newcomer = device;
            }
            hasSnapshot = true;
            emit(newcomer);
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            clear();
        }
    }

    private final Runnable refreshPending = this::refresh;

    private void clear() {
        for (Tracked tracked : devices.values()) tracked.close();
        devices.clear();
        hasSnapshot = false;
        listener.changed(Map.of(), null);
    }

    private void emit(BluetoothDevice newcomer) {
        var result = new LinkedHashMap<BluetoothDevice, Connection>();
        for (Tracked tracked : devices.values()) result.put(tracked.device, new Connection(tracked, tracked.read()));
        listener.changed(java.util.Collections.unmodifiableMap(result), newcomer);
    }

    private final class Tracked {
        final BluetoothDevice device;
        final Object cached;
        final EarbudModel model;
        final boolean audioHeadset;
        volatile boolean current = true;
        Bitmap icon;
        Object cachedSubscription;
        Object metadataSubscription;
        BluetoothAdapter adapter;

        Tracked(BluetoothDevice device, Object cached) {
            this.device = device;
            this.cached = cached;
            model = EarbudModel.identify(device);
            audioHeadset = model != EarbudModel.UNKNOWN || headset();
        }

        boolean headset() {
            try {
                if (device.getBondState() != BluetoothDevice.BOND_BONDED) return false;
                BluetoothClass info = device.getBluetoothClass();
                if (info != null) {
                    int category = info.getDeviceClass();
                    if (category == BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET
                            || category == BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES) return true;
                }
                return false;
            } catch (RuntimeException unavailable) {
                return false;
            }
        }

        void open() {
            try {
                Object callback = proxy(cachedCallback, (unused, method, args) -> {
                    if (devices.get(device) == this && isOwner()) emit(null);
                    return null;
                });
                registerCached.invoke(cached, (Executor) worker::post, callback);
                cachedSubscription = callback;
            } catch (ReflectiveOperationException | RuntimeException ignored) { }
            if (metadataListener != null) {
                try {
                    adapter = context.getSystemService(BluetoothManager.class).getAdapter();
                    Object callback = proxy(metadataListener, (unused, method, args) -> {
                        if (devices.get(device) == this && isOwner() && device.equals(args[0])
                                && batteryMetadata((Integer) args[1])) emit(null);
                        return null;
                    });
                    if (Boolean.TRUE.equals(registerMetadata.invoke(adapter, device, (Executor) worker::post, callback))) {
                        metadataSubscription = callback;
                    }
                } catch (ReflectiveOperationException | RuntimeException ignored) { }
            }
        }

        boolean batteryMetadata(int key) {
            if (key == splitHeadsetKey) return true;
            for (int i = 0; i < PARTS.length; i++) {
                if (key == batteryKeys[i] || key == chargingKeys[i]) return true;
            }
            return false;
        }

        void close() {
            current = false;
            try {
                if (cachedSubscription != null) unregisterCached.invoke(cached, cachedSubscription);
            } catch (ReflectiveOperationException | RuntimeException ignored) { }
            try {
                if (metadataSubscription != null) removeMetadata.invoke(adapter, device, metadataSubscription);
            } catch (ReflectiveOperationException | RuntimeException ignored) { }
        }

        BluetoothPanel.Device read() {
            String name = null;
            int battery = -1;
            try {
                name = (String) cachedName.invoke(cached);
                // SettingsLib can fall back to displaying the MAC address as the name.
                if (name != null && BluetoothAdapter.checkBluetoothAddress(name)) name = null;
                battery = validLevel((Integer) batteryLevel.invoke(device));
            } catch (ReflectiveOperationException | RuntimeException ignored) { }
            boolean split = audioHeadset && "true".equalsIgnoreCase(readMetadata(splitHeadsetKey));
            boolean readParts = metadataListener != null && (split || model != EarbudModel.UNKNOWN);
            if (icon == null) icon = readIcon();
            return new BluetoothPanel.Device(name == null || name.isBlank() ? "蓝牙设备" : name,
                    battery, readParts ? charge(0) : null, readParts ? charge(1) : null, readParts ? charge(2) : null,
                    model, split, audioHeadset, activeAudio(), icon);
        }

        private Bitmap readIcon() {
            if (cachedIcon == null) return null;
            try {
                if (cachedIcon.invoke(null, context, cached) instanceof Pair<?, ?> result && result.first instanceof Drawable glyph) {
                    return IconImages.render(glyph, 96);
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) { }
            return null;
        }

        private boolean activeAudio() {
            if (!audioHeadset || isActiveDevice == null) return false;
            try {
                return Boolean.TRUE.equals(isActiveDevice.invoke(cached, BluetoothProfile.A2DP))
                        || Boolean.TRUE.equals(isActiveDevice.invoke(cached, BluetoothProfile.LE_AUDIO));
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                return false;
            }
        }

        String readMetadata(int key) {
            if (getMetadata == null || key < 0) return "";
            try {
                byte[] value = (byte[]) getMetadata.invoke(device, key);
                if (value != null && value.length <= 8) {
                    return new String(value, java.nio.charset.StandardCharsets.US_ASCII);
                }
            } catch (ReflectiveOperationException | RuntimeException unavailable) { }
            return "";
        }

        BluetoothPanel.Charge charge(int part) {
            try {
                int level = validLevel(Integer.parseInt(readMetadata(batteryKeys[part])));
                return level < 0 ? null : new BluetoothPanel.Charge(level,
                        "true".equalsIgnoreCase(readMetadata(chargingKeys[part])));
            } catch (NumberFormatException unavailable) {
                return null;
            }
        }
    }

    static int validLevel(int value) {
        return value >= 0 && value <= 100 ? value : -1;
    }
}
