package com.manu.tvdisk.ui;

import com.manu.tvdisk.fs.Volume;
import com.manu.tvdisk.server.StreamServer;

import java.util.ArrayList;
import java.util.List;

/** A row on screen: a file or folder with its volume, or one of the places on the start screen. */
final class Item {
    final Volume vol;
    final Volume.Entry e;
    final String label;
    // Place and folders down to this entry (["usb", "Movies", "Movie.mkv"]) and its key; null for places.
    final List<String> route;
    final String key;
    // Real size and duration in ms, read in the background for videos (-1 = unknown).
    long size;
    long duration = -1;

    /** A place on the start screen; vol is null when the USB disk is not connected. */
    static Item place(Volume vol, String label) {
        return new Item(vol, vol != null ? vol.root() : null, label, null);
    }

    /** An entry inside the folder whose route is given. */
    static Item entry(Volume vol, Volume.Entry e, List<String> folder) {
        return new Item(vol, e, e.dir ? "📁  " + e.name : e.name, folder);
    }

    private Item(Volume vol, Volume.Entry e, String label, List<String> folder) {
        this.vol = vol;
        this.e = e;
        this.label = label;
        this.size = e != null ? e.size : -1;
        if (folder != null) {
            route = new ArrayList<>(folder);
            route.add(e.name);
            key = StreamServer.key(route);
        } else {
            route = null;
            key = null;
        }
    }

    boolean isPlace() {
        return route == null;
    }

    boolean isFile() {
        return e != null && !e.dir;
    }

    @Override
    public String toString() {
        return label;
    }
}
