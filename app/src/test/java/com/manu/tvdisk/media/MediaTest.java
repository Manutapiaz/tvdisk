package com.manu.tvdisk.media;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.manu.tvdisk.fs.Volume;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Locale;

public class MediaTest {

    @Test
    public void mediaTypesAreCaseInsensitive() {
        assertTrue(MediaTypes.isVideo("Movie.MKV"));
        assertTrue(MediaTypes.isSubtitle("Movie.es.SRT"));
        assertTrue(MediaTypes.isImage("photo.JPeG"));
        assertFalse(MediaTypes.isVideo("notes.txt"));
        assertFalse(MediaTypes.isVideo("mkv"));
        assertEquals("video/x-matroska", MediaTypes.mime("/usb/a b/Movie.mkv"));
        assertEquals("application/octet-stream", MediaTypes.mime("file"));
        assertEquals("Movie.es", MediaTypes.stripExtension("Movie.es.srt"));
    }

    @Test
    public void subtitlePrefersTheDeviceLanguage() {
        String sub = Subtitles.pick("Movie.mkv",
                Arrays.asList("Movie.mkv", "Movie.en.srt", "Movie.spa.srt", "Other.srt"), new Locale("es"));
        assertEquals("Movie.spa.srt", sub);
        assertEquals("Movie.English.srt", Subtitles.pick("Movie.mkv",
                Arrays.asList("Movie.mkv", "Movie.spa.srt", "Movie.English.srt"), Locale.ENGLISH));
    }

    @Test
    public void subtitleFallsBackToTheOnlyOneInTheFolder() {
        assertEquals("subs.srt", Subtitles.pick("Movie.mkv", Arrays.asList("Movie.mkv", "subs.srt"), Locale.ENGLISH));
        assertNull(Subtitles.pick("Movie.mkv", Arrays.asList("Movie.mkv", "Other.mkv", "subs.srt"), Locale.ENGLISH));
        assertEquals("Movie.srt", Subtitles.pick("Movie.mkv", Arrays.asList("Movie.mkv", "Movie.srt"), Locale.ENGLISH));
    }

    @Test
    public void mp4DurationFromMvhd() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        box(out, "ftyp", new byte[8]);
        ByteBuffer mvhd = ByteBuffer.allocate(100);
        mvhd.putInt(12, 1000).putInt(16, 5_400_000);
        ByteArrayOutputStream moov = new ByteArrayOutputStream();
        box(moov, "mvhd", mvhd.array());
        box(out, "moov", moov.toByteArray());
        assertEquals(5_400_000, Duration.of(file(out.toByteArray())));
    }

    @Test
    public void matroskaDurationFromSegmentInfo() throws IOException {
        ByteArrayOutputStream info = new ByteArrayOutputStream();
        info.write(new byte[]{0x2A, (byte) 0xD7, (byte) 0xB1, (byte) 0x83, 0x0F, 0x42, 0x40});
        info.write(new byte[]{0x44, (byte) 0x89, (byte) 0x88});
        info.write(ByteBuffer.allocate(8).putDouble(7_200_000.0).array());
        ByteArrayOutputStream mkv = new ByteArrayOutputStream();
        mkv.write(new byte[]{0x1A, 0x45, (byte) 0xDF, (byte) 0xA3, (byte) 0x80});
        // Segment with unknown size, as written by live muxers.
        mkv.write(new byte[]{0x18, 0x53, (byte) 0x80, 0x67, 0x01, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF});
        mkv.write(new byte[]{0x15, 0x49, (byte) 0xA9, 0x66, (byte) (0x80 | info.size())});
        mkv.write(info.toByteArray());
        assertEquals(7_200_000, Duration.of(file(mkv.toByteArray())));
    }

    @Test
    public void unknownFormatHasNoDuration() throws IOException {
        assertEquals(-1, Duration.of(file("just some text, not a video".getBytes())));
    }

    private static void box(ByteArrayOutputStream out, String type, byte[] content) throws IOException {
        out.write(ByteBuffer.allocate(8).putInt(8 + content.length).put(type.getBytes()).array());
        out.write(content);
    }

    static Volume.OpenFile file(byte[] data) {
        return new Volume.OpenFile(data.length) {
            @Override
            public int read(long pos, byte[] buf, int off, int len) {
                if (pos >= size) return -1;
                int n = (int) Math.min(len, size - pos);
                System.arraycopy(data, (int) pos, buf, off, n);
                return n;
            }
        };
    }
}
