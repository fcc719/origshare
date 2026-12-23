package tw.fcc.origshare;

import android.content.Context;

import java.security.SecureRandom;

/** One server per app process, shared by the send screen and the share-app screen. */
final class ServerHolder {
    private ServerHolder() { }

    private static PhotoServer server;
    private static String token;
    private static int users = 0;

    static synchronized PhotoServer acquire(Context c) throws java.io.IOException {
        if (server == null) {
            token = newToken();
            server = new PhotoServer(c, token);
            server.start();
        }
        users++;
        return server;
    }

    /** Last user gone: stop serving and forget what was shared. */
    static synchronized void release() {
        users = Math.max(0, users - 1);
        if (users == 0 && server != null) {
            server.shutdown();
            server = null;
            ShareState.set(new java.util.ArrayList<>());
        }
    }

    static synchronized String token() {
        return token;
    }

    private static String newToken() {
        SecureRandom r = new SecureRandom();
        String chars = "abcdefghjkmnpqrstuvwxyz23456789";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 6; i++) sb.append(chars.charAt(r.nextInt(chars.length())));
        return sb.toString();
    }
}
