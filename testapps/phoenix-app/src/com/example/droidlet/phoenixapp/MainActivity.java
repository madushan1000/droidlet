package com.example.droidlet.phoenixapp;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.util.ArrayList;
import java.util.Collections;

/**
 * Exercises droidlet's in-process emulation of Process Phoenix.  Asking the
 * framework to launch PhoenixActivity would normally kill this process before
 * the saved intent could run.
 */
public class MainActivity extends Activity {
    private static final String TAG = "PhoenixApp";

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (getIntent().getBooleanExtra("relaunched", false)) {
            Log.i(TAG, "PhoenixApp: relaunched");
            new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override public void run() { finish(); }
            }, 600);
            return;
        }

        Intent restart = new Intent(this, MainActivity.class);
        restart.putExtra("relaunched", true);
        restart.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);

        Intent phoenix = new Intent();
        phoenix.setClassName(this, "com.jakewharton.processphoenix.PhoenixActivity");
        phoenix.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        phoenix.putParcelableArrayListExtra("phoenix_restart_intents",
                new ArrayList<Intent>(Collections.singletonList(restart)));
        phoenix.putExtra("phoenix_main_process_pid", android.os.Process.myPid());

        Log.i(TAG, "PhoenixApp: requesting rebirth");
        startActivity(phoenix);
    }
}
