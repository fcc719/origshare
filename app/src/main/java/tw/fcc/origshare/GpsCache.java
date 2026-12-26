package tw.fcc.origshare;

import android.content.Context;

import java.io.File;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Remembers each photo/video's location status (1 has, 0 none, -1 unreadable) so the picker's
 * "exclude no-location" filter doesn't rescan the whole gallery every time it opens.
 * Keyed by MediaStore id (stable; a replaced file gets a new id). Persisted as a small CSV.
 */
final class GpsCache {
    private GpsCache() { }

    private static final ConcurrentHashMap<Long, Integer> map = new ConcurrentHashMap<>();
    private static boolean loaded = false;

    static synchronized void load(Context c) {
        if (loaded) return;
        loaded = true;
        File f = new File(c.getFilesDir(), "gpscache.csv");
        if (!f.exists()) return;
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(f))) {
            String line;
            while ((line = r.readLine()) != null) {
                int comma = line.indexOf(',');
                if (comma <= 0) continue;
                try {
                    map.put(Long.parseLong(line.substring(0, comma)),
                            Integer.parseInt(line.substring(comma + 1).trim()));
                } catch (Exception ignored) { }
            }
        } catch (Exception ignored) { }
    }

    static Integer get(long id) {
        return map.get(id);
    }

    static void put(long id, int v) {
        map.put(id, v);
    }

    /** Resolve via cache or by reading the file; caches the result. */
    static int resolve(Context c, Media.Item it) {
        Integer v = map.get(it.id);
        if (v != null) return v;
        int r = Media.location(c, it);
        map.put(it.id, r);
        return r;
    }

    static synchronized void save(Context c) {
        File f = new File(c.getFilesDir(), "gpscache.csv");
        try (java.io.BufferedWriter w = new java.io.BufferedWriter(new java.io.FileWriter(f))) {
            for (java.util.Map.Entry<Long, Integer> e : map.entrySet()) {
                w.write(e.getKey() + "," + e.getValue());
                w.newLine();
            }
        } catch (Exception ignored) { }
    }
}
