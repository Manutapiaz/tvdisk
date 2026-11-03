package com.manu.tvdisk.media;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.MissingResourceException;

/** Picks the external subtitle file that belongs to a video. */
public final class Subtitles {
    private Subtitles() {
    }

    /**
     * Among the names in the video's folder, the subtitle whose name starts like the video's (Movie.srt,
     * Movie.en.srt…), preferring one tagged with the given language. If the folder has a single video and a
     * single subtitle, that one. Returns null when there is none.
     */
    public static String pick(String video, List<String> folder, Locale language) {
        String base = MediaTypes.stripExtension(video).toLowerCase(Locale.ROOT);
        List<String> subs = new ArrayList<>();
        int videos = 0;
        for (String name : folder) {
            if (MediaTypes.isSubtitle(name)) subs.add(name);
            else if (MediaTypes.isVideo(name)) videos++;
        }
        List<String> tags = languageTags(language);
        String best = null;
        for (String s : subs) {
            String n = s.toLowerCase(Locale.ROOT);
            if (!n.startsWith(base)) continue;
            if (best == null) best = s;
            for (String tag : MediaTypes.stripExtension(n).substring(base.length()).split("[^\\p{L}]+")) {
                if (tags.contains(tag)) return s;
            }
        }
        if (best == null && videos == 1 && subs.size() == 1) best = subs.get(0);
        return best;
    }

    /** Ways a language may appear in a subtitle file name: en, eng, english… */
    static List<String> languageTags(Locale l) {
        List<String> tags = new ArrayList<>();
        tags.add(l.getLanguage());
        try {
            tags.add(l.getISO3Language());
        } catch (MissingResourceException ignored) {
        }
        tags.add(l.getDisplayLanguage(Locale.ENGLISH).toLowerCase(Locale.ROOT));
        tags.add(l.getDisplayLanguage(l).toLowerCase(l));
        if (l.getLanguage().equals("es")) tags.addAll(Arrays.asList("esp", "espanol", "lat", "latino"));
        return tags;
    }
}
