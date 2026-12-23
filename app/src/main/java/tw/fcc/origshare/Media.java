package tw.fcc.origshare;

import android.Manifest;
import android.content.ContentUris;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.media.ExifInterface;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/** Photos AND videos from MediaStore, always read as originals so GPS survives. */
final class Media {
    private Media() { }

    static final Uri FILES = MediaStore.Files.getContentUri("external");
    private static final String TYPE = MediaStore.Files.FileColumns.MEDIA_TYPE;
    private static final int T_IMAGE = MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE;
    private static final int T_VIDEO = MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO;

    static final class Item {
        long id, size, taken, added, duration;
        int width, height;
        String name, mime, folder;
        boolean video;

        Uri uri() {
            return ContentUris.withAppendedId(video ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    : MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id);
        }
    }

    private static final String[] COLS = {
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_TAKEN,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.MIME_TYPE,
            TYPE,
            MediaStore.MediaColumns.DURATION,
            MediaStore.MediaColumns.WIDTH,
            MediaStore.MediaColumns.HEIGHT,
            MediaStore.MediaColumns.RELATIVE_PATH,
    };

    private static Item read(Cursor c) {
        Item it = new Item();
        it.id = c.getLong(0);
        it.name = c.getString(1);
        it.size = c.getLong(2);
        long taken = c.isNull(3) ? 0 : c.getLong(3);
        it.added = c.getLong(4) * 1000L;
        it.taken = taken > 0 ? taken : it.added;
        it.mime = c.getString(5);
        it.video = c.getInt(6) == T_VIDEO;
        it.duration = c.isNull(7) ? 0 : c.getLong(7);
        it.width = c.isNull(8) ? 0 : c.getInt(8);
        it.height = c.isNull(9) ? 0 : c.getInt(9);
        it.folder = c.getString(10) == null ? "" : c.getString(10);
        if (it.name == null) it.name = (it.video ? "VID_" : "IMG_") + it.id;
        if (it.mime == null) it.mime = it.video ? "video/mp4" : "image/jpeg";
        return it;
    }

    static Item item(Context c, long id) {
        try (Cursor cur = c.getContentResolver().query(FILES, COLS,
                MediaStore.MediaColumns._ID + "=? AND " + TYPE + " IN (" + T_IMAGE + "," + T_VIDEO + ")",
                new String[]{String.valueOf(id)}, null)) {
            if (cur != null && cur.moveToFirst()) return read(cur);
        } catch (Exception ignored) { }
        return null;
    }

    /** Newest first. */
    static List<Item> all(Context c, boolean images, boolean videos) {
        List<Item> out = new ArrayList<>();
        String types = images && videos ? T_IMAGE + "," + T_VIDEO : images ? "" + T_IMAGE : "" + T_VIDEO;
        try (Cursor cur = c.getContentResolver().query(FILES, COLS, TYPE + " IN (" + types + ")", null,
                MediaStore.MediaColumns.DATE_ADDED + " DESC")) {
            while (cur != null && cur.moveToNext()) out.add(read(cur));
        } catch (Exception ignored) { }
        return out;
    }

    static boolean hasLocationPermission(Context c) {
        return c.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    /** Original, un-redacted uri when we may; plain uri otherwise. */
    static Uri original(Context c, Item it) {
        Uri u = it.uri();
        return hasLocationPermission(c) ? MediaStore.setRequireOriginal(u) : u;
    }

    static ParcelFileDescriptor openFd(Context c, Item it) {
        try {
            return c.getContentResolver().openFileDescriptor(original(c, it), "r");
        } catch (Exception e) {
            try { return c.getContentResolver().openFileDescriptor(it.uri(), "r"); }
            catch (Exception e2) { return null; }
        }
    }

    static InputStream open(Context c, Item it) throws Exception {
        try {
            return c.getContentResolver().openInputStream(original(c, it));
        } catch (Exception e) {
            return c.getContentResolver().openInputStream(it.uri());
        }
    }

    /** 1 = has location, 0 = none, -1 = could not read. */
    static int location(Context c, Item it) {
        if (it.video) {
            ParcelFileDescriptor pfd = openFd(c, it);
            if (pfd == null) return -1;
            MediaMetadataRetriever r = new MediaMetadataRetriever();
            try (ParcelFileDescriptor p = pfd) {
                r.setDataSource(p.getFileDescriptor());
                String loc = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION);
                return loc != null && !loc.trim().isEmpty() ? 1 : 0;
            } catch (Exception e) {
                return -1;
            } finally {
                try { r.release(); } catch (Exception ignored) { }
            }
        }
        try (InputStream in = open(c, it)) {
            if (in == null) return -1;
            return new ExifInterface(in).getLatLong(new float[2]) ? 1 : 0;
        } catch (Exception e) {
            return -1;
        }
    }

    static String duration(long ms) {
        long s = ms / 1000;
        return s >= 3600 ? String.format(java.util.Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
                : String.format(java.util.Locale.US, "%d:%02d", s / 60, s % 60);
    }
}
