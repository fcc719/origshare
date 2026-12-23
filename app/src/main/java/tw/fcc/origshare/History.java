package tw.fcc.origshare;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Delivery records kept on the sender: photo id → { receiver id → receiver name }.
 * A photo counts as delivered to a receiver only after that receiver's app confirmed the save.
 */
final class History {
    private History() { }

    private static final String PREFS = "history", KEY = "byReceiver";
    private static JSONObject cache;

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static JSONObject load(Context c) {
        if (cache == null) {
            try { cache = new JSONObject(prefs(c).getString(KEY, "{}")); }
            catch (Exception e) { cache = new JSONObject(); }
        }
        return cache;
    }

    private static void save(Context c) {
        prefs(c).edit().putString(KEY, cache.toString()).apply();
    }

    static synchronized void markSent(Context c, long id, String rid, String rname) {
        try {
            JSONObject all = load(c);
            JSONObject who = all.optJSONObject(String.valueOf(id));
            if (who == null) { who = new JSONObject(); all.put(String.valueOf(id), who); }
            who.put(rid == null || rid.isEmpty() ? "?" : rid, rname == null || rname.isEmpty() ? "未知裝置" : rname);
            save(c);
        } catch (Exception ignored) { }
    }

    /** Did this particular receiver already get the photo? */
    static synchronized boolean sentTo(Context c, long id, String rid) {
        JSONObject who = load(c).optJSONObject(String.valueOf(id));
        return who != null && rid != null && who.has(rid);
    }

    /** Names of every receiver that got this photo. */
    static synchronized List<String> receivers(Context c, long id) {
        List<String> out = new ArrayList<>();
        JSONObject who = load(c).optJSONObject(String.valueOf(id));
        if (who == null) return out;
        for (Iterator<String> it = who.keys(); it.hasNext(); ) out.add(who.optString(it.next()));
        return out;
    }

    static synchronized int count(Context c) {
        return load(c).length();
    }

    static synchronized void clear(Context c) {
        cache = new JSONObject();
        prefs(c).edit().remove(KEY).remove("sent").apply();
    }
}
