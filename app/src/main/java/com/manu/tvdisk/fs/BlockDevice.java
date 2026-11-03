package com.manu.tvdisk.fs;

import java.io.IOException;

/**
 * A disk addressed in fixed-size blocks. The file systems only talk to this interface, so they work the same
 * on a USB drive and on a disk image in a test.
 */
public interface BlockDevice {
    int blockSize();

    long blockCount();

    void read(long lba, int count, byte[] buf, int off) throws IOException;

    void write(long lba, int count, byte[] buf, int off) throws IOException;

    /** Flushes the device's write cache, if it has one. */
    void sync();
}
