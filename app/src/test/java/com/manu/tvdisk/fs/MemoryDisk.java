package com.manu.tvdisk.fs;

/** A disk image held in memory, with 512-byte sectors. */
final class MemoryDisk implements BlockDevice {
    final byte[] data;
    int syncs;

    MemoryDisk(byte[] data) {
        this.data = data;
    }

    @Override
    public int blockSize() {
        return 512;
    }

    @Override
    public long blockCount() {
        return data.length / 512;
    }

    @Override
    public void read(long lba, int count, byte[] buf, int off) {
        System.arraycopy(data, (int) (lba * 512), buf, off, count * 512);
    }

    @Override
    public void write(long lba, int count, byte[] buf, int off) {
        System.arraycopy(buf, off, data, (int) (lba * 512), count * 512);
    }

    @Override
    public void sync() {
        syncs++;
    }

    static int u16(byte[] b, int p) {
        return (b[p] & 0xFF) | (b[p + 1] & 0xFF) << 8;
    }

    static long u32(byte[] b, int p) {
        return u16(b, p) | (long) u16(b, p + 2) << 16;
    }

    static void put16(byte[] b, int p, int v) {
        b[p] = (byte) v;
        b[p + 1] = (byte) (v >>> 8);
    }

    static void put32(byte[] b, int p, long v) {
        put16(b, p, (int) v);
        put16(b, p + 2, (int) (v >>> 16));
    }

    static void put64(byte[] b, int p, long v) {
        put32(b, p, v);
        put32(b, p + 4, v >>> 32);
    }
}
