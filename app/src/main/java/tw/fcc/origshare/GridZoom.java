package tw.fcc.origshare;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.ScaleGestureDetector;
import android.widget.GridView;

import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;

/** Pinch a grid to change how many columns it shows (2–7), plus a big long-press preview. */
final class GridZoom {
    private GridZoom() { }

    static int columns(Context c, String key, int def) {
        return c.getSharedPreferences("ui", Context.MODE_PRIVATE).getInt(key, def);
    }

    /** Thumbnail edge in px that looks sharp at the current column count. */
    static int thumbPx(Context c, int columns) {
        int w = c.getResources().getDisplayMetrics().widthPixels;
        return Math.max(160, Math.min(720, w / columns));
    }

    static void attach(GridView grid, String key, Runnable onChanged) {
        Context c = grid.getContext();
        final float[] acc = {1f};
        ScaleGestureDetector det = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScaleBegin(ScaleGestureDetector d) { acc[0] = 1f; return true; }

            @Override public boolean onScale(ScaleGestureDetector d) {
                acc[0] *= d.getScaleFactor();
                int cols = grid.getNumColumns();
                int next = cols;
                if (acc[0] > 1.25f && cols > 2) next = cols - 1;        // spread fingers: bigger photos
                else if (acc[0] < 0.8f && cols < 7) next = cols + 1;    // pinch: more photos
                if (next != cols) {
                    acc[0] = 1f;
                    grid.setNumColumns(next);
                    c.getSharedPreferences("ui", Context.MODE_PRIVATE).edit().putInt(key, next).apply();
                    onChanged.run();
                }
                return true;
            }
        });
        grid.setOnTouchListener((v, e) -> {
            det.onTouchEvent(e);
            return e.getPointerCount() > 1;   // two fingers: zoom; one finger: normal scroll / tap
        });
    }

    static void attachRecycler(RecyclerView rv, GridLayoutManager glm, String key, Runnable onChanged) {
        Context c = rv.getContext();
        final float[] acc = {1f};
        ScaleGestureDetector det = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScaleBegin(ScaleGestureDetector dd) { acc[0] = 1f; return true; }

            @Override public boolean onScale(ScaleGestureDetector dd) {
                acc[0] *= dd.getScaleFactor();
                int cols = glm.getSpanCount(), next = cols;
                if (acc[0] > 1.25f && cols > 2) next = cols - 1;
                else if (acc[0] < 0.8f && cols < 7) next = cols + 1;
                if (next != cols) {
                    acc[0] = 1f;
                    glm.setSpanCount(next);
                    glm.getSpanSizeLookup().invalidateSpanIndexCache();
                    c.getSharedPreferences("ui", Context.MODE_PRIVATE).edit().putInt(key, next).apply();
                    onChanged.run();
                }
                return true;
            }
        });
        rv.addOnItemTouchListener(new RecyclerView.SimpleOnItemTouchListener() {
            @Override public boolean onInterceptTouchEvent(RecyclerView r, android.view.MotionEvent e) {
                det.onTouchEvent(e);
                return e.getPointerCount() > 1;
            }
            @Override public void onTouchEvent(RecyclerView r, android.view.MotionEvent e) {
                det.onTouchEvent(e);
            }
        });
    }

    /** Big preview dialog. The bitmap loads in the background. */
    static void preview(Activity a, ExecutorService pool, Callable<Bitmap> loader, String caption,
                        String extraButton, Runnable extraAction) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(Color.BLACK);
        ImageView img = new ImageView(a);
        img.setAdjustViewBounds(true);
        img.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int h = Math.round(a.getResources().getDisplayMetrics().heightPixels * 0.6f);
        box.addView(img, new LinearLayout.LayoutParams(-1, h));
        TextView t = new TextView(a);
        t.setText(caption);
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        int p = Math.round(12 * a.getResources().getDisplayMetrics().density);
        t.setPadding(p, p, p, p);
        box.addView(t);
        AlertDialog.Builder b = new AlertDialog.Builder(a).setView(box).setPositiveButton("關閉", null);
        if (extraButton != null) b.setNeutralButton(extraButton, (d, w) -> extraAction.run());
        AlertDialog dlg = b.show();
        Handler ui = new Handler(Looper.getMainLooper());
        pool.execute(() -> {
            try {
                Bitmap bm = loader.call();
                ui.post(() -> { if (dlg.isShowing() && bm != null) img.setImageBitmap(bm); });
            } catch (Exception ignored) { }
        });
    }
}
