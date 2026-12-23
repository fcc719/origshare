package tw.fcc.origshare;

import android.view.View;
import android.view.WindowInsets;

/**
 * Android 15 draws apps edge-to-edge, under the status and navigation bars.
 * Add the bar sizes to a view's own padding so nothing hides behind them.
 */
final class Bars {
    private Bars() { }

    static void fit(View v) {
        final int l = v.getPaddingLeft(), t = v.getPaddingTop(), r = v.getPaddingRight(), b = v.getPaddingBottom();
        v.setOnApplyWindowInsetsListener((view, ins) -> {
            android.graphics.Insets s = ins.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(l + s.left, t + s.top, r + s.right, b + s.bottom);
            return ins;
        });
        v.requestApplyInsets();
    }
}
