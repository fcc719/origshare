package tw.fcc.origshare;

import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.util.Size;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Tiny LAN HTTP server. Serves ORIGINAL photo/video bytes, but only the items the sender chose
 * (ShareState), only with the session token. /app.apk (this app itself) is open to anyone on the LAN.
 */
public class PhotoServer extends Thread {

    private final Context ctx;
    private final String token;
    private final ServerSocket socket;
    private final ExecutorService pool = Executors.newFixedThreadPool(6);
    private volatile boolean running = true;

    public PhotoServer(Context ctx, String token) throws IOException {
        this.ctx = ctx.getApplicationContext();
        this.token = token;
        ServerSocket s;
        try {
            s = new ServerSocket();
            s.setReuseAddress(true);
            s.bind(new InetSocketAddress(8080));
        } catch (IOException e) {
            s = new ServerSocket(0); // 8080 busy: any free port
        }
        this.socket = s;
        setDaemon(true);
    }

    public int getPort() {
        return socket.getLocalPort();
    }

    public void shutdown() {
        running = false;
        try { socket.close(); } catch (IOException ignored) { }
        pool.shutdownNow();
    }

    @Override
    public void run() {
        while (running) {
            try {
                Socket c = socket.accept();
                pool.execute(() -> handle(c));
            } catch (IOException e) {
                if (!running) return;
            }
        }
    }

    // ---------- HTTP ----------

    private void handle(Socket c) {
        try (Socket s = c) {
            s.setSoTimeout(60000);
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = new BufferedOutputStream(s.getOutputStream(), 64 * 1024);
            String requestLine = readLine(in);
            if (requestLine == null) return;
            String h;
            while ((h = readLine(in)) != null && !h.isEmpty()) { /* skip headers */ }

            String[] parts = requestLine.split(" ");
            if (parts.length < 2 || !parts[0].equals("GET")) {
                send(out, 405, "text/plain; charset=utf-8", bytes("Method not allowed"));
                return;
            }
            Uri req = Uri.parse("http://x" + parts[1]);
            String path = req.getPath() == null ? "/" : req.getPath();

            if (path.equals("/favicon.ico")) { send(out, 404, "text/plain", bytes("")); return; }
            if (path.equals("/app.apk")) { apk(out); return; }   // share the app itself, no token
            if (!token.equals(req.getQueryParameter("k"))) {
                send(out, 403, "text/html; charset=utf-8",
                        bytes("<meta name=viewport content='width=device-width'><h2>通行碼錯誤</h2>"
                                + "<p>請掃傳送端「原檔傳」畫面上的 QR Code，或輸入完整網址（包含 ?k=…）。</p>"));
                return;
            }

            switch (path) {
                case "/": send(out, 200, "text/html; charset=utf-8", bytes(WebPage.HTML)); break;
                case "/api/info": send(out, 200, "application/json", bytes(info())); break;
                case "/api/list": send(out, 200, "application/json", bytes(list(req.getQueryParameter("rid"),
                        (int) Math.max(0, longParam(req, "offset")), (int) longParam(req, "limit")))); break;
                case "/api/gps":
                case "/api/ack":
                case "/thumb":
                case "/file": {
                    long id = longParam(req, "id");
                    Media.Item it = ShareState.contains(id) ? Media.item(ctx, id) : null;
                    if (it == null) { // only what the sender chose
                        send(out, 403, "text/plain; charset=utf-8", bytes("這個檔案沒有被分享"));
                        break;
                    }
                    if (path.equals("/api/gps")) {
                        int v = Media.location(ctx, it);
                        send(out, 200, "application/json", bytes("{\"has\":" + (v == 1) + ",\"state\":" + v + "}"));
                    } else if (path.equals("/api/ack")) {
                        // Sent by the receiver APP only after the file is saved and verified.
                        // Open-whole-gallery mode keeps no records.
                        if (!ShareState.isOpenAll())
                            History.markSent(ctx, id, req.getQueryParameter("rid"), req.getQueryParameter("rname"));
                        ShareState.bump();
                        send(out, 200, "application/json", bytes("{\"ok\":true}"));
                    } else if (path.equals("/thumb")) {
                        long sz = longParam(req, "size");
                        thumb(out, it, sz < 160 ? 320 : (int) Math.min(sz, 1080));
                    } else {
                        file(out, it);
                    }
                    break;
                }
                case "/zip": zip(out, req.getQueryParameter("ids")); break;
                default: send(out, 404, "text/plain; charset=utf-8", bytes("Not found"));
            }
        } catch (Throwable ignored) {
            // client went away or bad request; nothing to do
        }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int ch;
        while ((ch = in.read()) != -1) {
            if (ch == '\n') break;
            if (ch != '\r') b.write(ch);
            if (b.size() > 8192) throw new IOException("line too long");
        }
        if (ch == -1 && b.size() == 0) return null;
        return b.toString("UTF-8");
    }

    private static void writeHead(OutputStream out, int code, String type, long length, String extra)
            throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("HTTP/1.1 ").append(code).append(code == 200 ? " OK" : " Error").append("\r\n");
        sb.append("Content-Type: ").append(type).append("\r\n");
        if (length >= 0) sb.append("Content-Length: ").append(length).append("\r\n");
        sb.append("Cache-Control: no-store\r\nConnection: close\r\n");
        if (extra != null) sb.append(extra);
        sb.append("\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static void send(OutputStream out, int code, String type, byte[] body) throws IOException {
        writeHead(out, code, type, body.length, null);
        out.write(body);
        out.flush();
    }

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static long longParam(Uri u, String k) {
        try { return Long.parseLong(u.getQueryParameter(k)); } catch (Exception e) { return -1; }
    }

    // ---------- endpoints ----------

    private String info() throws Exception {
        JSONObject o = new JSONObject();
        o.put("location", Media.hasLocationPermission(ctx));
        o.put("device", Ids.deviceName());
        o.put("prefix", downloadName(""));
        o.put("sid", Ids.senderId(ctx));
        try {
            android.content.pm.PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            o.put("vcode", (int) pi.getLongVersionCode());
            o.put("vname", pi.versionName);
        } catch (Exception ignored) { }
        return o.toString();
    }

    private java.util.List<Media.Item> galleryCache;
    private int galleryCacheVersion = -1;
    private long galleryCacheTime = 0;

    /**
     * limit = 0 → only {version, mode, minutes} (cheap, for polling); limit < 0 → everything.
     * "sent" = THIS receiver (rid) already confirmed it. Browsers have no rid → false.
     */
    private String list(String rid, int offset, int limit) throws Exception {
        JSONObject o = new JSONObject();
        boolean all = ShareState.isOpenAll();
        o.put("version", ShareState.version());
        o.put("mode", all ? "all" : "selected");
        o.put("minutes", ShareState.minutesLeft());
        if (limit == 0) return o.toString();

        java.util.List<Media.Item> src;
        if (all) {
            synchronized (this) {
                long now = System.currentTimeMillis();
                if (galleryCache == null || galleryCacheVersion != ShareState.version() || now - galleryCacheTime > 30_000) {
                    galleryCache = Media.all(ctx, true, true);
                    galleryCacheVersion = ShareState.version();
                    galleryCacheTime = now;
                }
                src = galleryCache;
            }
        } else {
            src = new java.util.ArrayList<>();
            for (long id : ShareState.list()) {
                Media.Item it = Media.item(ctx, id);
                if (it != null) src.add(it);
            }
        }
        int from = Math.min(offset, src.size());
        int to = limit < 0 ? src.size() : Math.min(src.size(), from + limit);
        o.put("total", src.size());
        o.put("offset", from);

        JSONArray arr = new JSONArray();
        for (Media.Item it : src.subList(from, to)) {
            long id = it.id;
            JSONObject j = new JSONObject();
            j.put("id", it.id);
            j.put("name", it.name);
            j.put("size", it.size);
            j.put("taken", it.taken);
            j.put("mime", it.mime);
            j.put("video", it.video);
            j.put("duration", it.duration);
            j.put("sent", !all && History.sentTo(ctx, it.id, rid));
            arr.put(j);
        }
        o.put("items", arr);
        return o.toString();
    }

    private void thumb(OutputStream out, Media.Item it, int px) throws IOException {
        try {
            Bitmap bm = ctx.getContentResolver().loadThumbnail(it.uri(), new Size(px, px), null);
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            bm.compress(Bitmap.CompressFormat.JPEG, 80, b);
            send(out, 200, "image/jpeg", b.toByteArray());
        } catch (Exception e) {
            send(out, 404, "text/plain", bytes(""));
        }
    }

    /** Prefix so browser downloads are easy to find: search "原檔傳" in My Files. */
    static String downloadName(String name) {
        return "原檔傳_" + name;
    }

    private static String disposition(String name) {
        String ascii = name.replaceAll("[^A-Za-z0-9._-]", "_");
        String enc;
        try { enc = URLEncoder.encode(name, "UTF-8").replace("+", "%20"); } catch (Exception e) { enc = ascii; }
        return "Content-Disposition: attachment; filename=\"" + ascii + "\"; filename*=UTF-8''" + enc + "\r\n";
    }

    private void file(OutputStream out, Media.Item it) throws IOException {
        ParcelFileDescriptor pfd = Media.openFd(ctx, it);
        if (pfd == null) { send(out, 404, "text/plain; charset=utf-8", bytes("找不到檔案")); return; }
        try (ParcelFileDescriptor p = pfd; InputStream in = new FileInputStream(p.getFileDescriptor())) {
            writeHead(out, 200, it.mime, p.getStatSize(), disposition(downloadName(it.name)));
            copy(in, out);
            out.flush();
            ShareState.servedOne();
            TransferService.refresh();
        }
    }

    private void apk(OutputStream out) throws IOException {
        java.io.File f = new java.io.File(ctx.getApplicationInfo().sourceDir);
        String ver;
        try { ver = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName; }
        catch (Exception e) { ver = ""; }
        try (InputStream in = new FileInputStream(f)) {
            writeHead(out, 200, "application/vnd.android.package-archive", f.length(),
                    disposition("OrigShare-v" + ver + ".apk"));
            copy(in, out);
            out.flush();
        }
    }

    private void zip(OutputStream out, String ids) throws IOException {
        if (ids == null || ids.isEmpty()) { send(out, 400, "text/plain", bytes("no ids")); return; }
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        writeHead(out, 200, "application/zip", -1, disposition("原檔傳_" + stamp + ".zip"));
        ZipOutputStream z = new ZipOutputStream(out);
        z.setLevel(Deflater.NO_COMPRESSION); // photos/videos don't compress; keep it fast
        Set<String> used = new HashSet<>();
        for (String s : ids.split(",")) {
            long id;
            try { id = Long.parseLong(s.trim()); } catch (Exception e) { continue; }
            if (!ShareState.contains(id)) continue;
            Media.Item it = Media.item(ctx, id);
            if (it == null) continue;
            ParcelFileDescriptor pfd = Media.openFd(ctx, it);
            if (pfd == null) continue;
            String name = it.name;
            int dup = 1;
            while (!used.add(name)) {
                int dot = it.name.lastIndexOf('.');
                name = dot > 0 ? it.name.substring(0, dot) + "_" + (dup++) + it.name.substring(dot) : it.name + "_" + (dup++);
            }
            try (ParcelFileDescriptor p = pfd; InputStream in = new FileInputStream(p.getFileDescriptor())) {
                ZipEntry e = new ZipEntry(name);
                e.setTime(it.taken);
                z.putNextEntry(e);
                copy(in, z);
                z.closeEntry();
            }
        }
        z.finish();
        out.flush();
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[64 * 1024];
        int r;
        while ((r = in.read(buf)) != -1) out.write(buf, 0, r);
    }
}
