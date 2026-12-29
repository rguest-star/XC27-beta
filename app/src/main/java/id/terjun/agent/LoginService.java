package id.terjun.agent;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;

/** Menjaga jaringan XC27 tetap menyala selama browser login di depan. Kode login hanya berlaku sebentar. */
public class LoginService extends Service {
    static void start(Context c) {
        try { c.startForegroundService(new Intent(c, LoginService.class)); } catch (RuntimeException ignored) {} // login tetap dicoba tanpa penjaga ini
    }
    static void stop(Context c) { c.stopService(new Intent(c, LoginService.class)); }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel("login", "Login", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, "login").setSmallIcon(R.drawable.ic_tile).setContentTitle("Menunggu login")
                .setContentText("Selesaikan di browser, lalu kembali ke XC27").build();
        try { startForeground(28, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC); } catch (RuntimeException e) { stopSelf(); }
        return START_NOT_STICKY;
    }

    /** Android 15 ke atas membatasi lamanya. */
    public void onTimeout(int id, int type) { stopSelf(); }
}
