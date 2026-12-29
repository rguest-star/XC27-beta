package id.terjun.agent;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.widget.Toast;

/** Menjaga mikrofon tetap boleh dipakai selama mode Live, dengan notifikasi yang selalu terlihat. */
public class LiveService extends Service {
    static final String STOP = "stop";
    private Live live;
    private boolean ears;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        if (i != null && STOP.equals(i.getAction())) { end(null); return START_NOT_STICKY; }
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("live", "Mode Live", NotificationManager.IMPORTANCE_LOW));
        Store s = new Store(this);
        PendingIntent off = PendingIntent.getService(this, 1, new Intent(this, LiveService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, "live").setSmallIcon(R.drawable.ic_tile).setContentTitle("XC27 Live menyala")
                .setContentText(s.geminiLive() ? "Mikrofon dan layar sedang dikirim ke Gemini" : "Mikrofon menyala lewat pengenal suara HP").setOngoing(true)
                .addAction(new Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_tile), "Matikan", off).build()).build();
        try {
            startForeground(27, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
        } catch (RuntimeException e) { // izin mikrofon dicabut atau aplikasi tidak sedang terlihat
            end("Mode Live tidak bisa memakai mikrofon. Buka XC27, lalu coba lagi.");
            return START_NOT_STICKY;
        }
        if (live != null || ears) return START_NOT_STICKY;
        AgentService svc = AgentService.instance;
        if (svc == null) { end("Aktifkan dulu izin Aksesibilitas untuk XC27."); return START_NOT_STICKY; }
        if (!s.geminiLive()) {
            ears = svc.earsStart(() -> { ears = false; stopSelf(); });
            if (!ears) end("Mode Live tidak bisa dinyalakan sekarang.");
            return START_NOT_STICKY;
        }
        Live l = new Live(svc, s.geminiKey(), s.text("about"), () -> new Handler(Looper.getMainLooper()).post(() -> { live = null; stopSelf(); }));
        if (!svc.liveStart(l)) { end("Agen masih bekerja. Hentikan dulu tugasnya."); return START_NOT_STICKY; }
        live = l;
        l.start();
        return START_NOT_STICKY;
    }

    private void end(String message) {
        if (message != null) Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        Live l = live;
        AgentService svc = AgentService.instance;
        if (l != null) l.stop(null);
        else if (ears && svc != null) svc.earsStop("Mode Live dimatikan.");
        else stopSelf();
    }

    @Override public void onDestroy() {
        Live l = live;
        live = null;
        if (l != null) l.stop(null);
        AgentService svc = AgentService.instance;
        if (ears && svc != null) { ears = false; svc.earsStop(null); }
        super.onDestroy();
    }
}
