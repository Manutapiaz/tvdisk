package com.manu.tvdisk.fs;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;

public class Fat32Test {
    private Fat32Image img;
    private int movies;
    private byte[] movie, fragmented;
    private int movieCluster, fragmentedCluster;

    @Before
    public void build() {
        img = new Fat32Image(512);
        movie = bytes(5000, 1);
        fragmented = bytes(3000, 2);
        movies = img.mkdir(Fat32Image.ROOT, "Movies");
        movieCluster = img.file(movies, "A Long Movie Name (1996).mkv", movie);
        fragmentedCluster = img.file(Fat32Image.ROOT, "fragmented.bin", fragmented, true);
        img.file(Fat32Image.ROOT, "README.TXT", "hello".getBytes());
        img.file(Fat32Image.ROOT, "empty.txt", new byte[0]);
    }

    private Volume mount() throws IOException {
        return Volume.mount(new MemoryDisk(img.image));
    }

    @Test
    public void detectsFat32() throws IOException {
        Volume v = mount();
        assertEquals("FAT32", v.format());
        assertTrue(v.editable());
    }

    @Test
    public void listsFoldersFirstWithLongAndShortNames() throws IOException {
        Volume v = mount();
        assertEquals(Arrays.asList("Movies", "empty.txt", "fragmented.bin", "README.TXT"), names(v.list(v.root().ref)));
        Volume.Entry dir = v.list(v.root().ref).get(0);
        assertTrue(dir.dir);
        assertEquals(Collections.singletonList("A Long Movie Name (1996).mkv"), names(v.list(dir.ref)));
    }

    @Test
    public void readsContiguousFragmentedAndEmptyFiles() throws IOException {
        Volume v = mount();
        assertArrayEquals(movie, read(v, v.find(Arrays.asList("Movies", "A Long Movie Name (1996).mkv"))));
        assertArrayEquals(fragmented, read(v, v.find(Collections.singletonList("fragmented.bin"))));
        assertArrayEquals(new byte[0], read(v, v.find(Collections.singletonList("empty.txt"))));
    }

    @Test
    public void readsAtArbitraryOffsets() throws IOException {
        Volume v = mount();
        try (Volume.OpenFile f = v.open(v.find(Arrays.asList("Movies", "A Long Movie Name (1996).mkv")).ref)) {
            byte[] buf = new byte[700];
            assertEquals(700, f.readFully(1234, buf, 0, 700));
            assertArrayEquals(Arrays.copyOfRange(movie, 1234, 1934), buf);
            assertEquals(-1, f.read(movie.length, buf, 0, 10));
        }
    }

    @Test
    public void findIgnoresCaseOnlyWhenThereIsNoExactMatch() throws IOException {
        Volume v = mount();
        assertEquals("README.TXT", v.find(Collections.singletonList("readme.txt")).name);
        assertThrows(IOException.class, () -> v.find(Collections.singletonList("missing")));
    }

    @Test
    public void ignoresOrphanedLongNames() throws IOException {
        // A long-name entry whose checksum does not match the short name after it belongs to nothing.
        Volume v = mount();
        Volume.Entry readme = v.find(Collections.singletonList("README.TXT"));
        assertNotNull(readme);
        int slot = img.clusterOffset(Fat32Image.ROOT);
        for (int p = slot; p < slot + 512; p += 32) {
            if (img.image[p] != 0 && img.image[p + 11] == 0x0F) img.image[p + 13] ^= 0x55;
        }
        Volume again = mount();
        List<String> names = names(again.list(again.root().ref));
        assertFalse(names.contains("fragmented.bin"));
        assertTrue(names.contains("FRAGME~2.BIN") || names.stream().anyMatch(n -> n.startsWith("FRAGME")));
    }

    @Test
    public void movesAFileIntoAFolderAndBack() throws IOException {
        Volume v = mount();
        Volume.Entry file = v.find(Collections.singletonList("README.TXT"));
        Volume.Entry dir = v.find(Collections.singletonList("Movies"));
        v.move(file, dir);
        assertNull(find(v, "README.TXT"));
        Volume reopened = mount();
        Volume.Entry moved = reopened.find(Arrays.asList("Movies", "README.TXT"));
        assertArrayEquals("hello".getBytes(), read(reopened, moved));
        reopened.move(moved, reopened.root());
        Volume last = mount();
        assertArrayEquals("hello".getBytes(), read(last, last.find(Collections.singletonList("README.TXT"))));
    }

    @Test
    public void movingAFolderUpdatesItsParentLink() throws IOException {
        Volume v = mount();
        int box = img.mkdir(Fat32Image.ROOT, "Box");
        v = mount();
        v.move(v.find(Collections.singletonList("Movies")), v.find(Collections.singletonList("Box")));
        // ".." is the second entry of the moved folder and must now point to Box.
        int dotdot = img.clusterOffset(movies) + 32;
        long parent = (long) MemoryDisk.u16(img.image, dotdot + 20) << 16 | MemoryDisk.u16(img.image, dotdot + 26);
        assertEquals(box, parent);
        Volume reopened = mount();
        assertArrayEquals(movie, read(reopened, reopened.find(Arrays.asList("Box", "Movies", "A Long Movie Name (1996).mkv"))));
    }

    @Test
    public void refusesToOverwriteOnMove() throws IOException {
        img.file(movies, "README.TXT", "other".getBytes());
        Volume v = mount();
        assertThrows(IOException.class, () -> v.move(v.find(Collections.singletonList("README.TXT")), v.find(Collections.singletonList("Movies"))));
    }

    @Test
    public void deletingAFileFreesItsClustersInEveryFat() throws IOException {
        Volume v = mount();
        v.delete(v.find(Collections.singletonList("fragmented.bin")));
        assertNull(find(mount(), "fragmented.bin"));
        for (int c = fragmentedCluster, k = 0; k < 6; k++, c += 2) {
            assertEquals(0, img.fat(0, c));
            assertEquals(0, img.fat(1, c));
        }
        // FSInfo's free count is no longer trustworthy: it must say "unknown".
        assertEquals(0xFFFFFFFFL, MemoryDisk.u32(img.image, Fat32Image.SECTOR + 488));
        // Everything else is untouched.
        Volume reopened = mount();
        assertArrayEquals(movie, read(reopened, reopened.find(Arrays.asList("Movies", "A Long Movie Name (1996).mkv"))));
    }

    @Test
    public void deletingAFolderDeletesItsContents() throws IOException {
        Volume v = mount();
        v.delete(v.find(Collections.singletonList("Movies")));
        assertNull(find(mount(), "Movies"));
        assertEquals(0, img.fat(movieCluster));
        assertEquals(0, img.fat(movies));
    }

    @Test
    public void readOnlyRootCannotBeDeleted() throws IOException {
        Volume v = mount();
        assertThrows(IOException.class, () -> v.delete(v.root()));
    }

    @Test
    public void mountsAPartitionInsideAnMbrDisk() throws IOException {
        int start = 8;
        byte[] disk = new byte[start * 512 + img.image.length];
        System.arraycopy(img.image, 0, disk, start * 512, img.image.length);
        disk[446 + 4] = 0x0C;
        MemoryDisk.put32(disk, 446 + 8, start);
        disk[510] = 0x55;
        disk[511] = (byte) 0xAA;
        Volume v = Volume.mount(new MemoryDisk(disk));
        assertArrayEquals(movie, read(v, v.find(Arrays.asList("Movies", "A Long Movie Name (1996).mkv"))));
    }

    static byte[] bytes(int n, long seed) {
        byte[] b = new byte[n];
        new Random(seed).nextBytes(b);
        return b;
    }

    static byte[] read(Volume v, Volume.Entry e) throws IOException {
        try (Volume.OpenFile f = v.open(e.ref)) {
            byte[] b = new byte[(int) f.size];
            assertEquals(b.length, f.readFully(0, b, 0, b.length));
            return b;
        }
    }

    static List<String> names(List<Volume.Entry> entries) {
        List<String> out = new ArrayList<>();
        for (Volume.Entry e : entries) out.add(e.name);
        return out;
    }

    static Volume.Entry find(Volume v, String name) throws IOException {
        for (Volume.Entry e : v.list(v.root().ref)) if (e.name.equals(name)) return e;
        return null;
    }
}
