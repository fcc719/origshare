package tw.fcc.origshare;

import android.app.Activity;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import android.Manifest;
import android.app.AlertDialog;
import android.content.pm.PackageManager;
import android.provider.Settings;
import android.text.InputType;
import android.widget.EditText;

import com.google.zxing.BarcodeFormat;
import com.journeyapps.barcodescanner.DecoratedBarcodeView;
import com.journeyapps.barcodescanner.DefaultDecoderFactory;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Receiver mode: talks to the sender's PhotoServer, saves originals into Pictures/原檔傳,
 * verifies size + GPS, and only then tells the sender "received" (ack).
 */
public class ReceiveActivity extends Activity {

    static final String ALBUM = "原檔傳";
    private static final int C_ACC = 0xFF2F5BD3, C_OK = 0xFF1E7F4E, C_BAD = 0xFFB42318;

    private static class Photo {
        long id, size; String name; long taken, duration;
        String mime = "image/jpeg";
        boolean video;
        int gps = -2;          // -2 unknown, 1 yes, 0 no
        String state = "";     // "", "dl", "ok", "err"
    }

    private final ExecutorService pool = Executors.newFixedThreadPool(3);
    private final ExecutorService saver = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<Photo> photos = new ArrayList<>();
    private final Set<Long> chosen = new LinkedHashSet<>();
    private final Set<Long> seen = new HashSet<>();
    private LruCache<Long, Bitmap> thumbs;

    private String base, key, sid = "", peerName = "";
    private LinearLayout lastConnBox;
    private int version = -1;
    private boolean busy = false, alive = true;
    private Uri lastSaved;
    private String lastMime = "image/*";

    private TextView title, sub, msg;
    private DecoratedBarcodeView scanner;
    private Button scanBtn;
    private boolean scanning = false;
    private LinearLayout connectBox;
    private GridView grid;
    private Button actionBtn, viewBtn;
    private BaseAdapter adapter;

    // ---------- lifecycle ----------

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        int maxKb = (int) (Runtime.getRuntime().maxMemory() / 1024 / 8);
        thumbs = new LruCache<Long, Bitmap>(maxKb) {
            @Override protected int sizeOf(Long k, Bitmap v) { return v.getByteCount() / 1024; }
        };
        buildUi();
        if (!TransferService.receiving) saver.execute(this::cleanupPending);
        Uri data = getIntent().getData();
        if (data != null) connect(data.toString());
        else showLastConn();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent.getData() != null) connect(intent.getData().toString());
    }

    @Override
    protected void onDestroy() {
        alive = false;
        pool.shutdownNow();
        if (!busy) saver.shutdownNow();   // a running save keeps going in the background (TransferService)
        super.onDestroy();
    }

    private static final int REQ_CAMERA = 7;

    @Override
    protected void onResume() {
        super.onResume();
        if (scanning) scanner.resume();
    }

    @Override
    protected void onPause() {
        scanner.pause();
        super.onPause();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (code != REQ_CAMERA) return;
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startScan();
        } else {
            new AlertDialog.Builder(this)
                    .setTitle("沒有相機權限")
                    .setMessage("掃描 QR Code 需要相機。\n\n"
                            + "可以：\n• 按「去設定」→ 權限 → 相機 → 允許\n"
                            + "• 或改用「手動輸入」\n"
                            + "• 或用手機內建的相機 App 掃對方的 QR Code，網頁打開後按「用原檔傳 App 接收」")
                    .setPositiveButton("去設定", (d, w) -> startActivity(new Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", getPackageName(), null))))
                    .setNegativeButton("關閉", null)
                    .show();
        }
    }

    // ---------- UI ----------

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.VERTICAL);
        head.setPadding(dp(16), dp(12), dp(16), dp(8));
        title = text("接收照片", 21, true, 0xFF1B1D24);
        sub = text("照片和影片會存進相簿裡的「" + ALBUM + "」相簿", 13, false, 0xFF6B7080);
        head.addView(title);
        head.addView(sub);
        root.addView(head);

        connectBox = new LinearLayout(this);
        connectBox.setOrientation(LinearLayout.VERTICAL);
        connectBox.setPadding(dp(16), dp(8), dp(16), dp(8));
        lastConnBox = new LinearLayout(this);
        lastConnBox.setOrientation(LinearLayout.VERTICAL);
        connectBox.addView(lastConnBox);
        connectBox.addView(text("1. 兩支手機連同一個 Wi-Fi，或連上對方的熱點\n"
                + "2. 對方打開「原檔傳」→ 傳出照片 → 選好照片\n"
                + "3. 按下面的「掃描」，對準對方畫面上的 QR Code", 15, false, 0xFF3A3F4B));

        scanner = new DecoratedBarcodeView(this);
        scanner.getBarcodeView().setDecoderFactory(
                new DefaultDecoderFactory(java.util.Collections.singletonList(BarcodeFormat.QR_CODE)));
        scanner.setStatusText("對準對方「原檔傳」畫面上的 QR Code");
        scanner.setVisibility(View.GONE);
        connectBox.addView(scanner, new LinearLayout.LayoutParams(-1, dp(340)));

        scanBtn = button("📷　掃描 QR Code", true);
        scanBtn.setOnClickListener(v -> {
            if (scanning) stopScan();
            else if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startScan();
            else requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
        });
        connectBox.addView(scanBtn, full(14));

        Button manual = button("⌨　手動輸入（掃不到時用）", false);
        manual.setOnClickListener(v -> manualDialog());
        connectBox.addView(manual, full(8));

        connectBox.addView(text("收到照片列表後：兩指縮放可調整大小，長按照片可放大預覽。\n\n"
                + "其他方法：用手機內建的相機 App 掃對方的 QR Code，會打開一個網頁，"
                + "按網頁上的「用原檔傳 App 接收」就會回到這裡。", 13, false, 0xFF6B7080), full(12));
        root.addView(connectBox);

        grid = new GridView(this);
        grid.setNumColumns(GridZoom.columns(this, "receive_cols", 3));
        grid.setHorizontalSpacing(dp(3));
        grid.setVerticalSpacing(dp(3));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setVisibility(View.GONE);
        adapter = new Adapter();
        grid.setAdapter(adapter);
        GridZoom.attach(grid, "receive_cols", () -> { thumbs.evictAll(); adapter.notifyDataSetChanged(); });
        grid.setOnScrollListener(new android.widget.AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(android.widget.AbsListView v, int st) { }
            @Override public void onScroll(android.widget.AbsListView v, int first, int visible, int count) {
                if (count > 0 && first + visible >= count - 30 && photos.size() < total && !busy) loadPage(false);
            }
        });
        grid.setOnItemLongClickListener((par, v, pos, id) -> {
            Photo ph = photos.get(pos);
            String cap = ph.name + (ph.video ? "　▶ " + Media.duration(ph.duration) : "")
                    + (ph.gps == 1 ? "　📍有位置" : ph.gps == 0 ? "　⚠無位置" : "")
                    + (isReceived(ph.id) ? "\n✓ 這支手機已經收過" : "");
            GridZoom.preview(this, pool, () -> fetchThumb(ph.id, 1080), cap, null, null);
            return true;
        });
        grid.setOnItemClickListener((p, v, pos, id) -> {
            if (busy) return;
            long pid = photos.get(pos).id;
            if (!chosen.remove(pid)) chosen.add(pid);
            adapter.notifyDataSetChanged();
            updateBar();
        });
        root.addView(grid, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setPadding(dp(14), dp(8), dp(14), dp(14));
        msg = text("", 13, false, 0xFF3A3F4B);
        bottom.addView(msg);
        actionBtn = button("存到相簿", true);
        actionBtn.setVisibility(View.GONE);
        actionBtn.setOnClickListener(v -> saveChosen());
        bottom.addView(actionBtn, full(6));
        viewBtn = button("打開相簿查看", false);
        viewBtn.setVisibility(View.GONE);
        viewBtn.setOnClickListener(v -> openGallery());
        bottom.addView(viewBtn, full(6));
        root.addView(bottom);

        setContentView(root);
        Bars.fit(root);
    }

    private void startScan() {
        scanning = true;
        scanner.setVisibility(View.VISIBLE);
        scanBtn.setText("取消掃描");
        scanner.resume();
        scanner.decodeSingle(result -> {
            String t = result.getText();
            stopScan();
            connect(t);
        });
    }

    private void stopScan() {
        scanning = false;
        scanner.pause();
        scanner.setVisibility(View.GONE);
        scanBtn.setText("📷　掃描 QR Code");
    }

    /** Address + code typed by hand, or a pasted full link. */
    private void manualDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(text("請看對方「原檔傳」畫面 QR Code 下方的「位址」和「通行碼」，照著輸入：",
                14, false, 0xFF3A3F4B));
        EditText addr = new EditText(this);
        addr.setHint("位址，例如 192.168.1.23:8080");
        addr.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        box.addView(addr);
        EditText code = new EditText(this);
        code.setHint("通行碼（6 碼英數字）");
        code.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        box.addView(code);
        box.addView(text("如果對方用 LINE 等傳了完整網址給你：複製網址後按「貼上網址」。", 13, false, 0xFF6B7080));

        // Prefill from clipboard when it holds a valid link.
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        String clip = null;
        try {
            if (cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0)
                clip = cm.getPrimaryClip().getItemAt(0).coerceToText(this).toString().trim();
        } catch (Exception ignored) { }
        String[] parsed = parse(clip);
        if (parsed != null) {
            addr.setText(parsed[0]);
            code.setText(parsed[1]);
        }
        final String fClip = clip;

        new AlertDialog.Builder(this)
                .setTitle("手動輸入")
                .setView(box)
                .setPositiveButton("連線", (d, w) -> {
                    String a = addr.getText().toString().trim().replaceFirst("^https?://", "");
                    String k = code.getText().toString().trim();
                    if (a.isEmpty() || k.isEmpty()) { toast("位址和通行碼都要填"); return; }
                    if (!a.contains(":")) a = a + ":8080";
                    connect("http://" + a.replaceAll("/.*$", "") + "/?k=" + k);
                })
                .setNeutralButton("貼上網址", (d, w) -> {
                    if (fClip == null || fClip.isEmpty()) toast("剪貼簿是空的：請先在 LINE 等 App 裡長按網址 → 複製");
                    else connect(fClip);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** "http://1.2.3.4:8080/?k=abc" or "origshare://…" → {host:port, k}; null if not ours. */
    private static String[] parse(String raw) {
        if (raw == null) return null;
        try {
            Uri u = Uri.parse(raw.trim());
            String k = u.getQueryParameter("k");
            if (u.getHost() == null || u.getPort() <= 0 || k == null) return null;
            return new String[]{u.getHost() + ":" + u.getPort(), k};
        } catch (Exception e) {
            return null;
        }
    }

    private void updateBar() {
        int got = 0;
        for (Photo p : photos) if (isReceived(p.id)) got++;
        if (openAll()) {
            title.setText("對方開放了整個相簿（共 " + total + " 個）");
            sub.setText("請自己挑選要的照片／影片。這個模式不留任何紀錄。"
                    + (minutesLeft > 0 ? "　剩 " + minutesLeft + " 分鐘" : ""));
        } else {
            title.setText(photos.isEmpty() ? "等待對方選照片…" : "對方分享了 " + photos.size() + " 張（已收 " + got + " 張）");
        }
        actionBtn.setVisibility(base == null ? View.GONE : View.VISIBLE);
        actionBtn.setEnabled(!busy && !chosen.isEmpty());
        actionBtn.setAlpha(actionBtn.isEnabled() ? 1f : 0.45f);
        actionBtn.setText(busy ? "儲存中…" : "存到相簿（" + chosen.size() + " 張）");
    }

    // ---------- network ----------

    private void connect(String raw) {
        String[] pr = parse(raw);
        if (pr == null) {
            String shown = raw == null ? "" : raw.length() > 60 ? raw.substring(0, 60) + "…" : raw;
            new AlertDialog.Builder(this)
                    .setTitle("看不懂這個內容")
                    .setMessage("讀到的是：\n" + shown + "\n\n"
                            + "「原檔傳」的網址長這樣：\nhttp://192.168.1.23:8080/?k=ab3k9x\n\n"
                            + "請掃對方「原檔傳 → 傳出照片」畫面上的 QR Code，或用「手動輸入」。")
                    .setPositiveButton("知道了", null)
                    .show();
            return;
        }
        Uri u = Uri.parse("http://" + pr[0] + "/?k=" + pr[1]);
        String host = u.getHost(), k = pr[1];
        int port = u.getPort();
        base = "http://" + host + ":" + port;
        key = k;
        version = -1;
        photos.clear();
        chosen.clear();
        seen.clear();
        sub.setText("連線中：" + host + "…");
        pool.execute(() -> {
            try {
                JSONObject info = new JSONObject(getText("/api/info", null));
                ui.post(() -> {
                    sub.setTextColor(0xFF6B7080);
                    sid = info.optString("sid", host);
                    peerName = info.optString("device", host);
                    sub.setText("來自：" + peerName + "　→ 存進「" + ALBUM + "」相簿"
                            + (info.optBoolean("location") ? "" : "\n⚠ 對方沒開位置權限，照片會沒有位置"));
                    connectBox.setVisibility(View.GONE);
                    grid.setVisibility(View.VISIBLE);
                    saveLastConn();
                    peerVersionCheck(info.optInt("vcode", 0), info.optString("vname", ""));
                    updateBar();
                    poll();
                });
            } catch (Exception e) {
                ui.post(() -> {
                    sub.setText("連不上 " + host + "：\n• 兩支手機要在同一個 Wi-Fi，或你連著對方的熱點\n"
                            + "• 對方的「原檔傳」畫面要開著\n• 飯店／咖啡廳 Wi-Fi 常會擋，改用對方熱點");
                    sub.setTextColor(C_BAD);
                    base = null;
                });
            }
        });
    }

    private static final int PAGE = 150;
    private String mode = "selected";   // "all" = sender opened the whole gallery
    private int total = 0, minutesLeft = 0;
    private boolean loadingPage = false;

    private boolean openAll() { return "all".equals(mode); }

    /** Every 3 s: a cheap check of the sender's version; reload page 1 only when it changed. */
    private void poll() {
        if (!alive || base == null) return;
        if (!busy) {
            String b0 = base;
            pool.execute(() -> {
                try {
                    Map<String, String> m = new HashMap<>();
                    m.put("limit", "0");
                    JSONObject j = new JSONObject(getText("/api/list", m));
                    int v = j.getInt("version");
                    String md = j.optString("mode", "selected");
                    int mins = j.optInt("minutes");
                    ui.post(() -> {
                        if (!b0.equals(base)) return;
                        minutesLeft = mins;
                        if (busy || v == version) { updateBar(); return; }
                        version = v;
                        mode = md;
                        loadPage(true);
                    });
                } catch (Exception e) {
                    ui.post(() -> msg.setText("連線中斷：請確認對方有在分享（對方通知列顯示「分享中」）。"));
                }
            });
        }
        ui.postDelayed(this::poll, 3000);
    }

    /** reset = start over from the newest; otherwise append the next page (open-all browsing). */
    private void loadPage(boolean reset) {
        if (loadingPage && !reset) return;
        loadingPage = true;
        int offset = reset ? 0 : photos.size();
        String b0 = base;
        pool.execute(() -> {
            try {
                Map<String, String> m = new HashMap<>();
                m.put("rid", Ids.receiverId(this));
                m.put("offset", String.valueOf(offset));
                m.put("limit", String.valueOf(PAGE));
                JSONObject j = new JSONObject(getText("/api/list", m));
                JSONArray arr = j.getJSONArray("items");
                int tot = j.optInt("total", arr.length());
                String md = j.optString("mode", "selected");
                ui.post(() -> {
                    loadingPage = false;
                    if (!b0.equals(base) || busy) return;
                    mode = md;
                    total = tot;
                    Map<Long, Photo> old = new HashMap<>();
                    for (Photo p : photos) old.put(p.id, p);
                    if (reset) photos.clear();
                    Set<Long> ids = new HashSet<>();
                    for (Photo p : photos) ids.add(p.id);
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.optJSONObject(i);
                        long pid = o.optLong("id");
                        if (ids.contains(pid)) continue;
                        Photo p = old.containsKey(pid) ? old.get(pid) : new Photo();
                        p.id = pid;
                        p.name = o.optString("name");
                        p.taken = o.optLong("taken");
                        p.size = o.optLong("size");
                        p.video = o.optBoolean("video");
                        p.duration = o.optLong("duration");
                        p.mime = o.optString("mime", p.video ? "video/mp4" : "image/jpeg");
                        photos.add(p);
                        ids.add(pid);
                        // Pre-select only what the sender picked for us; never the whole gallery.
                        if (seen.add(pid) && !openAll() && !isReceived(pid)) chosen.add(pid);
                    }
                    if (reset) chosen.retainAll(ids);
                    adapter.notifyDataSetChanged();
                    updateBar();
                });
            } catch (Exception e) {
                ui.post(() -> loadingPage = false);
            }
        });
    }

    private HttpURLConnection open(String path, Map<String, String> params) throws Exception {
        StringBuilder sb = new StringBuilder(base).append(path).append("?k=").append(URLEncoder.encode(key, "UTF-8"));
        if (params != null) for (Map.Entry<String, String> e : params.entrySet())
            sb.append('&').append(e.getKey()).append('=').append(URLEncoder.encode(e.getValue(), "UTF-8"));
        HttpURLConnection c = (HttpURLConnection) new URL(sb.toString()).openConnection();
        c.setConnectTimeout(5000);
        c.setReadTimeout(30000);
        return c;
    }

    private String getText(String path, Map<String, String> params) throws Exception {
        HttpURLConnection c = open(path, params);
        try (InputStream in = c.getInputStream()) {
            if (c.getResponseCode() != 200) throw new Exception("HTTP " + c.getResponseCode());
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            copy(in, b);
            return b.toString("UTF-8");
        } finally {
            c.disconnect();
        }
    }

    private static Map<String, String> id(long id) {
        Map<String, String> m = new HashMap<>();
        m.put("id", String.valueOf(id));
        return m;
    }

    // ---------- saving ----------

    private void saveChosen() {
        List<Photo> todo = new ArrayList<>();
        for (Photo p : photos) if (chosen.contains(p.id)) todo.add(p);
        if (todo.isEmpty()) return;
        busy = true;
        updateBar();
        viewBtn.setVisibility(View.GONE);
        TransferService.startReceiving(this, todo.size());
        saver.execute(() -> {
            int ok = 0, bad = 0, withGps = 0, skipped = 0;
            Set<Long> savedNow = new HashSet<>();
            for (int i = 0; i < todo.size(); i++) {
                Photo p = todo.get(i);
                final int n = i + 1;
                ui.post(() -> {
                    p.state = "dl";
                    msg.setText("儲存中 " + n + " / " + todo.size() + "：" + p.name);
                    adapter.notifyDataSetChanged();
                });
                TransferService.receiveProgress(p.name, i, todo.size());
                try {
                    boolean gps;
                    if (existsInAlbum(p)) {          // already saved earlier (e.g. before an interruption)
                        skipped++;
                        gps = p.gps == 1;
                    } else {
                        gps = saveOne(p, n, todo.size());
                    }
                    markReceived(p.id);
                    savedNow.add(p.id);
                    if (!openAll()) try {
                        Map<String, String> ack = id(p.id);
                        ack.put("rid", Ids.receiverId(this));
                        ack.put("rname", Ids.deviceName());
                        getText("/api/ack", ack);
                    } catch (Exception ignored) { }
                    ok++;
                    if (gps) withGps++;
                    ui.post(() -> { p.state = "ok"; p.gps = gps ? 1 : 0; chosen.remove(p.id); });
                } catch (Exception e) {
                    bad++;
                    ui.post(() -> p.state = "err");
                }
            }
            // Whole batch, not just this run: how many of everything shared are here, and with location?
            // (Open-all mode: the "batch" is only what was saved now.)
            List<Photo> batch = openAll() ? todo : new ArrayList<>(photos);
            int have = 0, located = 0;
            List<String> noLoc = new ArrayList<>();
            for (Photo p : batch) {
                if (openAll() ? !savedNow.contains(p.id) : !isReceived(p.id)) continue;
                have++;
                int g = p.gps;
                if (g < 0) {
                    try { g = new JSONObject(getText("/api/gps", id(p.id))).optBoolean("has") ? 1 : 0; }
                    catch (Exception e) { g = -1; }
                    final int fg = g;
                    ui.post(() -> p.gps = fg);
                }
                if (g == 1) located++; else if (g == 0) noLoc.add(p.name);
            }
            final int fOk = ok, fBad = bad, fSkip = skipped;
            final String total = "這批共 " + batch.size() + " 個：已收 " + have + " / " + batch.size()
                    + "，其中 " + located + " 個有拍攝位置";
            final String noLocText = noLoc.isEmpty() ? "" : "\n沒有位置的：" + String.join("、",
                    noLoc.size() > 5 ? noLoc.subList(0, 5) : noLoc) + (noLoc.size() > 5 ? " 等 " + noLoc.size() + " 個" : "")
                    + "（拍攝時就沒記錄位置）";
            TransferService.finishReceiving(this, (fBad > 0 ? "失敗 " + fBad + " 個。" : "") + total);
            ui.post(() -> {
                busy = false;
                version = -1;
                msg.setText("這次存入 " + (fOk - fSkip) + " 個"
                        + (fSkip > 0 ? "（另有 " + fSkip + " 個先前已存過，略過）" : "")
                        + (fBad > 0 ? "，失敗 " + fBad + " 個（仍保持勾選，可以再按一次）" : "")
                        + "\n" + total + noLocText
                        + "\n位置：相簿 →「" + ALBUM + "」");
                msg.setTextColor(fBad > 0 ? C_BAD : C_OK);
                viewBtn.setVisibility(fOk > 0 ? View.VISIBLE : View.GONE);
                adapter.notifyDataSetChanged();
                updateBar();
            });
        });
    }

    /**
     * Photos: download to a temp file, check size, read GPS locally, then publish.
     * Videos (can be GBs): stream straight into a pending MediaStore entry, check size, then publish;
     * GPS comes from the sender's check — same bytes (size verified), same location.
     * Everything lands in Pictures/原檔傳 so photos and videos share one album.
     */
    private boolean saveOne(Photo p, int n, int total) throws Exception {
        ContentResolver cr = getContentResolver();
        HttpURLConnection c = open("/file", id(p.id));
        File tmp = p.video ? null : new File(getCacheDir(), "dl_" + p.id);
        Uri uri = null;
        try {
            InputStream in = c.getInputStream();
            if (c.getResponseCode() != 200) throw new Exception("HTTP " + c.getResponseCode());
            String mime = c.getContentType() != null ? c.getContentType() : p.mime;
            long expect = c.getContentLengthLong();
            Progress prog = new Progress(p, n, total, expect);

            if (p.video) {
                uri = insertPending(cr, p, mime);
                try (OutputStream out = cr.openOutputStream(uri)) {
                    if (out == null) throw new Exception("no stream");
                    long got = copy(in, out, prog);
                    if (expect > 0 && got != expect) throw new Exception("incomplete");
                }
                publish(cr, uri);
                lastSaved = uri;
                lastMime = "video/*";
                int g = p.gps;
                if (g < 0) {
                    try { g = new JSONObject(getText("/api/gps", id(p.id))).optBoolean("has") ? 1 : 0; }
                    catch (Exception e) { g = 0; }
                }
                return g == 1;
            }

            long got;
            try (OutputStream out = new FileOutputStream(tmp)) { got = copy(in, out, prog); }
            if (expect > 0 && got != expect) throw new Exception("incomplete");
            boolean gps;
            try { gps = new ExifInterface(tmp.getAbsolutePath()).getLatLong(new float[2]); }
            catch (Exception e) { gps = false; }
            uri = insertPending(cr, p, mime);
            try (OutputStream out = cr.openOutputStream(uri); InputStream fin = new FileInputStream(tmp)) {
                if (out == null) throw new Exception("no stream");
                copy(fin, out, null);
            }
            publish(cr, uri);
            lastSaved = uri;
            lastMime = "image/*";
            return gps;
        } catch (Exception e) {
            if (uri != null) try { cr.delete(uri, null, null); } catch (Exception ignored) { }
            throw e;
        } finally {
            c.disconnect();
            if (tmp != null) //noinspection ResultOfMethodCallIgnored
                tmp.delete();
        }
    }

    /** Same name and size already in Pictures/原檔傳 → don't save a second copy. */
    private boolean existsInAlbum(Photo p) {
        if (p.size <= 0) return false;
        try (android.database.Cursor c = getContentResolver().query(Media.FILES,
                new String[]{MediaStore.MediaColumns._ID},
                MediaStore.MediaColumns.DISPLAY_NAME + "=? AND " + MediaStore.MediaColumns.SIZE + "=? AND "
                        + MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?",
                new String[]{p.name, String.valueOf(p.size), Environment.DIRECTORY_PICTURES + "/" + ALBUM + "%"},
                null)) {
            return c != null && c.moveToFirst();
        } catch (Exception e) {
            return false;
        }
    }

    /** Half-written files left by an interrupted transfer (still marked pending) are removed. */
    private void cleanupPending() {
        if (android.os.Build.VERSION.SDK_INT < 30) return;
        try {
            Bundle q = new Bundle();
            q.putString(ContentResolver.QUERY_ARG_SQL_SELECTION, MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?");
            q.putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
                    new String[]{Environment.DIRECTORY_PICTURES + "/" + ALBUM + "%"});
            q.putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_ONLY);
            long cutoff = System.currentTimeMillis() / 1000 - 120;
            List<Uri> stale = new ArrayList<>();
            try (android.database.Cursor c = getContentResolver().query(Media.FILES,
                    new String[]{MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATE_ADDED}, q, null)) {
                while (c != null && c.moveToNext()) {
                    if (c.getLong(1) < cutoff) stale.add(android.content.ContentUris.withAppendedId(Media.FILES, c.getLong(0)));
                }
            }
            for (Uri u : stale) try { getContentResolver().delete(u, null, null); } catch (Exception ignored) { }
        } catch (Exception ignored) { }
    }

    private Uri insertPending(ContentResolver cr, Photo p, String mime) throws Exception {
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, p.name);
        v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/" + ALBUM);
        if (p.taken > 0) v.put(MediaStore.MediaColumns.DATE_TAKEN, p.taken);
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri coll = p.video ? MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                : MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        Uri uri = cr.insert(coll, v);
        if (uri == null) throw new Exception("insert failed");
        return uri;
    }

    private static void publish(ContentResolver cr, Uri uri) {
        ContentValues done = new ContentValues();
        done.put(MediaStore.MediaColumns.IS_PENDING, 0);
        cr.update(uri, done, null, null);
    }

    /** Throttled progress line: "儲存中 2 / 5：VID_001.mp4　45%（120 / 268 MB）". */
    private class Progress {
        final Photo p; final int n, total; final long expect;
        long last = 0;
        Progress(Photo p, int n, int total, long expect) { this.p = p; this.n = n; this.total = total; this.expect = expect; }

        void at(long got) {
            long now = System.currentTimeMillis();
            if (now - last < 400) return;
            last = now;
            String pct = expect > 0 ? "　" + (got * 100 / expect) + "%（" + mb(got) + " / " + mb(expect) + "）" : "　" + mb(got);
            ui.post(() -> msg.setText("儲存中 " + n + " / " + total + "：" + p.name + pct));
            TransferService.receiveProgress(p.name + pct, n - 1, total);
        }
    }

    private static String mb(long b) {
        return b >= 1024 * 1024 ? String.format(java.util.Locale.US, "%.1f MB", b / 1048576.0)
                : (b / 1024) + " KB";
    }

    private void openGallery() {
        if (lastSaved == null) return;
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(lastSaved, lastMime);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(i);
        } catch (Exception e) {
            toast("請打開相簿 App →「" + ALBUM + "」相簿");
        }
    }

    private Bitmap fetchThumb(long pid, int px) throws Exception {
        Map<String, String> m = id(pid);
        m.put("size", String.valueOf(px));
        HttpURLConnection c = open("/thumb", m);
        try (InputStream in = c.getInputStream()) { return BitmapFactory.decodeStream(in); }
        finally { c.disconnect(); }
    }

    // ---------- version check (install the newer app over LAN) ----------

    private int myVcode() {
        try { return (int) getPackageManager().getPackageInfo(getPackageName(), 0).getLongVersionCode(); }
        catch (Exception e) { return 0; }
    }

    private String myVname() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (Exception e) { return "?"; }
    }

    private void peerVersionCheck(int peerCode, String peerVname) {
        if (peerCode <= 0) return;
        int mine = myVcode();
        if (peerCode > mine) {
            // The other phone is newer: offer to download its APK straight from it (no internet needed).
            String apk = base + "/app.apk";
            new AlertDialog.Builder(this)
                    .setTitle("對方是新版 v" + peerVname)
                    .setMessage("你目前是 v" + myVname() + "。要直接從對方手機下載新版安裝嗎？\n\n"
                            + "下載後點開檔案即可覆蓋安裝，照片與設定都會保留；不需要網路。")
                    .setPositiveButton("下載新版", (dd, w) ->
                            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(apk))))
                    .setNegativeButton("先用舊版接收", null)
                    .show();
        } else if (peerCode < mine) {
            // We are newer: the other (sending) phone should update from us.
            new AlertDialog.Builder(this)
                    .setTitle("對方是舊版 v" + peerVname)
                    .setMessage("你是 v" + myVname() + "，比對方新。可以把你的新版分享給對方：\n\n"
                            + "點「分享這個 App」→ 讓對方用相機掃 QR Code 下載。\n\n"
                            + "版本不同通常仍可接收，但建議更新到一致。")
                    .setPositiveButton("分享這個 App", (dd, w) ->
                            startActivity(new Intent(this, ShareAppActivity.class)))
                    .setNegativeButton("直接接收", null)
                    .show();
        }
    }

    // ---------- remember the last successful connection ----------

    private void saveLastConn() {
        getSharedPreferences("lastconn", MODE_PRIVATE).edit()
                .putString("url", base + "/?k=" + key)
                .putString("name", peerName)
                .putLong("time", System.currentTimeMillis())
                .apply();
    }

    private void showLastConn() {
        if (lastConnBox == null) return;
        lastConnBox.removeAllViews();
        android.content.SharedPreferences p = getSharedPreferences("lastconn", MODE_PRIVATE);
        String url = p.getString("url", null);
        long when = p.getLong("time", 0);
        // Offer it for a day; after that the IP/token is almost certainly stale.
        if (url == null || System.currentTimeMillis() - when > 24 * 3600_000L) return;
        String name = p.getString("name", "上次的裝置");

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        GradientDrawable g = new GradientDrawable();
        g.setColor(0xFFE9EEFB);
        g.setCornerRadius(dp(14));
        card.setBackground(g);
        card.addView(text("繼續上次連線", 15, true, C_ACC));
        card.addView(text(name + "　·　不用重掃，對方的「原檔傳」還開著就能直接連", 13, false, 0xFF3A3F4B));
        Button again = button("🔄　重新連線", true);
        again.setOnClickListener(v -> connect(url));
        card.addView(again, full(10));
        lastConnBox.addView(card, full(0));
        lastConnBox.addView(text("或重新掃描 ↓", 13, false, 0xFF6B7080), full(10));
    }

    @Override
    public void onBackPressed() {
        // After a transfer, Back returns to the connect screen (with "reconnect") instead of quitting.
        if (grid.getVisibility() == View.VISIBLE && !busy) {
            if (scanning) stopScan();
            grid.setVisibility(View.GONE);
            connectBox.setVisibility(View.VISIBLE);
            sub.setText("照片和影片會存進相簿裡的「" + ALBUM + "」相簿");
            sub.setTextColor(0xFF6B7080);
            showLastConn();
            return;
        }
        super.onBackPressed();
    }

    // ---------- local "already received" record ----------

    private SharedPreferences prefs() {
        return getSharedPreferences("received", MODE_PRIVATE);
    }

    private boolean isReceived(long id) {
        if (openAll()) return false;   // open-whole-gallery mode keeps no records
        return prefs().getStringSet("ids", new HashSet<>()).contains(sid + ":" + id);
    }

    private synchronized void markReceived(long id) {
        if (openAll()) return;
        Set<String> s = new HashSet<>(prefs().getStringSet("ids", new HashSet<>()));
        s.add(sid + ":" + id);
        prefs().edit().putStringSet("ids", s).apply();
    }

    // ---------- grid ----------

    private static final int R_ID = 0x7f0f0011, R_GPS = 0x7f0f0012;

    private class Adapter extends BaseAdapter {
        @Override public int getCount() { return photos.size(); }
        @Override public Object getItem(int i) { return photos.get(i); }
        @Override public long getItemId(int i) { return photos.get(i).id; }

        @Override
        public View getView(int pos, View cell, ViewGroup parent) {
            if (cell == null) {
                FrameLayout f = new SquareFrame(ReceiveActivity.this);
                ImageView img = new ImageView(ReceiveActivity.this);
                img.setTag("img");
                img.setScaleType(ImageView.ScaleType.CENTER_CROP);
                img.setBackgroundColor(0xFFDDE1EA);
                f.addView(img, new FrameLayout.LayoutParams(-1, -1));
                TextView ck = new TextView(ReceiveActivity.this);
                ck.setTag("ck");
                ck.setGravity(Gravity.CENTER);
                ck.setTextColor(Color.WHITE);
                ck.setTypeface(Typeface.DEFAULT_BOLD);
                FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.TOP | Gravity.END);
                lp.setMargins(0, dp(5), dp(5), 0);
                f.addView(ck, lp);
                f.addView(badge("gps"), badgeLp(Gravity.BOTTOM | Gravity.START));
                f.addView(badge("st"), badgeLp(Gravity.BOTTOM | Gravity.END));
                f.addView(badge("vid"), badgeLp(Gravity.TOP | Gravity.START));
                cell = f;
            }
            Photo p = photos.get(pos);

            ImageView img = cell.findViewWithTag("img");
            img.setTag(R_ID, p.id);
            Bitmap bm = thumbs.get(p.id);
            img.setImageBitmap(bm);
            if (bm == null && base != null) {
                pool.execute(() -> {
                    try {
                        Bitmap b = fetchThumb(p.id, GridZoom.thumbPx(ReceiveActivity.this, grid.getNumColumns()));
                        if (b == null) return;
                        thumbs.put(p.id, b);
                        ui.post(() -> {
                            Object t = img.getTag(R_ID);
                            if (t != null && (long) t == p.id) img.setImageBitmap(b);
                        });
                    } catch (Exception ignored) { }
                });
            }

            TextView vid = cell.findViewWithTag("vid");
            if (p.video) style(vid, "▶ " + Media.duration(p.duration), 0x99000000);
            else vid.setVisibility(View.GONE);

            boolean on = chosen.contains(p.id);
            TextView ck = cell.findViewWithTag("ck");
            GradientDrawable d = new GradientDrawable();
            d.setShape(GradientDrawable.OVAL);
            d.setStroke(dp(2), Color.WHITE);
            d.setColor(on ? C_ACC : 0x55000000);
            ck.setBackground(d);
            ck.setText(on ? "✓" : "");

            boolean received = isReceived(p.id);
            img.setAlpha(on ? 0.75f : received ? 0.55f : 1f);

            TextView st = cell.findViewWithTag("st");
            if ("dl".equals(p.state)) style(st, "儲存中", C_ACC);
            else if ("err".equals(p.state)) style(st, "失敗", C_BAD);
            else if ("ok".equals(p.state) || received) style(st, "✓已存", C_OK);
            else st.setVisibility(View.GONE);

            TextView g = cell.findViewWithTag("gps");
            g.setTag(R_GPS, p.id);
            if (p.gps == -2) {
                g.setVisibility(View.GONE);
                p.gps = -3; // loading
                pool.execute(() -> {
                    try {
                        JSONObject j = new JSONObject(getText("/api/gps", id(p.id)));
                        int v = j.optBoolean("has") ? 1 : 0;
                        ui.post(() -> { p.gps = v; adapter.notifyDataSetChanged(); });
                    } catch (Exception e) {
                        ui.post(() -> p.gps = -2);
                    }
                });
            } else if (p.gps == 1) style(g, "📍", 0x99000000);
            else if (p.gps == 0) style(g, "⚠無位置", C_BAD);
            else g.setVisibility(View.GONE);
            return cell;
        }
    }

    private void style(TextView t, String s, int color) {
        t.setVisibility(View.VISIBLE);
        t.setText(s);
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(5));
        t.setBackground(d);
    }

    private TextView badge(String tag) {
        TextView t = new TextView(this);
        t.setTag(tag);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        t.setTextColor(Color.WHITE);
        t.setPadding(dp(5), 0, dp(5), 0);
        t.setVisibility(View.GONE);
        return t;
    }

    private FrameLayout.LayoutParams badgeLp(int gravity) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, gravity);
        lp.setMargins(dp(4), dp(4), dp(4), dp(4));
        return lp;
    }

    private static class SquareFrame extends FrameLayout {
        SquareFrame(android.content.Context c) { super(c); }
        @Override protected void onMeasure(int w, int h) { super.onMeasure(w, w); }
    }

    // ---------- helpers ----------

    private static void copy(InputStream in, OutputStream out) throws java.io.IOException {
        copy(in, out, null);
    }

    private static long copy(InputStream in, OutputStream out, Progress prog) throws java.io.IOException {
        byte[] buf = new byte[256 * 1024];
        long total = 0;
        int r;
        while ((r = in.read(buf)) != -1) {
            out.write(buf, 0, r);
            total += r;
            if (prog != null) prog.at(total);
        }
        return total;
    }

    private Button button(String s, boolean primary) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        b.setTextColor(primary ? Color.WHITE : 0xFF1B1D24);
        GradientDrawable d = new GradientDrawable();
        d.setColor(primary ? C_ACC : 0xFFE7EBF7);
        d.setCornerRadius(dp(24));
        b.setBackground(d);
        return b;
    }

    private LinearLayout.LayoutParams full(int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(top);
        return p;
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

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
