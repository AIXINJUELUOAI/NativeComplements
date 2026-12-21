package dev.local.sunwindowdemo.features.bluetooth;

import dev.local.sunwindowdemo.hook.bridge.Hooks;
import android.app.Application;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.KeyguardManager;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserManager;
import android.view.Display;
import dev.local.sunwindowdemo.R;
import dev.local.sunwindowdemo.core.HostSnapshot;
import dev.local.sunwindowdemo.core.ShadeProtocol;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Consumer;

public final class BluetoothCenter {
    private static final long POPUP_DURATION_MS = 4500;
    private static final long BATTERY_POLL_MS = EarbudMonitor.FALLBACK_MS;
    private static BluetoothCenter installed;

    private record NativeFooter(Object config, boolean available) {}
    private static final class FooterHost {
        final Object utils;
        volatile boolean available;

        FooterHost(Object utils) { this.utils = utils; }
    }
    private record FooterState(boolean enabled, String title, boolean headset) {
        static final FooterState HIDDEN = new FooterState(false, "", false);
    }
    private record OpenDialog(Dialog dialog, BluetoothPanel panel, BluetoothDevice headset,
                              BluetoothDevices.Connection connection, Map<BluetoothDevice, Accessory> accessories) {}
    private static final class Accessory {
        final BluetoothDevices.Connection connection;
        EarbudControl.Snapshot confirmed;
        EarbudControl.Request request;
        EarbudMonitor monitor;
        String error = "";

        Accessory(BluetoothDevices.Connection connection) { this.connection = connection; }

        void close() {
            if (request != null) request.cancel();
            if (monitor != null) monitor.close();
        }

        boolean busy() { return request != null || monitor != null && monitor.busy(); }
    }
    private final BluetoothFooterAccess access;
    private final BluetoothDevices devices;
    private final Consumer<String> note;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final EarbudControl earbudControl = new EarbudControl(main);
    private final Map<Object, FooterHost> footers = Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<Object, Boolean> wrappedViewModels = new WeakHashMap<>();
    private final ThreadLocal<Boolean> centerClick = new ThreadLocal<>();
    private final Object footerState;
    private volatile Object bluetoothIcon;
    private volatile Object headsetIcon;
    private Handler worker;
    private Application app;
    private boolean centerEnabled;
    private boolean popupEnabled;
    private volatile boolean viewModelReady;
    private volatile Map<BluetoothDevice, BluetoothDevices.Connection> connected = Map.of();
    private final Map<BluetoothDevice, EarbudControl.Battery> batteries = new LinkedHashMap<>();
    private final Map<BluetoothDevice, EarbudControl.Strength> knownStrengths = new LinkedHashMap<>();
    private final Map<BluetoothDevice, Object> batteryAttempts = new java.util.concurrent.ConcurrentHashMap<>();
    private volatile OpenDialog open;

    private BluetoothCenter(ClassLoader loader, Consumer<String> note) throws ReflectiveOperationException {
        this.note = note;
        access = new BluetoothFooterAccess(loader);
        devices = new BluetoothDevices(access);
        footerState = access.newState(FooterState.HIDDEN);
    }

    public static synchronized void install(Hooks module, ClassLoader loader, Consumer<String> note) {
        if (Build.VERSION.SDK_INT != 37 || installed != null) return;
        try (var group = module.group()) {
            var center = new BluetoothCenter(loader, note);
            center.installHooks(group);
            group.commit();
            installed = center;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            note.accept("BLUETOOTH_CENTER_UNAVAILABLE " + unavailable.getClass().getSimpleName());
        }
    }

    private void installHooks(Hooks module) {
        devices.install(module, note);
        module.hook(access.nativeClick).intercept(chain -> {
            if (!Boolean.TRUE.equals(centerClick.get())) return chain.proceed();
            FooterHost owner = footers.get(chain.getThisObject());
            if (owner != null && owner.available && Looper.myLooper() == Looper.getMainLooper()
                    && centerEnabled && !connected.isEmpty() && canShow()) {
                show(owner.utils, (Context) chain.getArg(0), chain.getArg(1), null);
            }
            // A tap on a Bluetooth model must never open the disclosure for a stale VPN model.
            return null;
        });
        hookViewModels(module, access.createViewModel);
        if (access.createViewModelStatic != null) hookViewModels(module, access.createViewModelStatic);
        try (var layout = module.group()) {
            access.installBluetoothLayout(layout, icon -> icon != null && (icon == bluetoothIcon || icon == headsetIcon));
            layout.commit();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            note.accept("BLUETOOTH_CENTER_FOOTER_LAYOUT " + unavailable.getClass().getSimpleName());
        }
        module.hook(access.nativeConfig).intercept(chain -> {
            Object result = chain.proceed();
            Object transform = chain.getThisObject();
            Object owner = access.transformOwner.get(transform);
            FooterHost footer = footers.get(owner);
            if (footer == null || !access.canWrap(result)) return result;
            try {
                return new NativeFooter(result, access.canUseFooter(transform, result, footer.utils));
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                return new NativeFooter(result, false);
            }
        });
        module.hook(access.interactor).intercept(chain -> {
            Object result = chain.proceed();
            try {
                Object owner = chain.getThisObject();
                Object utils = access.securityUtils.get(owner);
                Object flow = access.originalFlow.get(owner);
                if (bluetoothIcon == null) bluetoothIcon = access.createIcon(utils, R.drawable.ic_suggestion_bluetooth);
                if (headsetIcon == null) headsetIcon = access.createIcon(utils, R.drawable.ic_bluetooth_headphones);
                var footer = new FooterHost(utils);
                Object combined = access.combine(flow, footerState, (proxy, method, args) -> {
                    if (!"invoke".equals(method.getName())) return null;
                    if (!(args[0] instanceof NativeFooter nativeFooter)) {
                        footer.available = false;
                        return args[0];
                    }
                    footer.available = nativeFooter.available();
                    FooterState state = (FooterState) args[1];
                    if (!viewModelReady || !nativeFooter.available() || !state.enabled() || !devices.isOwner()) {
                        return nativeFooter.config();
                    }
                    try {
                        return access.build(state.headset() ? headsetIcon : bluetoothIcon, state.title(), true);
                    } catch (ReflectiveOperationException | RuntimeException unavailable) {
                        return nativeFooter.config();
                    }
                });
                access.originalFlow.set(owner, combined);
                footers.put(owner, footer);
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                note.accept("BLUETOOTH_CENTER_FOOTER " + unavailable.getClass().getSimpleName());
            }
            return result;
        });
    }

    private void hookViewModels(Hooks module, Method factory) {
        module.hook(factory).intercept(chain -> {
            Object result = chain.proceed();
            if (result == null) return null;
            synchronized (wrappedViewModels) {
                if (wrappedViewModels.containsKey(result)) return result;
                try {
                    Object nativeFlow = access.securityButtonFlow.get(result);
                    // R8 inlines securityButtonViewModel. Adapt the actual model emitted to Compose.
                    Object replacement = access.combine(nativeFlow, footerState, (proxy, method, args) -> {
                        if (!"invoke".equals(method.getName())) return null;
                        Object button = args[0];
                        try {
                            if (!access.isBluetoothButton(button, bluetoothIcon)
                                    && !access.isBluetoothButton(button, headsetIcon)) return button;
                            Object nativeClick = access.securityButtonClick.get(button);
                            if (nativeClick == null) return null;
                            if (!Proxy.isProxyClass(nativeClick.getClass())) {
                                access.securityButtonClick.set(button, BluetoothFooterAccess.proxy(access.function2,
                                        (ignored, invoke, input) -> {
                                            if (!"invoke".equals(invoke.getName())) return null;
                                            Boolean previous = centerClick.get();
                                            centerClick.set(true);
                                            try {
                                                // Keep the native falsing check and the supplied transition source.
                                                return access.invokeClick.invoke(nativeClick, input);
                                            } catch (InvocationTargetException failure) {
                                                throw failure.getCause();
                                            } finally {
                                                if (previous == null) centerClick.remove();
                                                else centerClick.set(previous);
                                            }
                                        }));
                            }
                            return button;
                        } catch (ReflectiveOperationException | RuntimeException unavailable) {
                            note.accept("BLUETOOTH_CENTER_CLICK " + unavailable.getClass().getSimpleName());
                            return null;
                        }
                    });
                    access.securityButtonFlow.set(result, replacement);
                    wrappedViewModels.put(result, true);
                    viewModelReady = true;
                } catch (ReflectiveOperationException | RuntimeException unavailable) {
                    note.accept("BLUETOOTH_CENTER_VIEW_MODEL " + unavailable.getClass().getSimpleName());
                }
            }
            return result;
        });
    }

    public static void connect(Application app) {
        BluetoothCenter center = installed;
        if (center != null && ShadeProtocol.SYSTEM_UI.equals(app.getPackageName())) {
            center.main.post(() -> center.start(app));
        }
    }

    private void start(Application app) {
        if (this.app != null) return;
        this.app = app;
        HandlerThread thread = new HandlerThread("NativeComplements-Bluetooth");
        thread.start();
        worker = new Handler(thread.getLooper());
        devices.connect(app, worker, (current, newcomer) -> main.post(() -> update(current, newcomer)));
        try {
            var events = new IntentFilter(Intent.ACTION_SCREEN_OFF);
            events.addAction("android.intent.action.USER_SWITCHED");
            events.addAction(Intent.ACTION_USER_PRESENT);
            app.registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) {
                    batteryAttempts.clear();
                    if (Intent.ACTION_USER_PRESENT.equals(intent.getAction())) {
                        refreshFooterBatteries();
                        return;
                    }
                    if (open != null) open.dialog().dismiss();
                    batteries.clear();
                    if (!Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                        connected = Map.of();
                        knownStrengths.clear();
                        batteryAttempts.clear();
                        publishFooter();
                        worker.post(devices::refresh);
                    }
                }
            }, events, Context.RECEIVER_NOT_EXPORTED);
            app.getContentResolver().registerContentObserver(ShadeProtocol.BLUETOOTH_URI, false, new ContentObserver(worker) {
                @Override public void onChange(boolean selfChange) {
                    loadSettings();
                }
            });
        } catch (RuntimeException unavailable) {
            note.accept("BLUETOOTH_CENTER_OBSERVER " + unavailable.getClass().getSimpleName());
            return;
        }
        worker.post(this::loadSettings);
    }

    private void loadSettings() {
        Uri uri = ShadeProtocol.SETTINGS;
        HostSnapshot snapshot = HostSnapshot.open(app, "shade");
        HostSnapshot.Result result = snapshot.read(() -> app.getContentResolver().call(uri, "read", null, null));
        Bundle config = result.config();
        boolean nextCenter = config != null && config.getBoolean(ShadeProtocol.BLUETOOTH_CENTER);
        boolean nextPopup = config != null && config.getBoolean(ShadeProtocol.BLUETOOTH_POPUP);
        main.post(() -> {
            centerEnabled = nextCenter;
            popupEnabled = nextPopup;
            publishFooter();
            if (open != null && (open.headset() == null ? !nextCenter : !nextPopup)) open.dialog().dismiss();
        });
        devices.setEnabled(nextCenter || nextPopup);
        worker.removeCallbacks(retry);
        if (!result.live()) worker.postDelayed(retry, snapshot.retryDelay(3000));
    }

    private final Runnable retry = this::loadSettings;

    private void update(Map<BluetoothDevice, BluetoothDevices.Connection> current, BluetoothDevice newcomer) {
        for (var entry : current.entrySet()) {
            var previous = connected.get(entry.getKey());
            var next = entry.getValue();
            if (!next.sameConnection(previous)) {
                batteries.remove(entry.getKey());
                knownStrengths.remove(entry.getKey());
                batteryAttempts.remove(entry.getKey());
            } else if (previous.device().battery() != next.device().battery()) {
                batteryAttempts.remove(entry.getKey());
            }
        }
        connected = current;
        batteries.keySet().retainAll(current.keySet());
        knownStrengths.keySet().retainAll(current.keySet());
        batteryAttempts.keySet().retainAll(current.keySet());
        publishFooter();
        if (open != null) {
            BluetoothDevice headset = open.headset();
            if (!canShow()) open.dialog().dismiss();
            else if (headset != null && !visible(open, headset)) open.panel().dismiss();
            else updatePanel(open);
        }
        if (newcomer != null && popupEnabled && open == null && canShow()) {
            show(null, null, null, newcomer);
        }
        refreshFooterBatteries();
    }

    private boolean canShow() {
        if (app == null || !devices.isOwner()) return false;
        try {
            return app.getSystemService(UserManager.class).isUserUnlocked()
                    && app.getSystemService(PowerManager.class).isInteractive()
                    && !app.getSystemService(KeyguardManager.class).isKeyguardLocked();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private void updateBattery(BluetoothDevice key, EarbudControl.Battery battery) {
        // A failed read leaves the last valid reading for this connection available to both surfaces.
        if (battery == null || !connected.containsKey(key)) return;
        batteryAttempts.putIfAbsent(key, new Object());
        batteries.put(key, battery);
        publishFooter();
    }

    private void refreshFooterBatteries() {
        if (!centerEnabled || !canShow()) return;
        OpenDialog panel = open;
        for (var entry : connected.entrySet()) {
            var key = entry.getKey();
            var connection = entry.getValue();
            var device = connection.device();
            if (!connection.current() || !device.model().hasVendorBattery() || device.completeBattery()
                    || batteryAttempts.containsKey(key)
                    || panel != null && panel.accessories().containsKey(key)) continue;
            Object token = new Object();
            batteryAttempts.put(key, token);
            earbudControl.request(key, device.model(), null, false, true,
                    () -> batteryAttempts.get(key) == token && connection.current() && canShow(), result -> {
                if (batteryAttempts.get(key) == token && connection.current()) {
                    updateBattery(key, result.snapshot() == null ? null : result.snapshot().battery());
                    if (open != null && !open.panel().isClosing()) render(open);
                }
            });
        }
    }

    private void publishFooter() {
        FooterState state = FooterState.HIDDEN;
        if (centerEnabled && !connected.isEmpty()) {
            var available = new ArrayList<BluetoothPanel.Device>(connected.size());
            for (var entry : connected.entrySet()) {
                if (entry.getValue().current()) available.add(entry.getValue().device().withBattery(batteries.get(entry.getKey())));
            }
            var device = footerDevice(available);
            state = device == null ? new FooterState(true, "蓝牙设备", false)
                    : new FooterState(true, device.footerText(NumberFormat.getPercentInstance()),
                        device.headset() || device.splitBattery());
        }
        try {
            access.publish(footerState, state);
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            note.accept("BLUETOOTH_CENTER_STATE " + unavailable.getClass().getSimpleName());
        }
    }

    static BluetoothPanel.Device footerDevice(List<BluetoothPanel.Device> devices) {
        if (devices.size() == 1) return devices.get(0);
        return devices.stream().filter(device -> device.headset() || device.splitBattery())
                .min(Comparator.comparing((BluetoothPanel.Device device) -> !device.activeAudio())
                        .thenComparing(device -> !device.splitBattery())
                        .thenComparing(device -> device.earBattery() < 0))
                .orElse(null);
    }

    private boolean show(Object utils, Context context, Object source, BluetoothDevice headset) {
        boolean popup = headset != null;
        var connection = popup ? connected.get(headset) : null;
        if (popup && (connection == null || !connection.current())) return false;
        if (open != null) {
            if (open.headset() == null && open.dialog().isShowing()) return true;
            open.dialog().dismiss();
        }
        Dialog dialog = null;
        try {
            dialog = popup ? BluetoothPanel.arrivalDialog(app, Display.DEFAULT_DISPLAY)
                    : access.dialog(utils, context);
            if (dialog == null || (!popup && !(dialog instanceof AlertDialog))) return false;
            Dialog shownDialog = dialog;
            var btClass = popup ? headset.getBluetoothClass() : null;
            boolean overEar = btClass != null
                    && btClass.getDeviceClass() == BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES;
            var panel = new BluetoothPanel(dialog, popup, overEar, this::changeNoise, selected -> {
                if (open != null && open.dialog() == shownDialog) updatePanel(open);
            }, failure -> {
                note.accept("BLUETOOTH_CENTER_CONTENT " + failure.getClass().getSimpleName());
                main.post(shownDialog::dismiss);
            });
            OpenDialog candidate = new OpenDialog(dialog, panel, headset, connection, new LinkedHashMap<>());
            open = candidate;
            dialog.setOnDismissListener(ignored -> {
                main.removeCallbacksAndMessages(candidate);
                for (Accessory value : candidate.accessories().values()) value.close();
                panel.close();
                if (open == candidate) {
                    open = null;
                    refreshFooterBatteries();
                }
            });
            render(candidate);
            if (popup) dialog.show();
            else access.show(utils, dialog, source);
            panel.onShown();
            if (popup) schedulePopupDismiss(candidate);
            updatePanel(candidate);
            if (!popup) {
                worker.post(devices::refresh);
                scheduleBatteryPoll(candidate);
            }
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            if (dialog != null && dialog.isShowing()) dialog.dismiss();
            if (open != null) {
                for (Accessory value : open.accessories().values()) value.close();
                open.panel().close();
                open = null;
            }
            note.accept("BLUETOOTH_CENTER_DIALOG " + unavailable.getClass().getSimpleName());
            return false;
        }
    }

    private void schedulePopupDismiss(OpenDialog panel) {
        main.removeCallbacksAndMessages(panel);
        main.postAtTime(() -> {
            if (open == panel) panel.panel().dismiss();
        }, panel, SystemClock.uptimeMillis() + POPUP_DURATION_MS);
    }

    private void scheduleBatteryPoll(OpenDialog panel) {
        main.postAtTime(() -> {
            if (open != panel || panel.panel().isClosing() || !canShow()) return;
            worker.post(devices::refresh);
            panel.accessories().forEach((key, accessory) -> {
                if (accessory.monitor == null && accessory.request == null && monitored(panel, key)) {
                    queryAccessory(panel, key, accessory, null);
                }
            });
            scheduleBatteryPoll(panel);
        }, panel, SystemClock.uptimeMillis() + BATTERY_POLL_MS);
    }

    private void updatePanel(OpenDialog panel) {
        if (panel.panel().isClosing()) return;
        panel.accessories().entrySet().removeIf(entry -> {
            if (entry.getValue().connection.current() && monitored(panel, entry.getKey())) return false;
            entry.getValue().close();
            return true;
        });
        for (var entry : connected.entrySet()) {
            BluetoothDevice key = entry.getKey();
            var connection = entry.getValue();
            EarbudModel model = connection.device().model();
            if (!model.hasVendorBattery() || !monitored(panel, key)
                    || panel.accessories().containsKey(key)) continue;
            Accessory accessory = new Accessory(connection);
            panel.accessories().put(key, accessory);
            if (panel.headset() == null && !model.vivo && model.noise != EarbudModel.Noise.NONE) {
                accessory.monitor = new EarbudMonitor(app, main, key, model,
                        () -> currentAccessory(panel, key, accessory), result -> {
                    if (!currentAccessory(panel, key, accessory) || panel.accessories().get(key) != accessory) return;
                    accessory.confirmed = result.snapshot();
                    accessory.error = result.error();
                    var noise = result.snapshot() == null ? null : result.snapshot().noise();
                    if (noise != null && noise.strength() != null) knownStrengths.put(key, noise.strength());
                    updateBattery(key, result.snapshot() == null ? null : result.snapshot().battery());
                    render(panel);
                });
            } else {
                queryAccessory(panel, key, accessory, null);
            }
        }
        render(panel);
    }

    private void changeNoise(BluetoothDevice key, EarbudControl.NoiseSetting desired) {
        OpenDialog panel = open;
        if (panel == null || panel.panel().isClosing() || !canShow() || !monitored(panel, key)) return;
        Accessory accessory = panel.accessories().get(key);
        if (accessory == null || !currentAccessory(panel, key, accessory)) return;
        var device = accessory.connection.device();
        if (!device.model().supportsSetting(desired)) return;
        var current = accessory.confirmed == null ? null : accessory.confirmed.noise();
        if (!EarbudControl.canChangeMode(current, accessory.busy(), accessory.error)
                || desired.matches(current)) return;
        if (panel.headset() != null) main.removeCallbacksAndMessages(panel);
        accessory.error = "";
        var last = knownStrengths.get(key);
        var selection = desired.mode() == EarbudControl.Mode.ANC && desired.strength() == null
                && device.model().noise == EarbudModel.Noise.EARLY_X && last != null
                ? new EarbudControl.NoiseSetting(EarbudControl.Mode.ANC, last) : desired;
        if (accessory.monitor != null) accessory.monitor.change(selection);
        else queryAccessory(panel, key, accessory, selection);
        render(panel);
    }

    private void queryAccessory(OpenDialog panel, BluetoothDevice key, Accessory accessory,
                                EarbudControl.NoiseSetting desired) {
        if (!currentAccessory(panel, key, accessory)) return;
        var model = accessory.connection.device().model();
        boolean readMode = model.noise != EarbudModel.Noise.NONE;
        accessory.request = earbudControl.request(key, model, desired, readMode, true,
                () -> currentAccessory(panel, key, accessory), result -> {
            if (!currentAccessory(panel, key, accessory)
                    || panel.accessories().get(key) != accessory) return;
            accessory.request = null;
            accessory.error = result.error();
            accessory.confirmed = result.snapshot();
            var noise = accessory.confirmed == null ? null : accessory.confirmed.noise();
            if (noise != null && noise.strength() != null) knownStrengths.put(key, noise.strength());
            if (readMode && !EarbudControl.canChangeMode(noise, false, accessory.error)) {
                note.accept((desired == null ? "BLUETOOTH_CENTER_ANC_READ_UNCONFIRMED "
                        : "BLUETOOTH_CENTER_ANC_WRITE_UNCONFIRMED ") + result.stage());
            } else if (readMode && desired == null && panel.headset() != null && noise != null) {
                note.accept("BLUETOOTH_CENTER_ANC_READ_CONFIRMED " + noise.mode().name());
            }
            if (panel.headset() != null && desired == null) schedulePopupDismiss(panel);
            updateBattery(key, result.snapshot() == null ? null : result.snapshot().battery());
            render(panel);
        });
    }

    private boolean visible(OpenDialog panel, BluetoothDevice key) {
        var connection = connected.get(key);
        return connection != null && connection.current() && (panel.headset() == null
                || panel.headset().equals(key) && connection.sameConnection(panel.connection()));
    }

    private boolean monitored(OpenDialog panel, BluetoothDevice key) {
        return visible(panel, key) && (panel.headset() != null || key.equals(panel.panel().expanded()));
    }

    private boolean currentAccessory(OpenDialog panel, BluetoothDevice key, Accessory accessory) {
        return open == panel && !panel.panel().isClosing() && accessory.connection.current()
                && accessory.connection.sameConnection(connected.get(key)) && monitored(panel, key) && canShow();
    }

    private void render(OpenDialog panel) {
        var rows = new ArrayList<BluetoothPanel.Row>();
        for (var entry : connected.entrySet()) {
            BluetoothDevice key = entry.getKey();
            if (!visible(panel, key)) continue;
            Accessory accessory = panel.accessories().get(key);
            EarbudControl.Snapshot current = accessory == null ? null : accessory.confirmed;
            var device = entry.getValue().device().withBattery(batteries.get(key));
            rows.add(new BluetoothPanel.Row(key, device, current == null ? null : current.noise(),
                    accessory != null && accessory.busy(), accessory == null ? "" : accessory.error));
        }
        panel.panel().update(List.copyOf(rows));
    }
}
