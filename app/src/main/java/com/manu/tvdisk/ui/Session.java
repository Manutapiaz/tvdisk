package com.manu.tvdisk.ui;

import com.manu.tvdisk.fs.InternalStorage;
import com.manu.tvdisk.fs.Volume;
import com.manu.tvdisk.playback.Playing;
import com.manu.tvdisk.server.StreamServer;
import com.manu.tvdisk.usb.UsbDisk;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * State that lives as long as the process, not the activity: the disk is not reopened every time the user
 * comes back from the player, and a video keeps streaming while the activity is in the background.
 * Only touched from the main thread, except the volatile fields.
 */
final class Session {
    static UsbDisk disk;
    static volatile Volume usb;
    static InternalStorage internal;
    static volatile StreamServer server;
    // What was picked with "Copy" or "Move", until it is pasted into another folder.
    static Item clip;
    static boolean clipMove;
    // Video handed to the player, until the player returns.
    static Playing playing;
    // Video to restart once the disk is back, after it dropped during playback.
    static Playing resumeAfterReconnect;
    // Address of the network share while it is on.
    static String lanUrl;
    // Size and duration already read per video, so the disk is not read again when re-entering a folder.
    static final Map<String, long[]> details = new ConcurrentHashMap<>();

    private Session() {
    }
}
