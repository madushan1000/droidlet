package com.example.droidlet.serviceapp;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;
import android.util.Log;

public class LocalService extends Service {
    private static final String TAG = "ServiceApp";

    public class LocalBinder extends Binder {
        public int add(int left, int right) {
            return left + right;
        }
    }

    private final LocalBinder mBinder = new LocalBinder();

    @Override
    public void onCreate() {
        super.onCreate();
        Log.i(TAG, "service onCreate");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Log.i(TAG, "service onStartCommand id=" + startId);
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel("droidlet",
                "droidlet", NotificationManager.IMPORTANCE_DEFAULT));
        Notification notification = new Notification.Builder(this, "droidlet")
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle("droidlet service")
                .setContentText("running")
                .build();
        startForeground(42, notification);
        Log.i(TAG, "foreground active=" + manager.getActiveNotifications().length);
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        Log.i(TAG, "service onBind");
        return mBinder;
    }

    @Override
    public boolean onUnbind(Intent intent) {
        Log.i(TAG, "service onUnbind");
        return false;
    }

    @Override
    public void onDestroy() {
        stopForeground(STOP_FOREGROUND_REMOVE);
        NotificationManager manager = getSystemService(NotificationManager.class);
        Log.i(TAG, "after stopForeground active="
                + manager.getActiveNotifications().length);
        Log.i(TAG, "service onDestroy");
        super.onDestroy();
    }
}
