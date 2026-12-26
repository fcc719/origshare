package tw.fcc.origshare;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.util.Size;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Sender-side picker, grouped by date like a gallery.
 *  - tap a date header to select/deselect that whole day
 *  - a switch "含無位置資訊" (default OFF) hides photos/videos that have no location; while OFF,
 *    "select that day" picks only located items
 * Reads MediaStore directly (not the system picker, which strips GPS).
 */
public class PickerActivity extends Activity {

    private static final int C_ACC = 0xFF2F5BD3;
    private static final int TYPE_HEADER = 0, TYPE_CELL = 1;

    private final List<Media.Item> all = new ArrayList<>();
    private final List<Row> rows = new ArrayList<>();
    private final Map<String, List<Long>> shownByDay = new LinkedHashMap<>();
    private final Set<Long> chosen = new LinkedHashSet<>();

    private final ExecutorService thumbPool = Executors.newFixedThreadPool(3);
    private final ExecutorService scanPool = Executors.newFixedThreadPool(4);
    private final Handler ui = new Handler(Looper.getMainLooper());
    private LruCache<Long, Bitmap> cache;

    private boolean includeNoLoc = false;     // default: exclude no-location
    private boolean scanning = false;
    private final AtomicInteger scanned = new AtomicInteger();

    private TextView countText;
    private Button doneBtn;
    private RecyclerView rv;
    private GridLayoutManager glm;
    private Adapter adapter;

    private final SimpleDateFormat dayKeyFmt = new SimpleDateFormat("yyyyMMdd", Locale.US);
    private final SimpleDateFormat dayLabelFmt = new SimpleDateFormat("yyyy/MM/dd（E）", Locale.TAIWAN);

    static final class Row {
        final boolean header;
        final String key, label;
        final Media.Item item;
        Row(String key, String label) { this.header = true; this.key = key; this.label = label; this.item = null; }
        Row(Media.Item it, String key) { this.header = false; this.key = key; this.label = null; this.item = it; }
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        GpsCache.load(this);
        int maxKb = (int) (Runtime.getRuntime().maxMemory() / 1024 / 8);
        cache = new LruCache<Long, Bitmap>(maxKb) {
            @Override protected int sizeOf(Long k, Bitmap v) { return v.getByteCount() / 1024; }
        };

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);

        // top bar: title + clear + done
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(16), dp(12), dp(12), dp(8));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(this);
        t.setText("選擇要分享的照片／影片");
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(0xFF1B1D24);
        titles.addView(t);
        countText = new TextView(this);
        countText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        countText.setTextColor(0xFF6B7080);
        titles.addView(countText);
        bar.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));

        Button clear = new Button(this);
        clear.setText("清除");
        clear.setAllCaps(false);
        clear.setBackgroundColor(Color.TRANSPARENT);
        clear.setOnClickListener(v -> { chosen.clear(); rebuildAndRefresh(); });
        bar.addView(clear);

        doneBtn = new Button(this);
        doneBtn.setAllCaps(false);
        doneBtn.setTextColor(Color.WHITE);
        GradientDrawable d = new GradientDrawable();
        d.setColor(C_ACC);
        d.setCornerRadius(dp(22));
        doneBtn.setBackground(d);
        doneBtn.setPadding(dp(16), 0, dp(16), 0);
        doneBtn.setOnClickListener(v -> { ShareState.set(new ArrayList<>(chosen)); finish(); });
        bar.addView(doneBtn);
        root.addView(bar);

        // location filter switch
        LinearLayout filterRow = new LinearLayout(this);
        filterRow.setGravity(Gravity.CENTER_VERTICAL);
        filterRow.setPadding(dp(16), dp(2), dp(16), dp(8));
        TextView fl = new TextView(this);
        fl.setText("含無位置資訊的照片／影片");
        fl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        fl.setTextColor(0xFF1B1D24);
        filterRow.addView(fl, new LinearLayout.LayoutParams(0, -2, 1));
        Switch sw = new Switch(this);
        sw.setChecked(includeNoLoc);
        sw.setOnCheckedChangeListener((CompoundButton bv, boolean on) -> {
            includeNoLoc = on;
            if (!on) startScan();           // need every item's status to hide the no-location ones
            rebuildAndRefresh();
        });
        filterRow.addView(sw);
        root.addView(filterRow);

        // grid
        rv = new RecyclerView(this);
        glm = new GridLayoutManager(this, GridZoom.columns(this, "picker_cols", 4));
        glm.setSpanSizeLookup(new GridLayoutManager.SpanSizeLookup() {
            @Override public int getSpanSize(int pos) {
                return pos < rows.size() && rows.get(pos).header ? glm.getSpanCount() : 1;
            }
        });
        rv.setLayoutManager(glm);
        adapter = new Adapter();
        rv.setAdapter(adapter);
        rv.setHasFixedSize(true);
        GridZoom.attachRecycler(rv, glm, "picker_cols", () -> { cache.evictAll(); adapter.notifyDataSetChanged(); });
        root.addView(rv, new LinearLayout.LayoutParams(-1, 0, 1));

        setContentView(root);
        Bars.fit(root);

        if (android.os.Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(android.Manifest.permission.READ_MEDIA_VIDEO)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.READ_MEDIA_VIDEO}, 1);
        }
        loadAll();
    }

    @Override
    protected void onDestroy() {
        thumbPool.shutdownNow();
        scanPool.shutdownNow();
        GpsCache.save(this);
        super.onDestroy();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        loadAll();   // may now include videos
    }

    // ---------- data ----------

    private void loadAll() {
        all.clear();
        all.addAll(Media.all(this, true, true));   // photos + videos, newest first
        chosen.retainAll(idSet());
        if (!includeNoLoc) startScan();
        rebuildAndRefresh();
    }

    private Set<Long> idSet() {
        Set<Long> s = new LinkedHashSet<>();
        for (Media.Item it : all) s.add(it.id);
        return s;
    }

    /** Resolve every item's location (for the filter). Reveals results as they come in. */
    private void startScan() {
        if (scanning) return;
        List<Media.Item> todo = new ArrayList<>();
        for (Media.Item it : all) if (GpsCache.get(it.id) == null) todo.add(it);
        if (todo.isEmpty()) return;
        scanning = true;
        scanned.set(0);
        final int total = todo.size();
        for (Media.Item it : todo) {
            scanPool.execute(() -> {
                GpsCache.resolve(this, it);
                scanned.incrementAndGet();
            });
        }
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                rebuildAndRefresh();
                if (scanned.get() < total) {
                    ui.postDelayed(this, 500);
                } else {
                    scanning = false;
                    GpsCache.save(PickerActivity.this);
                    rebuildAndRefresh();
                }
            }
        }, 500);
    }

    private boolean shown(Media.Item it) {
        if (includeNoLoc) return true;
        Integer g = GpsCache.get(it.id);
        return g != null && g == 1;     // unknown (still scanning) stays hidden until resolved
    }

    private void rebuildAndRefresh() {
        rows.clear();
        shownByDay.clear();
        String curKey = null;
        for (Media.Item it : all) {
            if (!shown(it)) continue;
            String key = dayKeyFmt.format(new Date(it.taken > 0 ? it.taken : it.added));
            if (!key.equals(curKey)) {
                curKey = key;
                rows.add(new Row(key, dayLabelFmt.format(new Date(it.taken > 0 ? it.taken : it.added))));
                shownByDay.put(key, new ArrayList<>());
            }
            rows.add(new Row(it, key));
            shownByDay.get(key).add(it.id);
        }
        adapter.notifyDataSetChanged();
        updateCount();
    }

    private void updateCount() {
        int total = 0;
        for (List<Long> l : shownByDay.values()) total += l.size();
        String base = "已選 " + chosen.size() + " / 顯示 " + total + " 個";
        if (!includeNoLoc) {
            base += scanning ? "（檢查位置中 " + scanned.get() + "…，只顯示有位置的）"
                    : "（只顯示有位置的；打開上方開關可顯示全部）";
        }
        base += "\n點日期可整段全選　·　兩指縮放　·　長按放大";
        countText.setText(base);
        doneBtn.setText(chosen.isEmpty() ? "完成" : "分享 " + chosen.size() + " 個");
    }

    private boolean dayAllChosen(String key) {
        List<Long> ids = shownByDay.get(key);
        if (ids == null || ids.isEmpty()) return false;
        for (long id : ids) if (!chosen.contains(id)) return false;
        return true;
    }

    private void toggleDay(String key) {
        List<Long> ids = shownByDay.get(key);
        if (ids == null) return;
        if (dayAllChosen(key)) chosen.removeAll(ids);
        else chosen.addAll(ids);
        adapter.notifyDataSetChanged();
        updateCount();
    }

    // ---------- adapter ----------

    private class Adapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        @Override public int getItemViewType(int pos) { return rows.get(pos).header ? TYPE_HEADER : TYPE_CELL; }
        @Override public int getItemCount() { return rows.size(); }

        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent, int type) {
            if (type == TYPE_HEADER) {
                LinearLayout h = new LinearLayout(PickerActivity.this);
                h.setOrientation(LinearLayout.HORIZONTAL);
                h.setGravity(Gravity.CENTER_VERTICAL);
                h.setPadding(dp(12), dp(12), dp(12), dp(6));
                TextView date = new TextView(PickerActivity.this);
                date.setId(android.R.id.text1);
                date.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
                date.setTypeface(Typeface.DEFAULT_BOLD);
                date.setTextColor(0xFF1B1D24);
                h.addView(date, new LinearLayout.LayoutParams(0, -2, 1));
                TextView sel = new TextView(PickerActivity.this);
                sel.setId(android.R.id.text2);
                sel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                sel.setPadding(dp(10), dp(4), dp(10), dp(4));
                h.addView(sel);
                return new HeaderVH(h, date, sel);
            }
            SquareFrame f = new SquareFrame(PickerActivity.this);
            ImageView img = new ImageView(PickerActivity.this);
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            img.setBackgroundColor(0xFFDDE1EA);
            f.addView(img, new FrameLayout.LayoutParams(-1, -1));
            TextView ck = new TextView(PickerActivity.this);
            ck.setGravity(Gravity.CENTER);
            ck.setTextColor(Color.WHITE);
            ck.setTypeface(Typeface.DEFAULT_BOLD);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.TOP | Gravity.END);
            lp.setMargins(0, dp(5), dp(5), 0);
            f.addView(ck, lp);
            TextView gps = badge(), type2 = badge(), sent = badge();
            f.addView(gps, badgeLp(Gravity.BOTTOM | Gravity.START));
            f.addView(sent, badgeLp(Gravity.BOTTOM | Gravity.END));
            f.addView(type2, badgeLp(Gravity.TOP | Gravity.START));
            int pad = dp(1);
            f.setPadding(pad, pad, pad, pad);
            return new CellVH(f, img, ck, gps, type2, sent);
        }

        @Override
        public void onBindViewHolder(RecyclerView.ViewHolder vh, int pos) {
            Row row = rows.get(pos);
            if (vh instanceof HeaderVH) {
                HeaderVH h = (HeaderVH) vh;
                int n = shownByDay.containsKey(row.key) ? shownByDay.get(row.key).size() : 0;
                h.date.setText(row.label + "　" + n + " 個");
                boolean allSel = dayAllChosen(row.key);
                h.sel.setText(allSel ? "✓ 已全選" : "全選當日");
                GradientDrawable d = new GradientDrawable();
                d.setCornerRadius(dp(14));
                d.setColor(allSel ? C_ACC : 0xFFEEF1F8);
                h.sel.setBackground(d);
                h.sel.setTextColor(allSel ? Color.WHITE : C_ACC);
                h.itemView.setOnClickListener(v -> toggleDay(row.key));
                return;
            }
            CellVH h = (CellVH) vh;
            Media.Item item = row.item;
            h.img.setTag(item.id);
            Bitmap bm = cache.get(item.id);
            h.img.setImageBitmap(bm);
            if (bm == null) {
                thumbPool.execute(() -> {
                    try {
                        int px = GridZoom.thumbPx(PickerActivity.this, glm.getSpanCount());
                        Bitmap b = getContentResolver().loadThumbnail(item.uri(), new Size(px, px), null);
                        cache.put(item.id, b);
                        ui.post(() -> { if (item.id == (long) (Long) h.img.getTag()) h.img.setImageBitmap(b); });
                    } catch (Exception ignored) { }
                });
            }
            boolean on = chosen.contains(item.id);
            GradientDrawable cd = new GradientDrawable();
            cd.setShape(GradientDrawable.OVAL);
            cd.setStroke(dp(2), Color.WHITE);
            cd.setColor(on ? C_ACC : 0x55000000);
            h.ck.setBackground(cd);
            h.ck.setText(on ? "✓" : "");
            h.img.setAlpha(on ? 0.7f : 1f);

            // badges
            String label = item.video ? "▶ " + Media.duration(item.duration)
                    : item.mime == null ? "" : item.mime.contains("heic") || item.mime.contains("heif") ? "HEIC"
                    : item.mime.contains("png") ? "PNG" : item.mime.contains("webp") ? "WEBP"
                    : item.mime.contains("dng") ? "RAW" : "";
            setBadge(h.type, label, 0x99000000);

            List<String> to = History.receivers(PickerActivity.this, item.id);
            setBadge(h.sent, to.isEmpty() ? null : to.size() == 1 ? "已傳" : "已傳" + to.size(), 0x99000000);

            Integer g = GpsCache.get(item.id);
            if (g == null) h.gps.setVisibility(View.GONE);
            else if (g == 1) setBadge(h.gps, "📍", 0x99000000);
            else setBadge(h.gps, "⚠無位置", 0xD9B42318);

            h.itemView.setOnClickListener(v -> {
                if (!chosen.remove(item.id)) chosen.add(item.id);
                adapter.notifyItemChanged(vh.getBindingAdapterPosition());
                // the day header's "all selected" state may change
                int hp = headerPosOf(row.key);
                if (hp >= 0) adapter.notifyItemChanged(hp);
                updateCount();
            });
            h.itemView.setOnLongClickListener(v -> {
                List<String> rec = History.receivers(PickerActivity.this, item.id);
                String cap = item.name + (item.video ? "　▶ " + Media.duration(item.duration) : "")
                        + "\n" + (rec.isEmpty() ? "還沒傳給任何人" : "已傳給：" + String.join("、", rec));
                GridZoom.preview(PickerActivity.this, thumbPool,
                        () -> getContentResolver().loadThumbnail(item.uri(), new Size(1080, 1080), null),
                        cap, "用相簿開啟", () -> {
                            Intent i = new Intent(Intent.ACTION_VIEW);
                            i.setDataAndType(item.uri(), item.video ? "video/*" : "image/*");
                            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                            try { startActivity(i); } catch (Exception ignored) { }
                        });
                return true;
            });
        }
    }

    private int headerPosOf(String key) {
        for (int i = 0; i < rows.size(); i++) if (rows.get(i).header && rows.get(i).key.equals(key)) return i;
        return -1;
    }

    private static class HeaderVH extends RecyclerView.ViewHolder {
        final TextView date, sel;
        HeaderVH(View v, TextView date, TextView sel) { super(v); this.date = date; this.sel = sel; }
    }

    private static class CellVH extends RecyclerView.ViewHolder {
        final ImageView img; final TextView ck, gps, type, sent;
        CellVH(View v, ImageView img, TextView ck, TextView gps, TextView type, TextView sent) {
            super(v); this.img = img; this.ck = ck; this.gps = gps; this.type = type; this.sent = sent;
        }
    }

    // ---------- badge helpers ----------

    private TextView badge() {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        t.setTextColor(Color.WHITE);
        t.setPadding(dp(4), 0, dp(4), 0);
        return t;
    }

    private void setBadge(TextView t, String s, int bg) {
        if (s == null || s.isEmpty()) { t.setVisibility(View.GONE); return; }
        t.setVisibility(View.VISIBLE);
        t.setText(s);
        GradientDrawable d = new GradientDrawable();
        d.setColor(bg);
        d.setCornerRadius(dp(5));
        t.setBackground(d);
    }

    private FrameLayout.LayoutParams badgeLp(int gravity) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, gravity);
        lp.setMargins(dp(3), dp(3), dp(3), dp(3));
        return lp;
    }

    private static class SquareFrame extends FrameLayout {
        SquareFrame(android.content.Context c) { super(c); }
        @Override protected void onMeasure(int w, int h) { super.onMeasure(w, w); }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
