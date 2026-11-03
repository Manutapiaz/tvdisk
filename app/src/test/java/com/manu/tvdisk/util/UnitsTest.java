package com.manu.tvdisk.util;

import static org.junit.Assert.assertEquals;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.Locale;

public class UnitsTest {
    private Locale saved;

    @Before
    public void english() {
        saved = Locale.getDefault();
        Locale.setDefault(Locale.US);
    }

    @After
    public void restore() {
        Locale.setDefault(saved);
    }

    @Test
    public void durations() {
        assertEquals("38 s", Units.duration(38_000));
        assertEquals("45 min", Units.duration(45 * 60_000));
        assertEquals("1 h 38 min", Units.duration(98 * 60_000 + 10_000));
    }

    @Test
    public void sizes() {
        assertEquals("512 B", Units.size(512));
        assertEquals("12 KB", Units.size(12 * 1024));
        assertEquals("3.2 MB", Units.size(3_355_443));
        assertEquals("850 MB", Units.size(850L << 20));
        assertEquals("1.7 GB", Units.size(1_864_906_718L));
        assertEquals("1.50 TB", Units.size(3L << 39));
    }
}
