package com.example.droidlet.persistedwork;

import android.app.Activity;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;
import java.io.File;

public class MainActivity extends Activity {
    public static final String TAG = "PersistedWorkApp";
    public static final String ACTION_ALARM = "com.example.droidlet.persistedwork.ALARM";

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        File marker = new File(getFilesDir(), "scheduled");
        try {
            if (!marker.exists()) {
                Intent alarm = new Intent(this, AlarmReceiver.class).setAction(ACTION_ALARM);
                PendingIntent pending = PendingIntent.getBroadcast(this, 0, alarm,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                getSystemService(AlarmManager.class).setExact(
                        AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + 8000, pending);
                ComponentName jobService = new ComponentName(this, TestJobService.class);
                int result = getSystemService(JobScheduler.class).schedule(
                        new JobInfo.Builder(7, jobService).setPersisted(true)
                                .setMinimumLatency(8000).build());
                marker.getParentFile().mkdirs();
                marker.createNewFile();
                Log.i(TAG, "scheduled alarm and persisted job result=" + result);
            } else {
                Log.i(TAG, "marker exists; waiting for restored work");
            }
        } catch (Throwable t) {
            Log.e(TAG, "schedule failed: " + t);
        }
        finish();
    }
}
