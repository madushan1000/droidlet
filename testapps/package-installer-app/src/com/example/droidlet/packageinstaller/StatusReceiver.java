package com.example.droidlet.packageinstaller;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.util.Log;
import java.util.Arrays;

public class StatusReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999);
        int session = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1);
        String message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        String pkg = intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME);
        Log.i(MainActivity.TAG, "status=" + status + " session=" + session
                + " pkg=" + pkg + " msg=" + message);
        if (pkg == null) {
            return;
        }
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo(pkg, 0);
            ApplicationInfo appInfo = context.getPackageManager().getApplicationInfo(pkg, 0);
            if ("com.example.android.helloactivity".equals(pkg)) {
                Log.i(MainActivity.TAG, "installed package visible");
            }
            Log.i(MainActivity.TAG, "status package " + pkg
                    + " splits=" + Arrays.toString(info.splitNames)
                    + " splitSourceDirs="
                    + (appInfo.splitSourceDirs == null ? 0 : appInfo.splitSourceDirs.length));
        } catch (PackageManager.NameNotFoundException e) {
            Log.i(MainActivity.TAG, "installed package not visible: " + pkg);
        }
    }
}
