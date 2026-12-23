package tw.fcc.origshare;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.util.Size;

import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Duplicate finder.
 *  ① EXACT   – identical bytes (SHA-256). Any file type, photos and videos.
 *  ② SAME    – JPEG whose image data is identical but metadata (EXIF, location, names) differs.
 *              We hash every JPEG segment except APPn/COM, i.e. the picture itself.
 *  ③ SIMILAR – looks alike (dHash on a small thumbnail). Never pre-selected.
 */
final class Dedup {
    private Dedup() { }

    static final int EXACT = 1, SAME = 2, SIMILAR = 3;

    static final class Entry {
        final Media.Item item;
        String fileHash, imageHash;
        int gps = -2;             // 1 yes, 0 no, -1 unknown
        Entry(Media.Item it) { item = it; }
    }

    static final class Group {
        int kind;
        final List<Entry> members = new ArrayList<>();
        Entry keep;               // suggested keeper
    }

    interface Progress { void at(String stage, int done, int total); boolean cancelled(); }

    // ---------- ① + ② ----------

    static List<Group> findDuplicates(Context c, Progress p) {
        List<Media.Item> all = Media.all(c, true, true);
        List<Entry> entries = new ArrayList<>();
        for (Media.Item it : all) entries.add(new Entry(it));
        UnionFind uf = new UnionFind(entries.size());

        // ① same size → full hash
        Map<Long, List<Integer>> bySize = new HashMap<>();
        for (int i = 0; i < entries.size(); i++) {
            long sz = entries.get(i).item.size;
            if (sz > 0) bySize.computeIfAbsent(sz, k -> new ArrayList<>()).add(i);
        }
        List<Integer> sizeDup = new ArrayList<>();
        for (List<Integer> l : bySize.values()) if (l.size() > 1) sizeDup.addAll(l);
        Map<String, Integer> firstByHash = new HashMap<>();
        for (int n = 0; n < sizeDup.size(); n++) {
            if (p.cancelled()) return new ArrayList<>();
            p.at("① 比對完全相同的檔案", n, sizeDup.size());
            int i = sizeDup.get(n);
            Entry e = entries.get(i);
            e.fileHash = fileHash(c, e.item);
            if (e.fileHash == null) continue;
            Integer j = firstByHash.putIfAbsent(e.fileHash, i);
            if (j != null) uf.union(i, j);
        }

        // ② JPEG image data: quick key (first 64 KB of picture data) then full confirm
        List<Integer> jpegs = new ArrayList<>();
        for (int i = 0; i < entries.size(); i++) {
            Media.Item it = entries.get(i).item;
            if (!it.video && "image/jpeg".equalsIgnoreCase(it.mime)) jpegs.add(i);
        }
        Map<String, List<Integer>> byQuick = new HashMap<>();
        for (int n = 0; n < jpegs.size(); n++) {
            if (p.cancelled()) return new ArrayList<>();
            p.at("② 比對畫面相同的照片", n, jpegs.size());
            int i = jpegs.get(n);
            String q = imageHash(c, entries.get(i).item, 64 * 1024);
            if (q != null) byQuick.computeIfAbsent(q, k -> new ArrayList<>()).add(i);
        }
        for (List<Integer> l : byQuick.values()) {
            if (l.size() < 2) continue;
            Map<String, Integer> firstByImg = new HashMap<>();
            for (int i : l) {
                if (p.cancelled()) return new ArrayList<>();
                Entry e = entries.get(i);
                e.imageHash = imageHash(c, e.item, Long.MAX_VALUE);
                if (e.imageHash == null) continue;
                Integer j = firstByImg.putIfAbsent(e.imageHash, i);
                if (j != null) uf.union(i, j);
            }
        }

        List<Group> groups = collect(entries, uf);
        int n = 0, total = 0;
        for (Group g : groups) total += g.members.size();
        for (Group g : groups) {
            // ① if every member has the same file hash, else ②
            String h0 = g.members.get(0).fileHash;
            boolean exact = h0 != null;
            for (Entry e : g.members) {
                if (e.fileHash == null) e.fileHash = fileHash(c, e.item);
                exact &= h0 != null && h0.equals(e.fileHash);
                p.at("判斷建議保留哪一張", n++, total);
                e.gps = Media.location(c, e.item);
            }
            g.kind = exact ? EXACT : SAME;
            g.keep = pickKeeper(g);
        }
        return groups;
    }

    // ---------- ③ ----------

    /** Photos that look alike (excluding anything already in a duplicate group). */
    static List<Group> findSimilar(Context c, List<Group> already, Progress p) {
        java.util.Set<Long> skip = new java.util.HashSet<>();
        for (Group g : already) for (Entry e : g.members) skip.add(e.item.id);
        List<Entry> entries = new ArrayList<>();
        List<Long> hashes = new ArrayList<>();
        List<Media.Item> imgs = Media.all(c, true, false);
        for (int n = 0; n < imgs.size(); n++) {
            if (p.cancelled()) return new ArrayList<>();
            p.at("③ 計算相似度", n, imgs.size());
            Media.Item it = imgs.get(n);
            if (skip.contains(it.id)) continue;
            Long h = dHash(c, it);
            if (h == null) continue;
            entries.add(new Entry(it));
            hashes.add(h);
        }
        UnionFind uf = new UnionFind(entries.size());
        for (int i = 0; i < hashes.size(); i++) {
            if (i % 200 == 0) {
                if (p.cancelled()) return new ArrayList<>();
                p.at("③ 分組", i, hashes.size());
            }
            long a = hashes.get(i);
            for (int j = i + 1; j < hashes.size(); j++) {
                if (Long.bitCount(a ^ hashes.get(j)) <= 5) uf.union(i, j);
            }
        }
        List<Group> groups = collect(entries, uf);
        for (Group g : groups) {
            g.kind = SIMILAR;
            for (Entry e : g.members) e.gps = Media.location(c, e.item);
            g.keep = pickKeeper(g);
        }
        return groups;
    }

    // ---------- keeper ----------

    /** Has location > in DCIM/Camera > bigger file (usually more metadata) > oldest. */
    static Entry pickKeeper(Group g) {
        Entry best = null;
        for (Entry e : g.members) {
            if (best == null || better(e, best)) best = e;
        }
        return best;
    }

    private static boolean better(Entry a, Entry b) {
        if ((a.gps == 1) != (b.gps == 1)) return a.gps == 1;
        boolean ca = a.item.folder.startsWith("DCIM/Camera"), cb = b.item.folder.startsWith("DCIM/Camera");
        if (ca != cb) return ca;
        if (a.item.size != b.item.size) return a.item.size > b.item.size;
        return a.item.added < b.item.added;
    }

    // ---------- hashing ----------

    static String fileHash(Context c, Media.Item it) {
        try (InputStream in = Media.open(c, it)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[256 * 1024];
            int r;
            while ((r = in.read(buf)) != -1) md.update(buf, 0, r);
            return hex(md.digest());
        } catch (Exception e) {
            return null;
        }
    }

    /** SHA-256 of the JPEG minus APPn/COM segments (EXIF, XMP, thumbnails, comments). */
    static String imageHash(Context c, Media.Item it, long limit) {
        try (InputStream raw = Media.open(c, it)) {
            InputStream in = new BufferedInputStream(raw, 64 * 1024);
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update((it.width + "x" + it.height).getBytes());
            if (in.read() != 0xFF || in.read() != 0xD8) return null;
            long fed = 0;
            while (fed < limit) {
                int b = in.read();
                if (b < 0) break;
                if (b != 0xFF) return null;
                int m;
                do { m = in.read(); } while (m == 0xFF);
                if (m < 0) break;
                if (m == 0xD9) break;                       // EOI
                if ((m >= 0xE0 && m <= 0xEF) || m == 0xFE) { // metadata: skip
                    skipFully(in, read16(in) - 2);
                    continue;
                }
                int len = read16(in);
                byte[] seg = new byte[Math.max(0, len - 2)];
                readFully(in, seg);
                md.update((byte) 0xFF); md.update((byte) m);
                md.update(seg);
                fed += seg.length + 2;
                if (m == 0xDA) {                            // SOS: entropy data until EOI
                    byte[] buf = new byte[64 * 1024];
                    int prev = 0;
                    outer:
                    while (fed < limit) {
                        int want = (int) Math.min(buf.length, limit - fed);
                        int r = in.read(buf, 0, want);
                        if (r < 0) break;
                        for (int k = 0; k < r; k++) {
                            int x = buf[k] & 0xFF;
                            if (prev == 0xFF && x == 0xD9) {      // EOI: stop, ignore any trailer
                                md.update(buf, 0, k + 1);
                                break outer;
                            }
                            prev = x;
                        }
                        md.update(buf, 0, r);
                        fed += r;
                    }
                    break;
                }
            }
            return hex(md.digest());
        } catch (Exception e) {
            return null;
        }
    }

    /** 64-bit difference hash from a 9x8 grayscale thumbnail. */
    static Long dHash(Context c, Media.Item it) {
        try {
            Bitmap t = c.getContentResolver().loadThumbnail(it.uri(), new Size(96, 96), null);
            Bitmap s = Bitmap.createScaledBitmap(t, 9, 8, true);
            long h = 0;
            for (int y = 0; y < 8; y++) {
                for (int x = 0; x < 8; x++) {
                    h <<= 1;
                    if (gray(s.getPixel(x, y)) > gray(s.getPixel(x + 1, y))) h |= 1;
                }
            }
            return h;
        } catch (Exception e) {
            return null;
        }
    }

    private static int gray(int px) {
        return (Color.red(px) * 299 + Color.green(px) * 587 + Color.blue(px) * 114) / 1000;
    }

    private static int read16(InputStream in) throws IOException {
        int a = in.read(), b = in.read();
        if (a < 0 || b < 0) throw new EOFException();
        return (a << 8) | b;
    }

    private static void readFully(InputStream in, byte[] buf) throws IOException {
        int off = 0;
        while (off < buf.length) {
            int r = in.read(buf, off, buf.length - off);
            if (r < 0) throw new EOFException();
            off += r;
        }
    }

    private static void skipFully(InputStream in, long n) throws IOException {
        while (n > 0) {
            long s = in.skip(n);
            if (s <= 0) {
                if (in.read() < 0) throw new EOFException();
                s = 1;
            }
            n -= s;
        }
    }

    private static String hex(byte[] d) {
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    // ---------- grouping ----------

    private static List<Group> collect(List<Entry> entries, UnionFind uf) {
        Map<Integer, Group> m = new HashMap<>();
        for (int i = 0; i < entries.size(); i++) {
            m.computeIfAbsent(uf.find(i), k -> new Group()).members.add(entries.get(i));
        }
        List<Group> out = new ArrayList<>();
        for (Group g : m.values()) if (g.members.size() > 1) out.add(g);
        out.sort((a, b) -> Long.compare(b.members.get(0).item.taken, a.members.get(0).item.taken));
        return out;
    }

    private static final class UnionFind {
        final int[] p;
        UnionFind(int n) { p = new int[n]; for (int i = 0; i < n; i++) p[i] = i; }
        int find(int x) { while (p[x] != x) { p[x] = p[p[x]]; x = p[x]; } return x; }
        void union(int a, int b) { p[find(a)] = find(b); }
    }
}
