package com.manu.tvdisk.fs;

import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * A file system: a disk partition (NTFS, exFAT or FAT32) or the Fire TV's internal storage.
 * Entries are identified by a volume-specific reference that is only valid while the volume is open.
 */
public abstract class Volume {

    /** A file or folder inside a volume. */
    public static final class Entry {
        public final long ref;
        public final String name;
        public final boolean dir;
        // Size as recorded in the directory; -1 when unknown (folders, root).
        public final long size;

        public Entry(long ref, String name, boolean dir) {
            this(ref, name, dir, -1);
        }

        public Entry(long ref, String name, boolean dir, long size) {
            this.ref = ref;
            this.name = name;
            this.dir = dir;
            this.size = dir ? -1 : size;
        }

        @Override
        public String toString() {
            return name;
        }
    }

    /** An open file with random access. Reads may run on several threads at once. */
    public abstract static class OpenFile implements Closeable {
        public final long size;

        protected OpenFile(long size) {
            this.size = size;
        }

        /** Reads from pos; returns -1 at end of file. */
        public abstract int read(long pos, byte[] buf, int off, int len) throws IOException;

        /** Reads until len bytes or the end of the file; returns how many were read. */
        public final int readFully(long pos, byte[] buf, int off, int len) throws IOException {
            int done = 0;
            while (done < len) {
                int n = read(pos + done, buf, off + done, len - done);
                if (n <= 0) break;
                done += n;
            }
            return done;
        }

        @Override
        public void close() {
        }
    }

    static final class Run {
        final long vcn, lcn, len;

        Run(long vcn, long lcn, long len) {
            this.vcn = vcn;
            this.lcn = lcn;
            this.len = len;
        }
    }

    private final BlockDevice disk;
    private final long start;
    protected int clusterSize;

    /** disk is null for volumes that are not backed by a block device. */
    protected Volume(BlockDevice disk, long start) {
        this.disk = disk;
        this.start = start;
    }

    /** Display name of the format: "NTFS", "exFAT", "FAT32"… */
    public abstract String format();

    public abstract Entry root();

    /** Children of a folder, folders first, then by name. */
    public abstract List<Entry> list(long dir) throws IOException;

    public abstract OpenFile open(long ref) throws IOException;

    /** Walks names down from the root. An exact match wins over one that differs only in case. */
    public Entry find(List<String> names) throws IOException {
        Entry current = root();
        for (String name : names) {
            if (!current.dir) throw new IOException("Not found: " + name);
            Entry hit = null;
            for (Entry e : list(current.ref)) {
                if (e.name.equals(name)) {
                    hit = e;
                    break;
                }
                if (hit == null && e.name.equalsIgnoreCase(name)) hit = e;
            }
            if (hit == null) throw new IOException("Not found: " + name);
            current = hit;
        }
        return current;
    }

    /** Whether delete and move are supported. NTFS stays read-only so the disk is never put at risk. */
    public boolean editable() {
        return false;
    }

    /** Deletes a file, or a folder with everything in it. */
    public void delete(Entry e) throws IOException {
        throw new IOException("This disk is read-only");
    }

    /** Moves e into the folder to, within the same volume. */
    public void move(Entry e, Entry to) throws IOException {
        throw new IOException("This disk is read-only");
    }

    /** Makes sure everything written so far reaches the disk. */
    public void flush() {
        if (disk != null) disk.sync();
    }

    /** Finds the first supported partition on the disk (whole-disk, MBR or GPT) and opens it. */
    public static Volume mount(BlockDevice d) throws IOException {
        byte[] s = sector(d, 0);
        Volume v = detect(d, 0, s);
        if (v != null) return v;
        if (u8(s, 510) != 0x55 || u8(s, 511) != 0xAA) throw new IOException("No recognizable partitions on the disk");
        List<Long> candidates = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            int p = 446 + 16 * i;
            int type = u8(s, p + 4);
            long lba = u32(s, p + 8);
            if (type == 0xEE) candidates.addAll(gpt(d));
            else if (type != 0 && lba != 0) candidates.add(lba);
        }
        for (long lba : candidates) {
            v = detect(d, lba * d.blockSize(), sector(d, lba));
            if (v != null) return v;
        }
        throw new IOException("No NTFS, exFAT or FAT32 partition found");
    }

    private static Volume detect(BlockDevice d, long start, byte[] b) throws IOException {
        if (ascii(b, 3, 8).equals("NTFS    ")) return new Ntfs(d, start);
        if (ascii(b, 3, 8).equals("EXFAT   ")) return new Exfat(d, start);
        if (ascii(b, 82, 8).equals("FAT32   ")) return new Fat32(d, start);
        return null;
    }

    private static List<Long> gpt(BlockDevice d) throws IOException {
        List<Long> out = new ArrayList<>();
        byte[] h = sector(d, 1);
        if (!ascii(h, 0, 8).equals("EFI PART")) return out;
        long lba = u64(h, 72);
        int count = (int) Math.min(u32(h, 80), 128);
        int size = (int) u32(h, 84);
        int bs = d.blockSize();
        int blocks = (count * size + bs - 1) / bs;
        byte[] t = new byte[blocks * bs];
        d.read(lba, blocks, t, 0);
        for (int i = 0; i < count; i++) {
            long first = u64(t, i * size + 32);
            if (first != 0) out.add(first);
        }
        return out;
    }

    private static byte[] sector(BlockDevice d, long lba) throws IOException {
        byte[] b = new byte[d.blockSize()];
        d.read(lba, 1, b, 0);
        return b;
    }

    /** Byte offset of cluster lcn within the partition. */
    protected long clusterOffset(long lcn) {
        return lcn * clusterSize;
    }

    protected final void readAt(long pos, byte[] buf, int off, int len) throws IOException {
        int bs = disk.blockSize();
        long abs = start + pos;
        long lba = abs / bs;
        int skip = (int) (abs % bs);
        if (skip == 0 && len % bs == 0) {
            disk.read(lba, len / bs, buf, off);
            return;
        }
        int blocks = (skip + len + bs - 1) / bs;
        byte[] tmp = new byte[blocks * bs];
        disk.read(lba, blocks, tmp, 0);
        System.arraycopy(tmp, skip, buf, off, len);
    }

    protected final void writeAt(long pos, byte[] buf, int off, int len) throws IOException {
        int bs = disk.blockSize();
        long abs = start + pos;
        long lba = abs / bs;
        int skip = (int) (abs % bs);
        if (skip == 0 && len % bs == 0) {
            disk.write(lba, len / bs, buf, off);
            return;
        }
        // Partial sector write: read the whole sector, patch it and write it back.
        int blocks = (skip + len + bs - 1) / bs;
        byte[] tmp = new byte[blocks * bs];
        disk.read(lba, blocks, tmp, 0);
        System.arraycopy(buf, off, tmp, skip, len);
        disk.write(lba, blocks, tmp, 0);
    }

    protected final void writeRuns(List<Run> runs, long pos, byte[] buf, int off, int len) throws IOException {
        while (len > 0) {
            Run r = find(runs, pos / clusterSize);
            if (r == null || r.lcn < 0) throw new IOException("Write past end of file");
            int n = (int) Math.min(len, (r.vcn + r.len) * clusterSize - pos);
            writeAt(clusterOffset(r.lcn) + (pos - r.vcn * clusterSize), buf, off, n);
            pos += n;
            off += n;
            len -= n;
        }
    }

    /**
     * First gap of count consecutive free entries in a directory (exFAT and FAT32), or -1.
     * An entry starting with 0 marks the end: everything from there on is free.
     */
    protected static int freeSlot(byte[] d, int count, boolean exfat) {
        int run = 0;
        for (int p = 0; p + 32 <= d.length; p += 32) {
            int b0 = u8(d, p);
            if (b0 == 0) {
                int from = p - run * 32;
                return d.length - from >= count * 32 ? from : -1;
            }
            boolean free = exfat ? (b0 & 0x80) == 0 : b0 == 0xE5;
            run = free ? run + 1 : 0;
            if (run == count) return p - (count - 1) * 32;
        }
        return -1;
    }

    /** Writes an entry set into the gap; if it covered the end marker, puts it back right after the set. */
    protected final void placeEntries(List<Run> dir, byte[] d, int slot, byte[] set) throws IOException {
        writeRuns(dir, slot, set, 0, set.length);
        int after = slot + set.length;
        int end = 0;
        while (end + 32 <= d.length && d[end] != 0) end += 32;
        if (end < after && after + 32 <= d.length && d[after] != 0) writeRuns(dir, after, new byte[32], 0, 32);
    }

    protected final void readRuns(List<Run> runs, long pos, byte[] buf, int off, int len) throws IOException {
        while (len > 0) {
            Run r = find(runs, pos / clusterSize);
            if (r == null) throw new IOException("Read past end of file");
            int n = (int) Math.min(len, (r.vcn + r.len) * clusterSize - pos);
            if (r.lcn < 0) Arrays.fill(buf, off, off + n, (byte) 0);
            else readAt(clusterOffset(r.lcn) + (pos - r.vcn * clusterSize), buf, off, n);
            pos += n;
            off += n;
            len -= n;
        }
    }

    private static Run find(List<Run> runs, long vcn) {
        int lo = 0, hi = runs.size() - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            Run r = runs.get(mid);
            if (vcn < r.vcn) hi = mid - 1;
            else if (vcn >= r.vcn + r.len) lo = mid + 1;
            else return r;
        }
        return null;
    }

    /** Follows a FAT chain (exFAT and FAT32) and groups it into contiguous runs. */
    protected final List<Run> chain(long first, long fatOffset, long mask, long end, long maxClusters) throws IOException {
        List<Run> runs = new ArrayList<>();
        if (first < 2) return runs;
        byte[] cache = new byte[64 * 1024];
        long cacheStart = -1;
        long vcn = 0, runStart = first, runLen = 0, c = first;
        for (long steps = 0; steps <= maxClusters; steps++) {
            runLen++;
            long pos = fatOffset + c * 4;
            long window = pos - pos % cache.length;
            if (window != cacheStart) {
                readAt(window, cache, 0, cache.length);
                cacheStart = window;
            }
            long next = u32(cache, (int) (pos - window)) & mask;
            if (next == c + 1) {
                c = next;
                continue;
            }
            runs.add(new Run(vcn, runStart, runLen));
            vcn += runLen;
            if (next < 2 || next >= end) return runs;
            runStart = next;
            runLen = 0;
            c = next;
        }
        throw new IOException("Corrupted FAT chain");
    }

    /** Shared reader for files described by runs, zero-filled past validSize. */
    protected final OpenFile runsFile(List<Run> runs, long size, long validSize) {
        return new OpenFile(size) {
            @Override
            public int read(long pos, byte[] buf, int off, int len) throws IOException {
                if (pos >= size) return -1;
                len = (int) Math.min(len, size - pos);
                int valid = (int) Math.max(0, Math.min(len, validSize - pos));
                if (valid > 0) readRuns(runs, pos, buf, off, valid);
                if (valid < len) Arrays.fill(buf, off + valid, off + len, (byte) 0);
                return len;
            }
        };
    }

    protected static void sort(List<Entry> entries) {
        Collections.sort(entries, (a, b) -> a.dir != b.dir ? (a.dir ? -1 : 1) : a.name.compareToIgnoreCase(b.name));
    }

    protected static String ascii(byte[] b, int off, int len) {
        return new String(b, off, len, StandardCharsets.US_ASCII);
    }

    protected static String utf16(byte[] b, int off, int chars) {
        return new String(b, off, chars * 2, StandardCharsets.UTF_16LE);
    }

    protected static void put16(byte[] b, int p, int v) {
        b[p] = (byte) v;
        b[p + 1] = (byte) (v >>> 8);
    }

    protected static int u8(byte[] b, int p) {
        return b[p] & 0xFF;
    }

    protected static int u16(byte[] b, int p) {
        return (b[p] & 0xFF) | (b[p + 1] & 0xFF) << 8;
    }

    protected static long u32(byte[] b, int p) {
        return u16(b, p) | (long) u16(b, p + 2) << 16;
    }

    protected static long u64(byte[] b, int p) {
        return u32(b, p) | u32(b, p + 4) << 32;
    }
}
