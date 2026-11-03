package com.manu.tvdisk.fs;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * FAT32 with long file names (LFN). Supports delete and move within the same disk.
 * Every entry gets its own id; the root is 0.
 */
final class Fat32 extends Volume {
    private static final long MASK = 0x0FFFFFFFL;
    private static final long FAT_END = 0x0FFFFFF7L;
    private static final int MAX_DIR = 16 * 1024 * 1024;

    private static final class Node {
        final long first, size, parent;
        final boolean dir;
        // Where its entry set (LFN + short name) lives inside the parent folder.
        final int pos, count;
        volatile List<Run> runs;

        Node(long first, long size, long parent, boolean dir, int pos, int count) {
            this.first = first;
            this.size = size;
            this.parent = parent;
            this.dir = dir;
            this.pos = pos;
            this.count = count;
        }
    }

    private final Map<Long, Node> nodes = new ConcurrentHashMap<>();
    private final Map<String, Long> ids = new ConcurrentHashMap<>();
    private final AtomicLong nextId = new AtomicLong(1);
    private final long fatOffset, fatBytes, dataOffset, rootCluster, clusterCount;
    private final int fats;
    private long fsInfo;

    Fat32(BlockDevice disk, long start) throws IOException {
        super(disk, start);
        byte[] b = new byte[512];
        readAt(0, b, 0, 512);
        int bps = u16(b, 0x0B);
        clusterSize = bps * u8(b, 0x0D);
        long reserved = u16(b, 0x0E);
        long fatSize = u32(b, 0x24);
        fats = u8(b, 0x10);
        fatOffset = reserved * bps;
        fatBytes = fatSize * bps;
        dataOffset = (reserved + fats * fatSize) * bps;
        clusterCount = fatSize * bps / 4;
        rootCluster = u32(b, 0x2C);
        if (clusterSize <= 0) throw new IOException("Invalid FAT32 partition");
        int info = u16(b, 0x30);
        if (info != 0 && info != 0xFFFF) {
            readAt((long) info * bps, b, 0, 512);
            if (u32(b, 0) == 0x41615252L && u32(b, 484) == 0x61417272L) fsInfo = (long) info * bps;
        }
        nodes.put(0L, new Node(rootCluster, -1, -1, true, 0, 0));
    }

    @Override
    public String format() {
        return "FAT32";
    }

    @Override
    protected long clusterOffset(long cluster) {
        return dataOffset + (cluster - 2) * clusterSize;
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
        String[] lfn = null;
        int setStart = 0, lfnSum = -1;
        for (int p = 0; p + 32 <= d.length; p += 32) {
            int b0 = u8(d, p);
            if (b0 == 0) break;
            int attr = u8(d, p + 11);
            if (b0 == 0xE5) {
                lfn = null;
                continue;
            }
            if (attr == 0x0F) {
                int seq = b0 & 0x1F;
                if ((b0 & 0x40) != 0) {
                    lfn = new String[seq];
                    setStart = p;
                    lfnSum = u8(d, p + 13);
                }
                if (lfn != null && seq >= 1 && seq <= lfn.length) lfn[seq - 1] = lfnPart(d, p);
                continue;
            }
            if ((attr & 0x08) != 0) {
                lfn = null;
                continue;
            }
            // A long name left behind by a tool that does not know LFN belongs to another entry: ignore it.
            if (lfn != null && lfnSum != checksum(d, p)) lfn = null;
            int from = lfn != null ? setStart : p;
            String name = lfn != null ? join(lfn) : shortName(d, p);
            lfn = null;
            if (name.equals(".") || name.equals("..") || (!all && (attr & 0x04) != 0)) continue;
            long first = (long) u16(d, p + 20) << 16 | u16(d, p + 26);
            long size = u32(d, p + 28);
            boolean isDir = (attr & 0x10) != 0;
            long id = ids.computeIfAbsent(ref + ":" + from, k -> nextId.getAndIncrement());
            nodes.put(id, new Node(first, isDir ? -1 : size, ref, isDir, from, (p - from) / 32 + 1));
            out.add(new Entry(id, name, isDir, size));
        }
        sort(out);
        return out;
    }

    @Override
    public OpenFile open(long ref) throws IOException {
        Node n = node(ref);
        return runsFile(runs(n), n.size, n.size);
    }

    @Override
    public boolean editable() {
        return true;
    }

    @Override
    public synchronized void delete(Entry e) throws IOException {
        Node n = node(e.ref);
        if (n.parent < 0) throw new IOException("The disk root cannot be deleted");
        if (n.dir) for (Entry c : entries(e.ref, true)) delete(c);
        List<Run> data = runs(n);
        // The entry is removed first and the clusters freed afterwards: if this is interrupted,
        // the worst case is lost clusters, which chkdsk recovers.
        markDeleted(n);
        free(data);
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
        byte[] set = new byte[n.count * 32];
        readRuns(runs(node(n.parent)), n.pos, set, 0, set.length);
        byte[] d = dirData(dst);
        uniqueShortName(set, d);
        int slot = freeSlot(d, n.count, false);
        if (slot < 0) throw new IOException("The destination folder is full");
        placeEntries(runs(dst), d, slot, set);
        if (n.dir && n.first >= 2) {
            // The moved folder's ".." entry must point to its new parent (0 for the root).
            long parent = to.ref == 0 ? 0 : dst.first;
            List<Run> own = runs(n);
            byte[] dot = new byte[32];
            readRuns(own, 32, dot, 0, 32);
            if (dot[0] == '.' && dot[1] == '.') {
                put16(dot, 20, (int) (parent >>> 16));
                put16(dot, 26, (int) parent);
                writeRuns(own, 32, dot, 0, 32);
            }
        }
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
        byte[] d = new byte[(int) Math.min(total, MAX_DIR)];
        readRuns(runs, 0, d, 0, d.length);
        return d;
    }

    private void markDeleted(Node n) throws IOException {
        List<Run> dir = runs(node(n.parent));
        byte[] set = new byte[n.count * 32];
        readRuns(dir, n.pos, set, 0, set.length);
        for (int i = 0; i < set.length; i += 32) set[i] = (byte) 0xE5;
        writeRuns(dir, n.pos, set, 0, set.length);
    }

    /** Zeroes the FAT entries (in every FAT copy) of the file's clusters. */
    private void free(List<Run> runs) throws IOException {
        if (runs.isEmpty()) return;
        clearFsInfo();
        byte[] zeros = new byte[64 * 1024];
        for (int k = 0; k < fats; k++) {
            for (Run r : runs) {
                long end = (r.lcn + r.len) * 4;
                for (long c = r.lcn * 4; c < end; c += zeros.length) {
                    writeAt(fatOffset + k * fatBytes + c, zeros, 0, (int) Math.min(zeros.length, end - c));
                }
            }
        }
    }

    /** FSInfo caches the free space; after freeing clusters it is marked as unknown. */
    private void clearFsInfo() throws IOException {
        if (fsInfo == 0) return;
        byte[] unknown = new byte[8];
        Arrays.fill(unknown, (byte) 0xFF);
        writeAt(fsInfo + 488, unknown, 0, 8);
        fsInfo = 0;
    }

    /** If the destination already has that short (8.3) name, switch to a ~N name and recompute the LFN checksum. */
    private static void uniqueShortName(byte[] set, byte[] d) {
        int s = set.length - 32;
        Set<String> taken = new HashSet<>();
        for (int p = 0; p + 32 <= d.length; p += 32) {
            int b0 = u8(d, p);
            if (b0 == 0) break;
            if (b0 != 0xE5 && u8(d, p + 11) != 0x0F) taken.add(new String(d, p, 11, StandardCharsets.ISO_8859_1));
        }
        String sfn = new String(set, s, 11, StandardCharsets.ISO_8859_1);
        if (!taken.contains(sfn)) return;
        String base = sfn.substring(0, 8).trim();
        int tilde = base.indexOf('~');
        if (tilde > 0) base = base.substring(0, tilde);
        String ext = sfn.substring(8);
        for (int i = 1; i < 1000000; i++) {
            String tail = "~" + i;
            String candidate = String.format("%-8s", base.substring(0, Math.min(base.length(), 8 - tail.length())) + tail) + ext;
            if (taken.contains(candidate)) continue;
            System.arraycopy(candidate.getBytes(StandardCharsets.ISO_8859_1), 0, set, s, 11);
            int sum = checksum(set, s);
            for (int p = 0; p < s; p += 32) set[p + 13] = (byte) sum;
            return;
        }
    }

    /** LFN checksum of the short name at p. */
    private static int checksum(byte[] b, int p) {
        int sum = 0;
        for (int k = 0; k < 11; k++) sum = (((sum & 1) << 7) + (sum >> 1) + (b[p + k] & 0xFF)) & 0xFF;
        return sum;
    }

    private List<Run> runs(Node n) throws IOException {
        List<Run> r = n.runs;
        if (r == null) {
            r = chain(n.first, fatOffset, MASK, FAT_END, clusterCount);
            n.runs = r;
        }
        return r;
    }

    private static String lfnPart(byte[] d, int p) {
        StringBuilder sb = new StringBuilder();
        int[][] spans = {{1, 5}, {14, 6}, {28, 2}};
        for (int[] s : spans) {
            for (int i = 0; i < s[1]; i++) {
                int c = u16(d, p + s[0] + 2 * i);
                if (c == 0 || c == 0xFFFF) return sb.toString();
                sb.append((char) c);
            }
        }
        return sb.toString();
    }

    private static String join(String[] parts) {
        StringBuilder sb = new StringBuilder();
        for (String s : parts) if (s != null) sb.append(s);
        return sb.toString();
    }

    private static String shortName(byte[] d, int p) {
        byte[] raw = new byte[11];
        System.arraycopy(d, p, raw, 0, 11);
        if (raw[0] == 0x05) raw[0] = (byte) 0xE5;
        int caseFlags = u8(d, p + 12);
        String base = new String(raw, 0, 8, StandardCharsets.ISO_8859_1).trim();
        String ext = new String(raw, 8, 3, StandardCharsets.ISO_8859_1).trim();
        if ((caseFlags & 0x08) != 0) base = base.toLowerCase(Locale.ROOT);
        if ((caseFlags & 0x10) != 0) ext = ext.toLowerCase(Locale.ROOT);
        return ext.isEmpty() ? base : base + "." + ext;
    }
}
