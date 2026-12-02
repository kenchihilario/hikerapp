package ph.trailwatch.hikerphone;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.util.Log;

import com.hoho.android.usbserial.driver.UsbSerialDriver;
import com.hoho.android.usbserial.driver.UsbSerialPort;
import com.hoho.android.usbserial.driver.UsbSerialProber;

import java.io.IOException;
import java.util.List;

/** USB-host serial transport supporting CP210x, CH340, FTDI, and CDC ACM drivers. */
public final class UsbEsp32Transport extends AbstractLineEsp32Transport {
    private static final String TAG = "UsbEsp32Transport";
    private static final String ACTION_USB_PERMISSION = "ph.trailwatch.hikerphone.USB_PERMISSION";
    private static final int READ_TIMEOUT_MS = 1_000;
    private static final int WRITE_TIMEOUT_MS = 2_000;

    private final Context appContext;
    private final UsbManager usbManager;
    private volatile UsbDevice device;
    private volatile int baudRate;
    private volatile UsbDeviceConnection connection;
    private volatile UsbSerialPort port;
    private boolean receiverRegistered;

    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            UsbDevice changed = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
            if (changed == null || !sameUsbModel(changed, device)) return;
            if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) {
                reportPhysicalDisconnect("USB serial device was unplugged");
            } else if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(action)) {
                device = changed;
                if (!isUserDisconnected()) requestUsbPermissionOrConnect();
            } else if (ACTION_USB_PERMISSION.equals(action)) {
                if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
                    device = changed;
                    startConnectionAttempt();
                } else {
                    reportConnectionError("USB permission denied");
                }
            }
        }
    };

    /** Creates a USB transport using the requested serial baud rate. */
    public UsbEsp32Transport(Context context, UsbManager manager, UsbDevice device, int baudRate) {
        appContext = context.getApplicationContext();
        usbManager = manager;
        this.device = device;
        this.baudRate = baudRate > 0 ? baudRate : 115_200;
    }

    /** Changes the baud rate for the next connection attempt. */
    public void setBaudRate(int baudRate) {
        if (baudRate <= 0) throw new IllegalArgumentException("Baud rate must be positive");
        if (isConnected() || getState() == ConnectionState.CONNECTING) {
            throw new IllegalStateException("Disconnect before changing the baud rate");
        }
        this.baudRate = baudRate;
    }

    /** Returns the current serial baud rate. */
    public int getBaudRate() { return baudRate; }

    @Override public String getDeviceName() {
        UsbDevice current = device;
        return current == null ? "USB serial device" : String.format("USB %04X:%04X",
                current.getVendorId(), current.getProductId());
    }

    @Override public void connect(PhoneLinkDesign design, Listener listener) {
        beginConnecting(listener, "Requesting USB serial permission");
        registerUsbReceiver();
        requestUsbPermissionOrConnect();
    }

    private void registerUsbReceiver() {
        if (receiverRegistered) return;
        IntentFilter filter = new IntentFilter(ACTION_USB_PERMISSION);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if (Build.VERSION.SDK_INT >= 33) {
            appContext.registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            appContext.registerReceiver(usbReceiver, filter);
        }
        receiverRegistered = true;
    }

    private void requestUsbPermissionOrConnect() {
        UsbDevice current = device;
        if (current == null) {
            reportConnectionError("USB serial device not found");
            return;
        }
        if (usbManager.hasPermission(current)) {
            startConnectionAttempt();
            return;
        }
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        Intent permissionIntent = new Intent(ACTION_USB_PERMISSION).setPackage(appContext.getPackageName());
        PendingIntent pendingIntent = PendingIntent.getBroadcast(appContext, current.getDeviceId(), permissionIntent, flags);
        usbManager.requestPermission(current, pendingIntent);
    }

    @Override protected void openPhysical() throws IOException {
        UsbDevice current = device;
        if (current == null) throw new IOException("USB serial device not found");
        if (!usbManager.hasPermission(current)) throw new IOException("USB permission denied");
        UsbSerialDriver driver = findDriver(current);
        if (driver == null || driver.getPorts().isEmpty()) {
            throw new IOException("No supported USB serial driver found for " + getDeviceName());
        }
        UsbDeviceConnection opened = usbManager.openDevice(current);
        if (opened == null) throw new IOException("Could not open USB device");
        connection = opened;
        UsbSerialPort openedPort = driver.getPorts().get(0);
        port = openedPort;
        try {
            openedPort.open(opened);
            openedPort.setParameters(baudRate, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE);
            Log.i(TAG, "Serial port opened at " + baudRate + " baud for " + getDeviceName());
        } catch (IOException | RuntimeException e) {
            closePhysical();
            if (e instanceof IOException) throw (IOException) e;
            throw new IOException("Could not configure USB serial port: " + e.getMessage(), e);
        }
    }

    private UsbSerialDriver findDriver(UsbDevice requested) {
        List<UsbSerialDriver> drivers = UsbSerialProber.getDefaultProber().findAllDrivers(usbManager);
        for (UsbSerialDriver driver : drivers) {
            UsbDevice found = driver.getDevice();
            if (found.getDeviceId() == requested.getDeviceId()) return driver;
        }
        return null;
    }

    @Override protected int readBytes(byte[] buffer, int timeoutMs) throws IOException {
        UsbSerialPort current = port;
        if (current == null) throw new IOException("USB serial port is closed");
        return current.read(buffer, buffer.length, Math.min(timeoutMs, READ_TIMEOUT_MS));
    }

    @Override protected void writeBytes(byte[] bytes) throws IOException {
        UsbSerialPort current = port;
        if (current == null) throw new IOException("USB serial port is closed");
        current.write(bytes, bytes.length, WRITE_TIMEOUT_MS);
    }

    @Override protected void closePhysical() {
        UsbSerialPort currentPort = port;
        port = null;
        if (currentPort != null) {
            try { currentPort.close(); } catch (IOException ignored) { }
        }
        UsbDeviceConnection currentConnection = connection;
        connection = null;
        if (currentConnection != null) {
            try { currentConnection.close(); } catch (Exception ignored) { }
        }
    }

    @Override protected void onUserDisconnect() {
        if (!receiverRegistered) return;
        try { appContext.unregisterReceiver(usbReceiver); } catch (IllegalArgumentException ignored) { }
        receiverRegistered = false;
    }

    private static boolean sameUsbModel(UsbDevice first, UsbDevice second) {
        return first != null && second != null
                && first.getVendorId() == second.getVendorId()
                && first.getProductId() == second.getProductId();
    }
}
