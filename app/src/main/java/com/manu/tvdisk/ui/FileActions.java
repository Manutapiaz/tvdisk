package com.manu.tvdisk.ui;

import android.app.AlertDialog;
import android.os.SystemClock;

import com.manu.tvdisk.R;
import com.manu.tvdisk.fs.Copier;
import com.manu.tvdisk.fs.Volume;
import com.manu.tvdisk.media.MediaTypes;
import com.manu.tvdisk.playback.ProgressStore;
import com.manu.tvdisk.util.Units;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** The hold-OK menu and what it leads to: mark as watched, copy, move, delete and paste. */
final class FileActions {
    private interface Task {
        void run() throws IOException;
    }

    private final MainActivity a;
    private final ProgressStore progress;

    FileActions(MainActivity activity, ProgressStore progress) {
        this.a = activity;
        this.progress = progress;
    }

    /** Menu shown when the center button is held on a file or folder. */
    void show(Item item) {
        if (item.vol == null || item.isPlace()) return;
        List<String> labels = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        if (item.isFile() && MediaTypes.isVideo(item.e.name)) {
            ProgressStore.Progress p = progress.get(item.key);
            boolean watched = p != null && p.watched;
            labels.add(a.getString(watched ? R.string.mark_unwatched : R.string.mark_watched));
            acts.add(() -> {
                if (watched) progress.clear(item.key);
                else progress.markWatched(item.key, item.duration);
                a.refresh();
            });
        }
        labels.add(a.getString(item.vol == Session.internal ? R.string.copy : R.string.copy_to_fire_tv));
        acts.add(() -> setClip(item, false));
        if (item.vol.editable()) {
            labels.add(a.getString(R.string.move));
            acts.add(() -> setClip(item, true));
            labels.add(a.getString(R.string.delete));
            acts.add(() -> confirmDelete(item));
        } else {
            labels.add(a.getString(R.string.move_delete_unavailable, item.vol.format()));
            acts.add(() -> a.status(a.getString(R.string.read_only_explained, item.vol.format())));
        }
        new AlertDialog.Builder(a)
                .setTitle(item.e.name)
                .setItems(labels.toArray(new String[0]), (d, which) -> acts.get(which).run())
                .show();
    }

    void setClip(Item item, boolean move) {
        Session.clip = item;
        Session.clipMove = move;
        a.updateHint();
    }

    private void confirmDelete(Item item) {
        new AlertDialog.Builder(a)
                .setTitle(a.getString(R.string.delete_title, item.e.name))
                .setMessage(item.e.dir ? R.string.delete_folder_warning : R.string.delete_warning)
                .setPositiveButton(R.string.delete, (d, w) -> {
                    Item clip = Session.clip;
                    if (clip != null && clip.vol == item.vol && clip.e.ref == item.e.ref) setClip(null, false);
                    work(a.getString(R.string.deleting), item.vol, () -> item.vol.delete(item.e));
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** Pastes what was picked with Copy or Move into the folder on screen. */
    void paste() {
        Item dir = a.folder();
        Item src = Session.clip;
        if (dir == null || src == null) {
            a.status(R.string.enter_folder_first);
            return;
        }
        if (Session.clipMove) {
            if (dir.vol != src.vol) {
                a.status(R.string.move_same_disk);
                return;
            }
            if (a.isInsidePath(src)) {
                a.status(R.string.move_into_itself);
                return;
            }
            setClip(null, false);
            work(a.getString(R.string.moving), src.vol, () -> src.vol.move(src.e, dir.e));
            return;
        }
        if (dir.vol != Session.internal) {
            a.status(R.string.copy_only_to_fire_tv);
            return;
        }
        File dest;
        try {
            dest = Session.internal.file(dir.e.ref);
        } catch (IOException e) {
            a.status(a.getString(R.string.error, e.getMessage()));
            return;
        }
        setClip(null, false);
        copy(src, dest);
    }

    private void copy(Item src, File dest) {
        Copier c = new Copier();
        AlertDialog d = new AlertDialog.Builder(a)
                .setTitle(R.string.copying)
                .setMessage(src.e.name)
                .setCancelable(false)
                .setNegativeButton(R.string.cancel, (x, w) -> c.cancel())
                .show();
        a.keepAlive();
        long[] last = {0};
        new Thread(() -> {
            try {
                c.run(src.vol, src.e, dest, (name, done, total) -> {
                    long now = SystemClock.uptimeMillis();
                    if (now - last[0] < 500) return;
                    last[0] = now;
                    String text = name + "\n\n" + a.getString(R.string.copy_progress,
                            total > 0 ? done * 100 / total : 100, Units.size(done), Units.size(total));
                    a.runOnUiThread(() -> d.setMessage(text));
                });
                a.runOnUiThread(() -> {
                    d.dismiss();
                    a.reload();
                    a.status(a.title() + "   " + a.getString(R.string.copied, src.e.name));
                });
            } catch (IOException e) {
                a.runOnUiThread(() -> {
                    d.dismiss();
                    a.reload();
                    a.failed(src.vol, e);
                });
            }
        }, "copy").start();
    }

    /** Deletes or moves in the background, then reloads the folder. */
    private void work(String message, Volume vol, Task t) {
        a.status(message);
        new Thread(() -> {
            try {
                t.run();
                vol.flush();
                a.runOnUiThread(a::reload);
            } catch (IOException e) {
                vol.flush();
                a.runOnUiThread(() -> {
                    a.reload();
                    a.failed(vol, e);
                });
            }
        }, "file-action").start();
    }
}
