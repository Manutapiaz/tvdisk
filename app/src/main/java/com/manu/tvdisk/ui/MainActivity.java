package com.manu.tvdisk.ui;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.view.KeyEvent;
import android.view.View;
import android.widget.AbsListView;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import com.manu.tvdisk.KeepAliveService;
import com.manu.tvdisk.R;
import com.manu.tvdisk.fs.InternalStorage;
import com.manu.tvdisk.fs.Volume;
import com.manu.tvdisk.media.Duration;
import com.manu.tvdisk.media.MediaTypes;
import com.manu.tvdisk.media.Thumbnails;
import com.manu.tvdisk.playback.ProgressStore;
import com.manu.tvdisk.server.StreamServer;
import com.manu.tvdisk.usb.DiskConnector;
import com.manu.tvdisk.usb.UsbDisk;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * The file browser: places, folders and the ☰ menu. Playback lives in {@link Playback}, the hold-OK menu in
 * {@link FileActions}, the USB disk in {@link DiskConnector}, and drawing in {@link ItemAdapter}.
 */
public class MainActivity extends Activity implements DiskConnector.Listener {
    private static final String GRID = "grid";
    private static final String LAN = "lan";
    private static final String LAN_TOKEN = "lan_token";
    private static final int STORAGE = 1;

    private final ArrayDeque<Item> path = new ArrayDeque<>();
    private final ArrayDeque<Integer> positions = new ArrayDeque<>();
    // Folder on screen (path.peek()), readable from background threads.
    private volatile Item current;
    private String title = "";
    private TextView status;
    private TextView hint;
    // The active view: rows (list) or grid; both share the adapter.
    private AbsListView list;
    private ListView rows;
    private GridView grid;
    private boolean gridMode;
    private ItemAdapter adapter;
    private SharedPreferences prefs;
    private DiskConnector connector;
    private Playback playback;
    private FileActions files;

    // ---------------------------------------------------------------- lifecycle

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        buildViews();
        prefs = getSharedPreferences("settings", MODE_PRIVATE);
        ProgressStore progress = new ProgressStore(this);
        adapter = new ItemAdapter(this, progress);
        playback = new Playback(this, prefs, progress);
        files = new FileActions(this, progress);
        Thumbnails thumbs = adapter.thumbnails();
        for (AbsListView v : new AbsListView[]{rows, grid}) {
            v.setOnItemClickListener((parent, view, position, id) -> open(adapter.getItem(position), position));
            v.setOnItemLongClickListener((parent, view, position, id) -> {
                files.show(adapter.getItem(position));
                return true;
            });
        }
        grid.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(AbsListView view, int state) {
            }

            @Override
            public void onScroll(AbsListView view, int first, int count, int total) {
                thumbs.visible(first, first + count - 1);
            }
        });
        setGrid(prefs.getBoolean(GRID, false));

        connector = new DiskConnector(this, this);
        connector.start();
        if (Session.internal == null) Session.internal = new InternalStorage(Environment.getExternalStorageDirectory());
        if (Session.server == null) startServer();
        else restoreLan();
        updateHint();
        if (Session.usb != null) {
            enter(place(Session.usb), 0);
        } else {
            load(0);
            connector.connect();
        }
    }

    private void buildViews() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(48, 32, 48, 32);
        status = new TextView(this);
        status.setTextSize(20);
        rows = new ListView(this);
        grid = new GridView(this);
        float dp = getResources().getDisplayMetrics().density;
        grid.setNumColumns(5);
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setVerticalSpacing((int) (8 * dp));
        grid.setHorizontalSpacing((int) (8 * dp));
        FrameLayout views = new FrameLayout(this);
        views.addView(rows);
        views.addView(grid);
        hint = new TextView(this);
        hint.setTextSize(14);
        root.addView(status);
        root.addView(views, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        root.addView(hint);
        setContentView(root);
    }

    private void startServer() {
        new Thread(() -> {
            try {
                Session.server = new StreamServer(place -> place.equals("usb") ? Session.usb : null);
                runOnUiThread(this::restoreLan);
            } catch (IOException e) {
                runOnUiThread(() -> status.setText(getString(R.string.error, e.getMessage())));
            }
        }, "server-start").start();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(intent.getAction())) connector.attached();
    }

    @Override
    public void onBackPressed() {
        if (!path.isEmpty()) {
            path.pop();
            load(positions.isEmpty() ? 0 : positions.pop());
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        adapter.thumbnails().stop();
        connector.stop();
        super.onDestroy();
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == Playback.REQUEST) playback.onResult(result, data);
    }

    /** Keeps the app alive in the background while the player streams from it or a copy runs. */
    void keepAlive() {
        Intent service = new Intent(this, KeepAliveService.class);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(service);
        else startService(service);
    }

    // ---------------------------------------------------------------- USB disk

    @Override
    public boolean diskOpen() {
        return Session.usb != null;
    }

    @Override
    public void onStatus(int message) {
        status.setText(message);
    }

    @Override
    public void onOpened(UsbDisk disk, Volume volume) {
        Session.disk = disk;
        Session.usb = volume;
        if (Session.playing != null && Session.playing.fromUsb) disk.keepAwake = true;
        keepAlive();
        if (path.isEmpty()) enter(place(volume), 0);
        else status.setText(title);
        playback.resumeIfReady();
    }

    @Override
    public void onFailed(IOException e) {
        status.setText(getString(R.string.error, e.getMessage()));
    }

    @Override
    public void onDetached(String deviceName) {
        if (Session.disk != null && deviceName.equals(Session.disk.name)) diskLost(getString(R.string.disk_disconnected));
    }

    /** The disk was unplugged or stopped responding: close it and try to open it again. */
    void diskLost(String why) {
        UsbDisk old = Session.disk;
        Volume lost = Session.usb;
        Session.disk = null;
        Session.usb = null;
        // close() waits for the read in progress, which may last until it times out.
        if (old != null) new Thread(old::close, "disk-close").start();
        if (Session.clip != null && Session.clip.vol == lost) Session.clip = null;
        if (!path.isEmpty() && path.peekLast().vol == lost) {
            path.clear();
            positions.clear();
        }
        updateHint();
        load(0);
        status.setText(why + " " + getString(R.string.reconnecting));
        connector.connect();
    }

    /** If the USB disk stopped responding it is reopened; otherwise the error is just shown. */
    void failed(Volume vol, IOException e) {
        UsbDisk disk = Session.disk;
        if (vol != null && vol == Session.usb && disk != null && disk.failed) diskLost(getString(R.string.disk_not_responding));
        else status.setText(getString(R.string.error, e.getMessage()));
    }

    // ---------------------------------------------------------------- navigation

    void status(int message) {
        status.setText(message);
    }

    void status(String message) {
        status.setText(message);
    }

    String title() {
        return title;
    }

    /** The folder on screen, or null on the start screen. */
    Item folder() {
        return path.peek();
    }

    /** Whether item is the folder on screen or one of the folders above it. */
    boolean isInsidePath(Item item) {
        for (Item p : path) if (p.vol == item.vol && p.e.ref == item.e.ref) return true;
        return false;
    }

    /** Redraws the list, for example after progress marks changed. */
    void refresh() {
        adapter.notifyDataSetChanged();
    }

    /** Selects an item of the folder on screen and opens it. */
    void select(Item item) {
        int position = adapter.getPosition(item);
        if (position < 0) return;
        list.setSelection(position);
        open(item, position);
    }

    /** Replaces the whole path (place first, then folders) and loads the last folder. */
    void showPath(List<Item> folders, int select) {
        path.clear();
        positions.clear();
        for (Item f : folders) {
            positions.push(0);
            path.push(f);
        }
        load(select);
    }

    Item place(Volume v) {
        return Item.place(v, v == Session.internal ? "📺  " + getString(R.string.fire_tv)
                : "💾  " + getString(R.string.usb_disk, v.format()));
    }

    private void enter(Item dir, int fromPosition) {
        positions.push(fromPosition);
        path.push(dir);
        load(0);
    }

    void reload() {
        // After a copy, move or delete, a new file may reuse another file's id.
        Session.details.clear();
        Thumbnails.forget();
        load(Math.max(0, list.getSelectedItemPosition()));
    }

    /** Route of the folder on screen: ["usb", "Movies"]. */
    private List<String> folderRoute() {
        List<String> r = new ArrayList<>();
        for (Iterator<Item> it = path.descendingIterator(); it.hasNext(); ) {
            Item p = it.next();
            r.add(r.isEmpty() ? (p.vol == Session.internal ? "tv" : "usb") : p.e.name);
        }
        return r;
    }

    private void load(int select) {
        Item dir = path.peek();
        current = dir;
        if (dir == null) {
            List<Item> places = new ArrayList<>();
            places.add(Session.usb != null ? place(Session.usb) : Item.place(null, "💾  " + getString(R.string.usb_disk_disconnected)));
            places.add(place(Session.internal));
            title = getString(R.string.app_name);
            show(places, select);
            return;
        }
        StringBuilder t = new StringBuilder();
        for (Iterator<Item> it = path.descendingIterator(); it.hasNext(); ) {
            Item i = it.next();
            if (t.length() == 0) t.append(i.vol == Session.internal ? getString(R.string.fire_tv) : getString(R.string.usb_disk, i.vol.format()));
            else t.append(" / ").append(i.e.name);
        }
        title = t.toString();
        status.setText(title + "   " + getString(R.string.loading));
        Volume vol = dir.vol;
        List<String> folder = folderRoute();
        new Thread(() -> {
            try {
                List<Item> items = new ArrayList<>();
                for (Volume.Entry e : vol.list(dir.e.ref)) items.add(Item.entry(vol, e, folder));
                runOnUiThread(() -> {
                    if (path.peek() == dir) show(items, select);
                });
            } catch (IOException e) {
                runOnUiThread(() -> failed(vol, e));
            }
        }, "list").start();
    }

    private void show(List<Item> items, int select) {
        status.setText(title);
        adapter.thumbnails().clear();
        adapter.clear();
        adapter.addAll(items);
        list.requestFocus();
        list.setSelection(Math.min(select, Math.max(0, items.size() - 1)));
        readDetails(items);
    }

    /** Reads the duration (and real size) of the folder's videos one by one, without blocking navigation. */
    private void readDetails(List<Item> items) {
        List<Item> videos = new ArrayList<>();
        for (Item it : items) {
            if (!it.isFile() || !MediaTypes.isVideo(it.e.name)) continue;
            long[] known = Session.details.get(detailsKey(it));
            if (known != null) {
                it.size = known[0];
                it.duration = known[1];
            } else {
                videos.add(it);
            }
        }
        if (videos.isEmpty()) return;
        adapter.notifyDataSetChanged();
        Item dir = path.peek();
        new Thread(() -> {
            for (Item it : videos) {
                if (current != dir) return;
                try (Volume.OpenFile f = it.vol.open(it.e.ref)) {
                    long size = f.size, ms = Duration.of(f);
                    Session.details.put(detailsKey(it), new long[]{size, ms});
                    runOnUiThread(() -> {
                        it.size = size;
                        it.duration = ms;
                        if (current == dir) adapter.notifyDataSetChanged();
                    });
                } catch (IOException | RuntimeException ignored) {
                    // A video that cannot be read just shows no duration.
                }
            }
        }, "details").start();
    }

    private static String detailsKey(Item it) {
        return System.identityHashCode(it.vol) + ":" + it.e.ref;
    }

    /** Every file and folder in the folder on screen. */
    List<Item> siblings() {
        List<Item> items = new ArrayList<>();
        for (int k = 0; k < adapter.getCount(); k++) {
            Item it = adapter.getItem(k);
            if (!it.isPlace()) items.add(it);
        }
        return items;
    }

    private void setGrid(boolean on) {
        gridMode = on;
        adapter.setGrid(on);
        prefs.edit().putBoolean(GRID, on).apply();
        AbsListView old = on ? rows : grid;
        int selected = old.getSelectedItemPosition();
        old.setAdapter(null);
        old.setVisibility(View.GONE);
        list = on ? grid : rows;
        list.setVisibility(View.VISIBLE);
        list.setAdapter(adapter);
        list.requestFocus();
        if (selected >= 0) list.setSelection(selected);
    }

    // ---------------------------------------------------------------- opening things

    private void open(Item item, int position) {
        if (item.vol == null) {
            connector.connect();
            return;
        }
        if (item.e.dir) {
            if (item.vol == Session.internal && path.isEmpty() && !storageAllowed()) return;
            enter(item, position);
            return;
        }
        if (MediaTypes.isImage(item.e.name)) {
            showImages(item);
            return;
        }
        if (Session.server == null) {
            status.setText(R.string.starting);
            return;
        }
        playback.open(item);
    }

    /** Asks for the storage permission the first time the Fire TV storage is opened. */
    private boolean storageAllowed() {
        if (checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED) return true;
        requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE}, STORAGE);
        return false;
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        if (code != STORAGE) return;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) enter(place(Session.internal), 1);
        else status.setText(R.string.storage_denied);
    }

    /** Opens the viewer with every photo in the folder, starting at the selected one. */
    private void showImages(Item selected) {
        List<Item> images = new ArrayList<>();
        for (Item it : siblings()) if (it.isFile() && MediaTypes.isImage(it.e.name)) images.add(it);
        long[] refs = new long[images.size()];
        String[] names = new String[images.size()];
        for (int i = 0; i < refs.length; i++) {
            refs[i] = images.get(i).e.ref;
            names[i] = images.get(i).e.name;
        }
        Viewer.volume = selected.vol;
        startActivity(new Intent(this, Viewer.class)
                .putExtra(Viewer.REFS, refs)
                .putExtra(Viewer.NAMES, names)
                .putExtra(Viewer.INDEX, images.indexOf(selected)));
    }

    // ---------------------------------------------------------------- ☰ menu and network share

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (keyCode != KeyEvent.KEYCODE_MENU) return super.onKeyUp(keyCode, event);
        List<String> options = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        if (Session.clip != null) {
            options.add(getString(R.string.paste_here));
            acts.add(files::paste);
            options.add(getString(Session.clipMove ? R.string.cancel_move : R.string.cancel_copy));
            acts.add(() -> files.setClip(null, false));
        }
        options.add(getString(gridMode ? R.string.view_as_list : R.string.view_as_grid));
        acts.add(() -> setGrid(!gridMode));
        options.add(getString(R.string.change_player));
        acts.add(playback::choosePlayer);
        boolean sharing = prefs.getBoolean(LAN, false);
        options.add(getString(sharing ? R.string.lan_stop : R.string.lan_start));
        acts.add(() -> setLan(!sharing, true));
        new AlertDialog.Builder(this)
                .setTitle(Session.clip != null ? Session.clip.e.name : getString(R.string.app_name))
                .setItems(options.toArray(new String[0]), (d, which) -> acts.get(which).run())
                .show();
        return true;
    }

    void updateHint() {
        Item clip = Session.clip;
        if (clip != null) {
            hint.setText(getString(Session.clipMove ? R.string.hint_move : R.string.hint_copy, clip.e.name));
            return;
        }
        String text = getString(R.string.hint);
        if (Session.lanUrl != null) text += "\n" + getString(R.string.lan_hint, Session.lanUrl);
        hint.setText(text);
    }

    /** Turns the network share on or off; when turning it on from the menu, shows its address. */
    private void setLan(boolean on, boolean announce) {
        prefs.edit().putBoolean(LAN, on).apply();
        StreamServer s = Session.server;
        if (s == null) return;
        if (!on) {
            s.stopLan();
            Session.lanUrl = null;
            updateHint();
            if (announce) status.setText(R.string.lan_stopped);
            return;
        }
        String token = prefs.getString(LAN_TOKEN, null);
        if (token == null) {
            token = StreamServer.newToken();
            prefs.edit().putString(LAN_TOKEN, token).apply();
        }
        String t = token;
        new Thread(() -> {
            try {
                String url = s.startLan(t);
                runOnUiThread(() -> {
                    Session.lanUrl = url;
                    keepAlive();
                    updateHint();
                    if (!announce) return;
                    new AlertDialog.Builder(this)
                            .setTitle(R.string.lan_title)
                            .setMessage(url != null ? getString(R.string.lan_message, url) : getString(R.string.lan_no_address))
                            .setPositiveButton(android.R.string.ok, null)
                            .show();
                });
            } catch (IOException e) {
                runOnUiThread(() -> status.setText(getString(R.string.error, e.getMessage())));
            }
        }, "lan-start").start();
    }

    private void restoreLan() {
        if (prefs.getBoolean(LAN, false) && Session.lanUrl == null) setLan(true, false);
    }
}
