package com.manu.tvdisk.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.SystemClock;

import com.manu.tvdisk.R;
import com.manu.tvdisk.fs.Volume;
import com.manu.tvdisk.media.MediaTypes;
import com.manu.tvdisk.media.Subtitles;
import com.manu.tvdisk.playback.Players;
import com.manu.tvdisk.playback.Playing;
import com.manu.tvdisk.playback.ProgressStore;
import com.manu.tvdisk.server.StreamServer;
import com.manu.tvdisk.util.Units;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Everything around playing a video: resume or start over, handing it to the player, reading back where it
 * stopped, offering the next one, and restarting it after the disk dropped.
 */
final class Playback {
    static final int REQUEST = 2;
    private static final String PLAYER = "player";
    // Resuming steps back this much, so the moment before the stop is seen again.
    private static final long REWIND = 10000;
    // How far the player buffers ahead of the screen; used when estimating where playback stopped.
    private static final long PLAYER_BUFFER_MS = 30000;

    private final MainActivity a;
    private final SharedPreferences prefs;
    private final ProgressStore progress;

    Playback(MainActivity activity, SharedPreferences prefs, ProgressStore progress) {
        this.a = activity;
        this.prefs = prefs;
        this.progress = progress;
    }

    /** Plays a video from the folder on screen, asking whether to resume if it was left halfway. */
    void open(Item item) {
        Session.resumeAfterReconnect = null;
        List<Item> siblings = a.siblings();
        ProgressStore.Progress p = progress.get(item.key);
        if (p == null || !p.resumable()) {
            play(item, siblings, 0, false);
            return;
        }
        new AlertDialog.Builder(a)
                .setTitle(item.e.name)
                .setItems(new String[]{a.getString(R.string.resume_from, Units.duration(p.position)), a.getString(R.string.start_over)},
                        (d, which) -> play(item, siblings, which == 0 ? Math.max(0, p.position - REWIND) : 0, which == 1))
                .show();
    }

    /** Hands the video to the player, starting at position (ms). */
    private void play(Item item, List<Item> siblings, long position, boolean fromStart) {
        StreamServer s = Session.server;
        if (s == null) return;
        Intent i = Players.video(s.url(item.vol, item.route, item.e), item.e.name, position, fromStart, subtitle(s, item, siblings));
        Map<String, String> players = Players.installed(a, i);
        if (players.isEmpty()) {
            a.status(R.string.no_player_install);
            return;
        }
        a.keepAlive();
        Playing p = new Playing(item.route, item.vol == Session.usb, item.duration);
        String saved = prefs.getString(PLAYER, null);
        if (saved != null && players.containsKey(saved)) launch(i, saved, p);
        else if (players.size() == 1) launch(i, players.keySet().iterator().next(), p);
        else choosePlayer(players, pkg -> launch(i, pkg, p));
    }

    private static Uri subtitle(StreamServer s, Item video, List<Item> siblings) {
        List<String> names = new ArrayList<>();
        for (Item it : siblings) if (it.isFile()) names.add(it.e.name);
        String pick = Subtitles.pick(video.e.name, names, Locale.getDefault());
        for (Item it : siblings) {
            if (it.isFile() && it.e.name.equals(pick)) return Uri.parse(s.url(it.vol, it.route, it.e));
        }
        return null;
    }

    private void launch(Intent i, String pkg, Playing p) {
        Players.target(a, i, pkg);
        try {
            if (Session.server != null) Session.server.forget(p.key);
            a.startActivityForResult(i, REQUEST);
            Session.playing = p;
            if (p.fromUsb && Session.disk != null) Session.disk.keepAwake = true;
        } catch (ActivityNotFoundException ex) {
            prefs.edit().remove(PLAYER).apply();
            a.status(R.string.player_failed);
        }
    }

    /** The player closed: save where it stopped, offer the next video, or recover from a dropped disk. */
    void onResult(int result, Intent data) {
        Playing p = Session.playing;
        Session.playing = null;
        if (Session.disk != null) Session.disk.keepAwake = false;
        if (p == null) return;
        Players.Result r = Players.result(data);
        if (r.duration > 0) p.duration = r.duration;
        boolean finished = r.completed || p.duration > 0 && r.position >= p.duration * ProgressStore.WATCHED;
        StreamServer s = Session.server;
        if (p.fromUsb && !finished && s != null && s.broken(p.key)) {
            // The disk dropped or stopped answering mid-movie: reopen it if needed and continue from there.
            p.position = r.position > 0 ? r.position : estimate(p);
            progress.savePosition(p.key, p.position, p.duration);
            Session.resumeAfterReconnect = p;
            if (Session.disk != null && Session.disk.failed) a.diskLost(a.getString(R.string.disk_not_responding));
            else resumeIfReady();
            return;
        }
        long elapsed = SystemClock.uptimeMillis() - p.startedAt;
        // Some players report 0 at the end, so a full play time also counts.
        boolean watched = finished || p.duration > 0 && r.position == 0 && result == Activity.RESULT_OK
                && elapsed >= p.duration * ProgressStore.WATCHED;
        if (watched) progress.markWatched(p.key, p.duration);
        else if (r.position >= 0) progress.savePosition(p.key, r.position, p.duration);
        a.refresh();
        if (watched) offerNext(p);
    }

    /** Where playback was, from how far into the file the server got. */
    private static long estimate(Playing p) {
        StreamServer s = Session.server;
        long[] b = s != null ? s.played(p.key) : null;
        if (b == null || b[1] <= 0 || p.duration <= 0) return 0;
        return Math.max(0, (long) ((double) p.duration * b[0] / b[1]) - PLAYER_BUFFER_MS);
    }

    /** Restarts the video that was playing when the disk dropped, once the disk is open again. */
    void resumeIfReady() {
        Playing p = Session.resumeAfterReconnect;
        Volume v = Session.usb;
        if (p == null || v == null || Session.server == null) return;
        Session.resumeAfterReconnect = null;
        a.status(a.getString(R.string.resuming, p.name()));
        new Thread(() -> {
            try {
                // Ids change when the disk is reopened, so the folders are found again by name.
                List<Item> folders = new ArrayList<>();
                folders.add(a.place(v));
                Volume.Entry dir = v.root();
                List<Item> siblings = null;
                Item video = null;
                for (int k = 1; k < p.route.size(); k++) {
                    List<Item> items = new ArrayList<>();
                    for (Volume.Entry e : v.list(dir.ref)) items.add(Item.entry(v, e, p.route.subList(0, k)));
                    Item hit = match(items, p.route.get(k));
                    boolean last = k == p.route.size() - 1;
                    if (hit == null || (!last && !hit.e.dir)) throw new IOException("Not found: " + p.route.get(k));
                    if (last) {
                        siblings = items;
                        video = hit;
                    } else {
                        folders.add(hit);
                        dir = hit.e;
                    }
                }
                if (video == null) return;
                Item target = video;
                List<Item> found = siblings;
                target.duration = p.duration;
                a.runOnUiThread(() -> {
                    if (Session.usb != v) return;
                    a.showPath(folders, Math.max(0, found.indexOf(target)));
                    play(target, found, Math.max(0, p.position - REWIND), false);
                });
            } catch (IOException e) {
                a.runOnUiThread(() -> a.failed(v, e));
            }
        }, "resume").start();
    }

    private static Item match(List<Item> items, String name) {
        Item hit = null;
        for (Item it : items) {
            if (it.e.name.equals(name)) return it;
            if (hit == null && it.e.name.equalsIgnoreCase(name)) hit = it;
        }
        return hit;
    }

    /** After a video finishes, offers the next video in the folder. */
    private void offerNext(Playing p) {
        List<Item> items = a.siblings();
        int at = -1;
        for (int k = 0; k < items.size(); k++) if (p.key.equals(items.get(k).key)) at = k;
        if (at < 0) return;
        for (int k = at + 1; k < items.size(); k++) {
            Item next = items.get(k);
            if (!next.isFile() || !MediaTypes.isVideo(next.e.name)) continue;
            new AlertDialog.Builder(a)
                    .setTitle(R.string.play_next)
                    .setMessage(next.e.name)
                    .setPositiveButton(R.string.play, (d, w) -> a.select(next))
                    .setNegativeButton(R.string.close, null)
                    .show();
            return;
        }
    }

    private interface OnPlayer {
        void chosen(String pkg);
    }

    private void choosePlayer(Map<String, String> players, OnPlayer then) {
        List<String> pkgs = new ArrayList<>(players.keySet());
        String[] names = players.values().toArray(new String[0]);
        int selected = pkgs.indexOf(prefs.getString(PLAYER, null));
        new AlertDialog.Builder(a)
                .setTitle(R.string.choose_player)
                .setSingleChoiceItems(names, selected, (d, which) -> {
                    d.dismiss();
                    String pkg = pkgs.get(which);
                    prefs.edit().putString(PLAYER, pkg).apply();
                    if (then != null) then.chosen(pkg);
                })
                .show();
    }

    /** "Change player" in the ☰ menu. */
    void choosePlayer() {
        Map<String, String> players = Players.installed(a, Players.probe());
        if (players.isEmpty()) a.status(R.string.no_player);
        else choosePlayer(players, null);
    }
}
