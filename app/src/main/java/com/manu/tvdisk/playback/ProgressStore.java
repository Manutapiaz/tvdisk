package com.manu.tvdisk.playback;

import android.content.Context;
import android.content.SharedPreferences;

/** Where each video was left, keyed by its path (/usb/Movies/Movie.mkv), stored as "position,duration,watched". */
public final class ProgressStore {
    /** A video counts as watched once this share of it was played. */
    public static final double WATCHED = 0.92;
    /** Less than this played is not worth resuming. */
    public static final long MIN_POSITION = 15000;

    public static final class Progress {
        public final long position, duration;
        public final boolean watched;

        Progress(long position, long duration, boolean watched) {
            this.position = position;
            this.duration = duration;
            this.watched = watched;
        }

        /** Played share, 1–100 once something was played, or -1 when the duration is unknown. */
        public int percent() {
            if (duration <= 0) return -1;
            return (int) Math.max(position > 0 ? 1 : 0, Math.min(100, position * 100 / duration));
        }

        public boolean resumable() {
            return !watched && position > MIN_POSITION;
        }
    }

    private final SharedPreferences prefs;

    public ProgressStore(Context context) {
        prefs = context.getSharedPreferences("progress", Context.MODE_PRIVATE);
    }

    /** Saved progress, or null if the video was never played. */
    public Progress get(String key) {
        String v = key != null ? prefs.getString(key, null) : null;
        if (v == null) return null;
        String[] s = v.split(",");
        try {
            return new Progress(Long.parseLong(s[0]), Long.parseLong(s[1]), s[2].equals("1"));
        } catch (RuntimeException e) {
            return null;
        }
    }

    public void markWatched(String key, long duration) {
        put(key, 0, duration, true);
    }

    /** Remembers where playback stopped; a position too early to matter forgets the video instead. */
    public void savePosition(String key, long position, long duration) {
        if (position > MIN_POSITION) put(key, position, duration, false);
        else clear(key);
    }

    public void clear(String key) {
        prefs.edit().remove(key).apply();
    }

    private void put(String key, long position, long duration, boolean watched) {
        prefs.edit().putString(key, position + "," + duration + "," + (watched ? 1 : 0)).apply();
    }
}
