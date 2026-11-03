# Contributing to TVDisk

Thanks for helping! Bug reports, device test results and pull requests are all welcome.

## Reporting a problem

Please include:

- Fire TV model and Fire OS version (Settings → My Fire TV → About).
- The drive: brand, size, file system (NTFS, exFAT, FAT32) and how it is connected (OTG cable, powered hub…).
- The player you use (VLC, Kodi…) and what you did right before the problem.
- If you can, a log: `adb logcat -d > log.txt` right after it happens.

## Project layout

```
app/src/main/java/com/manu/tvdisk/
├── usb/       UsbDisk (USB Bulk-Only + SCSI), DiskConnector (permission, attach/detach)
├── fs/        BlockDevice, Volume and its implementations: Ntfs, Exfat, Fat32, InternalStorage; Copier
├── media/     MediaTypes (extensions, MIME), Duration (MKV/MP4), Subtitles, Images, Thumbnails
├── server/    StreamServer (HTTP with Range, LAN share), ByteRange
├── playback/  Players (intents and results), ProgressStore (continue watching), Playing
├── ui/        MainActivity (navigation), Playback, FileActions, ItemAdapter, Viewer, Session
└── util/      Units
```

Dependencies only point downwards: `ui` → `playback`, `server`, `media`, `fs`, `usb`; `fs` knows nothing about
USB or Android, which is what makes it testable on a plain JVM.

### Adding a file system

1. Create a `Volume` subclass in `fs/` that reads through `readAt`/`readRuns` (see `Exfat` for a small example).
2. Detect it in `Volume.detect()` from the partition's boot sector.
3. Add an image builder and tests next to `Fat32Image` / `Fat32Test`.

Writing (`delete`, `move`) is optional: leave `editable()` false until it is covered by tests.

### Adding a file type

Extensions and MIME types live only in `media/MediaTypes`.

## Building and testing

Requires JDK 17 and the Android SDK (API 34).

```sh
./gradlew testDebugUnitTest   # file systems, HTTP ranges, durations, subtitles… on the JVM, no device needed
./gradlew lintDebug
./gradlew assembleDebug       # app/build/outputs/apk/debug/app-debug.apk
```

The file system tests build FAT32 and exFAT images in memory and check reading, moving and deleting byte by
byte, including the FAT copies, FSInfo and the exFAT allocation bitmap. Any change to `fs/` must keep them
green, and changes that write to disk need a new test.

On a device: `adb install -r app/build/outputs/apk/debug/app-debug.apk`.

## Code style

- Plain Java, no third-party libraries in the app.
- Comments explain *why*, not *what*.
- User-facing text goes in `res/values/strings.xml`.
- Keep pull requests focused on one change.
