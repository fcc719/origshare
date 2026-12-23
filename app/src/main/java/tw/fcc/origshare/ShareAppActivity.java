package tw.fcc.origshare;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/**
 * Hand the app to someone else:
 *  A. from this phone over Wi-Fi/hotspot (no internet needed — works for a phone that can't reach GitHub)
 *  B. from GitHub (always the latest version, needs internet)
 */
public class ShareAppActivity extends Activity {

    static final String GITHUB_APK = "https://github.com/fcc719/origshare/releases/latest/download/OrigShare.apk";

    private PhotoServer server;
    private LinearLayout box;
    private int addrIndex = 0;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        ScrollView scroll = new ScrollView(this);
        scroll.setClipToPadding(false);
        scroll.setBackgroundColor(0xFFF6F7FB);
        box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(12), dp(18), dp(24));
        scroll.addView(box);
        setContentView(scroll);
        Bars.fit(scroll);
        try {
            server = ServerHolder.acquire(this);
        } catch (Exception ignored) { }
        render();
    }

    @Override
    protected void onDestroy() {
        if (server != null) ServerHolder.release();
        super.onDestroy();
    }

    private void render() {
        box.removeAllViews();
        box.addView(text("分享這個 App", 26, true, 0xFF1B1D24));
        box.addView(text("讓對方用手機相機掃 QR Code，就能下載安裝「原檔傳」。", 14, false, 0xFF6B7080));

        // A. local
        LinearLayout a = panel();
        a.addView(text("A. 從這支手機直接下載（推薦）", 17, true, 0xFF2F5BD3));
        a.addView(text("不用網路，也不用連 GitHub。對方要連同一個 Wi-Fi，或連上這支手機的熱點。", 13, false, 0xFF3A3F4B));
        List<String[]> addrs = Net.localAddresses();
        if (server == null || addrs.isEmpty()) {
            a.addView(text("\n⚠ 還沒有網路：請先連 Wi-Fi 或打開「個人熱點」，再按「重新整理」。", 14, true, 0xFFB54708));
        } else {
            if (addrIndex >= addrs.size()) addrIndex = 0;
            String[] ad = addrs.get(addrIndex);
            String url = "http://" + ad[1] + ":" + server.getPort() + "/app.apk";
            addQr(a, url);
            a.addView(center(text("目前網路：" + ad[0], 14, true, 0xFF2F5BD3)));
            a.addView(center(text(url, 12, false, 0xFF6B7080)));
            if (addrs.size() > 1) {
                Button sw = button("掃不到？換一個網路（" + (addrIndex + 1) + "/" + addrs.size() + "）");
                sw.setOnClickListener(v -> { addrIndex = (addrIndex + 1) % addrs.size(); render(); });
                a.addView(sw, lp(8));
            }
        }
        Button r = button("重新整理");
        r.setOnClickListener(v -> render());
        a.addView(r, lp(8));
        box.addView(a, lp(16));

        // B. GitHub
        LinearLayout g = panel();
        g.addView(text("B. 從 GitHub 下載最新版", 17, true, 0xFF1B1D24));
        g.addView(text("需要網路。中國大陸可能連不上，請改用 A。", 13, false, 0xFF3A3F4B));
        addQr(g, GITHUB_APK);
        g.addView(center(text("github.com/fcc719/origshare", 12, false, 0xFF6B7080)));
        box.addView(g, lp(14));

        LinearLayout tip = panel();
        tip.addView(text("對方安裝時", 15, true, 0xFF1B1D24));
        tip.addView(text("1. 掃 QR Code → 瀏覽器下載 APK\n"
                + "2. 點開下載好的檔案 → 系統問「允許安裝未知應用程式」→ 允許\n"
                + "3. 陸版小米／紅米可能跳出「安全檢查」，選「繼續安裝」\n"
                + "4. 之後新版會在 App 裡自動提醒（需要能連 GitHub）", 13, false, 0xFF3A3F4B));
        box.addView(tip, lp(14));
    }

    private void addQr(LinearLayout parent, String content) {
        ImageView qr = new ImageView(this);
        Bitmap bm = Qr.make(content, dp(220));
        if (bm != null) qr.setImageBitmap(bm);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(220), dp(220));
        p.gravity = Gravity.CENTER_HORIZONTAL;
        p.topMargin = dp(10);
        p.bottomMargin = dp(6);
        parent.addView(qr, p);
    }

    private TextView center(TextView t) {
        t.setGravity(Gravity.CENTER);
        return t;
    }

    private LinearLayout panel() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16), dp(14), dp(16), dp(14));
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.WHITE);
        d.setCornerRadius(dp(16));
        c.setBackground(d);
        return c;
    }

    private LinearLayout.LayoutParams lp(int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(top);
        return p;
    }

    private Button button(String s) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextColor(0xFF1B1D24);
        GradientDrawable d = new GradientDrawable();
        d.setColor(0xFFE7EBF7);
        d.setCornerRadius(dp(22));
        b.setBackground(d);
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
