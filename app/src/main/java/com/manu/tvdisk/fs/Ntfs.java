package com.manu.tvdisk.fs;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Read-only NTFS. References are MFT record numbers. */
final class Ntfs extends Volume {
    private static final long ROOT = 5;
    private static final int ATTR_LIST = 0x20;
    private static final int DATA = 0x80;
    private static final int INDEX_ROOT = 0x90;
    private static final int INDEX_ALLOCATION = 0xA0;
    private static final int BITMAP = 0xB0;

    private static final class Attr {
        int type;
        String name;
        int flags;
        boolean resident;
        byte[] value;
        long startVcn;
        List<Run> runs;
        long realSize;
        long initSize;
    }

    private final int recordSize;
    private final List<Run> mftRuns;

    Ntfs(BlockDevice disk, long start) throws IOException {
        super(disk, start);
        byte[] boot = new byte[512];
        readAt(0, boot, 0, 512);
        int sectorSize = u16(boot, 0x0B);
        int spc = u8(boot, 0x0D);
        clusterSize = sectorSize * (spc > 0x80 ? 1 << (256 - spc) : spc);
        byte rs = boot[0x40];
        recordSize = rs > 0 ? rs * clusterSize : 1 << -rs;
        long mftLcn = u64(boot, 0x30);
        if (clusterSize <= 0 || recordSize <= 0) throw new IOException("Invalid NTFS partition");

        byte[] r = new byte[recordSize];
        readAt(mftLcn * clusterSize, r, 0, recordSize);
        if (!fixup(r, recordSize, "FILE")) throw new IOException("The MFT is corrupted");
        Attr mft = merge(parseAttrs(r), DATA, "");
        if (mft == null) throw new IOException("The MFT is corrupted");
        mftRuns = mft.runs;
    }

    @Override
    public String format() {
        return "NTFS";
    }

    @Override
    public Entry root() {
        return new Entry(ROOT, "", true);
    }

    @Override
    public List<Entry> list(long dir) throws IOException {
        List<Attr> attrs = attrsOf(dir);
        Attr root = merge(attrs, INDEX_ROOT, "$I30");
        if (root == null) throw new IOException("Not a folder");
        Map<Long, Entry> found = new LinkedHashMap<>();
        entries(root.value, 0x10, found);

        Attr alloc = merge(attrs, INDEX_ALLOCATION, "$I30");
        if (alloc != null) {
            Attr bm = merge(attrs, BITMAP, "$I30");
            byte[] bits = bm != null ? content(bm) : null;
            int blockSize = (int) u32(root.value, 8);
            byte[] block = new byte[blockSize];
            for (long i = 0; i * blockSize < alloc.realSize; i++) {
                if (bits != null && ((i >> 3) >= bits.length || (bits[(int) (i >> 3)] & (1 << (i & 7))) == 0)) {
                    continue;
                }
                readRuns(alloc.runs, i * blockSize, block, 0, blockSize);
                if (fixup(block, blockSize, "INDX")) entries(block, 0x18, found);
            }
        }

        List<Entry> result = new ArrayList<>(found.values());
        sort(result);
        return result;
    }

    @Override
    public OpenFile open(long ref) throws IOException {
        Attr data = merge(attrsOf(ref), DATA, "");
        if (data == null) throw new IOException("The file has no data");
        if ((data.flags & 0x00FF) != 0) throw new IOException("NTFS-compressed files are not supported");
        if ((data.flags & 0x4000) != 0) throw new IOException("Encrypted files are not supported");
        if (!data.resident) return runsFile(data.runs, data.realSize, data.initSize);
        byte[] value = data.value;
        return new OpenFile(value.length) {
            @Override
            public int read(long pos, byte[] buf, int off, int len) {
                if (pos >= size) return -1;
                len = (int) Math.min(len, size - pos);
                System.arraycopy(value, (int) pos, buf, off, len);
                return len;
            }
        };
    }

    private void entries(byte[] b, int node, Map<Long, Entry> out) {
        int p = node + (int) u32(b, node);
        int end = Math.min(b.length, node + (int) u32(b, node + 4));
        while (p + 0x10 <= end) {
            int len = u16(b, p + 8);
            int keyLen = u16(b, p + 10);
            int flags = u16(b, p + 12);
            if ((flags & 2) != 0 || len == 0) break;
            if (keyLen >= 0x42) {
                long ref = u64(b, p) & 0xFFFFFFFFFFFFL;
                int k = p + 0x10;
                long fileFlags = u32(b, k + 0x38);
                int namespace = u8(b, k + 0x41);
                String name = utf16(b, k + 0x42, u8(b, k + 0x40));
                boolean hidden = name.startsWith("$") || (fileFlags & 0x4) != 0;
                if (namespace != 2 && !hidden) {
                    // The size in the index may be stale; for videos it is corrected when the duration is read.
                    out.put(ref, new Entry(ref, name, (fileFlags & 0x10000000L) != 0, u64(b, k + 0x30)));
                }
            }
            p += len;
        }
    }

    private List<Attr> attrsOf(long ref) throws IOException {
        List<Attr> attrs = parseAttrs(record(ref));
        Attr list = null;
        for (Attr a : attrs) if (a.type == ATTR_LIST) list = a;
        if (list == null) return attrs;

        // Heavily fragmented files spread their attributes over several MFT records.
        byte[] v = content(list);
        Set<Long> seen = new HashSet<>();
        seen.add(ref);
        List<Attr> result = new ArrayList<>(attrs);
        for (int p = 0; p + 0x1A <= v.length; ) {
            int len = u16(v, p + 4);
            if (len == 0) break;
            long rec = u64(v, p + 0x10) & 0xFFFFFFFFFFFFL;
            if (seen.add(rec)) result.addAll(parseAttrs(record(rec)));
            p += len;
        }
        return result;
    }

    private Attr merge(List<Attr> attrs, int type, String name) {
        List<Attr> parts = new ArrayList<>();
        for (Attr a : attrs) if (a.type == type && a.name.equals(name)) parts.add(a);
        if (parts.isEmpty()) return null;
        if (parts.size() == 1) return parts.get(0);
        Collections.sort(parts, (a, b) -> Long.compare(a.startVcn, b.startVcn));
        Attr m = parts.get(0);
        List<Run> runs = new ArrayList<>();
        for (Attr a : parts) if (a.runs != null) runs.addAll(a.runs);
        m.runs = runs;
        return m;
    }

    private byte[] content(Attr a) throws IOException {
        if (a.resident) return a.value;
        byte[] b = new byte[(int) a.realSize];
        readRuns(a.runs, 0, b, 0, b.length);
        return b;
    }

    private byte[] record(long n) throws IOException {
        byte[] r = new byte[recordSize];
        readRuns(mftRuns, n * recordSize, r, 0, recordSize);
        if (!fixup(r, recordSize, "FILE")) throw new IOException("Corrupted MFT record: " + n);
        return r;
    }

    private static List<Attr> parseAttrs(byte[] r) {
        List<Attr> list = new ArrayList<>();
        int p = u16(r, 0x14);
        while (p + 0x18 <= r.length) {
            long type = u32(r, p);
            if (type == 0xFFFFFFFFL) break;
            int len = (int) u32(r, p + 4);
            if (len <= 0 || p + len > r.length) break;
            Attr a = new Attr();
            a.type = (int) type;
            int nameLen = u8(r, p + 9);
            a.name = nameLen == 0 ? "" : utf16(r, p + u16(r, p + 0x0A), nameLen);
            a.flags = u16(r, p + 0x0C);
            if (r[p + 8] == 0) {
                a.resident = true;
                int vl = (int) u32(r, p + 0x10);
                int vo = u16(r, p + 0x14);
                a.value = Arrays.copyOfRange(r, p + vo, p + vo + vl);
                a.realSize = vl;
                a.initSize = vl;
            } else {
                a.startVcn = u64(r, p + 0x10);
                a.runs = decodeRuns(r, p + u16(r, p + 0x20), p + len, a.startVcn);
                a.realSize = u64(r, p + 0x30);
                a.initSize = u64(r, p + 0x38);
            }
            list.add(a);
            p += len;
        }
        return list;
    }

    private static List<Run> decodeRuns(byte[] r, int p, int end, long vcn) {
        List<Run> runs = new ArrayList<>();
        long lcn = 0;
        while (p < end) {
            int h = u8(r, p++);
            if (h == 0) break;
            int lenSize = h & 0x0F, offSize = h >> 4;
            long len = 0;
            for (int i = 0; i < lenSize; i++) len |= (long) u8(r, p + i) << (8 * i);
            p += lenSize;
            if (offSize == 0) {
                runs.add(new Run(vcn, -1, len));
            } else {
                long off = 0;
                for (int i = 0; i < offSize; i++) off |= (long) u8(r, p + i) << (8 * i);
                if (offSize < 8 && (r[p + offSize - 1] & 0x80) != 0) off |= -1L << (8 * offSize);
                p += offSize;
                lcn += off;
                runs.add(new Run(vcn, lcn, len));
            }
            vcn += len;
        }
        return runs;
    }

    private static boolean fixup(byte[] b, int size, String magic) {
        for (int i = 0; i < 4; i++) if (b[i] != magic.charAt(i)) return false;
        int usa = u16(b, 4), count = u16(b, 6);
        for (int i = 1; i < count; i++) {
            int p = i * 512 - 2;
            if (p + 1 >= size) break;
            if (b[p] != b[usa] || b[p + 1] != b[usa + 1]) return false;
            b[p] = b[usa + 2 * i];
            b[p + 1] = b[usa + 2 * i + 1];
        }
        return true;
    }
}
