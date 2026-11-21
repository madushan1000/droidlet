/*
 * droidlet microG probe: checks that com.google.android.gms is visible as a
 * package, reports its certificate, asks microG's GoogleApiAvailability for a
 * status, and binds one GMS service.
 */

package com.example.droidlet.gmsprobe;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;
import android.widget.TextView;

import java.security.MessageDigest;

public class MainActivity extends Activity {
    private static final String TAG = "GmsProbe";
    private static final String GMS_PACKAGE = "com.google.android.gms";
    private static final String GMS_SERVICE_ACTION = "com.google.android.gms.measurement.START";

    private boolean mBound;
    private final ServiceConnection mConnection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            mBound = true;
            String descriptor = null;
            try {
                descriptor = service.getInterfaceDescriptor();
            } catch (Throwable t) {
                descriptor = "error: " + t;
            }
            Log.i(TAG, "service connected: " + name
                    + " binder=" + service.getClass().getName()
                    + " alive=" + service.isBinderAlive()
                    + " descriptor=" + descriptor);
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            mBound = false;
            Log.i(TAG, "service disconnected: " + name);
        }

        @Override
        public void onNullBinding(ComponentName name) {
            Log.i(TAG, "service returned a null binding: " + name);
        }

        @Override
        public void onBindingDied(ComponentName name) {
            Log.i(TAG, "service binding died: " + name);
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(new TextView(this));

        reportPackage();
        reportAvailability();

        reportProvider();
        reportAccounts();

        Intent intent = new Intent(GMS_SERVICE_ACTION);
        intent.setPackage(GMS_PACKAGE);
        try {
            boolean ok = bindService(intent, mConnection, Context.BIND_AUTO_CREATE);
            Log.i(TAG, "bindService(" + GMS_SERVICE_ACTION + ")=" + ok);
        } catch (Throwable t) {
            Log.e(TAG, "bindService failed: " + t);
            Log.e(TAG, Log.getStackTraceString(t));
        }

        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    Intent settings = new Intent();
                    settings.setComponent(new ComponentName(GMS_PACKAGE,
                            "org.microg.gms.ui.MainSettingsActivity"));
                    settings.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(settings);
                    Log.i(TAG, "started microG settings");
                } catch (Throwable t) {
                    Log.e(TAG, "microG settings failed: " + t);
                    Log.e(TAG, Log.getStackTraceString(t));
                }
            }
        }, 3000);

        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                if (mBound) {
                    try {
                        unbindService(mConnection);
                    } catch (Throwable ignored) {
                    }
                    mBound = false;
                }
                finish();
            }
        }, 8000);
    }

    private void reportPackage() {
        try {
            PackageManager pm = getPackageManager();
            PackageInfo info = pm.getPackageInfo(GMS_PACKAGE, 0);
            Log.i(TAG, "gms package: " + info.packageName
                    + " versionName=" + info.versionName
                    + " versionCode=" + info.versionCode
                    + " uid=" + info.applicationInfo.uid
                    + " sourceDir=" + info.applicationInfo.sourceDir);
            try {
                PackageInfo signed = pm.getPackageInfo(GMS_PACKAGE,
                        PackageManager.GET_SIGNATURES);
                Signature[] signatures = signed.signatures;
                if (signatures == null || signatures.length == 0) {
                    Log.i(TAG, "gms signatures: none");
                } else {
                    for (int i = 0; i < signatures.length; i++) {
                        Log.i(TAG, "gms signature[" + i + "] sha256="
                                + sha256(signatures[i].toByteArray()));
                    }
                }
            } catch (Throwable t) {
                Log.i(TAG, "gms signatures unavailable: " + t);
            }
            try {
                PackageInfo signing = pm.getPackageInfo(GMS_PACKAGE,
                        PackageManager.GET_SIGNING_CERTIFICATES);
                if (signing.signingInfo == null) {
                    Log.i(TAG, "gms signingInfo: none");
                } else {
                    Signature[] history = signing.signingInfo
                            .getSigningCertificateHistory();
                    Log.i(TAG, "gms signingInfo multiple="
                            + signing.signingInfo.hasMultipleSigners()
                            + " history=" + (history == null ? 0 : history.length));
                    if (history != null) {
                        for (int i = 0; i < history.length; i++) {
                            Log.i(TAG, "gms signingInfo[" + i + "] sha1="
                                    + sha1(history[i].toByteArray())
                                    + " sha256=" + sha256(history[i].toByteArray()));
                        }
                    }
                }
            } catch (Throwable t) {
                Log.i(TAG, "gms signingInfo unavailable: " + t);
            }
            int match = pm.checkSignatures(getPackageName(), GMS_PACKAGE);
            Log.i(TAG, "checkSignatures(probe, gms)=" + match);
        } catch (Throwable t) {
            Log.e(TAG, "getPackageInfo(" + GMS_PACKAGE + ") failed: " + t);
        }
    }

    private void reportProvider() {
        android.content.ContentProviderClient client = null;
        try {
            client = getContentResolver()
                    .acquireContentProviderClient("com.google.android.gsf.gservices");
            Log.i(TAG, "gservices provider client=" + client);
        } catch (Throwable t) {
            Log.e(TAG, "gservices provider failed: " + t);
            Log.e(TAG, Log.getStackTraceString(t));
        } finally {
            if (client != null) {
                client.close();
            }
        }
    }

    private void reportAccounts() {
        try {
            android.accounts.AccountManager manager =
                    android.accounts.AccountManager.get(this);
            android.accounts.AuthenticatorDescription[] types =
                    manager.getAuthenticatorTypes();
            StringBuilder typeNames = new StringBuilder();
            for (android.accounts.AuthenticatorDescription type : types) {
                if (typeNames.length() > 0) {
                    typeNames.append(',');
                }
                typeNames.append(type.type).append('@').append(type.packageName);
            }
            Log.i(TAG, "authenticator types: " + typeNames);

            android.accounts.Account account =
                    new android.accounts.Account("probe@example.invalid", "com.google");
            boolean added = manager.addAccountExplicitly(account, "probe-password", null);
            manager.setUserData(account, "probeKey", "probeValue");
            manager.setAuthToken(account, "probeToken", "probe-token-value");
            android.accounts.Account[] accounts = manager.getAccountsByType("com.google");
            Log.i(TAG, "account added=" + added + " count=" + accounts.length
                    + " userData=" + manager.getUserData(account, "probeKey")
                    + " token=" + manager.peekAuthToken(account, "probeToken")
                    + " password=" + manager.getPassword(account));
            manager.removeAccountExplicitly(account);
        } catch (Throwable t) {
            Log.e(TAG, "AccountManager probe failed: " + t);
            Log.e(TAG, Log.getStackTraceString(t));
        }
    }

    private void reportAvailability() {
        try {
            Context gms = createPackageContext(GMS_PACKAGE,
                    Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY);
            Class<?> availability = Class.forName(
                    "com.google.android.gms.common.GoogleApiAvailability",
                    true, gms.getClassLoader());
            Object instance = availability.getMethod("getInstance").invoke(null);
            Object result = availability
                    .getMethod("isGooglePlayServicesAvailable", Context.class)
                    .invoke(instance, this);
            Log.i(TAG, "isGooglePlayServicesAvailable=" + result);
        } catch (Throwable t) {
            Log.e(TAG, "GoogleApiAvailability failed: " + t);
            Log.e(TAG, Log.getStackTraceString(t));
        }
    }

    private static String sha1(byte[] data) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            byte[] hash = digest.digest(data);
            StringBuilder result = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                result.append(String.format("%02x", b & 0xff));
            }
            return result.toString();
        } catch (Throwable t) {
            return "error: " + t;
        }
    }

    private static String sha256(byte[] data) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(data);
            StringBuilder result = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                result.append(String.format("%02x", b & 0xff));
            }
            return result.toString();
        } catch (Throwable t) {
            return "error: " + t;
        }
    }
}
