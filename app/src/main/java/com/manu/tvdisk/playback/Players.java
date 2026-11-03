package com.manu.tvdisk.playback;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Bundle;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Talks to external video players: which ones are installed, how to launch them and what they report back. */
public final class Players {
    // Real players come first, because file managers also claim videos and only pass them on.
    private static final List<String> KNOWN = Arrays.asList("org.videolan.vlc", "org.xbmc.kodi",
            "com.mxtech.videoplayer.pro", "com.mxtech.videoplayer.ad", "com.brouken.player");

    /** What the player reported when it closed. */
    public static final class Result {
        // Milliseconds; -1 when the player did not say.
        public final long position, duration;
        public final boolean completed;

        Result(long position, long duration, boolean completed) {
            this.position = position;
            this.duration = duration;
            this.completed = completed;
        }
    }

    private Players() {
    }

    /** An intent that plays url, starting at position (ms), with an optional external subtitle. */
    public static Intent video(String url, String title, long position, boolean fromStart, Uri subtitle) {
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(Uri.parse(url), "video/*");
        i.putExtra("title", title);
        // VLC and MX Player report where playback stopped when asked for a result.
        i.putExtra("return_result", true);
        if (position > 0) i.putExtra("position", (int) position);
        if (fromStart) i.putExtra("from_start", true);
        if (subtitle != null) {
            // VLC reads "subtitles_location"; MX Player reads "subs" and "subs.enable".
            i.putExtra("subtitles_location", subtitle.toString());
            i.putExtra("subs", new Uri[]{subtitle});
            i.putExtra("subs.enable", new Uri[]{subtitle});
        }
        return i;
    }

    /** An intent that only serves to find out which players are installed. */
    public static Intent probe() {
        return new Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("http://127.0.0.1/x.mkv"), "video/*");
    }

    /** Installed apps that accept the intent: package → display name, known players first. */
    public static Map<String, String> installed(Context context, Intent i) {
        PackageManager pm = context.getPackageManager();
        Map<String, String> found = new LinkedHashMap<>();
        for (ResolveInfo r : pm.queryIntentActivities(i, 0)) {
            String pkg = r.activityInfo.packageName;
            if (!found.containsKey(pkg)) found.put(pkg, r.loadLabel(pm).toString());
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (String pkg : KNOWN) if (found.containsKey(pkg)) out.put(pkg, found.get(pkg));
        out.putAll(found);
        return out;
    }

    /** Points the intent at one exact activity of pkg, so an app with several video screens does not ask again. */
    public static void target(Context context, Intent i, String pkg) {
        i.setPackage(pkg);
        List<ResolveInfo> screens = context.getPackageManager().queryIntentActivities(i, 0);
        if (!screens.isEmpty()) i.setClassName(pkg, screens.get(0).activityInfo.name);
    }

    /** Reads the player's result. Players differ in extra names and types. */
    public static Result result(Intent data) {
        Bundle b = data != null ? data.getExtras() : null;
        return new Result(number(b, "extra_position", "position"), number(b, "extra_duration", "duration"),
                b != null && "playback_completion".equals(b.getString("end_by")));
    }

    private static long number(Bundle b, String... keys) {
        if (b == null) return -1;
        for (String k : keys) {
            Object o = b.get(k);
            if (o instanceof Number) return ((Number) o).longValue();
        }
        return -1;
    }
}
