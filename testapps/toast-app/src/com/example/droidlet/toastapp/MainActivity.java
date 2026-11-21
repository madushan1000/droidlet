package com.example.droidlet.toastapp;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

public class MainActivity extends Activity {
    private static final String TAG = "ToastApp";
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Toast.makeText(this, "droidlet toast", Toast.LENGTH_LONG).show();
        Log.i(TAG, "toast requested");
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override public void run() {
                Log.i(TAG, "finishing");
                finish();
            }
        }, 5000);
    }
}
