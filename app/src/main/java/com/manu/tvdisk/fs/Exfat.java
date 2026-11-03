package com.manu.tvdisk.fs;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * exFAT. Supports delete and move within the same disk.
 * Every entry gets its own id; the root is 0.
 */
final class Exfat extends Volume {
    private static final long FAT_END = 0xFFFFFFF7L;
    private static final long MAX_DIR = 64L * 1024 * 1024;

    private static final class Node {
        final long first, size, valid, parent;
        final boolean contiguous, dir;
        // Where its entry set (0x85, 0xC0, 0xC1…) lives inside the parent folder.
        final int pos, count;
        volatile List<Run> runs;

        Node(long first, long size, long valid, boolean contiguous, boolean dir, long parent, int pos, int count) {
            this.first = first;
            this.size = size;
            this.valid = valid;
            this.contiguous = contiguous;
            this.dir = dir;
            this.parent = parent;
            this.pos = pos;
            this.count = count;
        }
    }

    private final Map<Long, Node> nodes = new ConcurrentHashMap<>();
    private final Map<String, Long> ids = new ConcurrentHashMap<>();
    private final AtomicLong nextId = new AtomicLong(1);
    private final long fatOffset, fatBytes, heapOffset, rootCluster, clusterCount;
    private final int fats;
    // Allocation bitmap: this is what exFAT uses to track free space.
    private Node bitmap;

    Exfat(BlockDevice disk, long start) throws IOException {
        super(disk, start);
        byte[] b = new byte[512];
        readAt(0, b, 0, 512);
        int bps = 1 << u8(b, 0x6C);
        clusterSize = bps << u8(b, 0x6D);
        fatOffset = u32(b, 0x50) * bps;
        fatBytes = u32(b, 0x54) * bps;
        heapOffset = u32(b, 0x58) * bps;
        clusterCount = u32(b, 0x5C);
        rootCluster = u32(b, 0x60);
        fats = u8(b, 0x6E);
        Node root = new Node(rootCluster, -1, -1, false, true, -1, 0, 0);
        nodes.put(0L, root);
        byte[] d = dirData(root);
        for (int p = 0; p + 32 <= d.length && u8(d, p) != 0; p += 32) {
            if (u8(d, p) == 0x81) {
                long size = u64(d, p + 24);
                bitmap = new Node(u32(d, p + 20), size, size, false, false, -1, 0, 0);
                break;
            }
        }
    }

    @Override
    public String format() {
        return "exFAT";
    }

    @Override
    protected long clusterOffset(long cluster) {
        return heapOffset + (cluster - 2) * clusterSize;
    }

    @Override
    public Entry root() {
        return new Entry(0, "", true);
    }

    @Override
    public List<Entry> list(long ref) throws IOException {
        return entries(ref, false);
    }

    /** With all, system files are included too, so deleting a folder does not orphan them. */
    private List<Entry> entries(long ref, boolean all) throws IOException {
        byte[] d = dirData(node(ref));
        List<Entry> out = new ArrayList<>();
        for (int p = 0; p + 32 <= d.length; p += 32) {
            int type = u8(d, p);
            if (type == 0) break;
            if (type != 0x85) continue;
            int secondary = u8(d, p + 1);
            int attrs = u16(d, p + 4);
            int s = p + 32;
            if (secondary < 2 || p + 32 * (secondary + 1) > d.length || u8(d, s) != 0xC0) continue;
            int flags = u8(d, s + 1);
            int nameLen = u8(d, s + 3);
            long valid = u64(d, s + 8);
            long first = u32(d, s + 20);
            long size = u64(d, s + 24);
            StringBuilder name = new StringBuilder();
            for (int k = 2; k <= secondary && name.length() < nameLen; k++) {
                int q = p + 32 * k;
                if (u8(d, q) != 0xC1) break;
                name.append(utf16(d, q + 2, Math.min(15, nameLen - name.length())));
            }
            int from = p;
            p += 32 * secondary;
            if (!all && (attrs & 0x4) != 0) continue;
            boolean isDir = (attrs & 0x10) != 0;
            long id = ids.computeIfAbsent(ref + ":" + from, k -> nextId.getAndIncrement());
            nodes.put(id, new Node(first, size, valid, (flags & 0x2) != 0, isDir, ref, from, secondary + 1));
            out.add(new Entry(id, name.toString(), isDir, size));
        }
        sort(out);
        return out;
    }

    @Override
    public OpenFile open(long ref) throws IOException {
        Node n = node(ref);
        return runsFile(runs(n), n.size, n.valid);
    }

    @Override
    public boolean editable() {
        return bitmap != null;
    }

    @Override
    public synchronized void delete(Entry e) throws IOException {
        Node n = node(e.ref);
        if (n.parent < 0) throw new IOException("The disk root cannot be deleted");
        if (bitmap == null) throw new IOException("The disk allocation bitmap was not found");
        if (n.dir) for (Entry c : entries(e.ref, true)) delete(c);
        List<Run> data = runs(n);
        // The entry is removed first and the space freed afterwards: if this is interrupted,
        // the worst case is space still marked as used, which chkdsk recovers.
        markDeleted(n);
        List<Run> map = runs(bitmap);
        for (Run r : data) {
            clearBits(map, r.lcn - 2, r.len);
            if (!n.contiguous) zeroFat(r);
        }
        nodes.remove(e.ref);
    }

    @Override
    public synchronized void move(Entry e, Entry to) throws IOException {
        Node n = node(e.ref), dst = node(to.ref);
        if (n.parent < 0) throw new IOException("The disk root cannot be moved");
        if (!dst.dir) throw new IOException("The destination is not a folder");
        if (n.parent == to.ref) return;
        for (Entry c : entries(to.ref, true)) {
            if (c.name.equalsIgnoreCase(e.name)) throw new IOException("\"" + e.name + "\" already exists in the destination folder");
        }
        // The entry set is copied as is: its checksum and name hash stay valid.
        byte[] set = new byte[n.count * 32];
        readRuns(runs(node(n.parent)), n.pos, set, 0, set.length);
        byte[] d = dirData(dst);
        int slot = freeSlot(d, n.count, true);
        if (slot < 0) throw new IOException("The destination folder is full");
        placeEntries(runs(dst), d, slot, set);
        markDeleted(n);
        nodes.remove(e.ref);
    }

    private Node node(long ref) throws IOException {
        Node n = nodes.get(ref);
        if (n == null) throw new IOException("Unknown file");
        return n;
    }

    private byte[] dirData(Node dir) throws IOException {
        List<Run> runs = runs(dir);
        long total = 0;
        for (Run r : runs) total += r.len * clusterSize;
        if (dir.size >= 0) total = Math.min(total, dir.size);
        byte[] d = new byte[(int) Math.min(total, MAX_DIR)];
        readRuns(runs, 0, d, 0, d.length);
        return d;
    }

    /** In exFAT an entry is deleted by clearing bit 7 of its type (0x85 → 0x05, 0xC0 → 0x40, 0xC1 → 0x41). */
    private void markDeleted(Node n) throws IOException {
        List<Run> dir = runs(node(n.parent));
        byte[] set = new byte[n.count * 32];
        readRuns(dir, n.pos, set, 0, set.length);
        for (int i = 0; i < set.length; i += 32) set[i] &= 0x7F;
        writeRuns(dir, n.pos, set, 0, set.length);
    }

    /** Marks count clusters as free in the bitmap, starting at index from (cluster 2 = bit 0). */
    private void clearBits(List<Run> map, long from, long count) throws IOException {
        long firstByte = from / 8, lastByte = (from + count - 1) / 8;
        byte[] buf = new byte[64 * 1024];
        for (long b = firstByte; b <= lastByte; b += buf.length) {
            int len = (int) Math.min(buf.length, lastByte - b + 1);
            readRuns(map, b, buf, 0, len);
            for (int i = 0; i < len; i++) {
                for (int bit = 0; bit < 8; bit++) {
                    long c = (b + i) * 8 + bit;
                    if (c >= from && c < from + count) buf[i] &= (byte) ~(1 << bit);
                }
            }
            writeRuns(map, b, buf, 0, len);
        }
    }

    private void zeroFat(Run r) throws IOException {
        byte[] zeros = new byte[64 * 1024];
        long end = (r.lcn + r.len) * 4;
        for (int k = 0; k < Math.max(1, fats); k++) {
            for (long c = r.lcn * 4; c < end; c += zeros.length) {
                writeAt(fatOffset + k * fatBytes + c, zeros, 0, (int) Math.min(zeros.length, end - c));
            }
        }
    }

    private List<Run> runs(Node n) throws IOException {
        List<Run> r = n.runs;
        if (r != null) return r;
        if (n.contiguous) {
            r = new ArrayList<>();
            if (n.first >= 2) r.add(new Run(0, n.first, (n.size + clusterSize - 1) / clusterSize));
        } else {
            r = chain(n.first, fatOffset, 0xFFFFFFFFL, FAT_END, clusterCount);
        }
        n.runs = r;
        return r;
    }
}
