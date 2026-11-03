package com.manu.tvdisk.util;

import java.util.Locale;

/** Human-readable durations and sizes. */
public final class Units {
    private Units() {
    }

    /** 2 h 14 min, 45 min, 38 s. */
    public static String duration(long ms) {
        long s = ms / 1000;
        if (s < 60) return s + " s";
        long min = (s + 30) / 60;
        if (min < 60) return min + " min";
        return String.format(Locale.ROOT, "%d h %02d min", min / 60, min % 60);
    }

    /** 4.2 GB, 850 MB, 12 KB. */
    public static String size(long bytes) {
        Locale l = Locale.getDefault();
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return (bytes + 512) / 1024 + " KB";
        double mb = bytes / (1024.0 * 1024);
        if (mb < 1024) return String.format(l, mb < 10 ? "%.1f MB" : "%.0f MB", mb);
        double gb = mb / 1024;
        if (gb < 1024) return String.format(l, "%.1f GB", gb);
        return String.format(l, "%.2f TB", gb / 1024);
    }
}
