package tw.fcc.origshare;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class MainActivity extends Activity {

    private static final int REQ_MEDIA = 1;
    private static final int REQ_LOCATION = 2;

    private PhotoServer server;
    private String token;
    private TextView permText;
    private LinearLayout urlBox;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        token = newToken();
        buildUi();
        requestMediaPermission();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    @Override
    protected void onDestroy() {
        if (server != null) server.shutdown();
        super.onDestroy();
    }

    // ---------- permissions ----------

    private String[] mediaPermissions() {
        if (Build.VERSION.SDK_INT >= 34) {
            return new String[]{Manifest.permission.READ_MEDIA_IMAGES,
                    Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED};
        } else if (Build.VERSION.SDK_INT >= 33) {
            return new String[]{Manifest.permission.READ_MEDIA_IMAGES};
        }
        return new String[]{Manifest.permission.READ_EXTERNAL_STORAGE};
    }

    boolean hasMedia() {
        if (Build.VERSION.SDK_INT >= 34
                && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)) return true;
        if (Build.VERSION.SDK_INT >= 33) return granted(Manifest.permission.READ_MEDIA_IMAGES);
        return granted(Manifest.permission.READ_EXTERNAL_STORAGE);
    }

    boolean hasFullMedia() {
        if (Build.VERSION.SDK_INT >= 33) return granted(Manifest.permission.READ_MEDIA_IMAGES);
        return granted(Manifest.permission.READ_EXTERNAL_STORAGE);
    }

    boolean hasLocation() {
        return granted(Manifest.permission.ACCESS_MEDIA_LOCATION);
    }

    private boolean granted(String p) {
        return checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestMediaPermission() {
        if (!hasMedia()) {
            requestPermissions(mediaPermissions(), REQ_MEDIA);
        } else {
            requestLocationPermission();
        }
    }

    // Requested after the media permission, as Android expects.
    private void requestLocationPermission() {
        if (!hasLocation()) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_MEDIA_LOCATION}, REQ_LOCATION);
        } else {
            refresh();
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (code == REQ_MEDIA && hasMedia()) {
            requestLocationPermission();
        } else {
            refresh();
        }
    }

    // ---------- UI ----------

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        root.setPadding(pad, dp(36), pad, pad);
        scroll.addView(root);

        TextView title = text("原檔傳 OrigShare", 26, true);
        root.addView(title);
        root.addView(text("v" + versionName() + "　把照片原檔（含拍攝位置）傳給同一個 Wi-Fi 裡的手機", 14, false));

        permText = text("", 16, false);
        permText.setPadding(0, dp(20), 0, dp(8));
        root.addView(permText);

        Button permBtn = new Button(this);
        permBtn.setText("重新授權／開啟 App 權限設定");
        permBtn.setOnClickListener(v -> {
            if (!hasMedia() || !hasLocation()) {
                requestMediaPermission();
            }
            if (hasMedia() && hasLocation()) {
                Toast.makeText(this, "權限都已允許", Toast.LENGTH_SHORT).show();
            } else {
                Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", getPackageName(), null));
                startActivity(i);
            }
        });
        root.addView(permBtn);

        TextView how = text("\n接收端手機：連上同一個 Wi-Fi（或連上這支手機的熱點），用瀏覽器打開下面的網址：", 16, false);
        root.addView(how);

        urlBox = new LinearLayout(this);
        urlBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(urlBox);

        Button refreshBtn = new Button(this);
        refreshBtn.setText("重新整理網址");
        refreshBtn.setOnClickListener(v -> refresh());
        root.addView(refreshBtn);

        root.addView(text("\n提示：\n• 傳送期間請讓這個畫面保持開著，不要切到背景。\n"
                + "• 飯店、咖啡廳 Wi-Fi 常會擋手機互連：改成這支手機開熱點、接收端連上熱點。\n"
                + "• 網址最後的 k= 是這次的通行碼，只有拿到網址的人能看到照片；關掉 App 就失效。", 14, false));

        setContentView(scroll);
    }

    private void refresh() {
        if (permText == null) return;
        String media = hasFullMedia() ? "✅ 已允許（全部照片）"
                : hasMedia() ? "⚠️ 只允許部分照片（只能傳你選的那些）" : "❌ 未允許";
        String loc = hasLocation() ? "✅ 已允許（會保留拍攝位置）"
                : "❌ 未允許：傳出去的照片會被系統刪掉位置！";
        permText.setText("讀取照片：" + media + "\n讀取照片位置：" + loc);

        if (hasMedia() && server == null) {
            try {
                server = new PhotoServer(this, token);
                server.start();
            } catch (Exception e) {
                Toast.makeText(this, "伺服器啟動失敗：" + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        }

        urlBox.removeAllViews();
        if (server == null) {
            urlBox.addView(text("（先允許讀取照片，伺服器才會啟動）", 16, false));
            return;
        }
        List<String[]> addrs = localAddresses();
        if (addrs.isEmpty()) {
            urlBox.addView(text("找不到網路位址：請先連上 Wi-Fi 或打開熱點，再按「重新整理網址」。", 16, false));
        }
        for (String[] a : addrs) {
            String url = "http://" + a[1] + ":" + server.getPort() + "/?k=" + token;
            TextView label = text(a[0], 13, false);
            label.setPadding(0, dp(10), 0, 0);
            urlBox.addView(label);
            TextView u = text(url, 20, true);
            u.setTextIsSelectable(true);
            u.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            u.setOnClickListener(v -> copy(url));
            urlBox.addView(u);
        }
        if (!addrs.isEmpty()) urlBox.addView(text("（點網址可複製）", 12, false));
    }

    private void copy(String s) {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText("url", s));
        Toast.makeText(this, "已複製網址", Toast.LENGTH_SHORT).show();
    }

    /** Returns [label, ipv4] for every usable non-loopback interface. Wi-Fi first. */
    private List<String[]> localAddresses() {
        List<String[]> out = new ArrayList<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                String name = ni.getName();
                if (name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("dummy")
                        || name.startsWith("tun") || name.startsWith("p2p")) continue;
                for (InetAddress ia : Collections.list(ni.getInetAddresses())) {
                    if (ia instanceof Inet4Address && !ia.isLoopbackAddress()) {
                        String label;
                        if (name.equals("wlan0")) label = "Wi-Fi（" + name + "）";
                        else if (name.startsWith("ap") || name.startsWith("swlan") || name.startsWith("wlan"))
                            label = "熱點（" + name + "）";
                        else label = name;
                        String[] row = {label, ia.getHostAddress()};
                        if (name.equals("wlan0")) out.add(0, row); else out.add(row);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private String newToken() {
        SecureRandom r = new SecureRandom();
        String chars = "abcdefghjkmnpqrstuvwxyz23456789";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 6; i++) sb.append(chars.charAt(r.nextInt(chars.length())));
        return sb.toString();
    }

    String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    private TextView text(String s, int sp, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setGravity(Gravity.START);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
