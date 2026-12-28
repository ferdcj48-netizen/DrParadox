package com.genio.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/** Mantem a conversa por voz viva fora do app, sempre com uma notificacao visivel. */
public class VoiceService extends Service {
    private static final String STOP = "com.genio.app.STOP";
    private static final String CHANNEL = "voz";
    private static final int ID = 1;
    private static VoiceService running;
    private PowerManager.WakeLock lock;
    private String name = "";

    @Override
    public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent i, int flags, int startId) {
        MainActivity a = MainActivity.current;
        if (i == null || a == null || STOP.equals(i.getAction())) {
            if (a != null) a.emit("stopVoice", "");
            stopSelf();
            return START_NOT_STICKY;
        }
        name = i.getStringExtra("name");
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, "Conversa por voz", NotificationManager.IMPORTANCE_LOW));
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(ID, build("Ouvindo"), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                        | ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(ID, build("Ouvindo"));
            }
        } catch (RuntimeException e) {
            stopSelf();
            return START_NOT_STICKY;
        }
        running = this;
        if (lock == null) {
            lock = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "genio:voz");
            lock.acquire(4 * 60 * 60 * 1000L);
        }
        return START_NOT_STICKY;
    }

    private Notification build(String text) {
        Context c = this;
        PendingIntent open = PendingIntent.getActivity(c, 0,
                new Intent(c, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(c, 1,
                new Intent(c, VoiceService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(c, CHANNEL)
                .setSmallIcon(R.drawable.ic_fg)
                .setContentTitle(name)
                .setContentText(text)
                .setOngoing(true)
                .setContentIntent(open)
                .addAction(new Notification.Action.Builder((Icon) null, "Encerrar conversa", stop).build())
                .build();
    }

    static void update(String text) {
        VoiceService s = running;
        if (s != null) s.getSystemService(NotificationManager.class).notify(ID, s.build(text));
    }

    @Override
    public void onDestroy() {
        running = null;
        if (lock != null && lock.isHeld()) lock.release();
        super.onDestroy();
    }
}
