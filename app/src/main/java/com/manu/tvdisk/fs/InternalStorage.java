package com.manu.tvdisk.fs;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The Fire TV's internal storage (/sdcard), accessed through the regular Java file APIs. */
public final class InternalStorage extends Volume {
    private final List<File> files = new ArrayList<>();
    private final Map<String, Long> ids = new HashMap<>();

    public InternalStorage(File root) {
        super(null, 0);
        id(root);
    }

    private synchronized long id(File f) {
        Long id = ids.get(f.getPath());
        if (id == null) {
            id = (long) files.size();
            files.add(f);
            ids.put(f.getPath(), id);
        }
        return id;
    }

    public synchronized File file(long ref) throws IOException {
        if (ref < 0 || ref >= files.size()) throw new IOException("Unknown file");
        return files.get((int) ref);
    }

    @Override
    public String format() {
        return "Fire TV";
    }

    @Override
    public Entry root() {
        return new Entry(0, "", true);
    }

    @Override
    public List<Entry> list(long ref) throws IOException {
        File[] children = file(ref).listFiles();
        if (children == null) throw new IOException("Cannot read the folder");
        List<Entry> out = new ArrayList<>();
        for (File f : children) {
            if (f.getName().startsWith(".")) continue;
            out.add(new Entry(id(f), f.getName(), f.isDirectory(), f.length()));
        }
        sort(out);
        return out;
    }

    @Override
    public OpenFile open(long ref) throws IOException {
        File f = file(ref);
        if (!f.isFile()) throw new IOException("Not a file");
        // Positional reads on one channel are thread-safe and avoid reopening the file for every chunk.
        RandomAccessFile raf = new RandomAccessFile(f, "r");
        FileChannel channel = raf.getChannel();
        return new OpenFile(f.length()) {
            @Override
            public int read(long pos, byte[] buf, int off, int len) throws IOException {
                if (pos >= size) return -1;
                return channel.read(ByteBuffer.wrap(buf, off, len), pos);
            }

            @Override
            public void close() {
                try {
                    raf.close();
                } catch (IOException ignored) {
                }
            }
        };
    }

    @Override
    public boolean editable() {
        return true;
    }

    @Override
    public void delete(Entry e) throws IOException {
        File f = file(e.ref);
        if (e.ref == 0) throw new IOException("The storage root cannot be deleted");
        deleteTree(f);
    }

    private static void deleteTree(File f) throws IOException {
        File[] children = f.isDirectory() ? f.listFiles() : null;
        if (children != null) for (File c : children) deleteTree(c);
        if (!f.delete() && f.exists()) throw new IOException("Could not delete \"" + f.getName() + "\"");
    }

    @Override
    public void move(Entry e, Entry to) throws IOException {
        File f = file(e.ref), dir = file(to.ref);
        File target = new File(dir, f.getName());
        if (target.equals(f)) return;
        if (target.exists()) throw new IOException("\"" + f.getName() + "\" already exists in the destination folder");
        if (!f.renameTo(target)) throw new IOException("Could not move \"" + f.getName() + "\"");
    }
}
