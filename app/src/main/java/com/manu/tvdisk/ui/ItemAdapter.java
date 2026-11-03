package com.manu.tvdisk.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.manu.tvdisk.media.MediaTypes;
import com.manu.tvdisk.media.Thumbnails;
import com.manu.tvdisk.playback.ProgressStore;
import com.manu.tvdisk.util.Units;

/** Draws items as list rows (name | progress and duration | size) or as grid cells with thumbnails. */
final class ItemAdapter extends ArrayAdapter<Item> {
    private static final int BLUE = 0xFF1565C0, GRAY = 0xFF757575, CELL_BACKGROUND = 0xFFE4E4E4;

    private final ProgressStore progress;
    private final Thumbnails thumbs;
    private final float dp;
    private boolean grid;

    ItemAdapter(Context context, ProgressStore progress) {
        super(context, android.R.layout.simple_list_item_1);
        this.progress = progress;
        this.thumbs = new Thumbnails(this::notifyDataSetChanged);
        this.dp = context.getResources().getDisplayMetrics().density;
    }

    Thumbnails thumbnails() {
        return thumbs;
    }

    void setGrid(boolean grid) {
        this.grid = grid;
    }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        Item item = getItem(position);
        return grid ? cell(item, position, convertView) : row(item, convertView, parent);
    }

    /** "✓" when watched, "◐ 40%" when started; empty otherwise. */
    String mark(Item item) {
        if (!item.isFile() || !MediaTypes.isVideo(item.e.name)) return "";
        ProgressStore.Progress p = progress.get(item.key);
        if (p == null) return "";
        if (p.watched) return "✓  ";
        return p.percent() >= 0 ? "◐ " + p.percent() + "%  " : "◐  ";
    }

    private View row(Item item, View convertView, ViewGroup parent) {
        LinearLayout row = (LinearLayout) convertView;
        if (row == null) {
            row = new LinearLayout(getContext());
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            TextView name = (TextView) LayoutInflater.from(getContext())
                    .inflate(android.R.layout.simple_list_item_1, row, false);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(name, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
            row.addView(column(BLUE), new LinearLayout.LayoutParams(px(210), LinearLayout.LayoutParams.WRAP_CONTENT));
            row.addView(column(GRAY), new LinearLayout.LayoutParams(px(110), LinearLayout.LayoutParams.WRAP_CONTENT));
            row.setPadding(0, 0, px(16), 0);
        }
        ((TextView) row.getChildAt(0)).setText(item.label);
        ((TextView) row.getChildAt(1)).setText(mark(item) + (item.duration > 0 ? "⏱ " + Units.duration(item.duration) : ""));
        ((TextView) row.getChildAt(2)).setText(item.isFile() && item.size >= 0 ? Units.size(item.size) : "");
        return row;
    }

    private View cell(Item item, int position, View convertView) {
        LinearLayout cell = (LinearLayout) convertView;
        if (cell == null) {
            cell = new LinearLayout(getContext());
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setPadding(px(6), px(6), px(6), px(6));
            FrameLayout frame = new FrameLayout(getContext());
            frame.setBackgroundColor(CELL_BACKGROUND);
            ImageView image = new ImageView(getContext());
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            TextView icon = new TextView(getContext());
            icon.setTextSize(40);
            icon.setGravity(Gravity.CENTER);
            FrameLayout.LayoutParams fill = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT);
            frame.addView(image, fill);
            frame.addView(icon, new FrameLayout.LayoutParams(fill));
            cell.addView(frame, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, px(100)));
            TextView name = new TextView(getContext());
            name.setTextSize(14);
            name.setMaxLines(2);
            name.setEllipsize(TextUtils.TruncateAt.END);
            name.setPadding(0, px(4), 0, 0);
            cell.addView(name);
            TextView info = column(GRAY);
            info.setGravity(Gravity.START);
            info.setTextSize(12);
            cell.addView(info);
        }
        FrameLayout frame = (FrameLayout) cell.getChildAt(0);
        ImageView image = (ImageView) frame.getChildAt(0);
        TextView icon = (TextView) frame.getChildAt(1);
        boolean isImage = item.isFile() && MediaTypes.isImage(item.e.name);
        Bitmap b = isImage ? thumbs.get(item.vol, item.e.ref, position) : null;
        image.setImageBitmap(b);
        icon.setText(b != null ? "" : icon(item, isImage));
        // On the start screen the icon is already in the cell: strip it from the text.
        ((TextView) cell.getChildAt(1)).setText(item.isPlace() ? item.label.replaceFirst("^\\S+\\s+", "") : item.e.name);
        String info = "";
        if (item.isFile()) {
            info = item.size >= 0 ? Units.size(item.size) : "";
            if (item.duration > 0) info = "⏱ " + Units.duration(item.duration) + "   " + info;
            info = mark(item) + info;
        }
        ((TextView) cell.getChildAt(2)).setText(info);
        return cell;
    }

    private static String icon(Item item, boolean isImage) {
        if (item.isPlace()) return item.vol != null && item.vol == Session.internal ? "📺" : "💾";
        if (item.e.dir) return "📁";
        if (MediaTypes.isVideo(item.e.name)) return "🎬";
        return isImage ? "🖼" : "📄";
    }

    private TextView column(int color) {
        TextView t = new TextView(getContext());
        t.setTextSize(16);
        t.setTextColor(color);
        t.setGravity(Gravity.END);
        t.setSingleLine(true);
        return t;
    }

    private int px(int dps) {
        return (int) (dps * dp);
    }
}
