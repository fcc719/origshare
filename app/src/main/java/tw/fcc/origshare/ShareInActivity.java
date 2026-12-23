package tw.fcc.origshare;

import android.app.Activity;
import android.content.ContentUris;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Receives "Share → 原檔傳" from the phone's own gallery.
 * We do NOT use the shared stream (galleries may strip location from it). Instead each shared
 * item is matched back to its MediaStore entry and served as the original, like a normal pick.
 */
public class ShareInActivity extends Activity {

    private final List<Uri> uris = new ArrayList<>();

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Intent in = getIntent();
        if (Intent.ACTION_SEND.equals(in.getAction())) {
            Uri u = in.getParcelableExtra(Intent.EXTRA_STREAM);
            if (u != null) uris.add(u);
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(in.getAction())) {
            ArrayList<Uri> list = in.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (list != null) uris.addAll(list);
        }
        String[] need = android.os.Build.VERSION.SDK_INT >= 33
                ? new String[]{android.Manifest.permission.READ_MEDIA_IMAGES, android.Manifest.permission.READ_MEDIA_VIDEO,
                android.Manifest.permission.ACCESS_MEDIA_LOCATION}
                : new String[]{android.Manifest.permission.READ_EXTERNAL_STORAGE, android.Manifest.permission.ACCESS_MEDIA_LOCATION};
        boolean ok = true;
        for (String p : need) ok &= checkSelfPermission(p) == android.content.pm.PackageManager.PERMISSION_GRANTED;
        if (ok) process(); else requestPermissions(need, 1);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        process();
    }

    private void process() {

        Set<Long> ids = new LinkedHashSet<>();
        int missed = 0;
        for (Uri u : uris) {
            Long id = resolve(u);
            if (id != null) ids.add(id); else missed++;
        }

        if (ids.isEmpty()) {
            Toast.makeText(this, "這些項目找不到原始檔（可能是雲端照片或其他 App 的檔案），無法用原檔傳分享",
                    Toast.LENGTH_LONG).show();
        } else {
            ShareState.set(new ArrayList<>(ids));
            if (missed > 0) {
                Toast.makeText(this, "已加入 " + ids.size() + " 個；另有 " + missed + " 個找不到原始檔，已略過",
                        Toast.LENGTH_LONG).show();
            }
            Intent go = new Intent(this, SendActivity.class);
            go.putExtra(SendActivity.EXTRA_FROM_SHARE, true);
            go.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(go);
        }
        finish();
    }

    /** MediaStore id for a shared uri, or null. */
    private Long resolve(Uri u) {
        try {
            // 1. Already a MediaStore uri: content://media/external/images/media/123 (or video/file)
            if ("media".equals(u.getAuthority())) {
                String path = u.getPath() == null ? "" : u.getPath();
                if (path.contains("/images/media/") || path.contains("/video/media/") || path.contains("/file/")) {
                    long id = ContentUris.parseId(u);
                    if (Media.item(this, id) != null) return id;
                }
            }
            // 2. Gallery's own provider: match by file name + size in MediaStore
            String name = null;
            long size = -1;
            try (Cursor c = getContentResolver().query(u,
                    new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    name = c.getString(0);
                    size = c.isNull(1) ? -1 : c.getLong(1);
                }
            }
            if (name == null) return null;
            String sel = MediaStore.MediaColumns.DISPLAY_NAME + "=?" + (size > 0 ? " AND " + MediaStore.MediaColumns.SIZE + "=?" : "");
            String[] args = size > 0 ? new String[]{name, String.valueOf(size)} : new String[]{name};
            try (Cursor c = getContentResolver().query(Media.FILES, new String[]{MediaStore.MediaColumns._ID},
                    sel, args, MediaStore.MediaColumns.DATE_ADDED + " DESC")) {
                if (c != null && c.moveToFirst()) return c.getLong(0);
            }
        } catch (Exception ignored) { }
        return null;
    }
}
