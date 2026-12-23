package tw.fcc.origshare;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** Checks GitHub Releases for a newer APK and asks before downloading it. */
final class Updater {
    private Updater() { }

    private static final String API = "https://api.github.com/repos/fcc719/origshare/releases/latest";

    /** @param manual true = user pressed the button: always report the result. */
    static void check(Activity a, boolean manual) {
        Handler ui = new Handler(Looper.getMainLooper());
        if (manual) Toast.makeText(a, "檢查更新中…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(API).openConnection();
                c.setConnectTimeout(6000);
                c.setReadTimeout(10000);
                c.setRequestProperty("Accept", "application/vnd.github+json");
                String body;
                try (InputStream in = c.getInputStream()) {
                    ByteArrayOutputStream b = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int r;
                    while ((r = in.read(buf)) != -1) b.write(buf, 0, r);
                    body = b.toString("UTF-8");
                } finally {
                    c.disconnect();
                }
                JSONObject j = new JSONObject(body);
                String latest = j.optString("tag_name").replaceFirst("^v", "");
                String notes = j.optString("body", "").trim();
                String apk = null;
                JSONArray assets = j.optJSONArray("assets");
                for (int i = 0; assets != null && i < assets.length(); i++) {
                    JSONObject as = assets.getJSONObject(i);
                    if (as.optString("name").endsWith(".apk")) apk = as.optString("browser_download_url");
                }
                String current = a.getPackageManager().getPackageInfo(a.getPackageName(), 0).versionName;
                final String fApk = apk;
                ui.post(() -> {
                    if (a.isFinishing()) return;
                    if (fApk != null && newer(latest, current)) {
                        new AlertDialog.Builder(a)
                                .setTitle("有新版本 v" + latest)
                                .setMessage("目前是 v" + current + "。\n\n"
                                        + (notes.isEmpty() ? "" : notes + "\n\n")
                                        + "按「下載」會用瀏覽器下載新版 APK，下載完點開通知即可覆蓋安裝，照片與紀錄都會保留。")
                                .setPositiveButton("下載", (d, w) ->
                                        a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(fApk))))
                                .setNegativeButton("以後再說", null)
                                .show();
                    } else if (manual) {
                        Toast.makeText(a, "已經是最新版 v" + current, Toast.LENGTH_LONG).show();
                    }
                });
            } catch (Exception e) {
                if (manual) ui.post(() -> Toast.makeText(a,
                        "連不到 GitHub，無法檢查更新（在中國大陸可能需要翻牆）", Toast.LENGTH_LONG).show());
            }
        }).start();
    }

    /** Semantic version compare: is a > b ? */
    static boolean newer(String a, String b) {
        String[] x = a.split("\\."), y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length ? parse(x[i]) : 0, q = i < y.length ? parse(y[i]) : 0;
            if (p != q) return p > q;
        }
        return false;
    }

    private static int parse(String s) {
        try { return Integer.parseInt(s.replaceAll("\\D.*", "")); } catch (Exception e) { return 0; }
    }
}
