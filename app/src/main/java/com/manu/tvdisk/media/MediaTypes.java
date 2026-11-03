package com.manu.tvdisk.media;

import java.util.Locale;

/** The one place that knows which file extensions are videos, subtitles and images, and their MIME types. */
public final class MediaTypes {
    private MediaTypes() {
    }

    public static boolean isVideo(String name) {
        switch (extension(name)) {
            case "mkv":
            case "mp4":
            case "m4v":
            case "mov":
            case "avi":
            case "ts":
            case "m2ts":
            case "webm":
                return true;
            default:
                return false;
        }
    }

    public static boolean isSubtitle(String name) {
        switch (extension(name)) {
            case "srt":
            case "ass":
            case "ssa":
            case "vtt":
                return true;
            default:
                return false;
        }
    }

    public static boolean isImage(String name) {
        switch (extension(name)) {
            case "jpg":
            case "jpeg":
            case "png":
            case "webp":
            case "gif":
            case "bmp":
                return true;
            default:
                return false;
        }
    }

    public static String mime(String name) {
        switch (extension(name)) {
            case "mkv":
                return "video/x-matroska";
            case "mp4":
            case "m4v":
                return "video/mp4";
            case "mov":
                return "video/quicktime";
            case "avi":
                return "video/x-msvideo";
            case "ts":
            case "m2ts":
                return "video/mp2t";
            case "webm":
                return "video/webm";
            case "srt":
                return "application/x-subrip";
            case "vtt":
                return "text/vtt";
            case "ass":
            case "ssa":
                return "text/x-ssa";
            case "jpg":
            case "jpeg":
                return "image/jpeg";
            case "png":
                return "image/png";
            case "webp":
                return "image/webp";
            case "gif":
                return "image/gif";
            case "bmp":
                return "image/bmp";
            default:
                return "application/octet-stream";
        }
    }

    /** Lower-case extension without the dot, or "" if there is none. */
    public static String extension(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    public static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }
}
