package com.manu.tvdisk.media;

import com.manu.tvdisk.fs.Volume;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Video duration read from the header only: MKV/WebM (Segment Info) and MP4/MOV (mvhd). */
public final class Duration {
    private static final int MAX_STEPS = 64;

    private Duration() {
    }

    /** Milliseconds, or -1 if the format is unknown or carries no duration. */
    public static long of(Volume.OpenFile f) throws IOException {
        byte[] head = read(f, 0, 12);
        if (head.length < 12) return -1;
        if ((head[0] & 0xFF) == 0x1A && (head[1] & 0xFF) == 0x45 && (head[2] & 0xFF) == 0xDF && (head[3] & 0xFF) == 0xA3) {
            return matroska(f);
        }
        String type = ascii(head, 4);
        if (type.equals("ftyp") || type.equals("moov") || type.equals("mdat") || type.equals("free") || type.equals("wide")) {
            return mp4(f);
        }
        return -1;
    }

    private static long matroska(Volume.OpenFile f) throws IOException {
        long[] el = new long[3];
        long pos = 0;
        // EBML header, then Segment, whose children are walked until Info is found.
        if (!element(f, pos, el)) return -1;
        pos = el[1] + el[2];
        if (!element(f, pos, el) || el[0] != 0x18538067) return -1;
        long segEnd = el[2] < 0 ? f.size : el[1] + el[2];
        pos = el[1];
        for (int s = 0; s < MAX_STEPS && pos < segEnd; s++) {
            if (!element(f, pos, el)) return -1;
            // A Cluster before Info means Info is at the end: not worth searching for.
            if (el[0] == 0x1F43B675 || el[2] < 0) return -1;
            if (el[0] == 0x1549A966) return info(read(f, el[1], (int) Math.min(el[2], 4096)));
            pos = el[1] + el[2];
        }
        return -1;
    }

    private static long info(byte[] b) {
        long scale = 1000000;
        double duration = -1;
        int p = 0;
        while (p < b.length) {
            int idLen = vintLength(b[p]);
            if (idLen == 0 || p + idLen >= b.length) break;
            long id = 0;
            for (int k = 0; k < idLen; k++) id = id << 8 | (b[p + k] & 0xFF);
            p += idLen;
            int sizeLen = vintLength(b[p]);
            if (sizeLen == 0 || p + sizeLen > b.length) break;
            long size = b[p] & (0xFF >> sizeLen);
            for (int k = 1; k < sizeLen; k++) size = size << 8 | (b[p + k] & 0xFF);
            p += sizeLen;
            if (size < 0 || p + size > b.length) break;
            int n = (int) size;
            if (id == 0x2AD7B1) {
                scale = 0;
                for (int k = 0; k < n; k++) scale = scale << 8 | (b[p + k] & 0xFF);
            } else if (id == 0x4489) {
                long bits = 0;
                for (int k = 0; k < n; k++) bits = bits << 8 | (b[p + k] & 0xFF);
                if (n == 4) duration = Float.intBitsToFloat((int) bits);
                else if (n == 8) duration = Double.longBitsToDouble(bits);
            }
            p += n;
        }
        if (duration <= 0) return -1;
        return (long) (duration * scale / 1000000);
    }

    /** Reads an EBML element at pos: el[0] = id, el[1] = content start, el[2] = size (-1 if unknown). */
    private static boolean element(Volume.OpenFile f, long pos, long[] el) throws IOException {
        byte[] b = read(f, pos, 12);
        if (b.length < 2) return false;
        int idLen = vintLength(b[0]);
        if (idLen == 0 || idLen > 4 || idLen >= b.length) return false;
        long id = 0;
        for (int k = 0; k < idLen; k++) id = id << 8 | (b[k] & 0xFF);
        int sizeLen = vintLength(b[idLen]);
        if (sizeLen == 0 || idLen + sizeLen > b.length) return false;
        long size = b[idLen] & (0xFF >> sizeLen);
        boolean unknown = size == (0xFF >> sizeLen);
        for (int k = 1; k < sizeLen; k++) {
            int v = b[idLen + k] & 0xFF;
            size = size << 8 | v;
            if (v != 0xFF) unknown = false;
        }
        el[0] = id;
        el[1] = pos + idLen + sizeLen;
        el[2] = unknown ? -1 : size;
        return true;
    }

    private static int vintLength(byte first) {
        int v = first & 0xFF;
        for (int k = 1; k <= 8; k++) if ((v & (0x100 >> k)) != 0) return k;
        return 0;
    }

    private static long mp4(Volume.OpenFile f) throws IOException {
        long[] moov = new long[2];
        long[] mvhd = new long[2];
        if (!box(f, 0, f.size, "moov", moov) || !box(f, moov[0], moov[1], "mvhd", mvhd)) return -1;
        byte[] h = read(f, mvhd[0], 32);
        if (h.length < 20) return -1;
        long timescale, duration;
        if (h[0] == 1) {
            if (h.length < 32) return -1;
            timescale = u32(h, 20);
            duration = u32(h, 24) << 32 | u32(h, 28);
        } else {
            timescale = u32(h, 12);
            duration = u32(h, 16);
        }
        if (timescale == 0 || duration == 0 || duration == 0xFFFFFFFFL) return -1;
        return duration * 1000 / timescale;
    }

    /** Finds box type between from and end: found[0] = content start, found[1] = its end. */
    private static boolean box(Volume.OpenFile f, long from, long end, String type, long[] found) throws IOException {
        long pos = from;
        for (int s = 0; s < MAX_STEPS && pos + 8 <= end; s++) {
            byte[] h = read(f, pos, 16);
            if (h.length < 8) return false;
            long size = u32(h, 0);
            int header = 8;
            if (size == 1) {
                if (h.length < 16) return false;
                size = u32(h, 8) << 32 | u32(h, 12);
                header = 16;
            } else if (size == 0) {
                size = end - pos;
            }
            if (size < header) return false;
            if (ascii(h, 4).equals(type)) {
                found[0] = pos + header;
                found[1] = Math.min(end, pos + size);
                return true;
            }
            pos += size;
        }
        return false;
    }

    private static String ascii(byte[] b, int p) {
        return new String(b, p, 4, StandardCharsets.US_ASCII);
    }

    private static long u32(byte[] b, int p) {
        return ((b[p] & 0xFFL) << 24) | ((b[p + 1] & 0xFF) << 16) | ((b[p + 2] & 0xFF) << 8) | (b[p + 3] & 0xFF);
    }

    private static byte[] read(Volume.OpenFile f, long pos, int len) throws IOException {
        if (pos < 0 || pos >= f.size) return new byte[0];
        len = (int) Math.min(len, f.size - pos);
        byte[] b = new byte[len];
        int done = f.readFully(pos, b, 0, len);
        return done == len ? b : Arrays.copyOf(b, done);
    }
}
