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

    static synchronized void set(List<Long> ids) {
        selected.clear();
        selected.addAll(ids);
        version++;
    }

    static synchronized boolean contains(long id) {
        return selected.contains(id);
    }

    static synchronized List<Long> list() {
        return new ArrayList<>(selected);
    }

    static synchronized int size() {
        return selected.size();
    }

    static synchronized int version() {
        return version;
    }
}
