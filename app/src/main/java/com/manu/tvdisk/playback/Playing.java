package com.manu.tvdisk.playback;

import android.os.SystemClock;

import com.manu.tvdisk.server.StreamServer;

import java.util.List;

/** A video handed to the player, from launch until the player returns. */
public final class Playing {
    // Place and folders down to the video, for example ["usb", "Movies", "Movie.mkv"].
    public final List<String> route;
    public final String key;
    public final boolean fromUsb;
    public final long startedAt = SystemClock.uptimeMillis();
    public long duration;
    public long position;

    public Playing(List<String> route, boolean fromUsb, long duration) {
        this.route = route;
        this.key = StreamServer.key(route);
        this.fromUsb = fromUsb;
        this.duration = duration;
    }

    public String name() {
        return route.get(route.size() - 1);
    }
}
