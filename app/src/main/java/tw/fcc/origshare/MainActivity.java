package tw.fcc.origshare;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Start screen: send or receive. */
public class MainActivity extends Activity {

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFFF6F7FB);
        root.setPadding(dp(20), dp(24), dp(20), dp(20));

        root.addView(text("原檔傳", 30, true, 0xFF1B1D24));
        root.addView(text("在兩支手機之間直接傳照片和影片，保留拍攝位置。不經過任何網路伺服器。", 15, false, 0xFF6B7080));

        root.addView(choice("📤　傳出照片", "從這支手機選照片或影片，讓另一支手機來拿",
                0xFF2F5BD3, Color.WHITE, () -> startActivity(new Intent(this, SendActivity.class))), lp(22));
        root.addView(choice("📥　接收照片", "掃對方畫面上的 QR Code，照片存進這支手機的「原檔傳」相簿",
                Color.WHITE, 0xFF1B1D24, () -> startActivity(new Intent(this, ReceiveActivity.class))), lp(14));
        root.addView(choice("🧹　整理重複照片", "找出完全相同、或只差拍攝資訊的照片和影片，選好後移到垃圾桶",
                Color.WHITE, 0xFF1B1D24, () -> startActivity(new Intent(this, DedupActivity.class))), lp(14));
        root.addView(choice("📲　分享這個 App", "顯示 QR Code，對方一掃就能下載安裝",
                Color.WHITE, 0xFF1B1D24, () -> startActivity(new Intent(this, ShareAppActivity.class))), lp(14));

        TextView v = text("v" + versionName() + "　·　檢查更新", 13, false, 0xFF2F5BD3);
        v.setGravity(Gravity.CENTER);
        v.setPadding(0, dp(10), 0, dp(10));
        v.setOnClickListener(x -> Updater.check(this, true));
        root.addView(v, lp(28));
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.setBackgroundColor(0xFFF6F7FB);
        sv.setClipToPadding(false);
        sv.addView(root);
        setContentView(sv);
        Bars.fit(sv);
        Updater.check(this, false);
        if (android.os.Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED
                && !getSharedPreferences("ui", MODE_PRIVATE).getBoolean("asked_notif", false)) {
            getSharedPreferences("ui", MODE_PRIVATE).edit().putBoolean("asked_notif", true).apply();
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 9);
        }   // quiet: only speaks up when a newer version exists
    }

    private LinearLayout.LayoutParams lp(int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(top);
        return p;
    }

    private LinearLayout choice(String title, String sub, int bg, int fg, Runnable r) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(20), dp(22), dp(20), dp(22));
        GradientDrawable d = new GradientDrawable();
        d.setColor(bg);
        d.setCornerRadius(dp(18));
        if (bg == Color.WHITE) d.setStroke(dp(1), 0xFFDDE1EA);
        c.setBackground(d);
        c.addView(text(title, 22, true, fg));
        TextView s = text(sub, 14, false, bg == Color.WHITE ? 0xFF6B7080 : 0xFFDDE5FF);
        s.setPadding(0, dp(4), 0, 0);
        c.addView(s);
        c.setOnClickListener(v -> r.run());
        return c;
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
