package com.manu.tvdisk.fs;

import static com.manu.tvdisk.fs.MemoryDisk.put16;
import static com.manu.tvdisk.fs.MemoryDisk.put32;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Builds small FAT32 images following the Microsoft FAT specification: 512-byte sectors, one sector per
 * cluster, two FATs, FSInfo, and long file names. Independent from the reader under test.
 */
final class Fat32Image {
    static final int SECTOR = 512;
    static final int RESERVED = 32;
    static final int FATS = 2;
    static final int ROOT = 2;
    private static final int DIR_CLUSTERS = 4;

    final int clusters;
    final int fatSectors;
    final byte[] image;
    private int nextCluster = ROOT;
    private final Map<Integer, Integer> nextSlot = new HashMap<>();
    private int shortNames;

    Fat32Image(int clusters) {
        this.clusters = clusters;
        this.fatSectors = ((clusters + 2) * 4 + SECTOR - 1) / SECTOR;
        this.image = new byte[(RESERVED + FATS * fatSectors + clusters) * SECTOR];
        byte[] b = image;
        b[0] = (byte) 0xEB;
        b[1] = 0x58;
        b[2] = (byte) 0x90;
        put16(b, 0x0B, SECTOR);
        b[0x0D] = 1;
        put16(b, 0x0E, RESERVED);
        b[0x10] = FATS;
        put32(b, 0x20, image.length / SECTOR);
        put32(b, 0x24, fatSectors);
        put32(b, 0x2C, ROOT);
        put16(b, 0x30, 1);
        System.arraycopy("FAT32   ".getBytes(StandardCharsets.US_ASCII), 0, b, 0x52, 8);
        b[510] = 0x55;
        b[511] = (byte) 0xAA;
        // FSInfo with a known free count, which a delete must reset to "unknown".
        put32(b, SECTOR, 0x41615252L);
        put32(b, SECTOR + 484, 0x61417272L);
        put32(b, SECTOR + 488, 1234);
        put32(b, SECTOR + 492, 3);
        setFat(0, 0x0FFFFFF8L);
        setFat(1, 0x0FFFFFFFL);
        int root = allocate(DIR_CLUSTERS, false);
        if (root != ROOT) throw new IllegalStateException();
    }

    long fat(int cluster) {
        return MemoryDisk.u32(image, RESERVED * SECTOR + cluster * 4) & 0x0FFFFFFFL;
    }

    long fat(int copy, int cluster) {
        return MemoryDisk.u32(image, (RESERVED + copy * fatSectors) * SECTOR + cluster * 4) & 0x0FFFFFFFL;
    }

    private void setFat(int cluster, long value) {
        for (int k = 0; k < FATS; k++) put32(image, (RESERVED + k * fatSectors) * SECTOR + cluster * 4, value);
    }

    int clusterOffset(int cluster) {
        return (RESERVED + FATS * fatSectors + cluster - 2) * SECTOR;
    }

    /** Allocates count clusters as a chain; fragmented leaves a free cluster between each. Returns the first. */
    private int allocate(int count, boolean fragmented) {
        int first = 0, prev = 0;
        for (int i = 0; i < count; i++) {
            int c = nextCluster;
            nextCluster += fragmented ? 2 : 1;
            if (prev != 0) setFat(prev, c);
            else first = c;
            prev = c;
        }
        if (prev != 0) setFat(prev, 0x0FFFFFFFL);
        return first;
    }

    /** Creates a folder; returns its first cluster. */
    int mkdir(int parent, String name) {
        int c = allocate(DIR_CLUSTERS, false);
        entry(parent, name, 0x10, c, 0);
        dotEntry(c, ".", c);
        dotEntry(c, "..", parent == ROOT ? 0 : parent);
        return c;
    }

    /** Creates a file with the given contents; returns its first cluster. */
    int file(int dir, String name, byte[] data, boolean fragmented) {
        int count = (data.length + SECTOR - 1) / SECTOR;
        int c = count == 0 ? 0 : allocate(count, fragmented);
        entry(dir, name, 0x20, c, data.length);
        int cluster = c;
        for (int off = 0; off < data.length; off += SECTOR) {
            System.arraycopy(data, off, image, clusterOffset(cluster), Math.min(SECTOR, data.length - off));
            cluster = (int) fat(cluster);
        }
        return c;
    }

    int file(int dir, String name, byte[] data) {
        return file(dir, name, data, false);
    }

    /** First cluster of the directory chain that holds slot. */
    private int slotOffset(int dir, int slot) {
        int cluster = dir;
        for (int i = 0; i < slot * 32 / SECTOR; i++) cluster = (int) fat(cluster);
        return clusterOffset(cluster) + slot * 32 % SECTOR;
    }

    private int takeSlot(int dir) {
        int s = nextSlot.getOrDefault(dir, 0);
        nextSlot.put(dir, s + 1);
        return s;
    }

    private void dotEntry(int dir, String name, int first) {
        int p = slotOffset(dir, takeSlot(dir));
        byte[] sfn = String.format("%-11s", name).getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(sfn, 0, image, p, 11);
        image[p + 11] = 0x10;
        put16(image, p + 20, first >>> 16);
        put16(image, p + 26, first);
    }

    private void entry(int dir, String name, int attr, int first, long size) {
        byte[] sfn = shortName(name);
        boolean needsLfn = !new String(sfn, StandardCharsets.US_ASCII).trim().equals(simpleShort(name));
        if (needsLfn) {
            int sum = checksum(sfn);
            int parts = (name.length() + 12) / 13;
            for (int seq = parts; seq >= 1; seq--) {
                int p = slotOffset(dir, takeSlot(dir));
                image[p] = (byte) (seq | (seq == parts ? 0x40 : 0));
                image[p + 11] = 0x0F;
                image[p + 13] = (byte) sum;
                int[] offsets = {1, 3, 5, 7, 9, 14, 16, 18, 20, 22, 24, 28, 30};
                for (int k = 0; k < 13; k++) {
                    int i = (seq - 1) * 13 + k;
                    int ch = i < name.length() ? name.charAt(i) : i == name.length() ? 0 : 0xFFFF;
                    put16(image, p + offsets[k], ch);
                }
            }
        }
        int p = slotOffset(dir, takeSlot(dir));
        System.arraycopy(sfn, 0, image, p, 11);
        image[p + 11] = (byte) attr;
        put16(image, p + 20, first >>> 16);
        put16(image, p + 26, first);
        put32(image, p + 28, size);
    }

    /** The name as it would look in 8.3 form, used to decide whether a long name is needed. */
    private static String simpleShort(String name) {
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name, ext = dot > 0 ? name.substring(dot + 1) : "";
        return String.format("%-8s%-3s", base, ext).trim();
    }

    private byte[] shortName(String name) {
        int dot = name.lastIndexOf('.');
        String base = (dot > 0 ? name.substring(0, dot) : name).toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
        String ext = (dot > 0 ? name.substring(dot + 1) : "").toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
        if (ext.length() > 3) ext = ext.substring(0, 3);
        boolean fits = base.length() <= 8 && name.equals(dot > 0 ? base + "." + ext : base);
        if (!fits) base = base.substring(0, Math.min(base.length(), 6)) + "~" + (++shortNames % 10);
        return String.format("%-8s%-3s", base, ext).getBytes(StandardCharsets.US_ASCII);
    }

    static int checksum(byte[] sfn) {
        int sum = 0;
        for (int k = 0; k < 11; k++) sum = (((sum & 1) << 7) + (sum >> 1) + (sfn[k] & 0xFF)) & 0xFF;
        return sum;
    }
}
