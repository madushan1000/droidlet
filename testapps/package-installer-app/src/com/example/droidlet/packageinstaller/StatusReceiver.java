package com.example.droidlet.packageinstaller;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.util.Log;

public class StatusReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999);
        int session = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1);
        String message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        String pkg = intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME);
        Log.i(MainActivity.TAG, "status=" + status + " session=" + session
                + " pkg=" + pkg + " msg=" + message);
        try {
            context.getPackageManager().getPackageInfo("com.example.android.helloactivity", 0);
            Log.i(MainActivity.TAG, "installed package visible");
        } catch (PackageManager.NameNotFoundException e) {
            Log.i(MainActivity.TAG, "installed package not visible");
        }
    }
}
