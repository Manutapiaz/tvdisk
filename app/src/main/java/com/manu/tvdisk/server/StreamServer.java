package com.manu.tvdisk.server;

import android.net.Uri;
import android.text.Html;

import com.manu.tvdisk.fs.Volume;
import com.manu.tvdisk.media.MediaTypes;
import com.manu.tvdisk.util.Units;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Serves disk and Fire TV files over HTTP with seeking (Range) support.
 * The player endpoint listens on 127.0.0.1 only. The optional LAN endpoint serves the USB disk to other
 * devices on the network, behind a random token in the URL.
 */
public final class StreamServer {
    // Fixed port: the same movie always gets the same URL, so VLC can resume where it left off.
    private static final int PORT = 48123;
    private static final int LAN_PORT = 48124;
    // Read-ahead: the disk keeps reading the next chunks while the previous ones are sent.
    private static final int CHUNK = 512 * 1024;
    private static final int AHEAD = 6;
    // Chunks start on 4 KB boundaries, so disk reads stay sector-aligned and need no bounce buffer.
    private static final int ALIGN = 4096;
    // A request that streamed this much is real playback, not the player probing the index at the end.
    private static final long PLAYBACK_BYTES = 8L * 1024 * 1024;

    /** The current volume for a place ("usb"), or null while it is not connected. */
    public interface Places {
        Volume volume(String place);
    }

    private static final class Target {
        final Volume vol;
        final long ref;

        Target(Volume vol, long ref) {
            this.vol = vol;
            this.ref = ref;
        }
    }

    private static final class Chunk {
        final byte[] buf;
        final int len;

        Chunk(byte[] buf, int len) {
            this.buf = buf;
            this.len = len;
        }
    }

    private static final Object END = new Object();

    // Keyed by the decoded full path (/usb/Movies/Movie.mkv), not the internal id, which changes between sessions.
    private final Map<String, Target> targets = new ConcurrentHashMap<>();
    // Furthest byte streamed during real playback, and the file size, per path.
    private final Map<String, long[]> played = new ConcurrentHashMap<>();
    // Paths whose stream failed on a disk error and has not worked again since.
    private final Set<String> broken = ConcurrentHashMap.newKeySet();
    private final Places places;
    private final ServerSocket local;
    private volatile ServerSocket lan;
    private volatile String token;

    public StreamServer(Places places) throws IOException {
        this.places = places;
        ServerSocket s;
        try {
            s = new ServerSocket(PORT, 16, InetAddress.getByName("127.0.0.1"));
        } catch (IOException busy) {
            s = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
        }
        local = s;
        accept(local, false);
    }

    private void accept(ServerSocket server, boolean fromLan) {
        Thread t = new Thread(() -> {
            while (true) {
                try {
                    Socket s = server.accept();
                    Thread c = new Thread(() -> serve(s, fromLan), "stream-client");
                    c.setDaemon(true);
                    c.start();
                } catch (IOException e) {
                    return;
                }
            }
        }, fromLan ? "lan-server" : "stream-server");
        t.setDaemon(true);
        t.start();
    }

    /** route: place and folders down to the file, for example ["usb", "Movies", "Movie.mkv"]. */
    public String url(Volume v, List<String> route, Volume.Entry e) {
        targets.put(key(route), new Target(v, e.ref));
        StringBuilder path = new StringBuilder();
        for (String part : route) path.append('/').append(Uri.encode(part));
        return "http://127.0.0.1:" + local.getLocalPort() + path;
    }

    public static String key(List<String> route) {
        StringBuilder key = new StringBuilder();
        for (String part : route) key.append('/').append(part);
        return key.toString();
    }

    /** {furthest byte streamed during playback, file size} for a path, or null. */
    public long[] played(String key) {
        return played.get(key);
    }

    /** Whether the last stream of this path failed because the disk did. */
    public boolean broken(String key) {
        return broken.contains(key);
    }

    public void forget(String key) {
        played.remove(key);
        broken.remove(key);
    }

    /** Starts the LAN endpoint; returns its URL, or null if the device has no network address. */
    public synchronized String startLan(String token) throws IOException {
        this.token = token;
        if (lan == null) {
            ServerSocket s = new ServerSocket(LAN_PORT, 16);
            lan = s;
            accept(s, true);
        }
        String ip = address();
        return ip == null ? null : "http://" + ip + ":" + LAN_PORT + "/" + token + "/";
    }

    public synchronized void stopLan() {
        if (lan == null) return;
        try {
            lan.close();
        } catch (IOException ignored) {
        }
        lan = null;
    }

    /** A random token for the LAN address: 8 characters, about 40 bits. */
    public static String newToken() {
        String chars = "abcdefghijkmnpqrstuvwxyz23456789";
        SecureRandom r = new SecureRandom();
        StringBuilder t = new StringBuilder();
        for (int k = 0; k < 8; k++) t.append(chars.charAt(r.nextInt(chars.length())));
        return t.toString();
    }

    private static String address() {
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || n.isLoopback()) continue;
                for (InetAddress a : Collections.list(n.getInetAddresses())) {
                    if (a instanceof Inet4Address && a.isSiteLocalAddress()) return a.getHostAddress();
                }
            }
        } catch (IOException ignored) {
        }
        return null;
    }

    private void serve(Socket socket, boolean fromLan) {
        try (Socket s = socket) {
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();
            String request = line(in);
            if (request == null) return;
            String[] parts = request.split(" ");
            if (parts.length < 2) return;
            boolean head = parts[0].equals("HEAD");
            String range = null;
            for (String h = line(in); h != null && !h.isEmpty(); h = line(in)) {
                if (h.regionMatches(true, 0, "range:", 0, 6)) range = h.substring(6).trim();
            }
            // Players may re-encode the path differently, so it is compared decoded.
            String raw = parts[1];
            int query = raw.indexOf('?');
            if (query >= 0) raw = raw.substring(0, query);
            String path = Uri.decode(raw);

            Target target;
            try {
                target = fromLan ? lanTarget(out, head, raw, path) : localTarget(path);
            } catch (IOException | RuntimeException e) {
                status(out, "404 Not Found");
                return;
            }
            if (target == null) return;
            try (Volume.OpenFile f = open(target, fromLan ? null : path, out)) {
                if (f != null) respond(f, range, head, path, out, fromLan ? null : path);
            }
        } catch (IOException | RuntimeException ignored) {
            // VLC drops the connection every time the user seeks.
        }
    }

    /** The file the player asked for, found again on the current disk if it was reopened. */
    private Target localTarget(String path) throws IOException {
        Target t = targets.get(path);
        if (t == null) throw new IOException("Not found");
        Volume current = path.startsWith("/usb/") ? places.volume("usb") : null;
        if (current != null && current != t.vol) {
            // The disk was reopened after dropping: find the file again, so the player can carry on.
            t = new Target(current, current.find(names(path.substring(5))).ref);
            targets.put(path, t);
        }
        return t;
    }

    /** The file a LAN request points to, or null when the response (a listing or a redirect) was already sent. */
    private Target lanTarget(OutputStream out, boolean head, String raw, String path) throws IOException {
        String t = token;
        String prefix = "/" + t + "/";
        if (t == null || !(path + "/").startsWith(prefix)) throw new IOException("Not found");
        List<String> names = names((path + "/").substring(prefix.length()));
        if (names.isEmpty()) {
            if (!raw.endsWith("/")) redirect(out, raw + "/");
            else page(out, head, "TVDisk", Collections.singletonList("usb/"), Collections.singletonList("USB disk/"));
            return null;
        }
        Volume vol = places.volume(names.get(0));
        if (vol == null) throw new IOException("Not found");
        Volume.Entry entry = vol.find(names.subList(1, names.size()));
        if (!entry.dir) return new Target(vol, entry.ref);
        if (!raw.endsWith("/")) redirect(out, raw + "/");
        else listing(out, head, vol, entry, names.size() == 1 ? "USB disk" : names.get(names.size() - 1));
        return null;
    }

    /** Opens the target, or answers 500 and returns null. A failure on the player's path marks it broken. */
    private Volume.OpenFile open(Target t, String key, OutputStream out) throws IOException {
        try {
            return t.vol.open(t.ref);
        } catch (IOException | RuntimeException e) {
            if (key != null) broken.add(key);
            status(out, "500 Internal Server Error");
            return null;
        }
    }

    private void respond(Volume.OpenFile f, String rangeHeader, boolean head, String path, OutputStream out, String key)
            throws IOException {
        ByteRange r = rangeHeader == null ? ByteRange.all(f.size) : ByteRange.parse(rangeHeader, f.size);
        if (r == null) {
            write(out, "HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */" + f.size
                    + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
            return;
        }
        boolean partial = rangeHeader != null;
        StringBuilder h = new StringBuilder(partial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
        h.append("Content-Type: ").append(MediaTypes.mime(path)).append("\r\n");
        h.append("Content-Length: ").append(Math.max(0, r.length())).append("\r\n");
        if (partial) h.append("Content-Range: bytes ").append(r.from).append('-').append(r.to).append('/').append(f.size).append("\r\n");
        h.append("Accept-Ranges: bytes\r\nConnection: close\r\n\r\n");
        write(out, h.toString());
        if (!head && r.length() > 0) send(f, r.from, r.to, out, key);
    }

    private static void status(OutputStream out, String status) throws IOException {
        write(out, "HTTP/1.1 " + status + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
    }

    private static void redirect(OutputStream out, String location) throws IOException {
        write(out, "HTTP/1.1 301 Moved Permanently\r\nLocation: " + location
                + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
    }

    /** Sends bytes from..to while a second thread reads ahead from the disk. */
    private void send(Volume.OpenFile f, long from, long to, OutputStream out, String key) throws IOException {
        BlockingQueue<byte[]> free = new ArrayBlockingQueue<>(AHEAD);
        for (int i = 0; i < AHEAD; i++) free.add(new byte[CHUNK]);
        // Room for every buffer plus the end marker, so the reader never blocks when finishing.
        BlockingQueue<Object> ready = new ArrayBlockingQueue<>(AHEAD + 1);
        Thread reader = new Thread(() -> {
            long pos = from;
            try {
                while (pos <= to) {
                    byte[] buf = free.take();
                    int want = buf.length - (int) (pos % ALIGN);
                    int n = f.read(pos, buf, 0, (int) Math.min(want, to - pos + 1));
                    if (n <= 0) break;
                    ready.add(new Chunk(buf, n));
                    pos += n;
                }
                ready.add(END);
            } catch (IOException e) {
                ready.add(e);
            } catch (InterruptedException ignored) {
                // The client went away.
            }
        }, "read-ahead");
        reader.setDaemon(true);
        reader.start();
        long pos = from;
        try {
            while (true) {
                Object o = ready.take();
                if (o == END) break;
                if (o instanceof IOException) {
                    if (key != null) broken.add(key);
                    throw (IOException) o;
                }
                Chunk c = (Chunk) o;
                out.write(c.buf, 0, c.len);
                free.add(c.buf);
                pos += c.len;
                if (key != null && pos - from >= PLAYBACK_BYTES) {
                    played.put(key, new long[]{pos, f.size});
                    broken.remove(key);
                }
            }
            out.flush();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            reader.interrupt();
        }
    }

    /** Path segments, rejecting any that could climb out of the volume. */
    private static List<String> names(String path) throws IOException {
        List<String> names = new ArrayList<>();
        for (String n : path.split("/")) {
            if (n.equals("..")) throw new IOException("Not found");
            if (!n.isEmpty() && !n.equals(".")) names.add(n);
        }
        return names;
    }

    private static void listing(OutputStream out, boolean head, Volume vol, Volume.Entry dir, String title) throws IOException {
        List<String> links = new ArrayList<>(), labels = new ArrayList<>();
        links.add("../");
        labels.add("..");
        for (Volume.Entry e : vol.list(dir.ref)) {
            links.add(Uri.encode(e.name) + (e.dir ? "/" : ""));
            labels.add(e.dir ? e.name + "/" : e.size >= 0 ? e.name + "   (" + Units.size(e.size) + ")" : e.name);
        }
        page(out, head, title, links, labels);
    }

    private static void page(OutputStream out, boolean head, String title, List<String> links, List<String> labels) throws IOException {
        StringBuilder b = new StringBuilder("<!doctype html><meta charset=utf-8>"
                + "<meta name=viewport content='width=device-width'><title>")
                .append(Html.escapeHtml(title)).append("</title><body style='font:16px sans-serif;margin:16px'><h2>")
                .append(Html.escapeHtml(title)).append("</h2><ul>");
        for (int i = 0; i < links.size(); i++) {
            b.append("<li><a href=\"").append(links.get(i)).append("\">").append(Html.escapeHtml(labels.get(i))).append("</a>");
        }
        b.append("</ul>");
        byte[] body = b.toString().getBytes(StandardCharsets.UTF_8);
        write(out, "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: " + body.length
                + "\r\nConnection: close\r\n\r\n");
        if (!head) out.write(body);
        out.flush();
    }

    private static void write(OutputStream out, String s) throws IOException {
        out.write(s.getBytes(StandardCharsets.ISO_8859_1));
    }

    private static String line(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') sb.append((char) c);
            if (sb.length() > 8192) throw new IOException("Header too long");
        }
        return c == -1 && sb.length() == 0 ? null : sb.toString();
    }
}
