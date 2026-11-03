package com.manu.tvdisk.fs;

import static com.manu.tvdisk.fs.MemoryDisk.put16;
import static com.manu.tvdisk.fs.MemoryDisk.put32;
import static com.manu.tvdisk.fs.MemoryDisk.put64;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Builds small exFAT images following the Microsoft exFAT specification: 512-byte sectors and clusters,
 * one FAT, an allocation bitmap and file entry sets (0x85, 0xC0, 0xC1…). Independent from the reader under test.
 */
final class ExfatImage {
    static final int SECTOR = 512;
    static final int FAT_OFFSET = 32;
    private static final int DIR_CLUSTERS = 4;

    final int clusters;
    final int fatSectors;
    final int heapOffset;
    final byte[] image;
    final int bitmapCluster;
    final int root;
    private int nextCluster = 2;
    private final Map<Integer, Integer> nextSlot = new HashMap<>();

    ExfatImage(int clusters) {
        this.clusters = clusters;
        this.fatSectors = ((clusters + 2) * 4 + SECTOR - 1) / SECTOR;
        this.heapOffset = FAT_OFFSET + fatSectors;
        this.image = new byte[(heapOffset + clusters) * SECTOR];
        byte[] b = image;
        b[0] = (byte) 0xEB;
        b[1] = 0x76;
        b[2] = (byte) 0x90;
        System.arraycopy("EXFAT   ".getBytes(StandardCharsets.US_ASCII), 0, b, 3, 8);
        put64(b, 0x48, image.length / SECTOR);
        put32(b, 0x50, FAT_OFFSET);
        put32(b, 0x54, fatSectors);
        put32(b, 0x58, heapOffset);
        put32(b, 0x5C, clusters);
        b[0x6C] = 9;
        b[0x6D] = 0;
        b[0x6E] = 1;
        b[510] = 0x55;
        b[511] = (byte) 0xAA;
        put32(b, FAT_OFFSET * SECTOR, 0xFFFFFFF8L);
        put32(b, FAT_OFFSET * SECTOR + 4, 0xFFFFFFFFL);
        int bitmapBytes = (clusters + 7) / 8;
        bitmapCluster = allocate((bitmapBytes + SECTOR - 1) / SECTOR, false);
        root = allocate(DIR_CLUSTERS, false);
        put32(b, 0x60, root);
        // The bitmap's own directory entry, first in the root.
        int p = slotOffset(root, takeSlot(root));
        b[p] = (byte) 0x81;
        put32(b, p + 20, bitmapCluster);
        put64(b, p + 24, bitmapBytes);
    }

    long fat(int cluster) {
        return MemoryDisk.u32(image, FAT_OFFSET * SECTOR + cluster * 4);
    }

    boolean allocated(int cluster) {
        int bit = cluster - 2;
        return (image[clusterOffset(bitmapCluster) + bit / 8] >> (bit % 8) & 1) != 0;
    }

    int clusterOffset(int cluster) {
        return (heapOffset + cluster - 2) * SECTOR;
    }

    private int allocate(int count, boolean fragmented) {
        int first = 0, prev = 0;
        for (int i = 0; i < count; i++) {
            int c = nextCluster;
            nextCluster += fragmented ? 2 : 1;
            if (prev != 0) put32(image, FAT_OFFSET * SECTOR + prev * 4, c);
            else first = c;
            prev = c;
            if (bitmapCluster != 0) markAllocated(c);
        }
        if (prev != 0) put32(image, FAT_OFFSET * SECTOR + prev * 4, 0xFFFFFFFFL);
        if (bitmapCluster == 0 && first != 0) pendingBitmap = new int[]{first, count};
        return first;
    }

    // The bitmap clusters themselves are marked once the bitmap exists.
    private int[] pendingBitmap;

    private void markAllocated(int c) {
        if (pendingBitmap != null) {
            int[] p = pendingBitmap;
            pendingBitmap = null;
            for (int k = 0; k < p[1]; k++) markAllocated(p[0] + k);
        }
        int bit = c - 2;
        image[clusterOffset(bitmapCluster) + bit / 8] |= (byte) (1 << (bit % 8));
    }

    int mkdir(int parent, String name) {
        int c = allocate(DIR_CLUSTERS, false);
        entrySet(parent, name, 0x10, c, (long) DIR_CLUSTERS * SECTOR, false);
        return c;
    }

    /** contiguous files set NoFatChain, as most exFAT drivers do; fragmented ones need the FAT. */
    int file(int dir, String name, byte[] data, boolean fragmented) {
        int count = (data.length + SECTOR - 1) / SECTOR;
        int c = count == 0 ? 0 : allocate(count, fragmented);
        entrySet(dir, name, 0x20, c, data.length, !fragmented && count > 0);
        int cluster = c;
        for (int off = 0; off < data.length; off += SECTOR) {
            System.arraycopy(data, off, image, clusterOffset(cluster), Math.min(SECTOR, data.length - off));
            cluster = (int) fat(cluster);
        }
        return c;
    }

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

    private void entrySet(int dir, String name, int attrs, int first, long size, boolean contiguous) {
        int nameEntries = (name.length() + 14) / 15;
        int p = slotOffset(dir, takeSlot(dir));
        image[p] = (byte) 0x85;
        image[p + 1] = (byte) (1 + nameEntries);
        put16(image, p + 4, attrs);
        int s = slotOffset(dir, takeSlot(dir));
        image[s] = (byte) 0xC0;
        image[s + 1] = (byte) (0x01 | (contiguous ? 0x02 : 0));
        image[s + 3] = (byte) name.length();
        put64(image, s + 8, size);
        put32(image, s + 20, first);
        put64(image, s + 24, size);
        for (int k = 0; k < nameEntries; k++) {
            int q = slotOffset(dir, takeSlot(dir));
            image[q] = (byte) 0xC1;
            for (int i = 0; i < 15; i++) {
                int at = k * 15 + i;
                put16(image, q + 2 + 2 * i, at < name.length() ? name.charAt(at) : 0);
            }
        }
    }
}
