package com.example.droidlet.packageinstaller;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.io.InputStream;
import java.io.OutputStream;

public class MainActivity extends Activity {
    public static final String TAG = "PackageInstallerApp";
    public static final String ACTION_STATUS = "com.example.droidlet.packageinstaller.STATUS";

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        try {
            PackageInstaller installer = getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                    PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            params.setAppPackageName("com.example.android.helloactivity");
            int id = installer.createSession(params);
            Log.i(TAG, "session=" + id);
            PackageInstaller.Session session = installer.openSession(id);
            try (InputStream in = getAssets().open("HelloActivity.apk");
                 OutputStream out = session.openWrite("com.example.android.helloactivity", 0, -1)) {
                byte[] buffer = new byte[65536];
                int read;
                long total = 0;
                while ((read = in.read(buffer)) > 0) {
                    out.write(buffer, 0, read);
                    total += read;
                }
                session.fsync(out);
                Log.i(TAG, "wrote bytes=" + total);
            }
            Intent status = new Intent(ACTION_STATUS).setPackage(getPackageName());
            PendingIntent pending = PendingIntent.getBroadcast(this, 1, status,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
            session.commit(pending.getIntentSender());
            session.close();
            Log.i(TAG, "committed");
        } catch (Throwable t) {
            Log.e(TAG, "install failed: " + t);
            Log.e(TAG, Log.getStackTraceString(t));
        }
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override public void run() { finish(); }
        }, 6000);
    }
}
