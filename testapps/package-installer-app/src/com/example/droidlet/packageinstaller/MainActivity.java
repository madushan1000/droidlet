package com.example.droidlet.packageinstaller;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

public class MainActivity extends Activity {
    public static final String TAG = "PackageInstallerApp";
    public static final String ACTION_STATUS = "com.example.droidlet.packageinstaller.STATUS";

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        install("com.example.android.helloactivity", "HelloActivity.apk",
                "com.example.android.helloactivity", new String[0], 1);
        if (assetExists("SplitApp.apk") && assetExists("SplitAppFeature.apk")) {
            // Aurora names every stream "<package>_<file>.apk"; the installer
            // must still identify the base rather than the first config split.
            install("com.example.droidlet.splitapp", "SplitApp.apk",
                    "com.example.droidlet.splitapp_base.apk",
                    new String[] {"SplitAppFeature.apk"}, 2);
        }
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override public void run() {
                Intent launch = getPackageManager()
                        .getLaunchIntentForPackage("com.example.droidlet.splitapp");
                if (launch == null || launch.getComponent() == null) {
                    Log.i(TAG, "launch intent=null");
                } else {
                    Log.i(TAG, "launch intent package="
                            + launch.getComponent().getPackageName()
                            + " class=" + launch.getComponent().getClassName());
                }
            }
        }, 3500);
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override public void run() { finish(); }
        }, 6000);
    }

    private boolean assetExists(String name) {
        try (InputStream ignored = getAssets().open(name)) {
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private void install(String packageName, String baseAsset, String baseStream,
            String[] splitAssets, int requestCode) {
        try {
            PackageInstaller installer = getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                    PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            params.setAppPackageName(packageName);
            int id = installer.createSession(params);
            Log.i(TAG, "session=" + id + " package=" + packageName);
            PackageInstaller.Session session = installer.openSession(id);
            try {
                writeAsset(session, baseAsset, baseStream);
                for (String split : splitAssets) {
                    writeAsset(session, split, packageName + "_" + split);
                }
                Intent status = new Intent(ACTION_STATUS).setPackage(getPackageName());
                PendingIntent pending = PendingIntent.getBroadcast(this, requestCode, status,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
                session.commit(pending.getIntentSender());
                Log.i(TAG, "committed " + packageName);
            } finally {
                session.close();
            }
        } catch (Throwable t) {
            Log.e(TAG, "install failed: " + t);
            Log.e(TAG, Log.getStackTraceString(t));
        }
    }

    private void writeAsset(PackageInstaller.Session session, String asset, String stream)
            throws IOException {
        try (InputStream in = getAssets().open(asset);
             OutputStream out = session.openWrite(stream, 0, -1)) {
            byte[] buffer = new byte[65536];
            int read;
            long total = 0;
            while ((read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
                total += read;
            }
            session.fsync(out);
            Log.i(TAG, "wrote bytes=" + total + " stream=" + stream);
        }
    }
}
