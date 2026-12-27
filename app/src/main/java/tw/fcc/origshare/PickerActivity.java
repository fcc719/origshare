package tw.fcc.origshare;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.ExifInterface;
import android.net.Uri;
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
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.InputStream;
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
 *  - choose which folders to include (default: the camera folder only)
 *  - "含GPS" switch (default ON): show only items that carry a location
 *  - tap a date header to select / deselect that whole day (tri-state indicator)
 *  - +/- buttons set the thumbnail size (level 1..7; 7 = one per row, full width; default 4)
 * Reads MediaStore directly (not the system picker, which strips GPS).
 */
public class PickerActivity extends Activity {

    private static final int C_ACC = 0xFF2F5BD3, C_GREY = 0xFFAAB0BD;
    private static final int TYPE_HEADER = 0, TYPE_CELL = 1;
    private static final int MIN_LEVEL = 1, MAX_LEVEL = 7, DEF_LEVEL = 4;

    private final List<Media.Item> all = new ArrayList<>();
    private final List<Row> rows = new ArrayList<>();
    private final Map<String, List<Long>> shownByDay = new LinkedHashMap<>();
    private final Set<Long> chosen = new LinkedHashSet<>();
    private final Set<String> folders = new LinkedHashSet<>();          // folders to include
    private final Map<String, Integer> folderCounts = new LinkedHashMap<>();

    private final ExecutorService thumbPool = Executors.newFixedThreadPool(3);
    private final ExecutorService scanPool = Executors.newFixedThreadPool(4);
    private final Handler ui = new Handler(Looper.getMainLooper());
    private LruCache<Long, Bitmap> cache;

    private boolean gpsOnly = true;       // "含GPS" default ON
    private int level = DEF_LEVEL;
    private boolean scanning = false;
    private final AtomicInteger scanned = new AtomicInteger();

    private TextView countText, levelText, foldersBtn;
    private Button doneBtn, gpsBtn;
    private RecyclerView rv;
    private GridLayoutManager glm;
    private Adapter adapter;

    private final SimpleDateFormat dayKeyFmt = new SimpleDateFormat("yyyyMMdd", Locale.US);
    private final SimpleDateFormat dayLabelFmt = new SimpleDateFormat("yyyy/MM/dd（E）", Locale.TAIWAN);

    static final class Row {
        final boolean header;
        final String key, label;
        final Media.Item item;
        Row(String key, String label) { header = true; this.key = key; this.label = label; item = null; }
        Row(Media.Item it, String key) { header = false; this.key = key; label = null; item = it; }
    }

    private int columns() { return 8 - level; }   // level 1 -> 7 cols, level 7 -> 1 col

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        GpsCache.load(this);
        SharedPreferences p = getSharedPreferences("ui", MODE_PRIVATE);
        level = Math.max(MIN_LEVEL, Math.min(MAX_LEVEL, p.getInt("picker_level", DEF_LEVEL)));
        gpsOnly = p.getBoolean("picker_gps_only", true);

        int maxKb = (int) (Runtime.getRuntime().maxMemory() / 1024 / 6);
        cache = new LruCache<Long, Bitmap>(maxKb) {
            @Override protected int sizeOf(Long k, Bitmap v) { return v.getByteCount() / 1024; }
        };

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);
        root.addView(buildTopBar());
        root.addView(buildControls());

        countText = new TextView(this);
        countText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        countText.setTextColor(0xFF6B7080);
        countText.setPadding(dp(16), 0, dp(16), dp(6));
        root.addView(countText);

        rv = new RecyclerView(this);
        glm = new GridLayoutManager(this, columns());
        glm.setSpanSizeLookup(new GridLayoutManager.SpanSizeLookup() {
            @Override public int getSpanSize(int pos) {
                return pos < rows.size() && rows.get(pos).header ? glm.getSpanCount() : 1;
            }
        });
        rv.setLayoutManager(glm);
        adapter = new Adapter();
        rv.setAdapter(adapter);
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
        loadAll();
    }

    // ---------- top UI ----------

    private View buildTopBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(16), dp(12), dp(10), dp(6));
        TextView t = new TextView(this);
        t.setText("選擇照片／影片");
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(0xFF1B1D24);
        bar.addView(t, new LinearLayout.LayoutParams(0, -2, 1));

        TextView clear = new TextView(this);
        clear.setText("清除");
        clear.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        clear.setTextColor(C_ACC);
        clear.setPadding(dp(10), dp(8), dp(12), dp(8));
        clear.setOnClickListener(v -> { chosen.clear(); adapter.notifyDataSetChanged(); updateCount(); });
        bar.addView(clear);

        doneBtn = new Button(this);
        doneBtn.setAllCaps(false);
        doneBtn.setTextColor(Color.WHITE);
        doneBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        GradientDrawable d = new GradientDrawable();
        d.setColor(C_ACC);
        d.setCornerRadius(dp(22));
        doneBtn.setBackground(d);
        doneBtn.setMinWidth(dp(96));
        doneBtn.setPadding(dp(14), 0, dp(14), 0);
        doneBtn.setOnClickListener(v -> { ShareState.set(new ArrayList<>(chosen)); finish(); });
        bar.addView(doneBtn);
        return bar;
    }

    private View buildControls() {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), 0, dp(10), dp(6));

        foldersBtn = chip("資料夾", v -> folderDialog());
        row.addView(foldersBtn);

        gpsBtn = new Button(this);
        gpsBtn.setAllCaps(false);
        gpsBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        gpsBtn.setPadding(dp(12), 0, dp(12), 0);
        gpsBtn.setMinHeight(dp(34));
        gpsBtn.setMinimumHeight(dp(34));
        gpsBtn.setOnClickListener(v -> {
            gpsOnly = !gpsOnly;
            getSharedPreferences("ui", MODE_PRIVATE).edit().putBoolean("picker_gps_only", gpsOnly).apply();
            if (gpsOnly) startScan();
            styleGps();
            rebuild();
        });
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(-2, -2);
        glp.setMargins(dp(6), 0, 0, 0);
        row.addView(gpsBtn, glp);

        row.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));  // spacer

        Button minus = sizeBtn("－", v -> setLevel(level - 1));
        levelText = new TextView(this);
        levelText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        levelText.setTextColor(0xFF1B1D24);
        levelText.setGravity(Gravity.CENTER);
        levelText.setMinWidth(dp(58));
        Button plus = sizeBtn("＋", v -> setLevel(level + 1));
        row.addView(minus);
        row.addView(levelText);
        row.addView(plus);

        styleGps();
        updateLevelText();
        return row;
    }

    private TextView chip(String s, View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        t.setTextColor(0xFF1B1D24);
        t.setPadding(dp(12), dp(7), dp(12), dp(7));
        GradientDrawable d = new GradientDrawable();
        d.setColor(0xFFEEF1F8);
        d.setCornerRadius(dp(16));
        t.setBackground(d);
        t.setOnClickListener(l);
        return t;
    }

    private Button sizeBtn(String s, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        b.setTextColor(0xFF1B1D24);
        b.setPadding(0, 0, 0, 0);
        b.setMinWidth(dp(40));
        b.setMinimumWidth(dp(40));
        GradientDrawable d = new GradientDrawable();
        d.setColor(0xFFEEF1F8);
        d.setCornerRadius(dp(16));
        b.setBackground(d);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(36));
        lp.setMargins(dp(3), 0, dp(3), 0);
        b.setLayoutParams(lp);
        b.setOnClickListener(l);
        return b;
    }

    private void styleGps() {
        gpsBtn.setText(gpsOnly ? "含GPS ✓" : "含GPS");
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(16));
        d.setColor(gpsOnly ? C_ACC : 0xFFEEF1F8);
        gpsBtn.setBackground(d);
        gpsBtn.setTextColor(gpsOnly ? Color.WHITE : 0xFF1B1D24);
    }

    private void setLevel(int lv) {
        lv = Math.max(MIN_LEVEL, Math.min(MAX_LEVEL, lv));
        if (lv == level) return;
        level = lv;
        getSharedPreferences("ui", MODE_PRIVATE).edit().putInt("picker_level", level).apply();
        glm.setSpanCount(columns());
        glm.getSpanSizeLookup().invalidateSpanIndexCache();
        cache.evictAll();           // reload thumbnails at the new resolution
        adapter.notifyDataSetChanged();
        updateLevelText();
    }

    private void updateLevelText() {
        levelText.setText("第 " + level + " 級");
    }

    // ---------- folders ----------

    private boolean isCamera(String folder) {
        String f = folder == null ? "" : folder.replace('\\', '/');
        return f.startsWith("DCIM/Camera");
    }

    private void folderDialog() {
        if (folderCounts.isEmpty()) { Toast.makeText(this, "還沒載入資料夾", Toast.LENGTH_SHORT).show(); return; }
        List<String> keys = new ArrayList<>(folderCounts.keySet());
        String[] labels = new String[keys.size()];
        boolean[] checked = new boolean[keys.size()];
        for (int i = 0; i < keys.size(); i++) {
            String k = keys.get(i);
            labels[i] = folderLabel(k) + "（" + folderCounts.get(k) + "）";
            checked[i] = folders.contains(k);
        }
        new AlertDialog.Builder(this)
                .setTitle("要顯示哪些資料夾")
                .setMultiChoiceItems(labels, checked, (d, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton("確定", (d, w) -> {
                    folders.clear();
                    for (int i = 0; i < keys.size(); i++) if (checked[i]) folders.add(keys.get(i));
                    saveFolders();
                    chosen.clear();
                    if (gpsOnly) startScan();
                    updateFoldersBtn();
                    rebuild();
                })
                .setNeutralButton("只看相機", (d, w) -> {
                    folders.clear();
                    for (String k : keys) if (isCamera(k)) folders.add(k);
                    saveFolders();
                    chosen.clear();
                    updateFoldersBtn();
                    rebuild();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private String folderLabel(String path) {
        if (path == null || path.isEmpty()) return "（根目錄）";
        String f = path.replace('\\', '/');
        if (f.endsWith("/")) f = f.substring(0, f.length() - 1);
        int slash = f.lastIndexOf('/');
        String leaf = slash >= 0 ? f.substring(slash + 1) : f;
        return leaf.isEmpty() ? f : leaf;
    }

    private void updateFoldersBtn() {
        foldersBtn.setText("資料夾（" + folders.size() + "）");
    }

    private void saveFolders() {
        getSharedPreferences("ui", MODE_PRIVATE).edit()
                .putStringSet("picker_folders", new LinkedHashSet<>(folders))
                .putBoolean("picker_folders_set", true).apply();
    }

    // ---------- data ----------

    private void loadAll() {
        all.clear();
        folderCounts.clear();
        for (Media.Item it : Media.all(this, true, true)) {
            all.add(it);
            String f = it.folder == null ? "" : it.folder;
            folderCounts.merge(f, 1, Integer::sum);
        }
        // default folder selection: camera only (first run)
        SharedPreferences p = getSharedPreferences("ui", MODE_PRIVATE);
        folders.clear();
        if (p.getBoolean("picker_folders_set", false)) {
            Set<String> saved = p.getStringSet("picker_folders", null);
            if (saved != null) for (String k : saved) if (folderCounts.containsKey(k)) folders.add(k);
        }
        if (folders.isEmpty()) {
            for (String k : folderCounts.keySet()) if (isCamera(k)) folders.add(k);
            if (folders.isEmpty()) folders.addAll(folderCounts.keySet());   // no camera folder: show all
        }
        updateFoldersBtn();
        chosen.retainAll(idSet());
        if (gpsOnly) startScan();
        rebuild();
    }

    private Set<Long> idSet() {
        Set<Long> s = new LinkedHashSet<>();
        for (Media.Item it : all) s.add(it.id);
        return s;
    }

    private void startScan() {
        if (scanning) return;
        List<Media.Item> todo = new ArrayList<>();
        for (Media.Item it : all) if (inFolders(it) && GpsCache.get(it.id) == null) todo.add(it);
        if (todo.isEmpty()) return;
        scanning = true;
        scanned.set(0);
        final int total = todo.size();
        for (Media.Item it : todo) scanPool.execute(() -> { GpsCache.resolve(this, it); scanned.incrementAndGet(); });
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                rebuild();
                if (scanned.get() < total) ui.postDelayed(this, 500);
                else { scanning = false; GpsCache.save(PickerActivity.this); rebuild(); }
            }
        }, 500);
    }

    private boolean inFolders(Media.Item it) {
        return folders.contains(it.folder == null ? "" : it.folder);
    }

    private boolean shown(Media.Item it) {
        if (!inFolders(it)) return false;
        if (!gpsOnly) return true;
        Integer g = GpsCache.get(it.id);
        return g != null && g == 1;
    }

    private void rebuild() {
        rows.clear();
        shownByDay.clear();
        String curKey = null;
        for (Media.Item it : all) {
            if (!shown(it)) continue;
            long when = it.taken > 0 ? it.taken : it.added;
            String key = dayKeyFmt.format(new Date(when));
            if (!key.equals(curKey)) {
                curKey = key;
                rows.add(new Row(key, dayLabelFmt.format(new Date(when))));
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
        String s = "已選 " + chosen.size() + " / 顯示 " + total;
        if (gpsOnly && scanning) s += "　檢查位置中…";
        countText.setText(s);
        doneBtn.setText(chosen.isEmpty() ? "完成" : "分享 " + chosen.size());
    }

    /** 0 none, 1 some, 2 all. */
    private int dayState(String key) {
        List<Long> ids = shownByDay.get(key);
        if (ids == null || ids.isEmpty()) return 0;
        int c = 0;
        for (long id : ids) if (chosen.contains(id)) c++;
        return c == 0 ? 0 : c == ids.size() ? 2 : 1;
    }

    private void toggleDay(String key) {
        List<Long> ids = shownByDay.get(key);
        if (ids == null) return;
        if (dayState(key) == 2) chosen.removeAll(ids);   // all -> none
        else chosen.addAll(ids);                          // none/partial -> all
        adapter.notifyDataSetChanged();
        updateCount();
    }

    // ---------- thumbnails (decoded at the right resolution so bigger cells look sharp) ----------

    private int thumbPx() {
        int w = getResources().getDisplayMetrics().widthPixels;
        return Math.max(160, Math.min(w, w / columns()));
    }

    private Bitmap loadThumb(Media.Item it, int px) {
        if (it.video) {
            try { return getContentResolver().loadThumbnail(it.uri(), new Size(px, px), null); }
            catch (Exception e) { return null; }
        }
        try {
            BitmapFactory.Options bo = new BitmapFactory.Options();
            bo.inJustDecodeBounds = true;
            try (InputStream in = getContentResolver().openInputStream(it.uri())) {
                BitmapFactory.decodeStream(in, null, bo);
            }
            int longer = Math.max(bo.outWidth, bo.outHeight), sample = 1;
            while (longer / sample > px * 1.4) sample *= 2;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            Bitmap bm;
            try (InputStream in = getContentResolver().openInputStream(it.uri())) {
                bm = BitmapFactory.decodeStream(in, null, o);
            }
            if (bm == null) return null;
            int rot = 0;
            try (InputStream in = getContentResolver().openInputStream(it.uri())) {
                int or = new ExifInterface(in).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1);
                rot = or == 6 ? 90 : or == 3 ? 180 : or == 8 ? 270 : 0;
            } catch (Exception ignored) { }
            if (rot != 0) {
                Matrix m = new Matrix();
                m.postRotate(rot);
                bm = Bitmap.createBitmap(bm, 0, 0, bm.getWidth(), bm.getHeight(), m, true);
            }
            return bm;
        } catch (Exception e) {
            try { return getContentResolver().loadThumbnail(it.uri(), new Size(px, px), null); }
            catch (Exception e2) { return null; }
        }
    }

    // ---------- adapter ----------

    private class Adapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        @Override public int getItemViewType(int pos) { return rows.get(pos).header ? TYPE_HEADER : TYPE_CELL; }
        @Override public int getItemCount() { return rows.size(); }

        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent, int type) {
            if (type == TYPE_HEADER) {
                LinearLayout h = new LinearLayout(PickerActivity.this);
                h.setGravity(Gravity.CENTER_VERTICAL);
                h.setPadding(dp(12), dp(12), dp(12), dp(6));
                TextView date = new TextView(PickerActivity.this);
                date.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
                date.setTypeface(Typeface.DEFAULT_BOLD);
                date.setTextColor(0xFF1B1D24);
                h.addView(date, new LinearLayout.LayoutParams(0, -2, 1));
                TextView sel = new TextView(PickerActivity.this);
                sel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                sel.setPadding(dp(10), dp(5), dp(10), dp(5));
                h.addView(sel);
                return new HeaderVH(h, date, sel);
            }
            SquareFrame f = new SquareFrame(PickerActivity.this);
            int pad = dp(1);
            f.setPadding(pad, pad, pad, pad);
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
            return new CellVH(f, img, ck, gps, type2, sent);
        }

        @Override
        public void onBindViewHolder(RecyclerView.ViewHolder vh, int pos) {
            Row row = rows.get(pos);
            if (vh instanceof HeaderVH) {
                HeaderVH h = (HeaderVH) vh;
                int n = shownByDay.containsKey(row.key) ? shownByDay.get(row.key).size() : 0;
                h.date.setText(row.label + "　" + n);
                int st = dayState(row.key);
                h.sel.setText("本日全選");
                GradientDrawable d = new GradientDrawable();
                d.setCornerRadius(dp(14));
                if (st == 2) { d.setColor(C_ACC); h.sel.setTextColor(Color.WHITE); h.sel.setText("✓ 本日全選"); }
                else if (st == 1) { d.setColor(C_GREY); h.sel.setTextColor(Color.WHITE); h.sel.setText("✓ 本日全選"); }
                else { d.setColor(0xFFEEF1F8); h.sel.setTextColor(C_ACC); }
                h.sel.setBackground(d);
                h.itemView.setOnClickListener(v -> toggleDay(row.key));
                return;
            }
            CellVH h = (CellVH) vh;
            Media.Item item = row.item;
            final int px = thumbPx();
            h.img.setTag(item.id);
            Bitmap bm = cache.get(item.id);
            h.img.setImageBitmap(bm);
            if (bm == null) {
                thumbPool.execute(() -> {
                    Bitmap b = loadThumb(item, px);
                    if (b == null) return;
                    cache.put(item.id, b);
                    ui.post(() -> { if (h.img.getTag() != null && item.id == (long) (Long) h.img.getTag()) h.img.setImageBitmap(b); });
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
                int hp = headerPosOf(row.key);
                if (hp >= 0) adapter.notifyItemChanged(hp);
                updateCount();
            });
            h.itemView.setOnLongClickListener(v -> {
                List<String> rec = History.receivers(PickerActivity.this, item.id);
                String cap = item.name + (item.video ? "　▶ " + Media.duration(item.duration) : "")
                        + "\n" + (rec.isEmpty() ? "還沒傳給任何人" : "已傳給：" + String.join("、", rec));
                GridZoom.preview(PickerActivity.this, thumbPool,
                        () -> loadThumb(item, 1440), cap, "用相簿開啟", () -> {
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

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
}
