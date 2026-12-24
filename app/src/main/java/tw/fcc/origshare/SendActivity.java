package tw.fcc.origshare;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

public class SendActivity extends Activity {

    static final String EXTRA_FROM_SHARE = "from_share";

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        refresh();   // shared from the gallery while this screen was open
    }

    private static final int REQ_MEDIA = 1;
    private static final int REQ_LOCATION = 2;

    private static final int C_OK = 0xFF1E7F4E, C_OK_BG = 0xFFE6F4EC;
    private static final int C_WARN = 0xFFB54708, C_WARN_BG = 0xFFFFF4E5;
    private static final int C_BAD = 0xFFB42318, C_BAD_BG = 0xFFFEECEB;
    private static final int C_ACC = 0xFF2F5BD3;

    private PhotoServer server;   // shared via ServerHolder
    private String token;
    private LinearLayout statusBox, shareBox;
    private int addrIndex = 0;
    private boolean askedLocationOnce = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        buildUi();
        requestMediaPermission();
    }

    @Override
    protected void onResume() {
        super.onResume();
        ticker.postDelayed(tick, 30_000);
        refresh();
    }

    @Override
    protected void onDestroy() {
        if (server != null) ServerHolder.release();
        super.onDestroy();
    }

    // ---------- permissions ----------

    private String[] mediaPermissions() {
        if (Build.VERSION.SDK_INT >= 34) {
            return new String[]{Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO,
                    Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED};
        } else if (Build.VERSION.SDK_INT >= 33) {
            return new String[]{Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO};
        }
        return new String[]{Manifest.permission.READ_EXTERNAL_STORAGE};
    }

    private boolean hasFullMedia() {
        if (Build.VERSION.SDK_INT >= 33) return granted(Manifest.permission.READ_MEDIA_IMAGES);
        return granted(Manifest.permission.READ_EXTERNAL_STORAGE);
    }

    private boolean hasPartialMedia() {
        return !hasFullMedia() && Build.VERSION.SDK_INT >= 34
                && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED);
    }

    private boolean hasLocation() {
        return granted(Manifest.permission.ACCESS_MEDIA_LOCATION);
    }

    private boolean granted(String p) {
        return checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestMediaPermission() {
        if (!hasFullMedia() && !hasPartialMedia()) {
            requestPermissions(mediaPermissions(), REQ_MEDIA);
        } else {
            maybeRequestLocation();
        }
    }

    private boolean askedVideoOnce = false;

    /** Users who granted photos before v1.7.0 never got asked for videos: ask once now. */
    private void maybeRequestVideo() {
        if (Build.VERSION.SDK_INT >= 33 && hasFullMedia() && !askedVideoOnce
                && !granted(Manifest.permission.READ_MEDIA_VIDEO)) {
            askedVideoOnce = true;
            requestPermissions(new String[]{Manifest.permission.READ_MEDIA_VIDEO}, 3);
        }
    }

    /** Android only grants media-location once full photo access is granted. */
    private void maybeRequestLocation() {
        if (hasFullMedia() && !hasLocation() && !askedLocationOnce) {
            askedLocationOnce = true;
            requestPermissions(new String[]{Manifest.permission.ACCESS_MEDIA_LOCATION}, REQ_LOCATION);
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (code == REQ_MEDIA) maybeRequestLocation();
        refresh();
    }

    private void openAppSettings() {
        Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", getPackageName(), null));
        startActivity(i);
    }

    // ---------- UI ----------

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setClipToPadding(false);
        scroll.setBackgroundColor(0xFFF6F7FB);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(18);
        root.setPadding(pad, dp(12), pad, dp(24));
        scroll.addView(root);

        root.addView(text("原檔傳", 28, true, 0xFF1B1D24));
        root.addView(text("把這支手機的照片「連同拍攝位置」傳給旁邊的手機。接收的手機不用裝 App。　v"
                + versionName(), 14, false, 0xFF6B7080));

        statusBox = new LinearLayout(this);
        statusBox.setOrientation(LinearLayout.VERTICAL);
        statusBox.setPadding(0, dp(16), 0, 0);
        root.addView(statusBox);

        shareBox = new LinearLayout(this);
        shareBox.setOrientation(LinearLayout.VERTICAL);
        shareBox.setPadding(0, dp(16), 0, 0);
        root.addView(shareBox);

        setContentView(scroll);
        Bars.fit(scroll);
    }

    private void refresh() {
        if (statusBox == null) return;
        refreshMain();
        shareBox.addView(controlsPanel());
    }

    private void refreshMain() {
        maybeRequestLocation();
        maybeRequestVideo();
        statusBox.removeAllViews();
        shareBox.removeAllViews();

        boolean full = hasFullMedia(), partial = hasPartialMedia(), loc = hasLocation();

        // --- step 1: permissions ---
        if (full && loc) {
            statusBox.addView(card("✅ 準備好了", "可以讀取所有照片，傳出去會保留拍攝位置。", C_OK, C_OK_BG, null, null));
        } else if (partial) {
            statusBox.addView(card("⚠️ 你只允許了部分照片",
                    "這個模式下 Android 會刪掉照片的位置，而且只能傳你當時勾選的幾張。\n\n"
                            + "請按下方按鈕 → 權限 →「照片和影片」→ 選「全部允許」，再回到這裡。",
                    C_WARN, C_WARN_BG, "去改成「全部允許」", v -> openAppSettings()));
        } else if (full) {
            statusBox.addView(card("❌ 還沒允許讀取照片位置",
                    "不允許的話，傳出去的照片會被系統刪掉位置。\n\n"
                            + "請按下方按鈕 → 權限 →「照片和影片」或「媒體位置」→ 允許，再回到這裡。",
                    C_BAD, C_BAD_BG, "去開啟權限", v -> {
                        askedLocationOnce = false;
                        if (shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_MEDIA_LOCATION)) {
                            maybeRequestLocation();
                        } else {
                            openAppSettings();
                        }
                    }));
        } else {
            statusBox.addView(card("❌ 還沒允許讀取照片",
                    "請按下方按鈕，系統問你時選「全部允許」（不要選「選取照片」）。",
                    C_BAD, C_BAD_BG, "允許讀取照片", v -> {
                        if (shouldShowRequestPermissionRationale(mediaPermissions()[0])) {
                            requestMediaPermission();
                        } else {
                            openAppSettings();
                        }
                    }));
            return;
        }

        // --- step 2: server + QR ---
        if (server == null) {
            try {
                server = ServerHolder.acquire(this);
                token = ServerHolder.token();
            } catch (Exception e) {
                shareBox.addView(card("❌ 無法啟動", e.getMessage(), C_BAD, C_BAD_BG, null, null));
                return;
            }
        }

        // --- step 2: sender chooses photos ---
        int n = ShareState.size();
        // Keep serving in the background (foreground service) while something is shared.
        boolean all = ShareState.isOpenAll();
        if ((n > 0 || all) && !TransferService.sending) TransferService.startSending(this);
        else if (n == 0 && !all && TransferService.sending) TransferService.stopSending(this);
        View.OnClickListener pick = v -> startActivity(new Intent(this, PickerActivity.class));
        if (n == 0) {
            shareBox.addView(card("① 選擇要分享的照片／影片",
                    "對方只看得到你勾選的照片，其他照片完全看不到。\n\n"
                            + "也可以在手機原本的相簿裡選好照片／影片 → 分享 →「原檔傳（保留位置）」。",
                    C_ACC, 0xFFE9EEFB, "選擇照片", pick));
        } else {
            shareBox.addView(card("① 已選 " + n + " 個檔案，分享中",
                    "對方只看得到這 " + n + " 個。改選之後，對方的畫面會自動更新。\n\n"
                            + "可以跳出畫面或關掉螢幕，會在背景繼續分享（通知列顯示「分享中」）。",
                    C_OK, C_OK_BG, "重新選擇", pick));
            Button stop = button("⏹　停止分享", false, v -> {
                ShareState.closeAll();
                ShareState.set(new java.util.ArrayList<>());
                TransferService.stopSending(this);
                Toast.makeText(this, "已停止分享，對方再也拿不到這些檔案", Toast.LENGTH_SHORT).show();
                refresh();
            });
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
            slp.topMargin = dp(8);
            shareBox.addView(stop, slp);
        }
        // Opt-in: let the receiver browse the whole gallery, for a limited time.
        View gap0 = new View(this);
        shareBox.addView(gap0, new LinearLayout.LayoutParams(1, dp(10)));
        if (all) {
            shareBox.addView(card("🔓 整個相簿開放中（剩 " + ShareState.minutesLeft() + " 分鐘）",
                    "對方可以瀏覽並下載這支手機裡所有照片和影片（含位置）。時間到會自動關閉，也不留傳送紀錄。",
                    C_WARN, C_WARN_BG, "立刻關閉開放", v -> {
                        ShareState.closeAll();
                        if (ShareState.size() == 0) TransferService.stopSending(this);
                        refresh();
                    }));
        } else {
            Button openBtn = button("🔓　改成讓對方自己挑（開放整個相簿）", false, v -> confirmOpenAll());
            shareBox.addView(openBtn, new LinearLayout.LayoutParams(-1, -2));
        }
        View gap = new View(this);
        shareBox.addView(gap, new LinearLayout.LayoutParams(1, dp(14)));

        List<String[]> addrs = Net.localAddresses();
        if (addrs.isEmpty()) {
            shareBox.addView(card("📶 還沒有網路",
                    "請先連上 Wi-Fi，或打開這支手機的「個人熱點」，然後按「重新整理」。",
                    C_WARN, C_WARN_BG, "重新整理", v -> refresh()));
            return;
        }
        if (addrIndex >= addrs.size()) addrIndex = 0;
        String[] a = addrs.get(addrIndex);
        String url = "http://" + a[1] + ":" + server.getPort() + "/?k=" + token;

        LinearLayout c = panel(Color.WHITE);
        c.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView h = text("② 讓接收的手機掃這個 QR Code", 18, true, 0xFF1B1D24);
        h.setGravity(Gravity.CENTER);
        c.addView(h);
        TextView sub = text("對方打開「原檔傳」→ 接收照片 → 掃描（推薦）\n沒裝 App 的話用相機掃，會開網頁", 14, false, 0xFF6B7080);
        sub.setGravity(Gravity.CENTER);
        c.addView(sub);

        ImageView qr = new ImageView(this);
        Bitmap bm = Qr.make(url, dp(260));
        if (bm != null) qr.setImageBitmap(bm);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(260), dp(260));
        lp.topMargin = dp(12);
        lp.bottomMargin = dp(12);
        c.addView(qr, lp);

        TextView net = text("目前網路：" + a[0], 14, true, C_ACC);
        net.setGravity(Gravity.CENTER);
        c.addView(net);
        TextView netHint = text(a[2], 13, false, 0xFF6B7080);
        netHint.setGravity(Gravity.CENTER);
        c.addView(netHint);

        TextView manual = text("手動輸入用　位址：" + a[1] + ":" + server.getPort() + "　通行碼：" + token,
                16, true, 0xFF1B1D24);
        manual.setGravity(Gravity.CENTER);
        manual.setPadding(0, dp(8), 0, 0);
        c.addView(manual);

        TextView u = text(url, 13, false, 0xFF6B7080);
        u.setTypeface(Typeface.MONOSPACE);
        u.setGravity(Gravity.CENTER);
        u.setPadding(0, dp(8), 0, 0);
        u.setOnClickListener(v -> copy(url));
        c.addView(u);
        TextView copyHint = text("（點網址可複製）", 12, false, 0xFF9AA0AE);
        copyHint.setGravity(Gravity.CENTER);
        c.addView(copyHint);

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER);
        row.setPadding(0, dp(10), 0, 0);
        if (addrs.size() > 1) {
            row.addView(button("掃不到？換一個網路（" + (addrIndex + 1) + "/" + addrs.size() + "）", false, v -> {
                addrIndex = (addrIndex + 1) % addrs.size();
                refresh();
            }));
        }
        row.addView(button("重新整理", false, v -> refresh()));
        c.addView(row);
        shareBox.addView(c);

        // --- step 3: plain instructions ---
        LinearLayout tips = panel(Color.WHITE);
        tips.addView(text("怎麼用", 16, true, 0xFF1B1D24));
        tips.addView(text(
                "1. 在這支手機選好要分享的照片\n"
                        + "2. 兩支手機連同一個 Wi-Fi；或這支開「個人熱點」，另一支連上它\n"
                        + "3. 另一支手機打開「原檔傳」→ 接收照片 → 掃上面的 QR Code\n"
                        + "4. 照片左下角 📍 = 有位置；⚠ = 拍的時候就沒記錄位置\n\n"
                        + "• 本 App 只在你們兩支手機之間直接傳，不會上傳到任何網路伺服器\n"
                        + "• 分享會在背景持續（跳出畫面、關螢幕都可以），不用時按「停止分享」\n"
                        + "• 掃到卻打不開網頁：多半是 Wi-Fi 擋住手機互連，改用熱點\n"
                        + "• 按「停止分享」後這個 QR Code 就失效，別人拿到也看不到照片",
                14, false, 0xFF3A3F4B));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(14);
        shareBox.addView(tips, tlp);
    }

    /** Grant / revoke permissions and clear the delivery history. */
    private View controlsPanel() {
        LinearLayout p = panel(Color.WHITE);
        p.addView(text("權限與紀錄", 16, true, 0xFF1B1D24));
        String media = hasFullMedia() ? "全部照片 ✅" : hasPartialMedia() ? "部分照片 ⚠️" : "未允許 ❌";
        p.addView(text("讀取照片：" + media + "　照片位置：" + (hasLocation() ? "✅" : "❌")
                + "\n用完建議撤銷權限，下次要用時 App 會再詢問。", 14, false, 0xFF3A3F4B));

        LinearLayout.LayoutParams full = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        full.topMargin = dp(10);

        boolean any = hasFullMedia() || hasPartialMedia() || hasLocation();
        if (any) {
            p.addView(button("用完了：撤銷權限並關閉 App", true, v -> revokeAndExit()), full);
        } else {
            p.addView(button("允許權限", true, v -> {
                askedLocationOnce = false;
                requestMediaPermission();
            }), full);
        }
        LinearLayout.LayoutParams full2 = new LinearLayout.LayoutParams(full);
        p.addView(button("開啟系統權限設定（手動開／關）", false, v -> openAppSettings()), full2);

        int sent = History.count(this);
        LinearLayout.LayoutParams full3 = new LinearLayout.LayoutParams(full);
        p.addView(button("清除「已傳」紀錄（" + sent + " 張）", false, v -> {
            History.clear(this);
            ShareState.bump();
            Toast.makeText(this, "已清除傳出紀錄", Toast.LENGTH_SHORT).show();
            refresh();
        }), full3);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(14);
        p.setLayoutParams(lp);
        return p;
    }

    private void confirmOpenAll() {
        new android.app.AlertDialog.Builder(this)
                .setTitle("開放整個相簿？")
                .setMessage("對方可以瀏覽並下載這支手機裡「所有」照片和影片，包含拍攝位置。\n\n"
                        + "• 30 分鐘後自動關閉，也可以隨時按「立刻關閉開放」或通知列的「停止分享」\n"
                        + "• 這個模式不留傳送紀錄\n"
                        + "• 只對你信任的人、在你們兩支手機之間使用")
                .setPositiveButton("開放 30 分鐘", (d, w) -> {
                    ShareState.openAll(30);
                    TransferService.startSending(this);
                    refresh();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private final android.os.Handler ticker = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (ShareState.isOpenAll() || ShareState.size() > 0) refresh();
            ticker.postDelayed(this, 30_000);
        }
    };

    @Override
    protected void onPause() {
        ticker.removeCallbacks(tick);
        super.onPause();
    }

    private void revokeAndExit() {
        ShareState.closeAll();
        ShareState.set(new java.util.ArrayList<>());
        TransferService.stopSending(this);
        if (Build.VERSION.SDK_INT >= 33) {
            java.util.List<String> perms = new java.util.ArrayList<>();
            perms.add(Manifest.permission.READ_MEDIA_IMAGES);
            perms.add(Manifest.permission.READ_MEDIA_VIDEO);
            perms.add(Manifest.permission.ACCESS_MEDIA_LOCATION);
            if (Build.VERSION.SDK_INT >= 34) perms.add(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED);
            revokeSelfPermissionsOnKill(perms);
            Toast.makeText(this, "已撤銷權限，App 關閉", Toast.LENGTH_LONG).show();
            if (server != null) { ServerHolder.release(); server = null; }
            finishAndRemoveTask();
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                    () -> android.os.Process.killProcess(android.os.Process.myPid()), 800);
        } else {
            Toast.makeText(this, "這個 Android 版本要在系統設定裡手動關閉權限", Toast.LENGTH_LONG).show();
            openAppSettings();
        }
    }

    // ---------- helpers ----------


    private LinearLayout card(String title, String body, int fg, int bg, String btn, View.OnClickListener l) {
        LinearLayout c = panel(bg);
        c.addView(text(title, 18, true, fg));
        TextView b = text(body, 15, false, 0xFF3A3F4B);
        b.setPadding(0, dp(6), 0, 0);
        c.addView(b);
        if (btn != null) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(12);
            c.addView(button(btn, true, l), lp);
        }
        return c;
    }

    private LinearLayout panel(int bg) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16), dp(16), dp(16), dp(16));
        GradientDrawable d = new GradientDrawable();
        d.setColor(bg);
        d.setCornerRadius(dp(16));
        c.setBackground(d);
        return c;
    }

    private Button button(String s, boolean primary, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        b.setTextColor(primary ? Color.WHITE : 0xFF1B1D24);
        GradientDrawable d = new GradientDrawable();
        d.setColor(primary ? C_ACC : 0xFFE7EBF7);
        d.setCornerRadius(dp(24));
        b.setBackground(d);
        b.setPadding(dp(16), dp(8), dp(16), dp(8));
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(4), 0, dp(4), 0);
        b.setLayoutParams(lp);
        return b;
    }

    private void copy(String s) {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText("url", s));
        Toast.makeText(this, "已複製網址", Toast.LENGTH_SHORT).show();
    }



    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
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
