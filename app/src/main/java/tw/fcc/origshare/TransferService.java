package tw.fcc.origshare;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

/**
 * Keeps transfers alive when the screen is off or the user switches apps.
 *  - sending:   holds a reference on the shared PhotoServer, so it keeps serving after the
 *               send screen is left; stopped from the screen or the notification's 「停止」.
 *  - receiving: the receiver's save loop keeps running; progress shows in the notification.
 * Also holds a partial wake lock and a Wi-Fi lock while active.
 */
public class TransferService extends Service {

    private static final String CH = "transfer", CH_DONE = "transfer_done";
    private static final int ID = 1, ID_DONE = 2;
    private static final String ACTION_STOP_SEND = "stop_send";

    static volatile boolean sending = false, receiving = false;
    private static volatile String recvText = "";
    private static volatile int recvDone = 0, recvTotal = 0;
    private static TransferService instance;

    private PowerManager.WakeLock wake;
    private WifiManager.WifiLock wifi;
    private boolean holdsServer = false;
    private final Handler ui = new Handler(Looper.getMainLooper());

    // ---------- API used by the screens (call start* while the screen is in the foreground) ----------

    static void startSending(Context c) { sending = true; kick(c); }

    static void stopSending(Context c) { sending = false; kick(c); }

    static void startReceiving(Context c, int total) {
        receiving = true; recvDone = 0; recvTotal = total; recvText = "準備中…";
        kick(c);
    }

    static void receiveProgress(String text, int done, int total) {
        recvText = text; recvDone = done; recvTotal = total;
        TransferService s = instance;
        if (s != null) s.ui.post(s::update);
    }

    static void finishReceiving(Context c, String summary) {
        receiving = false;
        kick(c);
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        ensureChannels(c);
        Intent open = new Intent(c, ReceiveActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        nm.notify(ID_DONE, new Notification.Builder(c, CH_DONE)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("原檔傳：接收完成")
                .setContentText(summary)
                .setStyle(new Notification.BigTextStyle().bigText(summary))
                .setContentIntent(PendingIntent.getActivity(c, 2, open, PendingIntent.FLAG_IMMUTABLE))
                .setAutoCancel(true)
                .build());
    }

    /** Sender notification text changes (e.g. a file was downloaded). */
    static void refresh() {
        TransferService s = instance;
        if (s != null) s.ui.post(s::update);
    }

    private static void kick(Context c) {
        TransferService s = instance;
        if (!sending && !receiving) {
            if (s != null) s.ui.post(s::shutdown);
            return;
        }
        if (s != null) { s.ui.post(s::sync); return; }
        c.startForegroundService(new Intent(c, TransferService.class));
    }

    // ---------- service ----------

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        instance = this;
        if (intent != null && ACTION_STOP_SEND.equals(intent.getAction())) {
            sending = false;
            ShareState.closeAll();
            ShareState.set(new java.util.ArrayList<>());
        }
        ensureChannels(this);
        startForeground(ID, build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        sync();
        return START_NOT_STICKY;
    }

    private void sync() {
        if (!sending && !receiving) { shutdown(); return; }
        if (sending && !holdsServer) {
            try { ServerHolder.acquire(this); holdsServer = true; } catch (Exception ignored) { }
        } else if (!sending && holdsServer) {
            holdsServer = false;
            ServerHolder.release();
        }
        if (wake == null) {
            wake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "origshare:transfer");
            wake.acquire(6 * 60 * 60 * 1000L);
        }
        ui.removeCallbacks(tick);
        ui.postDelayed(tick, 30_000);
        if (wifi == null) {
            wifi = getSystemService(WifiManager.class).createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "origshare");
            wifi.acquire();
        }
        update();
    }

    /** Open-whole-gallery countdown; stop sharing when the window closes and nothing else is shared. */
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (instance != TransferService.this) return;
            if (sending && !ShareState.active()) { sending = false; if (!receiving) { shutdown(); return; } }
            update();
            ui.postDelayed(this, 30_000);
        }
    };

    private void update() {
        if (instance != this) return;
        getSystemService(NotificationManager.class).notify(ID, build());
    }

    private Notification build() {
        Notification.Builder b = new Notification.Builder(this, CH).setOngoing(true).setOnlyAlertOnce(true);
        if (receiving) {
            b.setSmallIcon(android.R.drawable.stat_sys_download)
                    .setContentTitle("原檔傳：接收中 " + recvDone + " / " + recvTotal)
                    .setContentText(recvText)
                    .setProgress(Math.max(1, recvTotal), recvDone, recvTotal == 0)
                    .setContentIntent(PendingIntent.getActivity(this, 1,
                            new Intent(this, ReceiveActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                            PendingIntent.FLAG_IMMUTABLE));
        } else {
            int n = ShareState.size(), served = ShareState.served();
            boolean all = ShareState.isOpenAll();
            b.setSmallIcon(android.R.drawable.stat_sys_upload)
                    .setContentTitle(all ? "原檔傳：整個相簿開放中（剩 " + ShareState.minutesLeft() + " 分鐘）"
                            : "原檔傳：分享中（" + n + " 個檔案）")
                    .setContentText(served == 0 ? "等待對方接收。不用時請按「停止」。"
                            : "已被下載 " + served + " 次。不用時請按「停止」。")
                    .setContentIntent(PendingIntent.getActivity(this, 0,
                            new Intent(this, SendActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                            PendingIntent.FLAG_IMMUTABLE))
                    .addAction(new Notification.Action.Builder(null, "停止分享",
                            PendingIntent.getService(this, 3,
                                    new Intent(this, TransferService.class).setAction(ACTION_STOP_SEND),
                                    PendingIntent.FLAG_IMMUTABLE)).build());
        }
        return b.build();
    }

    private void shutdown() {
        ui.removeCallbacks(tick);
        if (holdsServer) { holdsServer = false; ServerHolder.release(); }
        if (wake != null && wake.isHeld()) wake.release();
        wake = null;
        if (wifi != null && wifi.isHeld()) wifi.release();
        wifi = null;
        stopForeground(STOP_FOREGROUND_REMOVE);
        if (instance == this) instance = null;
        stopSelf();
    }

    @Override
    public void onDestroy() {
        if (instance == this) {
            if (holdsServer) { holdsServer = false; ServerHolder.release(); }
            if (wake != null && wake.isHeld()) wake.release();
            if (wifi != null && wifi.isHeld()) wifi.release();
            instance = null;
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent i) { return null; }

    static void ensureChannels(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm.getNotificationChannel(CH) == null) {
            nm.createNotificationChannel(new NotificationChannel(CH, "傳輸中", NotificationManager.IMPORTANCE_LOW));
        }
        if (nm.getNotificationChannel(CH_DONE) == null) {
            nm.createNotificationChannel(new NotificationChannel(CH_DONE, "傳輸完成", NotificationManager.IMPORTANCE_DEFAULT));
        }
    }
}
