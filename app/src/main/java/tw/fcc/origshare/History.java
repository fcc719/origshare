package tw.fcc.origshare;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.HashSet;
import java.util.Set;

/** Which photos were fully delivered at least once (kept on the sender, across launches). */
final class History {
    private History() { }

    private static final String PREFS = "history", KEY = "sent";
    private static Set<String> cache;

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static synchronized Set<String> load(Context c) {
        if (cache == null) cache = new HashSet<>(prefs(c).getStringSet(KEY, new HashSet<>()));
        return cache;
    }

    static synchronized boolean isSent(Context c, long id) {
        return load(c).contains(String.valueOf(id));
    }

    static synchronized void markSent(Context c, long id) {
        if (load(c).add(String.valueOf(id))) {
            prefs(c).edit().putStringSet(KEY, new HashSet<>(cache)).apply();
        }
    }

    static synchronized int count(Context c) {
        return load(c).size();
    }

    static synchronized void clear(Context c) {
        load(c).clear();
        prefs(c).edit().remove(KEY).apply();
    }
}
