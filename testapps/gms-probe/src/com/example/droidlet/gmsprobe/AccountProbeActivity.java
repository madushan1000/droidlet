/*
 * droidlet AccountManager probe: starts the real add-account flow for the
 * microG "com.google" authenticator.  Launch it with
 * DROIDLET_START_COMPONENT=com.example.droidlet.gmsprobe/.AccountProbeActivity
 * to check authenticator dispatch and the cross-package LoginActivity launch.
 */

package com.example.droidlet.gmsprobe;

import android.accounts.AccountManager;
import android.accounts.AccountManagerCallback;
import android.accounts.AccountManagerFuture;
import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.TextView;

public class AccountProbeActivity extends Activity {
    private static final String TAG = "GmsProbe";

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(new TextView(this));
        try {
            Log.i(TAG, "addAccount com.google starting");
            AccountManager.get(this).addAccount("com.google", "ac2dm", null, null, this,
                    new AccountManagerCallback<Bundle>() {
                        @Override
                        public void run(AccountManagerFuture<Bundle> future) {
                            try {
                                Bundle result = future.getResult();
                                Log.i(TAG, "addAccount result keys=" + result.keySet()
                                        + " name=" + result.getString(
                                                AccountManager.KEY_ACCOUNT_NAME));
                            } catch (Throwable t) {
                                Log.e(TAG, "addAccount failed: " + t);
                                Log.e(TAG, Log.getStackTraceString(t));
                            }
                        }
                    }, new Handler(Looper.getMainLooper()));
        } catch (Throwable t) {
            Log.e(TAG, "addAccount dispatch failed: " + t);
            Log.e(TAG, Log.getStackTraceString(t));
        }
    }
}
