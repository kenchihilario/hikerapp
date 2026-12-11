package ph.trailwatch.hikerphone;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.util.Log;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.UUID;

/** Classic Bluetooth SPP transport for the paired ESP32_Tracker device. */
public final class BluetoothEsp32Transport extends AbstractLineEsp32Transport {
    public static final UUID SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    private static final String TAG = "BluetoothEsp32Transport";
    private final Context appContext;
    private final BluetoothAdapter adapter;
    private final BluetoothDevice device;
    private final Object socketLock = new Object();
    private volatile BluetoothSocket socket;
    private volatile InputStream input;
    private volatile OutputStream output;
    private boolean receiverRegistered;

    private final BroadcastReceiver aclReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (!BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(intent.getAction())) return;
            BluetoothDevice disconnected = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            if (disconnected != null && device.getAddress().equals(disconnected.getAddress())) {
                Log.w(TAG, "ACL disconnect broadcast for " + getDeviceName());
                reportPhysicalDisconnect("ESP32 Bluetooth ACL link disconnected");
            }
        }
    };

    /** Creates a transport for a Bluetooth device already paired in Android settings. */
    public BluetoothEsp32Transport(Context context, BluetoothAdapter adapter, BluetoothDevice device) {
        this.appContext = context.getApplicationContext();
        this.adapter = adapter;
        this.device = device;
    }

    @Override public String getDeviceName() {
        try {
            String name = device.getName();
            return name == null || name.trim().isEmpty() ? device.getAddress() : name;
        } catch (SecurityException denied) {
            return device.getAddress();
        }
    }

    @Override public void connect(PhoneLinkDesign design, Listener listener) {
        registerAclReceiver();
        super.connect(design, listener);
    }

    private void registerAclReceiver() {
        if (receiverRegistered) return;
        IntentFilter filter = new IntentFilter(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        if (Build.VERSION.SDK_INT >= 33) {
            appContext.registerReceiver(aclReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            appContext.registerReceiver(aclReceiver, filter);
        }
        receiverRegistered = true;
    }

    @Override protected void openPhysical() throws IOException {
        if (Build.VERSION.SDK_INT >= 31
                && appContext.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            throw new SecurityException("Bluetooth connect permission denied");
        }
        if (adapter == null || !adapter.isEnabled()) throw new IOException("Phone Bluetooth is off");
        adapter.cancelDiscovery();
        Log.i(TAG, "Opening RFCOMM SPP socket to " + getDeviceName());
        BluetoothSocket newSocket = device.createRfcommSocketToServiceRecord(SPP_UUID);
        synchronized (socketLock) { socket = newSocket; }
        newSocket.connect();
        input = newSocket.getInputStream();
        output = newSocket.getOutputStream();
        Log.i(TAG, "RFCOMM socket opened for " + getDeviceName());
    }

    @Override protected int readBytes(byte[] buffer, int timeoutMs) throws IOException {
        InputStream current = input;
        if (current == null) throw new IOException("Bluetooth input is closed");
        return current.read(buffer);
    }

    @Override protected void writeBytes(byte[] bytes) throws IOException {
        OutputStream current = output;
        if (current == null) throw new IOException("Bluetooth output is closed");
        current.write(bytes);
        current.flush();
    }

    @Override protected void closePhysical() {
        input = null;
        output = null;
        synchronized (socketLock) {
            BluetoothSocket current = socket;
            socket = null;
            if (current != null) {
                try { current.close(); } catch (IOException ignored) { }
            }
        }
    }

    @Override protected void onUserDisconnect() {
        if (!receiverRegistered) return;
        try { appContext.unregisterReceiver(aclReceiver); } catch (IllegalArgumentException ignored) { }
        receiverRegistered = false;
    }
}
