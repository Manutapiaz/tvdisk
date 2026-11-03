package com.manu.tvdisk.media;

import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;

import com.manu.tvdisk.fs.Volume;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;

/**
 * Photo thumbnails for the grid view. First the one embedded in the EXIF (fast, blurry), then a sharp one
 * decoded from the full photo. Only on-screen items are loaded; the most recent ones stay in memory.
 */
public final class Thumbnails {
    private static final int SIZE = 320;

    public interface Listener {
        void ready();
    }

    private static final class Request {
        final Volume vol;
        final long ref;
        final int position;

        Request(Volume vol, long ref, int position) {
            this.vol = vol;
            this.ref = ref;
            this.position = position;
        }
    }

    // About 16 MB: enough for several screens of thumbnails without straining the Fire TV's memory.
    private static final LruCache<String, Bitmap> sharp = new LruCache<String, Bitmap>(16 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap b) {
            return b.getByteCount();
        }
    };
    private static final LruCache<String, Bitmap> quick = new LruCache<String, Bitmap>(4 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap b) {
            return b.getByteCount();
        }
    };
    // Photos that could not be read, so they are not retried over and over.
    private static final Set<String> failed = new HashSet<>();

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Listener listener;
    private final ArrayDeque<Request> pending = new ArrayDeque<>();
    private final Set<String> queued = new HashSet<>();
    private volatile int first, last = -1;
    private volatile boolean stopped;

    public Thumbnails(Listener listener) {
        this.listener = listener;
        Thread t = new Thread(this::work, "thumbnails");
        t.setDaemon(true);
        t.start();
    }

    private static String key(Volume vol, long ref) {
        return System.identityHashCode(vol) + ":" + ref;
    }

    /** The best thumbnail in memory; if the sharp one is missing, it is requested. */
    public Bitmap get(Volume vol, long ref, int position) {
        String k = key(vol, ref);
        Bitmap b = sharp.get(k);
        if (b != null) return b;
        synchronized (failed) {
            if (failed.contains(k)) return quick.get(k);
        }
        synchronized (pending) {
            if (queued.add(k)) {
                pending.addLast(new Request(vol, ref, position));
                // The oldest requests were scrolled far past: drop them.
                while (pending.size() > 100) {
                    Request old = pending.pollFirst();
                    queued.remove(key(old.vol, old.ref));
                }
                pending.notify();
            }
        }
        return quick.get(k);
    }

    /** The visible range: anything outside it waits until it is shown again. */
    public void visible(int first, int last) {
        this.first = first;
        this.last = last;
        synchronized (pending) {
            pending.notify();
        }
    }

    /** Changing folders drops the pending requests. */
    public void clear() {
        synchronized (pending) {
            pending.clear();
            queued.clear();
        }
    }

    public static void forget() {
        sharp.evictAll();
        quick.evictAll();
        synchronized (failed) {
            failed.clear();
        }
    }

    public void stop() {
        stopped = true;
        synchronized (pending) {
            pending.notify();
        }
    }

    private void work() {
        while (!stopped) {
            Request p;
            synchronized (pending) {
                p = next();
                if (p == null) {
                    try {
                        pending.wait(500);
                    } catch (InterruptedException e) {
                        return;
                    }
                    continue;
                }
            }
            String k = key(p.vol, p.ref);
            try (Volume.OpenFile f = p.vol.open(p.ref)) {
                if (quick.get(k) == null) {
                    Bitmap q = Images.exifThumbnail(f);
                    if (q != null) {
                        quick.put(k, q);
                        ui.post(listener::ready);
                    }
                }
                // If the user scrolled away meanwhile, the sharp one waits until it is visible again.
                if (p.position < first || p.position > last) {
                    done(k);
                    continue;
                }
                Bitmap b = Images.decode(f, SIZE, SIZE);
                if (b != null) {
                    float scale = (float) SIZE / Math.max(b.getWidth(), b.getHeight());
                    if (scale < 1) {
                        Bitmap small = Bitmap.createScaledBitmap(b, Math.round(b.getWidth() * scale), Math.round(b.getHeight() * scale), true);
                        if (small != b) b.recycle();
                        b = small;
                    }
                    sharp.put(k, b);
                    ui.post(listener::ready);
                } else {
                    markFailed(k);
                }
            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                markFailed(k);
            }
            done(k);
        }
    }

    /** The newest request still on screen: when scrolling fast, what is visible loads first. */
    private Request next() {
        for (Iterator<Request> it = pending.descendingIterator(); it.hasNext(); ) {
            Request p = it.next();
            if (p.position >= first && p.position <= last) {
                it.remove();
                return p;
            }
        }
        return null;
    }

    private void done(String k) {
        synchronized (pending) {
            queued.remove(k);
        }
    }

    private void markFailed(String k) {
        synchronized (failed) {
            failed.add(k);
        }
    }
}
