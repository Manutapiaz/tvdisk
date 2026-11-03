package com.manu.tvdisk.fs;

import static com.manu.tvdisk.fs.Fat32Test.bytes;
import static com.manu.tvdisk.fs.Fat32Test.find;
import static com.manu.tvdisk.fs.Fat32Test.names;
import static com.manu.tvdisk.fs.Fat32Test.read;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;

public class ExfatTest {
    private ExfatImage img;
    private byte[] movie, fragmented;
    private int movieCluster, fragmentedCluster;

    @Before
    public void build() {
        img = new ExfatImage(512);
        movie = bytes(5000, 3);
        fragmented = bytes(3000, 4);
        int movies = img.mkdir(img.root, "Películas");
        movieCluster = img.file(movies, "A movie with a name longer than fifteen characters.mkv", movie, false);
        fragmentedCluster = img.file(img.root, "fragmented.bin", fragmented, true);
    }

    private Volume mount() throws IOException {
        return Volume.mount(new MemoryDisk(img.image));
    }

    @Test
    public void detectsExfatAndListsUnicodeNames() throws IOException {
        Volume v = mount();
        assertEquals("exFAT", v.format());
        assertTrue(v.editable());
        assertEquals(Arrays.asList("Películas", "fragmented.bin"), names(v.list(v.root().ref)));
    }

    @Test
    public void readsContiguousAndFatChainedFiles() throws IOException {
        Volume v = mount();
        assertArrayEquals(movie, read(v, v.find(Arrays.asList("Películas", "A movie with a name longer than fifteen characters.mkv"))));
        assertArrayEquals(fragmented, read(v, v.find(Collections.singletonList("fragmented.bin"))));
    }

    @Test
    public void deletingFreesTheClustersInTheBitmap() throws IOException {
        assertTrue(img.allocated(fragmentedCluster));
        Volume v = mount();
        v.delete(v.find(Collections.singletonList("fragmented.bin")));
        assertNull(find(mount(), "fragmented.bin"));
        for (int k = 0, c = fragmentedCluster; k < 6; k++, c += 2) {
            assertFalse("cluster " + c, img.allocated(c));
            assertEquals(0, img.fat(c));
        }
        assertTrue(img.allocated(movieCluster));
    }

    @Test
    public void deletingAFolderFreesItsContents() throws IOException {
        Volume v = mount();
        v.delete(v.find(Collections.singletonList("Películas")));
        assertNull(find(mount(), "Películas"));
        assertFalse(img.allocated(movieCluster));
        Volume reopened = mount();
        assertArrayEquals(fragmented, read(reopened, reopened.find(Collections.singletonList("fragmented.bin"))));
    }

    @Test
    public void movesAFileIntoAFolderAndBack() throws IOException {
        Volume v = mount();
        v.move(v.find(Collections.singletonList("fragmented.bin")), v.find(Collections.singletonList("Películas")));
        Volume reopened = mount();
        assertNull(find(reopened, "fragmented.bin"));
        Volume.Entry moved = reopened.find(Arrays.asList("Películas", "fragmented.bin"));
        assertArrayEquals(fragmented, read(reopened, moved));
        reopened.move(moved, reopened.root());
        Volume last = mount();
        assertArrayEquals(fragmented, read(last, last.find(Collections.singletonList("fragmented.bin"))));
    }

    @Test
    public void refusesToMoveOntoAnExistingName() throws IOException {
        int dir = img.mkdir(img.root, "Other");
        img.file(dir, "FRAGMENTED.BIN", new byte[10], false);
        Volume v = mount();
        assertThrows(IOException.class, () -> v.move(v.find(Collections.singletonList("fragmented.bin")), v.find(Collections.singletonList("Other"))));
    }
}
