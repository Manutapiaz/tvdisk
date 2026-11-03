package com.manu.tvdisk.fs;

import com.manu.tvdisk.util.Units;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/** Copies a file or folder from any volume into a local folder. Only reads the source. */
public final class Copier {
    public interface Progress {
        void update(String name, long done, long total);
    }

    private volatile boolean cancelled;

    public void cancel() {
        cancelled = true;
    }

    public void run(Volume src, Volume.Entry e, File dest, Progress p) throws IOException {
        File target = new File(dest, e.name);
        if (target.exists()) throw new IOException("\"" + e.name + "\" already exists on the Fire TV");
        if (src instanceof InternalStorage && e.dir) {
            // Copying a folder into itself would keep finding the copy and never end.
            File from = ((InternalStorage) src).file(e.ref).getCanonicalFile();
            for (File d = dest.getCanonicalFile(); d != null; d = d.getParentFile()) {
                if (d.equals(from)) throw new IOException("A folder cannot be copied into itself");
            }
        }
        copy(src, e, target, p);
    }

    private void copy(Volume src, Volume.Entry e, File target, Progress p) throws IOException {
        if (cancelled) throw new IOException("Copy cancelled");
        if (e.dir) {
            if (!target.mkdir()) throw new IOException("Could not create the folder \"" + e.name + "\"");
            for (Volume.Entry c : src.list(e.ref)) copy(src, c, new File(target, c.name), p);
            return;
        }
        try (Volume.OpenFile f = src.open(e.ref)) {
            long free = target.getParentFile().getUsableSpace();
            if (f.size > free) {
                throw new IOException("Not enough space on the Fire TV: \"" + e.name + "\" is " + Units.size(f.size)
                        + " and only " + Units.size(free) + " is free");
            }
            byte[] buf = new byte[512 * 1024];
            long pos = 0;
            try (FileOutputStream out = new FileOutputStream(target)) {
                while (pos < f.size) {
                    if (cancelled) throw new IOException("Copy cancelled");
                    int n = f.read(pos, buf, 0, (int) Math.min(buf.length, f.size - pos));
                    if (n <= 0) break;
                    out.write(buf, 0, n);
                    pos += n;
                    p.update(e.name, pos, f.size);
                }
            } catch (IOException ex) {
                // Never leave a half-written file that looks complete.
                target.delete();
                throw ex;
            }
        }
    }
}
