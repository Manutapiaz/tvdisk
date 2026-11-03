package com.manu.tvdisk.server;

/** An HTTP Range request ("bytes=from-to") resolved against a file size. Only the first range is honored. */
final class ByteRange {
    final long from, to;

    private ByteRange(long from, long to) {
        this.from = from;
        this.to = to;
    }

    long length() {
        return to - from + 1;
    }

    /** The whole file. */
    static ByteRange all(long size) {
        return new ByteRange(0, size - 1);
    }

    /** The range a Range header asks for, or null if it cannot be satisfied (HTTP 416). */
    static ByteRange parse(String header, long size) {
        if (!header.startsWith("bytes=")) return all(size);
        String spec = header.substring(6);
        int comma = spec.indexOf(',');
        if (comma >= 0) spec = spec.substring(0, comma);
        int dash = spec.indexOf('-');
        if (dash < 0) return null;
        String a = spec.substring(0, dash).trim(), b = spec.substring(dash + 1).trim();
        long from, to = size - 1;
        try {
            if (a.isEmpty()) {
                // "bytes=-500": the last 500 bytes.
                if (b.isEmpty()) return null;
                from = Math.max(0, size - Long.parseLong(b));
            } else {
                from = Long.parseLong(a);
                if (!b.isEmpty()) to = Math.min(to, Long.parseLong(b));
            }
        } catch (NumberFormatException e) {
            return null;
        }
        if (from < 0 || from >= size || from > to) return null;
        return new ByteRange(from, to);
    }
}
