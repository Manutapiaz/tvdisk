package com.manu.tvdisk.media;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;

import com.manu.tvdisk.fs.Volume;

import java.io.ByteArrayInputStream;
import java.io.IOException;

/** Decodes photos from a volume, downsampled and rotated as the camera intended. */
public final class Images {
    private static final long MAX_SIZE = 64L * 1024 * 1024;
    private static final int EXIF_HEAD = 128 * 1024;

    private Images() {
    }

    /** The photo scaled down to roughly w×h (never below it), or null if the format is not supported. */
    public static Bitmap decode(Volume.OpenFile f, int w, int h) throws IOException {
        if (f.size > MAX_SIZE) throw new IOException("The image is larger than 64 MB");
        byte[] data = new byte[(int) f.size];
        int len = f.readFully(0, data, 0, data.length);
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, len, o);
        if (o.outWidth <= 0 || o.outHeight <= 0) return null;
        int rotation = rotation(exif(data, len));
        int iw = rotation % 180 == 0 ? o.outWidth : o.outHeight;
        int ih = rotation % 180 == 0 ? o.outHeight : o.outWidth;
        // A 12 MP photo takes 48 MB in memory: downsample it to the requested size.
        o.inSampleSize = 1;
        while (iw / (o.inSampleSize * 2) >= w && ih / (o.inSampleSize * 2) >= h) o.inSampleSize *= 2;
        o.inJustDecodeBounds = false;
        return rotate(BitmapFactory.decodeByteArray(data, 0, len, o), rotation);
    }

    /**
     * Thumbnail that cameras embed in the EXIF (about 160×120) near the start of the file:
     * available without reading the whole photo. null if there is none.
     */
    public static Bitmap exifThumbnail(Volume.OpenFile f) throws IOException {
        byte[] head = new byte[(int) Math.min(f.size, EXIF_HEAD)];
        int len = f.readFully(0, head, 0, head.length);
        ExifInterface exif = exif(head, len);
        if (exif == null) return null;
        try {
            byte[] thumb = exif.getThumbnail();
            if (thumb == null) return null;
            return rotate(BitmapFactory.decodeByteArray(thumb, 0, thumb.length), rotation(exif));
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static ExifInterface exif(byte[] data, int len) {
        try {
            return new ExifInterface(new ByteArrayInputStream(data, 0, len));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Cameras store photos unrotated and record in the EXIF how they should be displayed. */
    private static int rotation(ExifInterface exif) {
        if (exif == null) return 0;
        switch (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            case ExifInterface.ORIENTATION_ROTATE_90:
                return 90;
            case ExifInterface.ORIENTATION_ROTATE_180:
                return 180;
            case ExifInterface.ORIENTATION_ROTATE_270:
                return 270;
            default:
                return 0;
        }
    }

    private static Bitmap rotate(Bitmap b, int rotation) {
        if (b == null || rotation == 0) return b;
        Matrix m = new Matrix();
        m.postRotate(rotation);
        Bitmap rotated = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
        if (rotated != b) b.recycle();
        return rotated;
    }
}
