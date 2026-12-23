package tw.fcc.origshare;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.UUID;

/** Stable random id for this install, so a receiver can tell senders apart. */
final class Ids {
    private Ids() { }

    static synchronized String senderId(Context c) {
        SharedPreferences p = c.getApplicationContext().getSharedPreferences("ids", Context.MODE_PRIVATE);
        String id = p.getString("sid", null);
        if (id == null) {
            id = UUID.randomUUID().toString().substring(0, 8);
            p.edit().putString("sid", id).apply();
        }
        return id;
    }
}
