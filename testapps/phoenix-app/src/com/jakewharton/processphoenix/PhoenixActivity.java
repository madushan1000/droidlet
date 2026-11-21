package com.jakewharton.processphoenix;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;

/**
 * Deliberately fatal stand-in for the Process Phoenix activity.  droidlet must
 * intercept startActivity() before this runs; if it does not, the process is
 * killed and the restart intent never launches.
 */
public class PhoenixActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Log.e("PhoenixApp", "PhoenixApp: PhoenixActivity ran (process kill)");
        android.os.Process.killProcess(android.os.Process.myPid());
        Runtime.getRuntime().exit(0);
    }
}
