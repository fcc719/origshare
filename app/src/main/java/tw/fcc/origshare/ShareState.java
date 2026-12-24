package tw.fcc.origshare;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** The photos the SENDER chose to share. The server serves nothing outside this set. */
final class ShareState {
    private ShareState() { }

    private static final Set<Long> selected = new LinkedHashSet<>();
    private static int version = 0;
    private static int served = 0;

    static synchronized void set(List<Long> ids) {
        served = 0;
        selected.clear();
        selected.addAll(ids);
        version++;
    }

    // "Open whole gallery": the sender lets the receiver browse everything, for a limited time.
    private static long openUntil = 0;

    static synchronized void openAll(int minutes) {
        openUntil = System.currentTimeMillis() + minutes * 60_000L;
        served = 0;
        version++;
    }

    static synchronized void closeAll() {
        if (openUntil != 0) { openUntil = 0; version++; }
    }

    /** Also expires the window when its time is up. */
    static synchronized boolean isOpenAll() {
        if (openUntil != 0 && System.currentTimeMillis() > openUntil) { openUntil = 0; version++; }
        return openUntil != 0;
    }

    static synchronized int minutesLeft() {
        return isOpenAll() ? (int) Math.ceil((openUntil - System.currentTimeMillis()) / 60_000.0) : 0;
    }

    /** Anything to serve at all? */
    static synchronized boolean active() {
        return isOpenAll() || !selected.isEmpty();
    }

    static synchronized boolean contains(long id) {
        return isOpenAll() || selected.contains(id);
    }

    static synchronized List<Long> list() {
        return new ArrayList<>(selected);
    }

    /** Completed file downloads since the selection was made (for the notification). */
    static synchronized void servedOne() { served++; }

    static synchronized int served() { return served; }

    static synchronized int size() {
        return selected.size();
    }

    /** Something the receiver should re-fetch changed (e.g. a photo was delivered). */
    static synchronized void bump() {
        version++;
    }

    static synchronized int version() {
        return version;
    }
}
