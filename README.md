# TVDisk

Watch movies and photos from a USB hard drive on an Amazon Fire TV Stick — including **NTFS** and **exFAT** drives that Fire OS refuses to mount.

> **Beta.** Playback from NTFS and FAT32 drives, resume, copy to the Fire TV and the network share have been tested on a Fire TV Stick 4K. exFAT and deleting or moving files on the USB drive are covered by unit tests but have had little real-world use: try them on a drive with nothing important first, and please [report](../../issues) what you find.

Fire OS only mounts FAT32 (and ext) volumes, so a typical 1–4 TB external drive formatted on Windows shows up as *"unsupported filesystem"*. TVDisk talks to the drive directly over USB, reads the filesystem itself, and streams files to VLC (or any other player) through a local HTTP server. No root, no kernel drivers, no third-party libraries.

## Features

- **Reads NTFS, exFAT and FAT32**, on MBR or GPT disks, including drives larger than 2 TB.
- **Streams to your favorite player** (VLC, Kodi, MX Player…) with full seeking support and read-ahead, so high-bitrate files play smoothly over USB 2.0.
- **Continue watching**: remembers where you stopped each video (✓ watched, ◐ 40% started), offers to resume, and offers the next episode when one ends. Works with players that report the position (VLC, MX Player).
- **Recovers from drops**: if the drive disconnects or stops answering mid-movie, TVDisk reopens it and restarts the video where it was.
- **Keeps the drive awake** while a video is open, so a long pause does not end with the drive spun down and the player timing out.
- **Network share** (off by default): browse and download the USB drive from a phone or computer on the same network, through an address with a random token.
- **External subtitles**: picks up `.srt`, `.ass`, `.ssa` and `.vtt` files next to the video, preferring the device language.
- **Photo viewer** with EXIF rotation, and a **grid view** with thumbnails.
- **Video durations and sizes** read straight from MKV/WebM and MP4/MOV headers.
- **Copy to the Fire TV** internal storage, plus **move and delete** on FAT32, exFAT and the Fire TV storage.
- Built for the remote: D-pad navigation, hold **OK** for file actions, press **☰** for paste, view mode and player choice.

## How it works

```
USB drive ──► UsbDisk ──► Volume ──► StreamServer ──► VLC / Kodi
  (OTG)     BOT + SCSI    NTFS        127.0.0.1:48123
                          exFAT       HTTP + Range
                          FAT32
```

| Package | Role |
| --- | --- |
| `usb` | `UsbDisk`: USB Mass Storage (Bulk-Only Transport) driver on Android's USB host API — SCSI `READ(10/16)`, `WRITE(10/16)`, `READ CAPACITY`, `SYNCHRONIZE CACHE`, retry and bus reset. `DiskConnector`: permission and attach/detach handling. |
| `fs` | `Volume` over a `BlockDevice`: partition detection (MBR/GPT) and the shared cluster/run plumbing. `Ntfs` (read-only: MFT, fixups, data runs, `$ATTRIBUTE_LIST`, `$I30`, sparse files), `Exfat` and `Fat32` (long names, FAT chains, delete/move by rewriting directory entries, the FAT and the allocation bitmap), and `InternalStorage`. |
| `server` | `StreamServer`: minimal HTTP/1.1 server with `Range` support and read-ahead — loopback for the player, plus the optional token-protected LAN share. |
| `media` | File types, header-only duration parsing (MKV/MP4), subtitle matching, photo decoding and thumbnails. |
| `playback` | Launching players and reading back their position; continue-watching storage. |
| `ui` | The browser, playback flow, file actions and the photo viewer. |

The file systems only see a `BlockDevice`, so they run unchanged on a disk image: the unit tests build FAT32 and
exFAT images in memory and check reading, moving and deleting byte by byte. See [CONTRIBUTING.md](CONTRIBUTING.md).

## Requirements

- Fire TV device on Fire OS 6, 7 or 8 (Android 7.1 – 11). Also runs on other Android TV boxes with USB host support.
- A USB OTG adapter. Spinning hard drives often need more power than the stick can supply: use an **OTG cable with external power** or a powered USB hub.
- A video player such as [VLC](https://www.videolan.org/vlc/download-android.html).

> Fire TV devices running Vega OS cannot install APKs.

## Installation

1. Download `TVDisk.apk` from the [Releases](../../releases) page.
2. Sideload it with the **Downloader** app, or over ADB:
   ```sh
   adb connect <fire-tv-ip>
   adb install -r TVDisk.apk
   ```
3. Plug the drive in, open TVDisk and accept the USB permission prompt.

## Usage

| Remote | Action |
| --- | --- |
| **OK** | Open folder / play video / view photo |
| **Hold OK** | Copy, move, delete, mark as watched |
| **☰ (menu)** | Paste, list/grid view, change player, network share |
| **Back** | Parent folder |
| **◄ / ►** (in the viewer) | Previous / next photo |

## Safety

- **NTFS is read-only by design.** Writing NTFS safely requires journal (`$LogFile`) handling; without it a power cut could corrupt the drive.
- On FAT32 and exFAT, delete and move write to the disk. Directory entries are updated before space is freed, so an interruption can at worst leave lost clusters that `chkdsk` recovers. Still, try it on a drive with nothing important first.
- The player endpoint only listens on `127.0.0.1` and only serves files you opened.
- The network share is off until you turn it on from the ☰ menu. While on, anyone on your network who has the address (it includes a random token) can read the USB drive; it never exposes the Fire TV storage and never writes.

## Building

Requires JDK 17 and the Android SDK (API 34).

```sh
./gradlew testDebugUnitTest   # unit tests on the JVM, no device needed
./gradlew assembleRelease
```

Release builds are signed with the key described in a `keystore.properties` file at the project root (ignored by git); without it they fall back to the debug key:

```properties
storeFile=release.jks
storePassword=...
keyAlias=tvdisk
keyPassword=...
```

The launcher icon and the TV banner are generated by `tools/generate-icons.ps1` (Windows PowerShell).

## Limitations

- NTFS-compressed and EFS-encrypted files cannot be read.
- Only the first supported partition on the drive is opened.
- Copying goes from any drive to the Fire TV storage; writing to NTFS is not supported.

## License

[MIT](LICENSE)
