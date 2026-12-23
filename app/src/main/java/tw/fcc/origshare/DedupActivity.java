package tw.fcc.origshare;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.LruCache;
import android.util.Size;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Find duplicates, suggest one keeper per group, move the rest to the system trash. */
public class DedupActivity extends Activity {

    private static final int REQ_PERM = 1, REQ_TRASH = 2;
    private static final int C_ACC = 0xFF2F5BD3, C_OK = 0xFF1E7F4E, C_BAD = 0xFFB42318, C_WARN = 0xFFB54708;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService work = Executors.newSingleThreadExecutor();
    private final ExecutorService thumbsPool = Executors.newFixedThreadPool(3);
    private LruCache<Long, Bitmap> thumbs;

    private List<Dedup.Group> dupGroups = new ArrayList<>(), simGroups = new ArrayList<>();
    private boolean showingSimilar = false, scanning = false, simDone = false;
    private volatile boolean cancel = false;
    private final Set<Long> marked = new HashSet<>();
    private List<Uri> pendingTrash = new ArrayList<>();

    private TextView status;
    private Button scanBtn, tabDup, tabSim, trashBtn;
    private ListView list;
    private GroupAdapter adapter;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        int maxKb = (int) (Runtime.getRuntime().maxMemory() / 1024 / 8);
        thumbs = new LruCache<Long, Bitmap>(maxKb) {
            @Override protected int sizeOf(Long k, Bitmap v) { return v.getByteCount() / 1024; }
        };
        buildUi();
        ensurePermissions();
    }

    @Override
    protected void onDestroy() {
        cancel = true;
        work.shutdownNow();
        thumbsPool.shutdownNow();
        super.onDestroy();
    }

    // ---------- permissions ----------

    private boolean hasAll() {
        boolean media = Build.VERSION.SDK_INT >= 33
                ? granted(Manifest.permission.READ_MEDIA_IMAGES) && granted(Manifest.permission.READ_MEDIA_VIDEO)
                : granted(Manifest.permission.READ_EXTERNAL_STORAGE);
        return media && granted(Manifest.permission.ACCESS_MEDIA_LOCATION);
    }

    private boolean granted(String p) {
        return checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED;
    }

    private void ensurePermissions() {
        if (hasAll()) { status.setText("按「開始掃描」找出重複的照片和影片。"); return; }
        String[] p = Build.VERSION.SDK_INT >= 33
                ? new String[]{Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.ACCESS_MEDIA_LOCATION}
                : new String[]{Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.ACCESS_MEDIA_LOCATION};
        requestPermissions(p, REQ_PERM);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (hasAll()) {
            status.setText("按「開始掃描」找出重複的照片和影片。");
        } else {
            status.setText("需要「全部照片和影片」與「照片位置」權限才能找重複（位置用來判斷保留哪一張）。");
            status.setTextColor(C_BAD);
            new AlertDialog.Builder(this)
                    .setTitle("需要權限")
                    .setMessage("請到 權限 →「照片和影片」選「全部允許」，並允許「媒體位置」。")
                    .setPositiveButton("去設定", (d, w) -> startActivity(new Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", getPackageName(), null))))
                    .setNegativeButton("關閉", null).show();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!scanning && dupGroups.isEmpty() && hasAll()) {
            status.setTextColor(0xFF3A3F4B);
            status.setText("按「開始掃描」找出重複的照片和影片。");
        }
    }

    // ---------- UI ----------

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFFF6F7FB);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.VERTICAL);
        head.setPadding(dp(16), dp(12), dp(16), dp(8));
        head.setBackgroundColor(Color.WHITE);
        head.addView(text("整理重複照片", 21, true, 0xFF1B1D24));
        head.addView(text("① 完全相同　② 畫面相同、只差拍攝資訊（例如一份有位置、一份沒有）\n"
                + "③ 看起來相似（連拍、壓縮過的副本）——只列出，不預設勾選", 13, false, 0xFF6B7080));
        status = text("", 14, false, 0xFF3A3F4B);
        status.setPadding(0, dp(8), 0, 0);
        head.addView(status);

        LinearLayout row = new LinearLayout(this);
        row.setPadding(0, dp(8), 0, 0);
        scanBtn = button("開始掃描", true);
        scanBtn.setOnClickListener(v -> {
            if (scanning) { cancel = true; return; }
            if (!hasAll()) { ensurePermissions(); return; }
            scanDuplicates();
        });
        row.addView(scanBtn);
        tabDup = button("重複", false);
        tabDup.setOnClickListener(v -> { showingSimilar = false; refreshList(); });
        tabSim = button("相似", false);
        tabSim.setOnClickListener(v -> {
            showingSimilar = true;
            if (!simDone && !scanning) scanSimilar(); else refreshList();
        });
        row.addView(tabDup);
        row.addView(tabSim);
        tabDup.setVisibility(View.GONE);
        tabSim.setVisibility(View.GONE);
        head.addView(row);
        root.addView(head);

        list = new ListView(this);
        list.setDividerHeight(dp(10));
        list.setDivider(new android.graphics.drawable.ColorDrawable(0xFFF6F7FB));
        adapter = new GroupAdapter();
        list.setAdapter(adapter);
        root.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setPadding(dp(14), dp(8), dp(14), dp(12));
        bottom.setBackgroundColor(Color.WHITE);
        bottom.addView(text("⭐＝建議保留（有位置 > 在 DCIM/Camera > 資訊較多 > 最早）。點照片可勾選／取消，長按可放大看。"
                + "刪除會移到系統垃圾桶，30 天內可救回。", 12, false, 0xFF6B7080));
        trashBtn = button("移到垃圾桶", true);
        trashBtn.setOnClickListener(v -> confirmTrash());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(6);
        bottom.addView(trashBtn, lp);
        root.addView(bottom);

        setContentView(root);
        Bars.fit(root);
        updateButtons();
    }

    private void updateButtons() {
        scanBtn.setText(scanning ? "停止" : dupGroups.isEmpty() ? "開始掃描" : "重新掃描");
        boolean have = !dupGroups.isEmpty() || simDone;
        tabDup.setVisibility(have ? View.VISIBLE : View.GONE);
        tabSim.setVisibility(have ? View.VISIBLE : View.GONE);
        tabDup.setText("重複（" + dupGroups.size() + " 組）");
        tabSim.setText(simDone ? "相似（" + simGroups.size() + " 組）" : "找相似照片");
        styleTab(tabDup, !showingSimilar);
        styleTab(tabSim, showingSimilar);
        trashBtn.setEnabled(!scanning && !marked.isEmpty());
        trashBtn.setAlpha(trashBtn.isEnabled() ? 1f : 0.45f);
        trashBtn.setText("移到垃圾桶（" + marked.size() + " 個）");
    }

    private void styleTab(Button b, boolean on) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(on ? 0xFF1B1D24 : 0xFFE7EBF7);
        d.setCornerRadius(dp(20));
        b.setBackground(d);
        b.setTextColor(on ? Color.WHITE : 0xFF1B1D24);
    }

    private void refreshList() {
        adapter.notifyDataSetChanged();
        updateButtons();
    }

    private List<Dedup.Group> current() {
        return showingSimilar ? simGroups : dupGroups;
    }

    // ---------- scanning ----------

    private Dedup.Progress progress() {
        return new Dedup.Progress() {
            long last = 0;
            @Override public void at(String stage, int done, int total) {
                long now = System.currentTimeMillis();
                if (now - last < 300) return;
                last = now;
                ui.post(() -> status.setText(stage + "　" + done + " / " + total));
            }
            @Override public boolean cancelled() { return cancel; }
        };
    }

    private void scanDuplicates() {
        scanning = true;
        cancel = false;
        showingSimilar = false;
        simDone = false;
        simGroups = new ArrayList<>();
        marked.clear();
        status.setTextColor(0xFF3A3F4B);
        updateButtons();
        work.execute(() -> {
            List<Dedup.Group> gs = Dedup.findDuplicates(this, progress());
            ui.post(() -> {
                scanning = false;
                if (cancel) { status.setText("已停止。"); updateButtons(); return; }
                dupGroups = gs;
                int extra = 0;
                for (Dedup.Group g : gs) for (Dedup.Entry e : g.members) if (e != g.keep) { marked.add(e.item.id); extra++; }
                status.setTextColor(gs.isEmpty() ? C_OK : 0xFF3A3F4B);
                status.setText(gs.isEmpty() ? "✅ 沒有找到重複的照片或影片。"
                        : "找到 " + gs.size() + " 組重複，共 " + extra + " 個多餘的檔案已預設勾選。請檢查後再刪除。");
                refreshList();
            });
        });
    }

    private void scanSimilar() {
        scanning = true;
        cancel = false;
        updateButtons();
        work.execute(() -> {
            List<Dedup.Group> gs = Dedup.findSimilar(this, dupGroups, progress());
            ui.post(() -> {
                scanning = false;
                if (cancel) { status.setText("已停止。"); updateButtons(); return; }
                simGroups = gs;
                simDone = true;
                status.setText(gs.isEmpty() ? "沒有找到相似的照片。"
                        : "找到 " + gs.size() + " 組相似照片。⚠ 相似不等於重複（例如連拍），所以沒有預設勾選，請自己挑。");
                refreshList();
            });
        });
    }

    // ---------- trash ----------

    private void confirmTrash() {
        // Never allow a whole group to go: keep at least one of every group.
        for (List<Dedup.Group> gs : java.util.Arrays.asList(dupGroups, simGroups)) {
            for (Dedup.Group g : gs) {
                boolean all = true;
                for (Dedup.Entry e : g.members) all &= marked.contains(e.item.id);
                if (all) {
                    new AlertDialog.Builder(this).setTitle("每組至少要留一張")
                            .setMessage("有一組的照片全部被勾選了（" + g.members.get(0).item.name + " 那組）。請至少取消勾選一張。")
                            .setPositiveButton("好", null).show();
                    return;
                }
            }
        }
        List<Uri> uris = new ArrayList<>();
        for (List<Dedup.Group> gs : java.util.Arrays.asList(dupGroups, simGroups))
            for (Dedup.Group g : gs) for (Dedup.Entry e : g.members)
                if (marked.contains(e.item.id) && !uris.contains(e.item.uri())) uris.add(e.item.uri());
        if (uris.isEmpty()) return;
        if (Build.VERSION.SDK_INT < 30) {
            Toast.makeText(this, "Android 11 以上才能從這裡刪除；請到相簿 App 手動刪除", Toast.LENGTH_LONG).show();
            return;
        }
        try {
            PendingIntent pi = MediaStore.createTrashRequest(getContentResolver(), uris, true);
            pendingTrash = uris;
            startIntentSenderForResult(pi.getIntentSender(), REQ_TRASH, null, 0, 0, 0);
        } catch (Exception e) {
            Toast.makeText(this, "無法刪除：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_TRASH) return;
        if (res != RESULT_OK) {
            Toast.makeText(this, "已取消，沒有刪除任何檔案", Toast.LENGTH_SHORT).show();
            return;
        }
        Set<Uri> gone = new HashSet<>(pendingTrash);
        int n = gone.size();
        for (List<Dedup.Group> gs : java.util.Arrays.asList(dupGroups, simGroups)) {
            for (int i = gs.size() - 1; i >= 0; i--) {
                Dedup.Group g = gs.get(i);
                g.members.removeIf(e -> gone.contains(e.item.uri()));
                if (g.members.size() < 2) gs.remove(i);
            }
        }
        marked.clear();
        status.setTextColor(C_OK);
        status.setText("✅ 已把 " + n + " 個檔案移到垃圾桶（相簿 App →「垃圾桶」30 天內可還原）。");
        refreshList();
    }

    // ---------- list ----------

    private class GroupAdapter extends BaseAdapter {
        @Override public int getCount() { return current().size(); }
        @Override public Object getItem(int i) { return current().get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int pos, View convert, ViewGroup parent) {
            Dedup.Group g = current().get(pos);
            LinearLayout card = new LinearLayout(DedupActivity.this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackgroundColor(Color.WHITE);
            card.setPadding(dp(12), dp(10), dp(12), dp(10));
            String kind = g.kind == Dedup.EXACT ? "① 完全相同" : g.kind == Dedup.SAME ? "② 畫面相同、資訊不同" : "③ 相似";
            int col = g.kind == Dedup.EXACT ? C_OK : g.kind == Dedup.SAME ? C_ACC : C_WARN;
            card.addView(text(kind + "　·　" + g.members.size() + " 個", 14, true, col));

            HorizontalScrollView hs = new HorizontalScrollView(DedupActivity.this);
            LinearLayout tiles = new LinearLayout(DedupActivity.this);
            tiles.setPadding(0, dp(8), 0, 0);
            for (Dedup.Entry e : g.members) tiles.addView(tile(g, e));
            hs.addView(tiles);
            card.addView(hs);
            return card;
        }
    }

    private View tile(Dedup.Group g, Dedup.Entry e) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, 0, dp(8), 0);
        FrameLayout f = new FrameLayout(this);
        ImageView img = new ImageView(this);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        img.setBackgroundColor(0xFFDDE1EA);
        f.addView(img, new FrameLayout.LayoutParams(dp(110), dp(110)));
        TextView ck = new TextView(this);
        ck.setGravity(Gravity.CENTER);
        ck.setTextColor(Color.WHITE);
        ck.setTypeface(Typeface.DEFAULT_BOLD);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(26), dp(26), Gravity.TOP | Gravity.END);
        lp.setMargins(0, dp(4), dp(4), 0);
        f.addView(ck, lp);
        if (e == g.keep) {
            TextView star = new TextView(this);
            star.setText("⭐保留");
            star.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            star.setTextColor(Color.WHITE);
            star.setPadding(dp(5), 0, dp(5), 0);
            GradientDrawable sd = new GradientDrawable();
            sd.setColor(0xDD1E7F4E);
            sd.setCornerRadius(dp(5));
            star.setBackground(sd);
            FrameLayout.LayoutParams sl = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
            sl.setMargins(dp(4), dp(4), 0, 0);
            f.addView(star, sl);
        }
        col.addView(f);

        Media.Item it = e.item;
        String info = (it.folder.isEmpty() ? "" : it.folder.replaceAll("/$", "")) + "\n" + shortName(it.name)
                + "\n" + mb(it.size) + (it.video ? "　▶" + Media.duration(it.duration) : "")
                + (e.gps == 1 ? "　📍" : e.gps == 0 ? "　無位置" : "");
        TextView t = text(info, 11, false, 0xFF3A3F4B);
        t.setMaxWidth(dp(110));
        col.addView(t);

        Runnable bind = () -> {
            boolean on = marked.contains(it.id);
            GradientDrawable d = new GradientDrawable();
            d.setShape(GradientDrawable.OVAL);
            d.setStroke(dp(2), Color.WHITE);
            d.setColor(on ? C_BAD : 0x55000000);
            ck.setBackground(d);
            ck.setText(on ? "🗑" : "");
            img.setAlpha(on ? 0.5f : 1f);
        };
        bind.run();
        col.setOnClickListener(v -> {
            if (!marked.remove(it.id)) marked.add(it.id);
            bind.run();
            updateButtons();
        });
        col.setOnLongClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(it.uri(), it.video ? "video/*" : "image/*");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            try { startActivity(i); } catch (Exception ignored) { }
            return true;
        });

        Bitmap bm = thumbs.get(it.id);
        if (bm != null) img.setImageBitmap(bm);
        else thumbsPool.execute(() -> {
            try {
                Bitmap b = getContentResolver().loadThumbnail(it.uri(), new Size(220, 220), null);
                thumbs.put(it.id, b);
                ui.post(() -> img.setImageBitmap(b));
            } catch (Exception ignored) { }
        });
        return col;
    }

    // ---------- helpers ----------

    private static String shortName(String n) {
        return n.length() > 16 ? n.substring(0, 15) + "…" : n;
    }

    private static String mb(long b) {
        return b >= 1024 * 1024 ? String.format(java.util.Locale.US, "%.1f MB", b / 1048576.0) : (b / 1024) + " KB";
    }

    private Button button(String s, boolean primary) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        b.setTextColor(primary ? Color.WHITE : 0xFF1B1D24);
        GradientDrawable d = new GradientDrawable();
        d.setColor(primary ? C_ACC : 0xFFE7EBF7);
        d.setCornerRadius(dp(20));
        b.setBackground(d);
        b.setPadding(dp(14), 0, dp(14), 0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMargins(0, 0, dp(6), 0);
        b.setLayoutParams(lp);
        return b;
    }

    private TextView text(String s, int sp, boolean bold, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setLineSpacing(0, 1.15f);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
