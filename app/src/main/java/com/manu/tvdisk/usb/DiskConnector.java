package com.manu.tvdisk.usb;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Build;

import com.manu.tvdisk.R;
import com.manu.tvdisk.fs.Volume;

import java.io.IOException;

/**
 * Finds the USB disk, asks for permission, opens it in the background and follows attach and detach events.
 * Every callback runs on the main thread.
 */
public final class DiskConnector {
    private static final String PERMISSION = "com.manu.tvdisk.USB_PERMISSION";

    public interface Listener {
        /** Whether a disk is open right now, so an attach event does not open a second one. */
        boolean diskOpen();

        /** Progress or problems worth telling the user, as a string resource. */
        void onStatus(int message);

        void onOpened(UsbDisk disk, Volume volume);

        void onFailed(IOException e);

        /** The device with this name (see {@link UsbDisk#name}) was unplugged. */
        void onDetached(String deviceName);
    }

    private final Activity activity;
    private final Listener listener;
    private final UsbManager manager;
    // Prevents a second permission prompt, or opening the disk twice at the same time. A disk that keeps
    // dropping and reconnecting (not enough power) would otherwise trigger both.
    private boolean asking, opening, permissionRegistered;

    private final Runnable attached = this::onAttached;

    private final BroadcastReceiver permission = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            UsbDevice d = i.getParcelableExtra(UsbManager.EXTRA_DEVICE);
            asking = false;
            if (d != null && i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) open(d);
            else listener.onStatus(R.string.permission_denied);
        }
    };

    private final BroadcastReceiver events = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            UsbDevice d = i.getParcelableExtra(UsbManager.EXTRA_DEVICE);
            if (d == null) return;
            if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(i.getAction())) listener.onDetached(d.getDeviceName());
            else if (UsbDisk.massStorage(d) != null) attached();
        }
    };

    public DiskConnector(Activity activity, Listener listener) {
        this.activity = activity;
        this.listener = listener;
        this.manager = (UsbManager) activity.getSystemService(Context.USB_SERVICE);
    }

    public void start() {
        IntentFilter f = new IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        f.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        register(events, f);
    }

    public void stop() {
        if (permissionRegistered) activity.unregisterReceiver(permission);
        activity.unregisterReceiver(events);
        activity.getWindow().getDecorView().removeCallbacks(attached);
    }

    /** A disk was plugged in: open it on the next loop, after any detach event already queued. */
    public void attached() {
        activity.getWindow().getDecorView().removeCallbacks(attached);
        activity.getWindow().getDecorView().post(attached);
    }

    private void onAttached() {
        if (!listener.diskOpen() && !asking && !opening) connect();
    }

    /** Opens the first USB disk found, asking for permission first if needed. */
    public void connect() {
        UsbDevice device = null;
        for (UsbDevice d : manager.getDeviceList().values()) {
            if (UsbDisk.massStorage(d) != null) device = d;
        }
        if (device == null) {
            listener.onStatus(R.string.no_disk);
            return;
        }
        if (manager.hasPermission(device)) {
            open(device);
            return;
        }
        if (asking) return;
        asking = true;
        listener.onStatus(R.string.accept_permission);
        if (!permissionRegistered) {
            register(permission, new IntentFilter(PERMISSION));
            permissionRegistered = true;
        }
        // The system adds the device and the answer to the intent: since Android 12 it must be mutable.
        Intent answer = new Intent(PERMISSION).setPackage(activity.getPackageName());
        int flags = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
        manager.requestPermission(device, PendingIntent.getBroadcast(activity, 0, answer, flags));
    }

    private void open(UsbDevice device) {
        if (opening) return;
        opening = true;
        listener.onStatus(R.string.opening_disk);
        new Thread(() -> {
            UsbDisk d = null;
            try {
                d = new UsbDisk(manager, device);
                UsbDisk disk = d;
                Volume v = Volume.mount(d);
                activity.runOnUiThread(() -> {
                    opening = false;
                    listener.onOpened(disk, v);
                });
            } catch (IOException e) {
                if (d != null) d.close();
                activity.runOnUiThread(() -> {
                    opening = false;
                    listener.onFailed(e);
                });
            }
        }, "disk-open").start();
    }

    private void register(BroadcastReceiver r, IntentFilter f) {
        if (Build.VERSION.SDK_INT >= 33) activity.registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED);
        else activity.registerReceiver(r, f);
    }
}
