package com.nexa.app;

import android.app.Service;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

public class LyraKeepAliveService extends Service {

    @Override
    public void onCreate() {
        super.onCreate();

        String channelId = "lyra_background";

        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(
                channelId, "LYRA en segundo plano",
                NotificationManager.IMPORTANCE_LOW
            );
            getSystemService(NotificationManager.class)
                .createNotificationChannel(channel);
        }

        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= 26) builder = new Notification.Builder(this, channelId);
        else builder = new Notification.Builder(this);

        Notification notification = builder
            .setSmallIcon(R.drawable.ic_music_notification)
            .setContentTitle("NEXA LYRA")
            .setContentText("Reproducción en segundo plano")
            .setOngoing(true)
            .build();

        startForeground(2001, notification);

    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
