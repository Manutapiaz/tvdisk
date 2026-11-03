package com.manu.tvdisk.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class ByteRangeTest {
    private static final long SIZE = 1000;

    private static void assertRange(String header, long from, long to) {
        ByteRange r = ByteRange.parse(header, SIZE);
        assertEquals(from, r.from);
        assertEquals(to, r.to);
        assertEquals(to - from + 1, r.length());
    }

    @Test
    public void openEndedRange() {
        assertRange("bytes=100-", 100, 999);
    }

    @Test
    public void closedRangeIsClampedToTheFile() {
        assertRange("bytes=0-499", 0, 499);
        assertRange("bytes=900-5000", 900, 999);
    }

    @Test
    public void suffixRange() {
        assertRange("bytes=-200", 800, 999);
        assertRange("bytes=-5000", 0, 999);
    }

    @Test
    public void onlyTheFirstOfSeveralRangesIsUsed() {
        assertRange("bytes=10-19,50-59", 10, 19);
    }

    @Test
    public void unsatisfiableRanges() {
        assertNull(ByteRange.parse("bytes=1000-", SIZE));
        assertNull(ByteRange.parse("bytes=500-100", SIZE));
        assertNull(ByteRange.parse("bytes=abc-", SIZE));
        assertNull(ByteRange.parse("bytes=-", SIZE));
        assertNull(ByteRange.parse("bytes=100", SIZE));
    }

    @Test
    public void otherUnitsMeanTheWholeFile() {
        assertRange("items=0-1", 0, 999);
        assertEquals(SIZE, ByteRange.all(SIZE).length());
    }
}
