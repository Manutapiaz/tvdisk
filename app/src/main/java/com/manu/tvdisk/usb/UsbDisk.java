package com.manu.tvdisk.usb;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.SystemClock;

import com.manu.tvdisk.fs.BlockDevice;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Random;

/**
 * USB mass storage disk (Bulk-Only Transport + SCSI).
 * Reads with READ; only writes (WRITE) when something is deleted or moved on a FAT32 or exFAT disk.
 */
public final class UsbDisk implements BlockDevice {
    private static final int TIMEOUT = 10000;
    // usbfs needs one contiguous kernel buffer per call, and large ones fail when memory is fragmented, which
    // leaves the disk stuck mid-transfer. Before Android 9 this is also the most bulkTransfer accepts.
    private static final int MAX_TRANSFER = 16384;
    private static final int MAX_BLOCKS = 256;
    // Many drives spin down after a few idle minutes and then take seconds to answer, long enough for
    // the player to give up after a pause. While a video is open the disk is touched before that happens.
    private static final long WAKE_AFTER = 40000;

    private final UsbDeviceConnection conn;
    private final UsbInterface intf;
    private final UsbEndpoint in;
    private final UsbEndpoint out;
    private final byte[] csw = new byte[13];
    private int tag;
    public final String name;
    // Set when the disk did not answer even after a retry: it was unplugged or lost power.
    public volatile boolean failed;
    // Set while a video from this disk is open in the player.
    public volatile boolean keepAwake;
    private volatile long lastIo = SystemClock.uptimeMillis();
    private volatile boolean closed;
    private Thread waker;
    private int blockSize;
    private long blockCount;

    /** The device's mass storage interface (SCSI, Bulk-Only), or null if it is not a disk. */
    public static UsbInterface massStorage(UsbDevice d) {
        for (int i = 0; i < d.getInterfaceCount(); i++) {
            UsbInterface f = d.getInterface(i);
            if (f.getInterfaceClass() == UsbConstants.USB_CLASS_MASS_STORAGE
                    && f.getInterfaceSubclass() == 6 && f.getInterfaceProtocol() == 0x50) {
                return f;
            }
        }
        return null;
    }

    public UsbDisk(UsbManager manager, UsbDevice device) throws IOException {
        name = device.getDeviceName();
        intf = massStorage(device);
        if (intf == null) throw new IOException("The device is not a USB disk");
        UsbEndpoint i = null, o = null;
        for (int k = 0; k < intf.getEndpointCount(); k++) {
            UsbEndpoint e = intf.getEndpoint(k);
            if (e.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
            if (e.getDirection() == UsbConstants.USB_DIR_IN) i = e; else o = e;
        }
        if (i == null || o == null) throw new IOException("The disk does not expose the expected USB endpoints");
        in = i;
        out = o;
        conn = manager.openDevice(device);
        if (conn == null) throw new IOException("Could not open the disk");
        if (!conn.claimInterface(intf, true)) {
            conn.close();
            throw new IOException("Another app is using the disk");
        }
        try {
            initialize();
        } catch (IOException e) {
            close();
            throw e;
        }
        waker = new Thread(this::wake, "disk-waker");
        waker.setDaemon(true);
        waker.start();
    }

    private void wake() {
        Random random = new Random();
        byte[] b = new byte[blockSize];
        while (!closed) {
            try {
                Thread.sleep(10000);
            } catch (InterruptedException e) {
                return;
            }
            if (!keepAwake || failed || closed || SystemClock.uptimeMillis() - lastIo < WAKE_AFTER) continue;
            try {
                // A random sector, so the read reaches the platters instead of the drive's cache.
                read(Math.floorMod(random.nextLong(), blockCount), 1, b, 0);
            } catch (IOException ignored) {
            }
        }
    }

    private void initialize() throws IOException {
        IOException last = null;
        // Spinning disks take a while to spin up: keep retrying until they answer.
        for (int t = 0; t < 20; t++) {
            try {
                command(new byte[]{0x00, 0, 0, 0, 0, 0}, null, 0, 0);
                readCapacity();
                return;
            } catch (IOException e) {
                last = e;
                try {
                    requestSense();
                } catch (IOException ignored) {
                }
                try {
                    Thread.sleep(500);
                } catch (InterruptedException ie) {
                    throw new IOException("Interrupted");
                }
            }
        }
        throw last;
    }

    private void readCapacity() throws IOException {
        byte[] b = new byte[8];
        command(new byte[]{0x25, 0, 0, 0, 0, 0, 0, 0, 0, 0}, b, 0, 8);
        ByteBuffer r = ByteBuffer.wrap(b);
        long last = r.getInt(0) & 0xFFFFFFFFL;
        blockSize = r.getInt(4);
        if (last == 0xFFFFFFFFL) {
            // Larger than 2 TB: READ CAPACITY(16).
            byte[] cb = new byte[16];
            cb[0] = (byte) 0x9E;
            cb[1] = 0x10;
            cb[13] = 32;
            byte[] big = new byte[32];
            command(cb, big, 0, 32);
            ByteBuffer r16 = ByteBuffer.wrap(big);
            last = r16.getLong(0);
            blockSize = r16.getInt(8);
        }
        blockCount = last + 1;
    }

    private void requestSense() throws IOException {
        byte[] b = new byte[18];
        command(new byte[]{0x03, 0, 0, 0, 18, 0}, b, 0, 18);
    }

    @Override
    public int blockSize() {
        return blockSize;
    }

    @Override
    public long blockCount() {
        return blockCount;
    }

    @Override
    public synchronized void read(long lba, int count, byte[] buf, int off) throws IOException {
        transfer(lba, count, buf, off, false);
    }

    @Override
    public synchronized void write(long lba, int count, byte[] buf, int off) throws IOException {
        transfer(lba, count, buf, off, true);
    }

    /** Asks the disk to flush its write cache; some adapters do not support it. */
    @Override
    public synchronized void sync() {
        try {
            command(new byte[]{0x35, 0, 0, 0, 0, 0, 0, 0, 0, 0}, null, 0, 0, false);
        } catch (IOException ignored) {
        }
    }

    private void transfer(long lba, int count, byte[] buf, int off, boolean write) throws IOException {
        lastIo = SystemClock.uptimeMillis();
        while (count > 0) {
            int n = Math.min(count, MAX_BLOCKS);
            byte[] cb;
            if (lba + n > 0xFFFFFFFFL) {
                cb = new byte[16];
                cb[0] = (byte) (write ? 0x8A : 0x88);
                ByteBuffer.wrap(cb).putLong(2, lba).putInt(10, n);
            } else {
                cb = new byte[]{(byte) (write ? 0x2A : 0x28), 0, (byte) (lba >>> 24), (byte) (lba >>> 16),
                        (byte) (lba >>> 8), (byte) lba, 0, (byte) (n >>> 8), (byte) n, 0};
            }
            try {
                command(cb, buf, off, n * blockSize, write);
            } catch (IOException e) {
                try {
                    requestSense();
                } catch (IOException ignored) {
                }
                try {
                    command(cb, buf, off, n * blockSize, write);
                } catch (IOException again) {
                    failed = true;
                    throw again;
                }
            }
            lba += n;
            count -= n;
            off += n * blockSize;
        }
    }

    private void command(byte[] cb, byte[] buf, int off, int len) throws IOException {
        command(cb, buf, off, len, false);
    }

    private void command(byte[] cb, byte[] buf, int off, int len, boolean write) throws IOException {
        byte[] cbw = new byte[31];
        int t = ++tag;
        ByteBuffer.wrap(cbw).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(0x43425355).putInt(t).putInt(len)
                .put((byte) (len > 0 && !write ? 0x80 : 0)).put((byte) 0).put((byte) cb.length).put(cb);
        if (conn.bulkTransfer(out, cbw, cbw.length, TIMEOUT) != cbw.length) {
            reset();
            throw new IOException("The disk did not accept the command");
        }
        int done = 0;
        while (done < len) {
            int n = conn.bulkTransfer(write ? out : in, buf, off + done, Math.min(MAX_TRANSFER, len - done), TIMEOUT);
            if (n <= 0) {
                reset();
                throw new IOException(write ? "Error writing to the disk" : "Error reading from the disk");
            }
            done += n;
        }
        int n = conn.bulkTransfer(in, csw, csw.length, TIMEOUT);
        if (n != csw.length) {
            clearHalt(in);
            n = conn.bulkTransfer(in, csw, csw.length, TIMEOUT);
        }
        ByteBuffer s = ByteBuffer.wrap(csw).order(ByteOrder.LITTLE_ENDIAN);
        if (n != csw.length || s.getInt(0) != 0x53425355 || s.getInt(4) != t) {
            reset();
            throw new IOException("Invalid USB response");
        }
        if (csw[12] != 0) {
            if (csw[12] == 2) reset();
            throw new IOException("The disk rejected the command");
        }
    }

    private void clearHalt(UsbEndpoint e) {
        conn.controlTransfer(0x02, 0x01, 0, e.getAddress(), null, 0, TIMEOUT);
    }

    private void reset() {
        conn.controlTransfer(0x21, 0xFF, 0, intf.getId(), null, 0, TIMEOUT);
        clearHalt(in);
        clearHalt(out);
    }

    public void close() {
        closed = true;
        if (waker != null) waker.interrupt();
        synchronized (this) {
            conn.releaseInterface(intf);
            conn.close();
        }
    }
}
