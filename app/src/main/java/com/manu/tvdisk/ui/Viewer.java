package com.manu.tvdisk.ui;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.KeyEvent;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import com.manu.tvdisk.R;
import com.manu.tvdisk.fs.Volume;
import com.manu.tvdisk.media.Images;

import java.io.IOException;

/** Shows the photos of a folder; the remote's arrows go to the previous or next one. */
public class Viewer extends Activity {
    static final String REFS = "refs";
    static final String NAMES = "names";
    static final String INDEX = "index";
    // Volume the photos belong to; set by MainActivity before opening the viewer.
    static Volume volume;

    private long[] refs;
    private String[] names;
    private int index;
    private int loading;
    private ImageView image;
    private TextView caption;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        refs = getIntent().getLongArrayExtra(REFS);
        names = getIntent().getStringArrayExtra(NAMES);
        // If Android killed the process in the meantime, the disk is no longer open.
        if (volume == null || refs == null || names == null || refs.length == 0) {
            finish();
            return;
        }
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        image = new ImageView(this);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        caption = new TextView(this);
        caption.setTextSize(16);
        caption.setTextColor(Color.WHITE);
        caption.setShadowLayer(4, 0, 0, Color.BLACK);
        caption.setPadding(48, 24, 48, 24);
        root.addView(image, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        root.addView(caption, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.START));
        setContentView(root);
        show(Math.max(0, Math.min(getIntent().getIntExtra(INDEX, 0), refs.length - 1)));
    }

    private void show(int i) {
        Volume vol = volume;
        index = i;
        int id = ++loading;
        String title = names[i] + "   " + (i + 1) + " / " + refs.length;
        caption.setText(title + "   " + getString(R.string.loading));
        long ref = refs[i];
        DisplayMetrics m = getResources().getDisplayMetrics();
        int w = m.widthPixels, h = m.heightPixels;
        new Thread(() -> {
            Bitmap b = null;
            String error = null;
            try (Volume.OpenFile f = vol.open(ref)) {
                b = Images.decode(f, w, h);
                if (b == null) error = getString(R.string.image_unsupported);
            } catch (IOException e) {
                error = e.getMessage();
            } catch (OutOfMemoryError e) {
                error = getString(R.string.image_too_large);
            }
            Bitmap result = b;
            String err = error;
            runOnUiThread(() -> {
                // If the user moved to another photo while this one loaded, discard it.
                if (id != loading) return;
                image.setImageBitmap(result);
                caption.setText(err == null ? title : title + "   " + getString(R.string.error, err));
            });
        }, "image").start();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT || keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) {
            if (index < refs.length - 1) show(index + 1);
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_MEDIA_REWIND) {
            if (index > 0) show(index - 1);
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }
}
