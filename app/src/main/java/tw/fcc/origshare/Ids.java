package tw.fcc.origshare;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.UUID;

/** Stable random id for this install, so a receiver can tell senders apart. */
final class Ids {
    private Ids() { }

    /** This phone as a receiver: random id + a readable name for the sender's records. */
    static synchronized String receiverId(Context c) {
        SharedPreferences p = c.getApplicationContext().getSharedPreferences("ids", Context.MODE_PRIVATE);
        String id = p.getString("rid", null);
        if (id == null) {
            id = UUID.randomUUID().toString().substring(0, 8);
            p.edit().putString("rid", id).apply();
        }
        return id;
    }

    static String deviceName() {
        String m = android.os.Build.MANUFACTURER, model = android.os.Build.MODEL;
        if (model.toLowerCase().startsWith(m.toLowerCase())) return model;
        return m.substring(0, 1).toUpperCase() + m.substring(1) + " " + model;
    }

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
