package tw.fcc.origshare;

import android.app.Activity;
import android.content.ContentUris;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.LruCache;
import android.util.Size;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Sender-side photo picker. Reads MediaStore directly (not the system picker, which strips GPS). */
public class PickerActivity extends Activity {

    private static final int C_ACC = 0xFF2F5BD3;

    private final List<Long> ids = new ArrayList<>();
    private final List<Media.Item> items = new ArrayList<>();
    private GridView grid;
    private final java.util.Map<Long, Integer> gpsState = new java.util.concurrent.ConcurrentHashMap<>();
    private final Set<Long> chosen = new LinkedHashSet<>();
    private final ExecutorService pool = Executors.newFixedThreadPool(3);
    private final Handler ui = new Handler(Looper.getMainLooper());
    private LruCache<Long, Bitmap> cache;
    private TextView countText;
    private Button doneBtn;
    private BaseAdapter adapter;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        int maxKb = (int) (Runtime.getRuntime().maxMemory() / 1024 / 8);
        cache = new LruCache<Long, Bitmap>(maxKb) {
            @Override
            protected int sizeOf(Long k, Bitmap v) {
                return v.getByteCount() / 1024;
            }
        };
        // Start fresh every time: earlier picks are not carried over.

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(16), dp(12), dp(12), dp(10));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(this);
        t.setText("選擇要分享的照片／影片");
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(0xFF1B1D24);
        titles.addView(t);
        countText = new TextView(this);
        countText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        countText.setTextColor(0xFF6B7080);
        titles.addView(countText);
        bar.addView(titles, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        Button clear = new Button(this);
        clear.setText("清除");
        clear.setAllCaps(false);
        clear.setBackgroundColor(Color.TRANSPARENT);
        clear.setOnClickListener(v -> { chosen.clear(); update(); adapter.notifyDataSetChanged(); });
        bar.addView(clear);

        doneBtn = new Button(this);
        doneBtn.setAllCaps(false);
        doneBtn.setTextColor(Color.WHITE);
        GradientDrawable d = new GradientDrawable();
        d.setColor(C_ACC);
        d.setCornerRadius(dp(22));
        doneBtn.setBackground(d);
        doneBtn.setPadding(dp(16), 0, dp(16), 0);
        doneBtn.setOnClickListener(v -> {
            ShareState.set(new ArrayList<>(chosen));
            finish();
        });
        bar.addView(doneBtn);
        root.addView(bar);

        grid = new GridView(this);
        grid.setNumColumns(GridZoom.columns(this, "picker_cols", 4));
        grid.setHorizontalSpacing(dp(2));
        grid.setVerticalSpacing(dp(2));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        adapter = new Adapter();
        grid.setAdapter(adapter);
        GridZoom.attach(grid, "picker_cols", () -> { cache.evictAll(); adapter.notifyDataSetChanged(); });
        grid.setOnItemLongClickListener((p, v, pos, id) -> {
            Media.Item it = items.get(pos);
            List<String> to = History.receivers(this, it.id);
            String cap = it.name + (it.video ? "　▶ " + Media.duration(it.duration) : "")
                    + "\n" + (to.isEmpty() ? "還沒傳給任何人" : "已傳給：" + String.join("、", to));
            GridZoom.preview(this, pool,
                    () -> getContentResolver().loadThumbnail(it.uri(), new Size(1080, 1080), null),
                    cap, "用相簿開啟", () -> {
                        android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_VIEW);
                        i.setDataAndType(it.uri(), it.video ? "video/*" : "image/*");
                        i.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        try { startActivity(i); } catch (Exception ignored) { }
                    });
            return true;
        });
        grid.setOnItemClickListener((p, v, pos, id) -> {
            long pid = ids.get(pos);
            if (!chosen.remove(pid)) chosen.add(pid);
            update();
            bindCheck(v, chosen.contains(pid));
        });
        root.addView(grid, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        Bars.fit(root);

        if (android.os.Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(android.Manifest.permission.READ_MEDIA_VIDEO)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.READ_MEDIA_VIDEO}, 1);
        }
        loadIds();
        update();
    }

    @Override
    protected void onDestroy() {
        pool.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (checkSelfPermission(android.Manifest.permission.READ_MEDIA_VIDEO)
                == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            ids.clear();
            items.clear();
            loadIds();            // now includes videos
            adapter.notifyDataSetChanged();
            update();
        } else {
            android.widget.Toast.makeText(this,
                    "沒有允許「影片」權限，所以只會列出照片。可到 設定 → 權限 →「照片和影片」改成全部允許。",
                    android.widget.Toast.LENGTH_LONG).show();
        }
    }

    private void loadIds() {
        for (Media.Item it : Media.all(this, true, true)) {   // photos + videos, newest first
            ids.add(it.id);
            items.add(it);
        }
        chosen.retainAll(new LinkedHashSet<>(ids));
    }

    private void update() {
        countText.setText("已選 " + chosen.size() + " 張（對方只看得到這些）\n📍有位置　⚠無位置　已傳＝誰收過\n兩指縮放可調整大小，長按照片可放大預覽");
        doneBtn.setText(chosen.isEmpty() ? "完成" : "分享 " + chosen.size() + " 張");
    }

    private void bindCheck(View cell, boolean on) {
        TextView ck = cell.findViewWithTag("ck");
        ImageView img = cell.findViewWithTag("img");
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setStroke(dp(2), Color.WHITE);
        d.setColor(on ? C_ACC : 0x55000000);
        ck.setBackground(d);
        ck.setText(on ? "✓" : "");
        img.setAlpha(on ? 0.7f : 1f);
    }

    private class Adapter extends BaseAdapter {
        @Override public int getCount() { return ids.size(); }
        @Override public Object getItem(int i) { return ids.get(i); }
        @Override public long getItemId(int i) { return ids.get(i); }

        @Override
        public View getView(int pos, View cell, ViewGroup parent) {
            if (cell == null) {
                FrameLayout f = new SquareFrame(PickerActivity.this);
                ImageView img = new ImageView(PickerActivity.this);
                img.setTag("img");
                img.setScaleType(ImageView.ScaleType.CENTER_CROP);
                img.setBackgroundColor(0xFFDDE1EA);
                f.addView(img, new FrameLayout.LayoutParams(-1, -1));
                TextView ck = new TextView(PickerActivity.this);
                ck.setTag("ck");
                ck.setGravity(Gravity.CENTER);
                ck.setTextColor(Color.WHITE);
                ck.setTypeface(Typeface.DEFAULT_BOLD);
                FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.TOP | Gravity.END);
                lp.setMargins(0, dp(5), dp(5), 0);
                f.addView(ck, lp);
                f.addView(badge("gps"), badgeLp(Gravity.BOTTOM | Gravity.START));
                f.addView(badge("sent"), badgeLp(Gravity.BOTTOM | Gravity.END));
                f.addView(badge("type"), badgeLp(Gravity.TOP | Gravity.START));
                cell = f;
            }
            long id = ids.get(pos);
            Media.Item item = items.get(pos);
            ImageView img = cell.findViewWithTag("img");
            img.setTag(R_ID, id);
            Bitmap bm = cache.get(id);
            img.setImageBitmap(bm);
            if (bm == null) {
                pool.execute(() -> {
                    try {
                        int px = GridZoom.thumbPx(PickerActivity.this, grid.getNumColumns());
                        Bitmap b = getContentResolver().loadThumbnail(item.uri(), new Size(px, px), null);
                        cache.put(id, b);
                        ui.post(() -> {
                            Object tag = img.getTag(R_ID);
                            if (tag != null && (long) tag == id) img.setImageBitmap(b);
                        });
                    } catch (Exception ignored) { }
                });
            }
            bindCheck(cell, chosen.contains(id));
            bindBadges(cell, item);
            return cell;
        }
    }

    private static final int R_ID = 0x7f0f0001;
    private static final int R_GPS = 0x7f0f0002;

    private TextView badge(String tag) {
        TextView t = new TextView(this);
        t.setTag(tag);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        t.setTextColor(Color.WHITE);
        t.setPadding(dp(4), 0, dp(4), 0);
        GradientDrawable d = new GradientDrawable();
        d.setColor(0x99000000);
        d.setCornerRadius(dp(5));
        t.setBackground(d);
        return t;
    }

    private FrameLayout.LayoutParams badgeLp(int gravity) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, gravity);
        lp.setMargins(dp(3), dp(3), dp(3), dp(3));
        return lp;
    }

    private void bindBadges(View cell, Media.Item item) {
        long id = item.id;
        String mime = item.mime;
        TextView type = cell.findViewWithTag("type");
        String label = item.video ? "▶ " + Media.duration(item.duration)
                : mime == null ? "" : mime.contains("heic") || mime.contains("heif") ? "HEIC"
                : mime.contains("png") ? "PNG" : mime.contains("webp") ? "WEBP"
                : mime.contains("gif") ? "GIF" : mime.contains("dng") ? "RAW" : "";
        type.setText(label);
        type.setVisibility(label.isEmpty() ? View.GONE : View.VISIBLE);

        TextView sent = cell.findViewWithTag("sent");
        List<String> to = History.receivers(this, id);
        sent.setText(to.isEmpty() ? "" : to.size() == 1 ? "已傳：" + shortName(to.get(0)) : "已傳 " + to.size() + " 人");
        sent.setVisibility(to.isEmpty() ? View.GONE : View.VISIBLE);

        TextView g = cell.findViewWithTag("gps");
        g.setTag(R_GPS, id);
        Integer st = gpsState.get(id);
        showGps(g, st);
        if (st == null) {
            pool.execute(() -> {
                int v = Media.location(PickerActivity.this, item);
                gpsState.put(id, v);
                ui.post(() -> {
                    Object tag = g.getTag(R_GPS);
                    if (tag != null && (long) tag == id) showGps(g, v);
                });
            });
        }
    }

    private static String shortName(String n) {
        return n.length() > 9 ? n.substring(0, 9) + "…" : n;
    }

    private void showGps(TextView g, Integer st) {
        if (st == null) { g.setVisibility(View.GONE); return; }
        g.setVisibility(View.VISIBLE);
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(5));
        if (st == 1) { g.setText("📍"); d.setColor(0x99000000); }
        else if (st == 0) { g.setText("⚠無位置"); d.setColor(0xD9B42318); }
        else { g.setText("?"); d.setColor(0x99000000); }
        g.setBackground(d);
    }

    private static class SquareFrame extends FrameLayout {
        SquareFrame(android.content.Context c) { super(c); }
        @Override
        protected void onMeasure(int w, int h) { super.onMeasure(w, w); }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
