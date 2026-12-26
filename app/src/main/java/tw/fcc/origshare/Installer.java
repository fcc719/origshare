package tw.fcc.origshare;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Downloads an APK and launches the system installer with THIS app as the install source.
 * The "install unknown apps" permission is then granted once to 原檔傳; later updates only show
 * the unavoidable final confirm dialog. Works for GitHub URLs and for a peer phone's /app.apk.
 */
final class Installer {
    private Installer() { }

    static void downloadAndInstall(Activity a, String url, String versionLabel) {
        // One-time: allow this app to install packages.
        if (!a.getPackageManager().canRequestPackageInstalls()) {
            new AlertDialog.Builder(a)
                    .setTitle("只需設定一次")
                    .setMessage("要讓「原檔傳」自己安裝更新，請在接下來的畫面把「允許安裝未知應用程式」打開，"
                            + "然後返回再按一次下載。設定一次之後，以後更新只要按一下確認即可。")
                    .setPositiveButton("去設定", (d, w) -> {
                        try {
                            a.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:" + a.getPackageName())));
                        } catch (Exception e) {
                            a.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES));
                        }
                    })
                    .setNegativeButton("取消", null)
                    .show();
            return;
        }

        Handler ui = new Handler(Looper.getMainLooper());
        ProgressDialog pd = new ProgressDialog(a);
        pd.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        pd.setTitle("下載新版 " + (versionLabel == null ? "" : "v" + versionLabel));
        pd.setMessage("下載中…");
        pd.setCancelable(false);
        pd.setMax(100);
        pd.show();

        new Thread(() -> {
            File out = new File(a.getCacheDir(), "update.apk");
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(8000);
                c.setReadTimeout(30000);
                c.setInstanceFollowRedirects(true);
                int code = c.getResponseCode();
                if (code / 100 == 3) {
                    String loc = c.getHeaderField("Location");
                    c.disconnect();
                    c = (HttpURLConnection) new URL(loc).openConnection();
                    c.setConnectTimeout(8000);
                    c.setReadTimeout(30000);
                }
                long total = c.getContentLengthLong();
                try (InputStream in = c.getInputStream(); OutputStream os = new FileOutputStream(out)) {
                    byte[] buf = new byte[128 * 1024];
                    long got = 0;
                    int r;
                    long last = 0;
                    while ((r = in.read(buf)) != -1) {
                        os.write(buf, 0, r);
                        got += r;
                        long now = System.currentTimeMillis();
                        if (total > 0 && now - last > 150) {
                            last = now;
                            int pct = (int) (got * 100 / total);
                            ui.post(() -> pd.setProgress(pct));
                        }
                    }
                } finally {
                    c.disconnect();
                }
                ui.post(() -> {
                    pd.dismiss();
                    try {
                        Uri uri = FileProvider.getUriForFile(a, a.getPackageName() + ".fileprovider", out);
                        Intent i = new Intent(Intent.ACTION_VIEW);
                        i.setDataAndType(uri, "application/vnd.android.package-archive");
                        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                        a.startActivity(i);
                    } catch (Exception e) {
                        Toast.makeText(a, "無法開啟安裝程式：" + e.getMessage(), Toast.LENGTH_LONG).show();
                    }
                });
            } catch (Exception e) {
                ui.post(() -> {
                    pd.dismiss();
                    Toast.makeText(a, "下載失敗：" + e.getMessage(), Toast.LENGTH_LONG).show();
                });
            }
        }).start();
    }
}
