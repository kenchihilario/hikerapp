package ph.trailwatch.hikerphone;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.Context;
import android.content.SharedPreferences;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import com.hoho.android.usbserial.driver.UsbSerialDriver;
import com.hoho.android.usbserial.driver.UsbSerialProber;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/** App-scoped owner and observer hub for the selected ESP32 transport. */
public final class TransportManager {
    public interface Listener {
        default void onTransportStateChanged(TransportType type, ConnectionState state,
                                             String message, String deviceName) { }
        default void onDownlink(HikerDownlink message) { }
        default void onReplySlotClosed(boolean replyReceived) { }
    }

    public static final String PREF_TRANSPORT_TYPE = "esp32_transport_type";
    public static final String PREF_LAST_BLUETOOTH_ADDRESS = "esp32_last_bluetooth_address";
    public static final String PREF_CHECKPOINT_IN_USE = "checkpoint_in_use";
    private static final String PREFS = "hiker";
    private static volatile TransportManager instance;

    private final Context appContext;
    private final SharedPreferences preferences;
    private final UsbManager usbManager;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private volatile TransportType selectedType;
    private volatile Esp32Transport activeTransport;
    private volatile ConnectionState idleState = ConnectionState.DISCONNECTED;
    private volatile String idleMessage = "Disconnected";
    private volatile String idleDeviceName = "";

    private TransportManager(Context context) {
        appContext = context.getApplicationContext();
        preferences = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        usbManager = (UsbManager) appContext.getSystemService(Context.USB_SERVICE);
        selectedType = parseType(preferences.getString(PREF_TRANSPORT_TYPE, TransportType.BLUETOOTH.name()));
    }

    /** Returns the process-wide manager backed only by application context. */
    public static TransportManager getInstance(Context context) {
        if (instance == null) {
            synchronized (TransportManager.class) {
                if (instance == null) instance = new TransportManager(context);
            }
        }
        return instance;
    }

    /** Registers a listener and immediately publishes the current state. */
    public void addListener(Listener listener) {
        if (listener == null) return;
        listeners.addIfAbsent(listener);
        notifyOne(listener, selectedType, getState(), getMessage(), getDeviceName());
    }

    /** Removes an observer without disconnecting the active transport. */
    public void removeListener(Listener listener) { listeners.remove(listener); }

    /** Returns the currently selected transport type. */
    public TransportType getSelectedType() { return selectedType; }

    /** Returns the active connection state. */
    public ConnectionState getState() {
        Esp32Transport current = activeTransport;
        return current == null ? idleState : current.getState();
    }

    /** Returns the latest transport status text. */
    public String getMessage() { return idleMessage; }

    /** Returns the connected device label, if any. */
    public String getDeviceName() {
        Esp32Transport current = activeTransport;
        return current == null ? idleDeviceName : current.getDeviceName();
    }

    /** Returns the active transport, or null while disconnected. */
    public Esp32Transport getActiveTransport() { return activeTransport; }

    public boolean isCheckpointInUse() {
        return preferences.getBoolean(PREF_CHECKPOINT_IN_USE, false);
    }

    public void setCheckpointInUse(boolean enabled) {
        preferences.edit().putBoolean(PREF_CHECKPOINT_IN_USE, enabled).apply();
        Esp32Transport current = activeTransport;
        if (current instanceof AbstractLineEsp32Transport) {
            ((AbstractLineEsp32Transport) current).setCheckpointInUse(enabled);
        }
    }

    /** Returns true only when the active transport has passed the handshake. */
    public boolean isConnected() {
        Esp32Transport current = activeTransport;
        return current != null && current.isConnected();
    }

    /** Returns whether the active link is the non-hardware simulator. */
    public boolean isSimulated() { return activeTransport instanceof FakeEsp32Transport; }

    /** Returns the simulator instance when SIMULATED is active. */
    public FakeEsp32Transport getFakeTransport() {
        return activeTransport instanceof FakeEsp32Transport ? (FakeEsp32Transport) activeTransport : null;
    }

    /** Persists the selection and disconnects a transport of a different type. */
    public void selectType(TransportType type) {
        if (type == null) return;
        if (selectedType != type) disconnect();
        selectedType = type;
        preferences.edit().putString(PREF_TRANSPORT_TYPE, type.name()).apply();
        if (activeTransport == null) {
            idleState = ConnectionState.DISCONNECTED;
            idleMessage = "Disconnected";
            idleDeviceName = "";
            publishState(type, idleState, idleMessage, idleDeviceName);
        }
    }

    /** Returns paired Bluetooth Classic devices; it does not scan for new devices. */
    public List<BluetoothDevice> getPairedBluetoothDevices() {
        ArrayList<BluetoothDevice> result = new ArrayList<>();
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) return result;
        try {
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded != null) result.addAll(bonded);
            Collections.sort(result, Comparator.comparing(TransportManager::bluetoothLabel,
                    String.CASE_INSENSITIVE_ORDER));
        } catch (SecurityException ignored) { }
        return result;
    }

    /** Returns attached devices recognized by the USB serial library's default drivers. */
    public List<UsbDevice> getSupportedUsbDevices() {
        if (usbManager == null) return new ArrayList<>();
        ArrayList<UsbDevice> result = new ArrayList<>();
        for (UsbSerialDriver driver : UsbSerialProber.getDefaultProber().findAllDrivers(usbManager)) {
            result.add(driver.getDevice());
        }
        return result;
    }

    /** Connects to a paired Bluetooth SPP device and remembers its address. */
    public void connectBluetooth(String address) {
        selectType(TransportType.BLUETOOTH);
        if (address == null || address.trim().isEmpty()) {
            reportError(TransportType.BLUETOOTH, "Select a paired Bluetooth device");
            return;
        }
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null) {
                reportError(TransportType.BLUETOOTH, "Bluetooth is not supported on this phone");
                return;
            }
            if (!adapter.isEnabled()) {
                reportError(TransportType.BLUETOOTH, "Phone Bluetooth is off");
                return;
            }
            BluetoothDevice device = adapter.getRemoteDevice(address);
            if (!getPairedBluetoothDevices().contains(device)) {
                reportError(TransportType.BLUETOOTH,
                        "Device is not paired; pair TrailHike (or ESP32_Tracker) in Bluetooth settings");
                return;
            }
            preferences.edit().putString(PREF_LAST_BLUETOOTH_ADDRESS, address).apply();
            install(new BluetoothEsp32Transport(appContext, adapter, device),
                    TransportType.BLUETOOTH, PhoneLinkDesign.BLE);
        } catch (SecurityException denied) {
            reportError(TransportType.BLUETOOTH, "Bluetooth permission denied");
        } catch (IllegalArgumentException invalidAddress) {
            reportError(TransportType.BLUETOOTH, "Paired Bluetooth device not found");
        }
    }

    /** Connects to an attached CP210x, CH340, FTDI, or CDC serial device. */
    public void connectUsb(int deviceId, int baudRate) {
        selectType(TransportType.USB);
        if (usbManager == null) {
            reportError(TransportType.USB, "USB host mode is not available");
            return;
        }
        UsbDevice selected = null;
        for (UsbDevice device : getSupportedUsbDevices()) {
            if (device.getDeviceId() == deviceId) { selected = device; break; }
        }
        if (selected == null) {
            reportError(TransportType.USB, "USB serial device not found or unsupported");
            return;
        }
        install(new UsbEsp32Transport(appContext, usbManager, selected, baudRate),
                TransportType.USB, PhoneLinkDesign.USB_OTG);
    }

    /** Connects the TEST-only simulated transport. */
    public void connectSimulated() {
        selectType(TransportType.SIMULATED);
        install(new FakeEsp32Transport(), TransportType.SIMULATED, PhoneLinkDesign.BLE);
    }

    /** Installs a caller-supplied transport, used by the simulator integration. */
    public void installExternal(Esp32Transport transport, PhoneLinkDesign design) {
        TransportType type = transport instanceof FakeEsp32Transport
                ? TransportType.SIMULATED : selectedType;
        install(transport, type, design);
    }

    /** Disconnects and disables future reconnect attempts on the active transport. */
    public void disconnect() {
        Esp32Transport previous = activeTransport;
        activeTransport = null;
        idleState = ConnectionState.DISCONNECTED;
        idleMessage = "Disconnected";
        idleDeviceName = "";
        if (previous != null) previous.disconnect();
        publishState(selectedType, idleState, idleMessage, idleDeviceName);
    }

    /** Reconnects to the remembered Bluetooth device if permission and radio are already available. */
    public void autoConnectLastBluetooth() {
        if (selectedType != TransportType.BLUETOOTH || activeTransport != null) return;
        if (Build.VERSION.SDK_INT >= 31
                && (appContext.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT)
                != android.content.pm.PackageManager.PERMISSION_GRANTED
                || appContext.checkSelfPermission(android.Manifest.permission.BLUETOOTH_SCAN)
                != android.content.pm.PackageManager.PERMISSION_GRANTED)) return;
        String address = preferences.getString(PREF_LAST_BLUETOOTH_ADDRESS, "");
        if (!address.isEmpty()) connectBluetooth(address);
    }

    /** Reports a UI-level failure such as denied Bluetooth permission. */
    public void reportError(TransportType type, String message) {
        if (activeTransport != null) disconnect();
        selectedType = type == null ? selectedType : type;
        idleState = ConnectionState.ERROR;
        idleMessage = message;
        idleDeviceName = "";
        publishState(selectedType, idleState, idleMessage, idleDeviceName);
    }

    private void install(Esp32Transport transport, TransportType type, PhoneLinkDesign design) {
        if (activeTransport != null) disconnect();
        selectedType = type;
        preferences.edit().putString(PREF_TRANSPORT_TYPE, type.name()).apply();
        if (transport == null) return;
        if (transport instanceof AbstractLineEsp32Transport) {
            ((AbstractLineEsp32Transport) transport).setCheckpointInUse(isCheckpointInUse());
        }
        activeTransport = transport;
        idleState = ConnectionState.CONNECTING;
        idleMessage = "Connecting";
        idleDeviceName = transport.getDeviceName();
        publishState(type, idleState, idleMessage, idleDeviceName);
        transport.connect(design, new Esp32Transport.Listener() {
            @Override public void onConnected() { }
            @Override public void onDisconnected() { }
            @Override public void onError(String safeMessage) { }
            @Override public void onDownlink(HikerDownlink message) {
                if (activeTransport == transport) for (Listener listener : listeners) listener.onDownlink(message);
            }
            @Override public void onReplySlotClosed(boolean replyReceived) {
                if (activeTransport == transport) for (Listener listener : listeners) listener.onReplySlotClosed(replyReceived);
            }
            @Override public void onStateChanged(ConnectionState state, String message) {
                if (activeTransport != transport) return;
                idleState = state;
                idleMessage = message;
                idleDeviceName = transport.getDeviceName();
                publishState(type, state, message, idleDeviceName);
            }
        });
    }

    private void publishState(TransportType type, ConnectionState state, String message, String deviceName) {
        for (Listener listener : listeners) notifyOne(listener, type, state, message, deviceName);
    }

    private void notifyOne(Listener listener, TransportType type, ConnectionState state,
                           String message, String deviceName) {
        mainHandler.post(() -> listener.onTransportStateChanged(type, state, message, deviceName));
    }

    private static String bluetoothLabel(BluetoothDevice device) {
        try {
            String name = device.getName();
            return name == null || name.isEmpty() ? device.getAddress() : name;
        } catch (SecurityException denied) {
            return "Bluetooth device";
        }
    }

    private static TransportType parseType(String value) {
        try { return TransportType.valueOf(value); }
        catch (Exception ignored) { return TransportType.BLUETOOTH; }
    }
}
