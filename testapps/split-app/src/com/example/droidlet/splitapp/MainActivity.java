package com.example.droidlet.splitapp;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.TextView;

/**
 * Base APK for the split-APK regression.  The feature class lives in the
 * feature split; Class.forName only succeeds when LoadedApk added the split
 * APK to the app classloader.
 */
public class MainActivity extends Activity {
    public static final String TAG = "SplitApp";

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        String message;
        try {
            Class<?> feature = Class.forName(
                    "com.example.droidlet.splitapp.feature.Feature");
            message = (String) feature.getMethod("message").invoke(null);
        } catch (Throwable t) {
            message = "SplitApp: feature missing: " + t;
        }
        Log.i(TAG, message);
        TextView view = new TextView(this);
        view.setText(message);
        setContentView(view);
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override public void run() { finish(); }
        }, 1200);
    }
}
