package tw.fcc.origshare;

import android.Manifest;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.util.Size;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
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
 * Tiny LAN HTTP server that streams ORIGINAL photo bytes.
 * Every read goes through MediaStore.setRequireOriginal(), which together with the
 * ACCESS_MEDIA_LOCATION permission stops Android from redacting the GPS EXIF tags.
 */
public class PhotoServer extends Thread {

    private static final Uri IMAGES = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;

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
            s.setSoTimeout(30000);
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

            if (path.equals("/favicon.ico")) {
                send(out, 404, "text/plain", bytes(""));
                return;
            }
            if (!token.equals(req.getQueryParameter("k"))) {
                send(out, 403, "text/html; charset=utf-8",
                        bytes("<meta name=viewport content='width=device-width'><h2>通行碼錯誤</h2>"
                                + "<p>請輸入傳送端 App 上顯示的完整網址（包含 ?k=…）。</p>"));
                return;
            }

            switch (path) {
                case "/": send(out, 200, "text/html; charset=utf-8", bytes(WebPage.HTML)); break;
                case "/api/info": send(out, 200, "application/json", bytes(info())); break;
                case "/api/list": send(out, 200, "application/json",
                        bytes(list(req.getQueryParameter("rid")))); break;
                case "/api/gps":
                case "/api/ack":
                case "/thumb":
                case "/file": {
                    long id = longParam(req, "id");
                    if (!ShareState.contains(id)) { // only photos the sender chose
                        send(out, 403, "text/plain; charset=utf-8", bytes("這張照片沒有被分享"));
                        break;
                    }
                    if (path.equals("/api/gps")) send(out, 200, "application/json", bytes(gps(id)));
                    else if (path.equals("/api/ack")) {
                        // Sent by the receiver APP only after the file is saved and verified.
                        History.markSent(ctx, id, req.getQueryParameter("rid"), req.getQueryParameter("rname"));
                        ShareState.bump();
                        send(out, 200, "application/json", bytes("{\"ok\":true}"));
                    }
                    else if (path.equals("/thumb")) thumb(out, id);
                    else file(out, id);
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

    private static void writeHead(OutputStream out, int code, String type, long length,
                                  String extra) throws IOException {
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

    // ---------- media ----------

    private boolean hasLocationPermission() {
        return ctx.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    private static final String[] COLS = {
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.SIZE,
            MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.Images.Media.DATE_ADDED,
            MediaStore.Images.Media.MIME_TYPE,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
    };

    private static class Item {
        long id; String name; long size; long taken; String mime; String bucket;
    }

    private static Item read(Cursor c) {
        Item it = new Item();
        it.id = c.getLong(0);
        it.name = c.getString(1);
        it.size = c.getLong(2);
        long taken = c.isNull(3) ? 0 : c.getLong(3);
        it.taken = taken > 0 ? taken : c.getLong(4) * 1000L;
        it.mime = c.getString(5);
        it.bucket = c.getString(6);
        if (it.name == null) it.name = "IMG_" + it.id + ".jpg";
        return it;
    }

    private Item item(long id) {
        try (Cursor c = ctx.getContentResolver().query(IMAGES, COLS,
                MediaStore.Images.Media._ID + "=?", new String[]{String.valueOf(id)}, null)) {
            if (c != null && c.moveToFirst()) return read(c);
        }
        return null;
    }

    private String info() throws Exception {
        JSONObject o = new JSONObject();
        o.put("location", hasLocationPermission());
        o.put("device", android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL);
        o.put("prefix", downloadName(""));
        o.put("sid", Ids.senderId(ctx));
        return o.toString();
    }

    /** "sent" means: THIS receiver (rid) already confirmed it. Browsers have no rid → false. */
    private String list(String rid) throws Exception {
        JSONObject o = new JSONObject();
        JSONArray arr = new JSONArray();
        for (long id : ShareState.list()) {
            Item it = item(id);
            if (it == null) continue;
            JSONObject j = new JSONObject();
            j.put("id", it.id);
            j.put("name", it.name);
            j.put("size", it.size);
            j.put("taken", it.taken);
            j.put("sent", History.sentTo(ctx, it.id, rid));
            arr.put(j);
        }
        o.put("version", ShareState.version());
        o.put("items", arr);
        return o.toString();
    }

    /** Opens the photo; tries the un-redacted original first. Returns null on failure. */
    private ParcelFileDescriptor openOriginal(long id, boolean[] isOriginal) {
        Uri base = ContentUris.withAppendedId(IMAGES, id);
        ContentResolver cr = ctx.getContentResolver();
        if (hasLocationPermission()) {
            try {
                ParcelFileDescriptor pfd = cr.openFileDescriptor(MediaStore.setRequireOriginal(base), "r");
                if (pfd != null) { isOriginal[0] = true; return pfd; }
            } catch (Exception ignored) { }
        }
        try {
            isOriginal[0] = false;
            return cr.openFileDescriptor(base, "r");
        } catch (Exception e) {
            return null;
        }
    }

    /** null = cannot open; otherwise {lat, lon} or empty array when the photo has no GPS. */
    static float[] readGps(Context ctx, long id) {
        Uri base = ContentUris.withAppendedId(IMAGES, id);
        ContentResolver cr = ctx.getContentResolver();
        Uri u = base;
        if (ctx.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION)
                == PackageManager.PERMISSION_GRANTED) u = MediaStore.setRequireOriginal(base);
        try (InputStream in = cr.openInputStream(u)) {
            if (in == null) return null;
            float[] ll = new float[2];
            return new ExifInterface(in).getLatLong(ll) ? ll : new float[0];
        } catch (Exception e) {
            return null;
        }
    }

    private String gps(long id) throws Exception {
        JSONObject o = new JSONObject();
        boolean[] orig = {false};
        ParcelFileDescriptor pfd = openOriginal(id, orig);
        o.put("original", orig[0]);
        if (pfd == null) { o.put("error", true); return o.toString(); }
        try (ParcelFileDescriptor p = pfd;
             InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(p.dup())) {
            ExifInterface ex = new ExifInterface(in);
            float[] ll = new float[2];
            if (ex.getLatLong(ll)) {
                o.put("has", true);
                o.put("lat", ll[0]);
                o.put("lon", ll[1]);
            } else {
                o.put("has", false);
            }
        } catch (Exception e) {
            o.put("has", false);
        }
        return o.toString();
    }

    private void thumb(OutputStream out, long id) throws IOException {
        try {
            Bitmap bm = ctx.getContentResolver().loadThumbnail(
                    ContentUris.withAppendedId(IMAGES, id), new Size(320, 320), null);
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            bm.compress(Bitmap.CompressFormat.JPEG, 80, b);
            send(out, 200, "image/jpeg", b.toByteArray());
        } catch (Exception e) {
            send(out, 404, "text/plain", bytes(""));
        }
    }

    private static String disposition(String name) {
        String ascii = name.replaceAll("[^A-Za-z0-9._-]", "_");
        String enc;
        try {
            enc = URLEncoder.encode(name, "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            enc = ascii;
        }
        return "Content-Disposition: attachment; filename=\"" + ascii + "\"; filename*=UTF-8''" + enc + "\r\n";
    }

    /** Prefix so received files are easy to find: search "原檔傳" in My Files. */
    static String downloadName(String name) {
        return "原檔傳_" + name;
    }

    private void file(OutputStream out, long id) throws IOException {
        Item it = item(id);
        boolean[] orig = {false};
        ParcelFileDescriptor pfd = it == null ? null : openOriginal(id, orig);
        if (pfd == null) {
            send(out, 404, "text/plain; charset=utf-8", bytes("找不到照片"));
            return;
        }
        try (ParcelFileDescriptor p = pfd;
             InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(p.dup())) {
            String type = it.mime == null ? "application/octet-stream" : it.mime;
            writeHead(out, 200, type, p.getStatSize(),
                    disposition(downloadName(it.name)) + "X-OrigShare-Original: " + orig[0] + "\r\n");
            copy(in, out);
            out.flush();
        }
    }

    private void zip(OutputStream out, String ids) throws IOException {
        if (ids == null || ids.isEmpty()) {
            send(out, 400, "text/plain", bytes("no ids"));
            return;
        }
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        writeHead(out, 200, "application/zip", -1, disposition("OrigShare-" + stamp + ".zip"));
        ZipOutputStream z = new ZipOutputStream(out);
        z.setLevel(Deflater.NO_COMPRESSION); // photos don't compress; keep it fast
        Set<String> used = new HashSet<>();
        for (String s : ids.split(",")) {
            long id;
            try { id = Long.parseLong(s.trim()); } catch (Exception e) { continue; }
            if (!ShareState.contains(id)) continue;
            Item it = item(id);
            if (it == null) continue;
            boolean[] orig = {false};
            ParcelFileDescriptor pfd = openOriginal(id, orig);
            if (pfd == null) continue;
            String name = it.name;
            int dup = 1;
            while (!used.add(name)) {
                int dot = it.name.lastIndexOf('.');
                name = dot > 0 ? it.name.substring(0, dot) + "_" + (dup++) + it.name.substring(dot)
                        : it.name + "_" + (dup++);
            }
            try (ParcelFileDescriptor p = pfd;
                 InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(p.dup())) {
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
