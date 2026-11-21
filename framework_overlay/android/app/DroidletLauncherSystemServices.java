/*
 * Small framework service handlers for DroidletLauncher.
 *
 * These are the IServiceManager proxies for the Android system services an
 * app touches during startup: audio, jobs, alarms, clipboard, accounts,
 * power/thermal, USB, media sessions, locale, storage and input.  The big
 * stateful handlers live in DroidletLauncherActivityServices,
 * DroidletLauncherServices, DroidletLauncherBroadcasts and
 * DroidletLauncherWindows.
 */

package android.app;

import android.content.Context;
import android.content.Intent;
import android.os.Binder;
import android.os.Bundle;
import android.service.notification.StatusBarNotification;

import java.io.File;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import static android.app.DroidletLauncher.*;
import static android.app.DroidletLauncherJobs.*;
import static android.app.DroidletLauncherStartup.*;

final class DroidletLauncherSystemServices {
    private DroidletLauncherSystemServices() {}

    /**
     * Local implementation of the WebView update service.  WebViewFactory
     * resolves it through ServiceManager ("webviewupdate"), waits for the
     * provider, then loads the provider package through PackageManager.  There
     * is exactly one provider: the auxiliary package installed by
     * DroidletPackageRegistry.
     */
    static final class WebViewUpdateServiceHandler implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if ("waitForAndGetProvider".equals(name)) {
                return new android.webkit.WebViewProviderResponse(
                        (android.content.pm.PackageInfo) webViewProviderPackageInfo(),
                        0 /* LIBLOAD_SUCCESS */);
            }
            if ("getCurrentWebViewPackage".equals(name)) {
                return webViewProviderPackageInfo();
            }
            if ("getCurrentWebViewPackageName".equals(name)
                    || "changeProviderAndSetting".equals(name)) {
                return sWebViewProviderPackage;
            }
            if ("getValidWebViewPackages".equals(name)
                    || "getAllWebViewPackages".equals(name)) {
                return new android.webkit.WebViewProviderInfo[] {
                        new android.webkit.WebViewProviderInfo(
                                sWebViewProviderPackage, "droidlet WebView", true, true, null)
                };
            }
            if ("getDefaultWebViewPackage".equals(name)) {
                return new android.webkit.WebViewProviderInfo(
                        sWebViewProviderPackage, "droidlet WebView", true, true, null);
            }
            return defaultValue(method.getReturnType());
        }

        private static Object webViewProviderPackageInfo() throws Exception {
            DroidletPackageRegistry.Entry entry =
                    DroidletPackageRegistry.find(sWebViewProviderPackage);
            if (entry == null) {
                return null;
            }
            int flags = 0x00000400 /* GET_SHARED_LIBRARY_FILES */
                    | 0x00000040 /* GET_SIGNATURES */
                    | 0x00000080 /* GET_META_DATA */
                    | 0x00002000 /* MATCH_UNINSTALLED_PACKAGES */;
            return DroidletPackageRegistry.makePackageInfo(entry, flags);
        }
    }

    /*
     * There is no managed profile on the host.  Return an empty profile list
     * and "cannot interact" rather than leaving the service unpublished:
     * SystemServiceRegistry caches a null CrossProfileApps, and microG's
     * Self-Check dereferences it unconditionally on API 30+.
     */
    static final class CrossProfileAppsHandler implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            if ("getTargetUserProfiles".equals(name)) {
                return new ArrayList<Object>();
            }
            if ("canInteractAcrossProfiles".equals(name)
                    || "canRequestInteractAcrossProfiles".equals(name)
                    || "canConfigureInteractAcrossProfiles".equals(name)
                    || "canUserAttemptToConfigureInteractAcrossProfiles".equals(name)) {
                return false;
            }
            return defaultValue(method.getReturnType());
        }
    }

    static final class UserManagerHandler implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            if ("isUserUnlocked".equals(method.getName())
                    || "isUserUnlockingOrUnlocked".equals(method.getName())
                    || "isUserRunning".equals(method.getName())) {
                return true;
            }
            return defaultValue(method.getReturnType());
        }
    }

    static final class InputMethodManagerHandler implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            // addClient(), reportFullscreenMode(), etc. are all fire-and-forget
            // for a window that never shows an editable view.
            return defaultValue(method.getReturnType());
        }
    }

    static final class ContentServiceHandler implements InvocationHandler {
        private final ArrayList<Object> mObservers = new ArrayList<>();

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if ("registerContentObserver".equals(name)) {
                // registerContentObserver(Uri, boolean, IContentObserver, int, int)
                if (args != null && args.length > 2 && args[2] != null) {
                    mObservers.add(args[2]);
                }
                return null;
            }
            if ("unregisterContentObserver".equals(name)) {
                if (args != null && args.length > 0 && args[0] != null) {
                    mObservers.remove(args[0]);
                }
                return null;
            }
            if ("notifyChange".equals(name)) {
                // No providers: local observers are never notified.
                return null;
            }
            if ("getCurrentSyncs".equals(name) || "getCurrentSyncsAsUser".equals(name)) {
                return new ArrayList<Object>();
            }
            if ("getMasterSyncAutomatically".equals(name)
                    || "getMasterSyncAutomaticallyAsUser".equals(name)) {
                return false;
            }
            if ("getSyncAutomatically".equals(name)
                    || "getSyncAutomaticallyAsUser".equals(name)) {
                return false;
            }
            if ("getIsSyncable".equals(name) || "getIsSyncableAsUser".equals(name)) {
                return 0;
            }
            return defaultValue(method.getReturnType());
        }
    }

    static final class PermissionManagerHandler implements InvocationHandler {
        private static final int PROTECTION_NORMAL = 0;
        private static final int PROTECTION_DANGEROUS = 1;

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if ("getSplitPermissions".equals(name)) {
                return new ArrayList<Object>();
            }
            if ("getPermissionInfo".equals(name) && args != null && args.length > 0) {
                return platformPermissionInfo((String) args[0]);
            }
            if ("getPermissionGroupInfo".equals(name) && args != null && args.length > 0) {
                return permissionGroupInfo((String) args[0]);
            }
            if ("getAllPermissionGroups".equals(name)
                    || "queryPermissionsByGroup".equals(name)) {
                return parceledList(new ArrayList<Object>());
            }
            return defaultValue(method.getReturnType());
        }

        /*
         * The host does not run PackageManagerService, but apps still expect
         * the platform's own permission declarations.  microG's Self-Check,
         * for example, calls getPermissionInfo() for each runtime permission
         * and treats NameNotFoundException as "system not set up".  Report
         * the standard android.permission.* namespace with the same runtime
         * classification the platform uses.
         */
        private static Object platformPermissionInfo(String permName) throws Exception {
            if (permName == null || !permName.startsWith("android.permission.")) {
                return null;
            }
            Class<?> infoClass = Class.forName("android.content.pm.PermissionInfo");
            Object info = infoClass.getDeclaredConstructor().newInstance();
            setField(info, "name", permName);
            setField(info, "packageName", "android");
            setField(info, "protectionLevel", isDangerousPermission(permName)
                    ? PROTECTION_DANGEROUS : PROTECTION_NORMAL);
            setField(info, "nonLocalizedLabel", permissionLabel(permName));
            return info;
        }

        private static Object permissionGroupInfo(String groupName) throws Exception {
            if (groupName == null || !groupName.startsWith("android.permission-group.")) {
                return null;
            }
            Class<?> infoClass = Class.forName("android.content.pm.PermissionGroupInfo");
            Object info = infoClass.getDeclaredConstructor().newInstance();
            setField(info, "name", groupName);
            setField(info, "packageName", "android");
            setField(info, "nonLocalizedLabel", permissionLabel(groupName));
            return info;
        }

        private static boolean isDangerousPermission(String permName) {
            switch (permName) {
                case "android.permission.ACCESS_COARSE_LOCATION":
                case "android.permission.ACCESS_FINE_LOCATION":
                case "android.permission.ACCESS_BACKGROUND_LOCATION":
                case "android.permission.READ_EXTERNAL_STORAGE":
                case "android.permission.WRITE_EXTERNAL_STORAGE":
                case "android.permission.GET_ACCOUNTS":
                case "android.permission.POST_NOTIFICATIONS":
                case "android.permission.READ_PHONE_STATE":
                case "android.permission.RECEIVE_SMS":
                case "android.permission.READ_CONTACTS":
                case "android.permission.WRITE_CONTACTS":
                case "android.permission.CAMERA":
                case "android.permission.RECORD_AUDIO":
                    return true;
                default:
                    return false;
            }
        }

        private static String permissionLabel(String name) {
            int dot = Math.max(name.lastIndexOf('.'), name.lastIndexOf('-'));
            String tail = dot >= 0 ? name.substring(dot + 1) : name;
            StringBuilder label = new StringBuilder();
            for (String word : tail.split("_")) {
                if (word.isEmpty()) {
                    continue;
                }
                if (label.length() > 0) {
                    label.append(' ');
                }
                label.append(Character.toUpperCase(word.charAt(0)))
                        .append(word.substring(1).toLowerCase());
            }
            return label.length() == 0 ? name : label.toString();
        }
    }

    static final class ConnectivityManagerHandler implements InvocationHandler {
        private Object mNetwork;
        private Object mCapabilities;
        private Object mNetworkInfo;
        private Object mLinkProperties;

        private synchronized Object network() throws Exception {
            if (mNetwork == null) {
                mNetwork = Class.forName("android.net.Network")
                        .getConstructor(int.class).newInstance(1);
            }
            return mNetwork;
        }

        private synchronized Object capabilities() throws Exception {
            if (mCapabilities == null) {
                Object caps = Class.forName("android.net.NetworkCapabilities")
                        .getDeclaredConstructor().newInstance();
                Class<?> capsClass = caps.getClass();
                Method add = capsClass.getMethod("addCapability", int.class);
                add.invoke(caps, staticInt(capsClass, "NET_CAPABILITY_NOT_METERED", 11));
                add.invoke(caps, staticInt(capsClass, "NET_CAPABILITY_INTERNET", 12));
                add.invoke(caps, staticInt(capsClass, "NET_CAPABILITY_NOT_RESTRICTED", 13));
                add.invoke(caps, staticInt(capsClass, "NET_CAPABILITY_TRUSTED", 14));
                add.invoke(caps, staticInt(capsClass, "NET_CAPABILITY_NOT_VPN", 15));
                add.invoke(caps, staticInt(capsClass, "NET_CAPABILITY_VALIDATED", 16));
                add.invoke(caps, staticInt(capsClass, "NET_CAPABILITY_NOT_ROAMING", 18));
                // NetworkRequest.Builder() adds NOT_VCN_MANAGED to every
                // request unless the caller removes it; WorkManager's
                // NetworkType.CONNECTED request requires it.
                add.invoke(caps, staticInt(capsClass, "NET_CAPABILITY_NOT_VCN_MANAGED", 28));
                Method addTransport = capsClass.getMethod("addTransportType", int.class);
                addTransport.invoke(caps, staticInt(capsClass, "TRANSPORT_WIFI", 1));
                // NetworkRequest.Builder() restricts the request to the calling
                // app's uid.  A capabilities object with no uids therefore
                // never satisfies WorkManager's NetworkType.CONNECTED request.
                try {
                    capsClass.getMethod("setSingleUid", int.class)
                            .invoke(caps, android.os.Process.myUid());
                } catch (Throwable t) {
                    log("connectivity: unable to set network uid: " + t);
                }
                mCapabilities = caps;
            }
            return mCapabilities;
        }

        private synchronized Object networkInfo() throws Exception {
            if (mNetworkInfo == null) {
                Class<?> infoClass = Class.forName("android.net.NetworkInfo");
                Object info = infoClass.getConstructor(int.class, int.class,
                        String.class, String.class)
                        .newInstance(1 /* TYPE_WIFI */, 0, "WIFI", "");
                Class<?> stateClass = Class.forName("android.net.NetworkInfo$DetailedState");
                Object connected = enumConstant(stateClass, "CONNECTED");
                infoClass.getMethod("setDetailedState", stateClass, String.class, String.class)
                        .invoke(info, connected, null, null);
                mNetworkInfo = info;
            }
            return mNetworkInfo;
        }

        private synchronized Object linkProperties() throws Exception {
            if (mLinkProperties == null) {
                Class<?> linkClass = Class.forName("android.net.LinkProperties");
                Object link = linkClass.getDeclaredConstructor().newInstance();
                linkClass.getMethod("setInterfaceName", String.class)
                        .invoke(link, "wlan0");
                // Chromium logs "Failed to read DnsConfig" without a
                // LinkProperties object.  Use the host resolver's nameservers
                // where the platform exposes addDnsServer().
                try {
                    Method addDns = linkClass.getMethod("addDnsServer",
                            Class.forName("java.net.InetAddress"));
                    java.io.BufferedReader reader = new java.io.BufferedReader(
                            new java.io.FileReader("/etc/resolv.conf"));
                    String line;
                    while ((line = reader.readLine()) != null) {
                        line = line.trim();
                        if (!line.startsWith("nameserver")) {
                            continue;
                        }
                        String[] parts = line.split("\\s+");
                        if (parts.length < 2) {
                            continue;
                        }
                        try {
                            addDns.invoke(link, java.net.InetAddress.getByName(parts[1]));
                        } catch (Throwable ignored) {
                        }
                    }
                    reader.close();
                } catch (Throwable ignored) {
                }
                mLinkProperties = link;
            }
            return mLinkProperties;
        }

        private Object firstNetworkCallback(Object[] args) {
            if (args == null) {
                return null;
            }
            try {
                Class<?> callbackClass =
                        Class.forName("android.net.ConnectivityManager$NetworkCallback");
                for (Object arg : args) {
                    if (callbackClass.isInstance(arg)) {
                        return arg;
                    }
                }
            } catch (Throwable ignored) {
            }
            return null;
        }

        private void notifyNetworkAvailable(final Object callback) {
            if (callback == null) {
                return;
            }
            postToActivityThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Class<?> callbackClass =
                                Class.forName("android.net.ConnectivityManager$NetworkCallback");
                        Class<?> networkClass = Class.forName("android.net.Network");
                        Class<?> capsClass = Class.forName("android.net.NetworkCapabilities");
                        Class<?> linkClass = Class.forName("android.net.LinkProperties");
                        callbackClass.getMethod("onAvailable", networkClass)
                                .invoke(callback, network());
                        callbackClass.getMethod("onCapabilitiesChanged", networkClass, capsClass)
                                .invoke(callback, network(), capabilities());
                        callbackClass.getMethod("onLinkPropertiesChanged", networkClass, linkClass)
                                .invoke(callback, network(), linkProperties());
                        // WorkManager's shared default-network callback waits for
                        // both onCapabilitiesChanged and onBlockedStatusChanged
                        // before it dispatches ConstraintsMet.  Without the
                        // blocked status it times out after 1 s and stops the
                        // foreground worker mid-download.
                        callbackClass.getMethod("onBlockedStatusChanged",
                                networkClass, boolean.class)
                                .invoke(callback, network(), false);
                    } catch (Throwable t) {
                        log("connectivity: unable to notify callback: " + t);
                    }
                }
            });
        }

        /**
         * Modern IConnectivityManager.requestNetwork() takes a Messenger for
         * the callback instead of a NetworkCallback object.  AOSP's
         * ConnectivityManager$CallbackHandler looks the callback up by the
         * NetworkRequest in a Bundle whose keys are the simple class names.
         */
        private void notifyNetworkMessenger(final Object messengerObj, final Object request) {
            if (messengerObj == null || request == null) {
                return;
            }
            try {
                Class<?> messengerClass = Class.forName("android.os.Messenger");
                if (!messengerClass.isInstance(messengerObj)) {
                    return;
                }
                // Deliver after the registration call returns.  WorkManager's
                // shared callback installs its request->listener map only
                // after registerDefaultNetworkCallback() returns; callbacks
                // that arrive inside the binder call are dropped and the
                // 1 s constraint timeout then cancels the worker.
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                        new Runnable() {
                            @Override
                            public void run() {
                                sendNetworkMessengerCallbacks(messengerObj, request);
                            }
                        }, 100);
            } catch (Throwable t) {
                log("connectivity: unable to notify callback messenger: " + t);
            }
        }

        private void sendNetworkMessengerCallbacks(Object messengerObj, Object request) {
            try {
                Class<?> messageClass = Class.forName("android.os.Message");
                Class<?> bundleClass = Class.forName("android.os.Bundle");
                Class<?> parcelableClass = Class.forName("android.os.Parcelable");
                Object network = network();
                Object caps = capabilities();
                Object link = linkProperties();
                Object local = null;
                try {
                    local = Class.forName("android.net.LocalNetworkInfo")
                            .getConstructor(Class.forName("android.net.Network"))
                            .newInstance(network);
                } catch (Throwable ignored) {
                }

                // CALLBACK_AVAILABLE (2)
                sendCallbackMessage(messengerObj, messageClass, bundleClass,
                        parcelableClass, 2, 0, request, network, caps, link, local);
                // CALLBACK_CAP_CHANGED (6)
                sendCallbackMessage(messengerObj, messageClass, bundleClass,
                        parcelableClass, 6, 0, request, network, caps, null, null);
                // CALLBACK_BLK_CHANGED (11); arg1 is the blocked reason (0 = none).
                sendCallbackMessage(messengerObj, messageClass, bundleClass,
                        parcelableClass, 11, 0, request, network, null, null, null);
            } catch (Throwable t) {
                log("connectivity: unable to notify callback messenger: " + t);
            }
        }

        private void sendCallbackMessage(Object messengerObj, Class<?> messageClass,
                Class<?> bundleClass, Class<?> parcelableClass, int what, int arg1,
                Object request, Object network, Object caps, Object link, Object local)
                throws Exception {
            Object message = messageClass.getMethod("obtain").invoke(null);
            Object data = bundleClass.getConstructor().newInstance();
            bundleClass.getMethod("putParcelable", String.class, parcelableClass)
                    .invoke(data, "NetworkRequest", request);
            if (network != null) {
                bundleClass.getMethod("putParcelable", String.class, parcelableClass)
                        .invoke(data, "Network", network);
            }
            if (caps != null) {
                bundleClass.getMethod("putParcelable", String.class, parcelableClass)
                        .invoke(data, "NetworkCapabilities", caps);
            }
            if (link != null) {
                bundleClass.getMethod("putParcelable", String.class, parcelableClass)
                        .invoke(data, "LinkProperties", link);
            }
            if (local != null) {
                bundleClass.getMethod("putParcelable", String.class, parcelableClass)
                        .invoke(data, "LocalNetworkInfo", local);
            }
            messageClass.getField("what").setInt(message, what);
            messageClass.getField("arg1").setInt(message, arg1);
            messageClass.getMethod("setData", bundleClass).invoke(message, data);
            Class.forName("android.os.Messenger")
                    .getMethod("send", messageClass).invoke(messengerObj, message);
        }

        private Object networkRequest(Object[] args, boolean listen) {
            try {
                Class<?> capsClass = Class.forName("android.net.NetworkCapabilities");
                Object caps = null;
                if (args != null) {
                    for (Object arg : args) {
                        if (capsClass.isInstance(arg)) {
                            caps = arg;
                            break;
                        }
                    }
                }
                if (caps == null) {
                    caps = capabilities();
                }
                Class<?> requestClass = Class.forName("android.net.NetworkRequest");
                Class<?> typeClass = Class.forName("android.net.NetworkRequest$Type");
                Object type = enumConstant(typeClass, listen ? "LISTEN" : "REQUEST");
                return requestClass
                        .getConstructor(capsClass, int.class, int.class, typeClass)
                        .newInstance(caps, 0, -1, type);
            } catch (Throwable t) {
                log("connectivity: unable to create NetworkRequest: " + t);
                return null;
            }
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if ("getActiveNetwork".equals(name)) {
                return network();
            }
            if ("getNetworkCapabilities".equals(name)) {
                // A null Network is not accepted by AndroidX callers; a fake
                // internet-capable network keeps WorkManager's tracker happy.
                return capabilities();
            }
            if ("getActiveNetworkInfo".equals(name) || "getNetworkInfo".equals(name)) {
                // Deprecated since API 29, but microG's login flow still calls
                // getActiveNetworkInfo() before showing the WebView.
                return networkInfo();
            }
            if ("getLinkProperties".equals(name)) {
                return linkProperties();
            }
            if ("getAllNetworks".equals(name)) {
                Object array = java.lang.reflect.Array.newInstance(
                        Class.forName("android.net.Network"), 1);
                java.lang.reflect.Array.set(array, 0, network());
                return array;
            }
            if ("getAllNetworkInfo".equals(name)) {
                return null;
            }
            if ("isDefaultNetworkActive".equals(name)) {
                return true;
            }
            if ("isActiveNetworkMetered".equals(name)) {
                return false;
            }
            if ("getRestrictBackgroundStatus".equals(name)) {
                // RESTRICT_BACKGROUND_STATUS_DISABLED
                return 1;
            }
            if ("requestNetwork".equals(name) || "listenForNetwork".equals(name)
                    || "pendingRequestForNetwork".equals(name)) {
                // ConnectivityManager keeps the returned NetworkRequest on its
                // NetworkCallback and throws "NetworkCallback was not
                // registered" from unregisterNetworkCallback() when it is null
                // (Glide's connectivity monitor does exactly that on onStop).
                Object request = networkRequest(args, "listenForNetwork".equals(name));
                // registerDefaultNetworkCallback() goes through requestNetwork()
                // rather than registerNetworkCallback(), so this is also where
                // WorkManager's constraint callback gets its initial state.
                Object callback = firstNetworkCallback(args);
                if (callback != null) {
                    notifyNetworkAvailable(callback);
                } else if (args != null) {
                    for (Object arg : args) {
                        if (arg instanceof android.os.Messenger) {
                            notifyNetworkMessenger(arg, request);
                            break;
                        }
                    }
                }
                return request;
            }
            if ("registerNetworkCallback".equals(name)
                    || "registerDefaultNetworkCallback".equals(name)) {
                notifyNetworkAvailable(firstNetworkCallback(args));
                return null;
            }
            if ("unregisterNetworkCallback".equals(name)
                    || "releaseNetworkRequest".equals(name)
                    || "addDefaultNetworkActiveListener".equals(name)
                    || "removeDefaultNetworkActiveListener".equals(name)) {
                return null;
            }
            return defaultValue(method.getReturnType());
        }
    }

    static final class JobSchedulerHandler implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            if ("schedule".equals(name) || "enqueue".equals(name)
                    || "scheduleAsPackage".equals(name)) {
                try {
                    scheduleNewJob((String) args[0], args[1]);
                } catch (Throwable t) {
                    log("job: schedule failed: " + t);
                }
                // JobScheduler.RESULT_SUCCESS.  WorkManager's
                // SystemJobScheduler treats <= 0 as a failed schedule,
                // logs "Unable to schedule work ID" and duplicates the
                // work through GreedyScheduler.
                return 1;
            }
            if ("cancel".equals(name)) {
                cancelJob((Integer) args[1]);
                return null;
            }
            if ("cancelAll".equals(name)) {
                ArrayList<Integer> ids;
                synchronized (sJobLock) {
                    ids = new ArrayList<>(sJobs.keySet());
                }
                for (Integer id : ids) {
                    cancelJob(id);
                }
                return null;
            }
            if ("cancelAllInNamespace".equals(name)) {
                String namespace = (String) args[0];
                ArrayList<Integer> ids = new ArrayList<>();
                synchronized (sJobLock) {
                    for (JobRecord record : sJobs.values()) {
                        if (namespace == null || namespace.equals(record.namespace)) {
                            ids.add(record.jobId);
                        }
                    }
                }
                for (Integer id : ids) {
                    cancelJob(id);
                }
                return null;
            }
            if ("getAllPendingJobs".equals(name)) {
                return jobMap();
            }
            if ("getAllPendingJobsInNamespace".equals(name)) {
                String namespace = (String) args[0];
                ArrayList<Object> list = new ArrayList<>();
                synchronized (sJobLock) {
                    for (JobRecord record : sJobs.values()) {
                        if (namespace == null || namespace.equals(record.namespace)) {
                            list.add(record.info);
                        }
                    }
                }
                return parceledList(list);
            }
            if ("getPendingJob".equals(name)) {
                int jobId = (Integer) args[1];
                synchronized (sJobLock) {
                    JobRecord record = sJobs.get(jobId);
                    return record != null ? record.info : null;
                }
            }
            if ("getStartedJobs".equals(name)) {
                ArrayList<Object> list = new ArrayList<>();
                synchronized (sJobLock) {
                    for (JobRecord record : sRunningJobs.values()) {
                        list.add(record.info);
                    }
                }
                return list;
            }
            if ("getAllJobSnapshots".equals(name)) {
                return parceledList(new ArrayList<Object>());
            }
            if ("getPendingJobReasons".equals(name)) {
                return new int[0];
            }
            if ("getPendingJobReasonsHistory".equals(name)) {
                return new ArrayList<Object>();
            }
            if ("getPendingJobReasonStats".equals(name)) {
                return new java.util.HashMap<String, Object>();
            }
            if ("getPendingJobReason".equals(name)) {
                return 0;
            }
            if ("canRunUserInitiatedJobs".equals(name)
                    || "hasRunUserInitiatedJobsPermission".equals(name)) {
                return true;
            }
            return defaultValue(method.getReturnType());
        }
    }

    static final class AppOpsHandler implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            if (name.startsWith("checkOperation")) {
                // AppOpsManager.MODE_ALLOWED
                return 0;
            }
            if ("getPackagesForOps".equals(name) || "getOpsForPackage".equals(name)
                    || "getHistoricalOps".equals(name)) {
                return new ArrayList<Object>();
            }
            if ("getUidOps".equals(name)) {
                return new ArrayList<Object>();
            }
            return defaultValue(method.getReturnType());
        }
    }

    static final class ShortcutServiceHandler implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            if ("getShortcuts".equals(name) || "getPinnedShortcuts".equals(name)
                    || "getManifestShortcuts".equals(name)) {
                return parceledList(new ArrayList<Object>());
            }
            if ("getMaxShortcutCountPerActivity".equals(name)) {
                return 5;
            }
            if ("getIconMaxWidth".equals(name) || "getIconMaxHeight".equals(name)
                    || "getRemainingCallCount".equals(name)) {
                return 0;
            }
            if ("isRateLimitingActive".equals(name)
                    || "hasShortcutHostPermission".equals(name)
                    || "isRequestPinItemSupported".equals(name)) {
                return false;
            }
            return defaultValue(method.getReturnType());
        }
    }

    static final class RoleManagerHandler implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            if (name.startsWith("isRole") || "isRoleAvailableAsUser".equals(name)
                    || "isRoleHeldAsUser".equals(name)) {
                // The host runs exactly one app, so it is also the browser.
                // Fennec/Fenix uses the default-browser role to decide
                // whether to show the first-run "set as default" prompt.
                String role = null;
                if (args != null) {
                    for (Object arg : args) {
                        if (arg instanceof String) {
                            role = (String) arg;
                            break;
                        }
                    }
                }
                return "android.app.role.BROWSER".equals(role);
            }
            Class<?> returnType = method.getReturnType();
            if ("android.content.pm.ParceledListSlice".equals(returnType.getName())) {
                return parceledList(new ArrayList<Object>());
            }
            if (java.util.List.class.isAssignableFrom(returnType)) {
                return new ArrayList<Object>();
            }
            return defaultValue(returnType);
        }
    }

    static final class AlarmManagerHandler implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            if ("set".equals(name)) {
                handleSetAlarm((String) args[0], (Integer) args[1], (Long) args[2],
                        (Long) args[4], args[6], args[7], (String) args[8]);
                return null;
            }
            if ("remove".equals(name)) {
                handleRemoveAlarm(args[0], args[1]);
                return null;
            }
            if ("removeAll".equals(name)) {
                handleRemoveAllAlarms((String) args[0]);
                return null;
            }
            if ("canScheduleExactAlarms".equals(name)
                    || "hasScheduleExactAlarm".equals(name)) {
                return true;
            }
            if ("getNextAlarmClock".equals(name) || "getNextAlarmClockImpl".equals(name)) {
                return null;
            }
            return defaultValue(method.getReturnType());
        }
    }

    static final class ClipboardHandler implements InvocationHandler {
        private Object mClip;

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            if ("setPrimaryClip".equals(name)) {
                mClip = args != null && args.length > 0 ? args[0] : null;
                return null;
            }
            if ("getPrimaryClip".equals(name)) {
                return mClip;
            }
            if ("getPrimaryClipDescription".equals(name)) {
                return mClip == null ? null
                        : invokeNoThrow(mClip, "getDescription");
            }
            if ("hasPrimaryClip".equals(name) || "hasClipboardText".equals(name)) {
                return mClip != null;
            }
            if ("clearPrimaryClip".equals(name)) {
                mClip = null;
                return null;
            }
            return defaultValue(method.getReturnType());
        }
    }

    static final class AccountManagerHandler implements InvocationHandler {
        private static final Object sLock = new Object();
        private static final java.util.LinkedHashMap<String, AccountRecord> sAccounts =
                new java.util.LinkedHashMap<>();
        private static final java.util.HashMap<String, Object> sAuthenticators =
                new java.util.HashMap<>();
        private static final java.util.HashMap<String, Object> sAccountResources =
                new java.util.HashMap<>();
        private static java.util.List<AuthenticatorInfo> sAuthenticatorInfos;
        private static boolean sLoaded;

        static final class AccountRecord {
            String name;
            String type;
            String password;
            final java.util.LinkedHashMap<String, String> userData =
                    new java.util.LinkedHashMap<>();
            final java.util.LinkedHashMap<String, String> tokens =
                    new java.util.LinkedHashMap<>();
            final java.util.LinkedHashMap<String, Integer> visibility =
                    new java.util.LinkedHashMap<>();
        }

        static final class AuthenticatorInfo {
            String accountType;
            String packageName;
            String serviceName;
            int labelId;
            int iconId;
            int smallIconId;
            int preferencesId;
            boolean customTokens;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            synchronized (sLock) {
                loadAccounts();
                try {
                    return handle(name, args, method.getReturnType());
                } catch (java.lang.reflect.InvocationTargetException e) {
                    Throwable cause = e.getCause() != null ? e.getCause() : e;
                    if (deliverError(method.getReturnType(), args, cause)) {
                        return defaultValue(method.getReturnType());
                    }
                    throw cause;
                } catch (Throwable t) {
                    if (deliverError(method.getReturnType(), args, t)) {
                        return defaultValue(method.getReturnType());
                    }
                    throw t;
                }
            }
        }

        private static boolean deliverError(Class<?> returnType, Object[] args, Throwable t) {
            if (args == null || args.length == 0
                    || !(args[0] instanceof android.accounts.IAccountManagerResponse)) {
                return false;
            }
            Bundle error = new Bundle();
            error.putInt(android.accounts.AccountManager.KEY_ERROR_CODE,
                    android.accounts.AccountManager.ERROR_CODE_REMOTE_EXCEPTION);
            error.putString(android.accounts.AccountManager.KEY_ERROR_MESSAGE,
                    String.valueOf(t));
            respond(args[0], error);
            log("account: request failed: " + t);
            return true;
        }

        private Object handle(String name, Object[] args, Class<?> returnType)
                throws Throwable {
            if ("getPassword".equals(name)) {
                AccountRecord record = record((android.accounts.Account) args[0], false);
                return record != null ? record.password : null;
            }
            if ("setPassword".equals(name)) {
                record((android.accounts.Account) args[0], true).password = (String) args[1];
                saveAccounts();
                return null;
            }
            if ("clearPassword".equals(name)) {
                AccountRecord record = record((android.accounts.Account) args[0], false);
                if (record != null) {
                    record.password = null;
                    saveAccounts();
                }
                return null;
            }
            if ("getUserData".equals(name)) {
                AccountRecord record = record((android.accounts.Account) args[0], false);
                return record != null ? record.userData.get((String) args[1]) : null;
            }
            if ("setUserData".equals(name)) {
                AccountRecord record = record((android.accounts.Account) args[0], true);
                String value = (String) args[2];
                if (value == null) {
                    record.userData.remove((String) args[1]);
                } else {
                    record.userData.put((String) args[1], value);
                }
                saveAccounts();
                return null;
            }
            if ("getAuthenticatorTypes".equals(name)
                    || "getAuthenticatorTypesAsUser".equals(name)) {
                return authenticatorTypes();
            }
            if ("getAccountsForPackage".equals(name)) {
                return accounts(null);
            }
            if ("getAccountsByTypeForPackage".equals(name)
                    || "getAccountsAsUser".equals(name)) {
                return accounts((String) args[0]);
            }
            if ("getAccountsAndVisibilityForPackage".equals(name)) {
                return visibilityMap((String) args[0], (String) args[1]);
            }
            if ("getPackagesAndVisibilityForAccount".equals(name)) {
                AccountRecord record = record((android.accounts.Account) args[0], false);
                java.util.Map<String, Integer> result = new java.util.HashMap<>();
                if (record != null) {
                    result.putAll(record.visibility);
                }
                return result;
            }
            if ("hasFeatures".equals(name)) {
                Bundle result = new Bundle();
                result.putBoolean(android.accounts.AccountManager.KEY_BOOLEAN_RESULT, false);
                respond(args[0], result);
                return null;
            }
            if ("getAccountByTypeAndFeatures".equals(name)) {
                android.accounts.Account[] matches = accounts((String) args[1]);
                Bundle result = new Bundle();
                if (matches.length > 0) {
                    result.putParcelableArray(android.accounts.AccountManager.KEY_ACCOUNTS,
                            new android.accounts.Account[] {matches[0]});
                }
                respond(args[0], result);
                return null;
            }
            if ("getAccountsByFeatures".equals(name)) {
                Bundle result = new Bundle();
                result.putParcelableArray(android.accounts.AccountManager.KEY_ACCOUNTS,
                        accounts((String) args[1]));
                respond(args[0], result);
                return null;
            }
            if ("addAccountExplicitly".equals(name)
                    || "addAccountExplicitlyWithVisibility".equals(name)) {
                android.accounts.Account account = (android.accounts.Account) args[0];
                String password = (String) args[1];
                Bundle extras = (Bundle) args[2];
                AccountRecord record = record(account, true);
                record.password = password;
                if (extras != null) {
                    for (String key : extras.keySet()) {
                        record.userData.put(key, String.valueOf(extras.get(key)));
                    }
                }
                if ("addAccountExplicitlyWithVisibility".equals(name) && args[3] != null) {
                    for (Object item : ((java.util.Map<?, ?>) args[3]).entrySet()) {
                        java.util.Map.Entry<?, ?> entry =
                                (java.util.Map.Entry<?, ?>) item;
                        record.visibility.put(String.valueOf(entry.getKey()),
                                ((Number) entry.getValue()).intValue());
                    }
                }
                saveAccounts();
                log("account: added " + account.type + "/" + account.name);
                return true;
            }
            if ("removeAccountExplicitly".equals(name)) {
                boolean removed = sAccounts.remove(
                        accountKey((android.accounts.Account) args[0])) != null;
                saveAccounts();
                return removed;
            }
            if ("removeAccountAsUser".equals(name)) {
                boolean removed = sAccounts.remove(
                        accountKey((android.accounts.Account) args[1])) != null;
                Bundle result = new Bundle();
                result.putBoolean(android.accounts.AccountManager.KEY_BOOLEAN_RESULT, removed);
                respond(args[0], result);
                saveAccounts();
                return null;
            }
            if ("copyAccountToUser".equals(name)) {
                respond(args[0], new Bundle());
                return null;
            }
            if ("invalidateAuthToken".equals(name)) {
                String type = (String) args[0];
                String token = (String) args[1];
                for (AccountRecord record : sAccounts.values()) {
                    if (!record.type.equals(type)) {
                        continue;
                    }
                    java.util.Iterator<String> keys = record.tokens.keySet().iterator();
                    while (keys.hasNext()) {
                        if (token != null && token.equals(record.tokens.get(keys.next()))) {
                            keys.remove();
                        }
                    }
                }
                saveAccounts();
                return null;
            }
            if ("peekAuthToken".equals(name)) {
                AccountRecord record = record((android.accounts.Account) args[0], false);
                return record != null ? record.tokens.get((String) args[1]) : null;
            }
            if ("setAuthToken".equals(name)) {
                AccountRecord record = record((android.accounts.Account) args[0], true);
                String tokenType = (String) args[1];
                String token = (String) args[2];
                if (token == null) {
                    record.tokens.remove(tokenType);
                } else {
                    record.tokens.put(tokenType, token);
                }
                saveAccounts();
                return null;
            }
            if ("updateAppPermission".equals(name)
                    || "registerAccountListener".equals(name)
                    || "unregisterAccountListener".equals(name)
                    || "onAccountAccessed".equals(name)) {
                return null;
            }
            if ("getAuthToken".equals(name)) {
                dispatchAuthToken(args[0], (android.accounts.Account) args[1],
                        (String) args[2], args[5]);
                return null;
            }
            if ("addAccount".equals(name) || "addAccountAsUser".equals(name)) {
                dispatchAddAccount(args[0], (String) args[1], (String) args[2],
                        (String[]) args[3], (Bundle) args[5]);
                return null;
            }
            if ("updateCredentials".equals(name)
                    || "startUpdateCredentialsSession".equals(name)) {
                dispatchUpdateCredentials(args[0], (android.accounts.Account) args[1],
                        (String) args[2], args[4]);
                return null;
            }
            if ("startAddAccountSession".equals(name)) {
                dispatchAddAccount(args[0], (String) args[1], (String) args[2],
                        (String[]) args[3], (Bundle) args[5]);
                return null;
            }
            if ("editProperties".equals(name)) {
                dispatchSimple(args[0], (String) args[1], "editProperties",
                        new Class<?>[] {
                                Class.forName("android.accounts.IAccountAuthenticatorResponse"),
                                String.class},
                        new Object[] {null, (String) args[1]});
                return null;
            }
            if ("confirmCredentialsAsUser".equals(name)) {
                android.accounts.Account account = (android.accounts.Account) args[1];
                dispatchSimple(args[0], account.type, "confirmCredentials",
                        new Class<?>[] {
                                Class.forName("android.accounts.IAccountAuthenticatorResponse"),
                                android.accounts.Account.class, Bundle.class},
                        new Object[] {null, account, args[2]});
                return null;
            }
            if ("getAuthTokenLabel".equals(name)) {
                dispatchSimple(args[0], (String) args[1], "getAuthTokenLabel",
                        new Class<?>[] {
                                Class.forName("android.accounts.IAccountAuthenticatorResponse"),
                                String.class, String.class},
                        new Object[] {null, (String) args[1], (String) args[2]});
                return null;
            }
            if ("accountAuthenticated".equals(name)) {
                return true;
            }
            if ("renameAccount".equals(name)) {
                android.accounts.Account oldAccount = (android.accounts.Account) args[1];
                AccountRecord record = sAccounts.remove(accountKey(oldAccount));
                Bundle result = new Bundle();
                if (record != null) {
                    record.name = (String) args[2];
                    sAccounts.put(accountKey(record), record);
                    result.putString(android.accounts.AccountManager.KEY_ACCOUNT_NAME,
                            record.name);
                    result.putString(android.accounts.AccountManager.KEY_ACCOUNT_TYPE,
                            record.type);
                    saveAccounts();
                }
                respond(args[0], result);
                return null;
            }
            if ("getPreviousName".equals(name)) {
                return null;
            }
            if ("finishSessionAsUser".equals(name)) {
                Bundle result = new Bundle();
                result.putInt(android.accounts.AccountManager.KEY_ERROR_CODE,
                        android.accounts.AccountManager.ERROR_CODE_UNSUPPORTED_OPERATION);
                result.putString(android.accounts.AccountManager.KEY_ERROR_MESSAGE,
                        "account sessions are not supported");
                respond(args[0], result);
                return null;
            }
            if ("someUserHasAccount".equals(name)) {
                return record((android.accounts.Account) args[0], false) != null;
            }
            if ("isCredentialsUpdateSuggested".equals(name)) {
                Bundle result = new Bundle();
                result.putBoolean(android.accounts.AccountManager.KEY_BOOLEAN_RESULT, false);
                respond(args[0], result);
                return null;
            }
            if ("setAccountVisibility".equals(name)) {
                AccountRecord record = record((android.accounts.Account) args[0], true);
                int visibility = ((Number) args[2]).intValue();
                record.visibility.put((String) args[1], visibility);
                saveAccounts();
                return visibility != android.accounts.AccountManager.VISIBILITY_NOT_VISIBLE;
            }
            if ("getAccountVisibility".equals(name)) {
                AccountRecord record = record((android.accounts.Account) args[0], false);
                Integer visibility = record != null
                        ? record.visibility.get((String) args[1]) : null;
                return visibility != null
                        ? visibility : android.accounts.AccountManager.VISIBILITY_VISIBLE;
            }
            if ("hasAccountAccess".equals(name)) {
                return true;
            }
            if ("createRequestAccountAccessIntentSenderAsUser".equals(name)) {
                return null;
            }
            // Only methods this shim does not model reach here.
            return defaultValue(returnType);
        }

        private static java.util.Map<android.accounts.Account, Integer> visibilityMap(
                String packageName, String accountType) {
            java.util.Map<android.accounts.Account, Integer> result =
                    new java.util.HashMap<>();
            for (AccountRecord record : sAccounts.values()) {
                if (accountType == null || accountType.equals(record.type)) {
                    Integer visibility = record.visibility.get(packageName);
                    result.put(account(record),
                            visibility != null
                                    ? visibility
                                    : android.accounts.AccountManager.VISIBILITY_VISIBLE);
                }
            }
            return result;
        }

        private static android.accounts.Account[] accounts(String type) {
            java.util.ArrayList<android.accounts.Account> result =
                    new java.util.ArrayList<>();
            for (AccountRecord record : sAccounts.values()) {
                if (type == null || type.equals(record.type)) {
                    result.add(account(record));
                }
            }
            return result.toArray(new android.accounts.Account[0]);
        }

        private static android.accounts.Account account(AccountRecord record) {
            return new android.accounts.Account(record.name, record.type);
        }

        private static String accountKey(android.accounts.Account account) {
            return account.type + "|" + account.name;
        }

        private static String accountKey(AccountRecord record) {
            return record.type + "|" + record.name;
        }

        private static AccountRecord record(android.accounts.Account account, boolean create) {
            if (account == null) {
                return null;
            }
            loadAccounts();
            AccountRecord record = sAccounts.get(accountKey(account));
            if (record == null && create) {
                record = new AccountRecord();
                record.name = account.name;
                record.type = account.type;
                sAccounts.put(accountKey(account), record);
            }
            return record;
        }

        private static void respond(Object response, Bundle result) {
            if (response instanceof android.accounts.IAccountManagerResponse) {
                try {
                    ((android.accounts.IAccountManagerResponse) response).onResult(result);
                } catch (Throwable t) {
                    log("account: unable to deliver response: " + t);
                }
            }
        }

        private static Object bridgeResponse(final Object managerResponse) throws Exception {
            Class<?> iface = Class.forName("android.accounts.IAccountAuthenticatorResponse");
            return java.lang.reflect.Proxy.newProxyInstance(iface.getClassLoader(),
                    new Class<?>[] {iface}, new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args)
                                throws Throwable {
                            String name = method.getName();
                            if ("onResult".equals(name)) {
                                respond(managerResponse, (Bundle) args[0]);
                            } else if ("onError".equals(name)) {
                                if (managerResponse instanceof
                                        android.accounts.IAccountManagerResponse) {
                                    ((android.accounts.IAccountManagerResponse) managerResponse)
                                            .onError(((Number) args[0]).intValue(),
                                                    (String) args[1]);
                                }
                            }
                            return null;
                        }
                    });
        }

        private void dispatchAddAccount(Object response, String accountType,
                String authTokenType, String[] features, Bundle options) throws Exception {
            AuthenticatorInfo info = authenticatorForType(accountType);
            if (info == null) {
                Bundle result = new Bundle();
                result.putInt(android.accounts.AccountManager.KEY_ERROR_CODE,
                        android.accounts.AccountManager.ERROR_CODE_UNSUPPORTED_OPERATION);
                result.putString(android.accounts.AccountManager.KEY_ERROR_MESSAGE,
                        "no authenticator for " + accountType);
                respond(response, result);
                return;
            }
            Object authenticator = authenticator(info);
            Object bridge = bridgeResponse(response);
            Bundle result = (Bundle) authenticatorMethod(authenticator, "addAccount",
                    new Class<?>[] {
                            Class.forName("android.accounts.IAccountAuthenticatorResponse"),
                            String.class, String.class, String[].class, Bundle.class},
                    new Object[] {bridge, accountType, authTokenType, features, options});
            if (result != null && response != null) {
                respond(response, result);
            }
        }

        private void dispatchAuthToken(Object response, android.accounts.Account account,
                String authTokenType, Object options) throws Exception {
            AuthenticatorInfo info = authenticatorForType(account.type);
            if (info == null) {
                Bundle result = new Bundle();
                result.putInt(android.accounts.AccountManager.KEY_ERROR_CODE,
                        android.accounts.AccountManager.ERROR_CODE_BAD_ARGUMENTS);
                respond(response, result);
                return;
            }
            Bundle request = options instanceof Bundle ? (Bundle) options : new Bundle();
            String callerPackage =
                    request.getString(android.accounts.AccountManager.KEY_ANDROID_PACKAGE_NAME);
            if (callerPackage == null || callerPackage.isEmpty()) {
                callerPackage = sPackageName;
                request.putString(android.accounts.AccountManager.KEY_ANDROID_PACKAGE_NAME,
                        callerPackage);
            }
            if (!request.containsKey(android.accounts.AccountManager.KEY_CALLER_UID)) {
                DroidletPackageRegistry.Entry entry =
                        DroidletPackageRegistry.find(callerPackage);
                request.putInt(android.accounts.AccountManager.KEY_CALLER_UID,
                        entry != null ? entry.uid : 1000);
            }
            request.putInt(android.accounts.AccountManager.KEY_CALLER_PID, 0);
            Object authenticator = authenticator(info);
            Object bridge = bridgeResponse(response);
            Bundle result = (Bundle) authenticatorMethod(authenticator, "getAuthToken",
                    new Class<?>[] {
                            Class.forName("android.accounts.IAccountAuthenticatorResponse"),
                            android.accounts.Account.class, String.class, Bundle.class},
                    new Object[] {bridge, account, authTokenType, request});
            if (result != null && response != null) {
                respond(response, result);
            }
        }

        private void dispatchUpdateCredentials(Object response, android.accounts.Account account,
                String authTokenType, Object options) throws Exception {
            AuthenticatorInfo info = authenticatorForType(account.type);
            if (info == null) {
                Bundle result = new Bundle();
                result.putInt(android.accounts.AccountManager.KEY_ERROR_CODE,
                        android.accounts.AccountManager.ERROR_CODE_BAD_ARGUMENTS);
                respond(response, result);
                return;
            }
            Object authenticator = authenticator(info);
            Object bridge = bridgeResponse(response);
            Bundle result = (Bundle) authenticatorMethod(authenticator, "updateCredentials",
                    new Class<?>[] {
                            Class.forName("android.accounts.IAccountAuthenticatorResponse"),
                            android.accounts.Account.class, String.class, Bundle.class},
                    new Object[] {bridge, account, authTokenType, options});
            if (result != null && response != null) {
                respond(response, result);
            }
        }

        private void dispatchSimple(Object response, String accountType, String methodName,
                Class<?>[] types, Object[] args) throws Exception {
            AuthenticatorInfo info = authenticatorForType(accountType);
            if (info == null) {
                respond(response, new Bundle());
                return;
            }
            Object authenticator = authenticator(info);
            args[0] = bridgeResponse(response);
            Bundle result = (Bundle) authenticatorMethod(authenticator, methodName, types, args);
            if (result != null && response != null) {
                respond(response, result);
            }
        }

        private static Object authenticatorMethod(Object authenticator, String name,
                Class<?>[] types, Object[] args) throws Exception {
            Class<?> iface = Class.forName("android.accounts.IAccountAuthenticator");
            return iface.getMethod(name, types).invoke(authenticator, args);
        }

        private static Object authenticator(AuthenticatorInfo info) throws Exception {
            Object cached = sAuthenticators.get(info.accountType);
            if (cached != null) {
                return cached;
            }
            android.app.Application application = android.app.ActivityThread.currentApplication();
            if (application == null) {
                throw new IllegalStateException("no application for authenticator "
                        + info.serviceName);
            }
            Context context = application.createPackageContext(info.packageName,
                    Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY);
            Class<?> serviceClass = Class.forName(info.serviceName, true,
                    context.getClassLoader());
            Object service = serviceClass.getDeclaredConstructor().newInstance();
            Method attach = Class.forName("android.content.ContextWrapper")
                    .getDeclaredMethod("attachBaseContext", Context.class);
            attach.setAccessible(true);
            attach.invoke(service, context);
            serviceClass.getMethod("onCreate").invoke(service);
            Intent intent = new Intent(android.accounts.AccountManager.ACTION_AUTHENTICATOR_INTENT);
            Object binder = serviceClass.getMethod("onBind", Intent.class).invoke(service, intent);
            if (binder == null) {
                throw new IllegalStateException("authenticator returned no binder: "
                        + info.serviceName);
            }
            Class<?> iface = Class.forName("android.accounts.IAccountAuthenticator");
            Object result = iface.isInstance(binder) ? binder
                    : Class.forName("android.accounts.IAccountAuthenticator$Stub")
                            .getMethod("asInterface", android.os.IBinder.class)
                            .invoke(null, binder);
            sAuthenticators.put(info.accountType, result);
            log("account: authenticator ready for " + info.accountType);
            return result;
        }

        private static AuthenticatorInfo authenticatorForType(String accountType)
                throws Exception {
            for (AuthenticatorInfo info : authenticatorInfos()) {
                if (info.accountType.equals(accountType)) {
                    return info;
                }
            }
            return null;
        }

        private static android.accounts.AuthenticatorDescription[] authenticatorTypes()
                throws Exception {
            java.util.List<AuthenticatorInfo> infos = authenticatorInfos();
            android.accounts.AuthenticatorDescription[] result =
                    new android.accounts.AuthenticatorDescription[infos.size()];
            for (int i = 0; i < infos.size(); i++) {
                AuthenticatorInfo info = infos.get(i);
                result[i] = new android.accounts.AuthenticatorDescription(
                        info.accountType, info.packageName, info.labelId, info.iconId,
                        info.smallIconId, info.preferencesId, info.customTokens);
            }
            return result;
        }

        private static java.util.List<AuthenticatorInfo> authenticatorInfos() throws Exception {
            if (sAuthenticatorInfos != null) {
                return sAuthenticatorInfos;
            }
            java.util.ArrayList<AuthenticatorInfo> result = new java.util.ArrayList<>();
            for (DroidletPackageRegistry.Entry entry : DroidletPackageRegistry.entries()) {
                if (entry.parsedPackage == null) {
                    continue;
                }
                for (Object parsed : (List<?>) getFieldValue(entry.parsedPackage, "services")) {
                    Object infoObject = getFieldValue(parsed, "info");
                    // The raw parsed ServiceInfo usually has no meta-data
                    // Bundle; PackageParser.generateServiceInfo loads it when
                    // GET_META_DATA is requested, just like the real service.
                    Object generated = generateComponentInfo("Service", parsed,
                            0x00000080 /* GET_META_DATA */);
                    if (generated != null) {
                        infoObject = generated;
                    }
                    Bundle metaData = (Bundle) getFieldValue(infoObject, "metaData");
                    if (metaData == null
                            || !metaData.containsKey("android.accounts.AccountAuthenticator")) {
                        continue;
                    }
                    int resource = metaData.getInt("android.accounts.AccountAuthenticator");
                    AuthenticatorInfo info = readAuthenticator(entry, resource);
                    if (info == null) {
                        continue;
                    }
                    info.packageName = entry.packageName;
                    info.serviceName = (String) getFieldValue(infoObject, "name");
                    Object customTokens = metaData.get(
                            "android.accounts.AccountAuthenticator.customTokens");
                    info.customTokens = customTokens instanceof Boolean
                            ? (Boolean) customTokens
                            : customTokens instanceof Number
                                    && ((Number) customTokens).intValue() != 0;
                    boolean enabled = getFieldValue(infoObject, "enabled") instanceof Boolean
                            ? (Boolean) getFieldValue(infoObject, "enabled") : true;
                    if (enabled) {
                        result.add(info);
                    }
                }
            }
            sAuthenticatorInfos = result;
            return result;
        }

        private static AuthenticatorInfo readAuthenticator(
                DroidletPackageRegistry.Entry entry, int resource) {
            if (resource == 0) {
                return null;
            }
            try {
                Object resources = accountResources(entry);
                Class<?> resourcesClass = Class.forName("android.content.res.Resources");
                Object xml = resourcesClass.getMethod("getXml", int.class)
                        .invoke(resources, resource);
                Class<?> parserClass = Class.forName(
                        "android.content.res.XmlResourceParser");
                Method next = parserClass.getMethod("next");
                Method getName = parserClass.getMethod("getName");
                Method getAttributeValue = parserClass.getMethod(
                        "getAttributeValue", String.class, String.class);
                Method getAttributeResourceValue = parserClass.getMethod(
                        "getAttributeResourceValue", String.class, String.class, int.class);
                Method getAttributeBooleanValue = parserClass.getMethod(
                        "getAttributeBooleanValue", String.class, String.class, boolean.class);
                String ns = "http://schemas.android.com/apk/res/android";
                for (int i = 0; i < 32; i++) {
                    int event = ((Integer) next.invoke(xml)).intValue();
                    if (event == 2 /* XmlPullParser.START_TAG */) {
                        Object tag = getName.invoke(xml);
                        if (!"account-authenticator".equals(tag)) {
                            continue;
                        }
                        String type = (String) getAttributeValue.invoke(xml, ns,
                                "accountType");
                        if (type == null || type.isEmpty()) {
                            return null;
                        }
                        AuthenticatorInfo info = new AuthenticatorInfo();
                        info.accountType = type;
                        info.labelId = ((Integer) getAttributeResourceValue
                                .invoke(xml, ns, "label", 0)).intValue();
                        info.iconId = ((Integer) getAttributeResourceValue
                                .invoke(xml, ns, "icon", 0)).intValue();
                        info.smallIconId = ((Integer) getAttributeResourceValue
                                .invoke(xml, ns, "smallIcon", 0)).intValue();
                        info.preferencesId = ((Integer) getAttributeResourceValue
                                .invoke(xml, ns, "accountPreferences", 0)).intValue();
                        info.customTokens = ((Boolean) getAttributeBooleanValue
                                .invoke(xml, ns, "customTokens", false)).booleanValue();
                        return info;
                    }
                    if (event == 1 /* XmlPullParser.END_DOCUMENT */) {
                        break;
                    }
                }
            } catch (Throwable t) {
                log("account: unable to read authenticator for " + entry.packageName
                        + ": " + t);
            }
            return null;
        }

        private static Object accountResources(DroidletPackageRegistry.Entry entry)
                throws Exception {
            Object cached = sAccountResources.get(entry.packageName);
            if (cached != null) {
                return cached;
            }
            Class<?> managerClass = Class.forName("android.content.res.AssetManager");
            Object assets = managerClass.getDeclaredConstructor().newInstance();
            managerClass.getMethod("addAssetPath", String.class)
                    .invoke(assets, entry.apkPath);
            Class<?> resourcesClass = Class.forName("android.content.res.Resources");
            Object system = resourcesClass.getMethod("getSystem").invoke(null);
            Object metrics = resourcesClass.getMethod("getDisplayMetrics").invoke(system);
            Object configuration = resourcesClass.getMethod("getConfiguration")
                    .invoke(system);
            Object resources = resourcesClass.getConstructor(
                    managerClass,
                    Class.forName("android.util.DisplayMetrics"),
                    Class.forName("android.content.res.Configuration"))
                    .newInstance(assets, metrics, configuration);
            sAccountResources.put(entry.packageName, resources);
            return resources;
        }

        private static java.io.File accountFile() {
            String data = System.getenv("ANDROID_DATA");
            if (data == null || data.isEmpty()) {
                data = "/tmp/droidlet-data";
            }
            return new java.io.File(data, "accounts/droidlet-accounts.properties");
        }

        private static void loadAccounts() {
            if (sLoaded) {
                return;
            }
            sLoaded = true;
            java.io.File file = accountFile();
            if (!file.isFile()) {
                return;
            }
            java.util.Properties properties = new java.util.Properties();
            try (java.io.FileInputStream in = new java.io.FileInputStream(file)) {
                properties.load(in);
            } catch (Throwable t) {
                log("account: unable to load " + file + ": " + t);
                return;
            }
            int count = Integer.parseInt(properties.getProperty("count", "0"));
            for (int i = 0; i < count; i++) {
                String prefix = "account." + i + ".";
                String name = properties.getProperty(prefix + "name");
                String type = properties.getProperty(prefix + "type");
                if (name == null || type == null) {
                    continue;
                }
                AccountRecord record = new AccountRecord();
                record.name = name;
                record.type = type;
                record.password = properties.getProperty(prefix + "password");
                int userDataCount = Integer.parseInt(
                        properties.getProperty(prefix + "userData.count", "0"));
                for (int j = 0; j < userDataCount; j++) {
                    String key = properties.getProperty(prefix + "userData." + j + ".key");
                    if (key != null) {
                        record.userData.put(key,
                                properties.getProperty(prefix + "userData." + j + ".value"));
                    }
                }
                int tokenCount = Integer.parseInt(
                        properties.getProperty(prefix + "token.count", "0"));
                for (int j = 0; j < tokenCount; j++) {
                    String key = properties.getProperty(prefix + "token." + j + ".key");
                    if (key != null) {
                        record.tokens.put(key,
                                properties.getProperty(prefix + "token." + j + ".value"));
                    }
                }
                int visibilityCount = Integer.parseInt(
                        properties.getProperty(prefix + "visibility.count", "0"));
                for (int j = 0; j < visibilityCount; j++) {
                    String key = properties.getProperty(prefix + "visibility." + j + ".key");
                    if (key != null) {
                        record.visibility.put(key, Integer.parseInt(properties.getProperty(
                                prefix + "visibility." + j + ".value", "1")));
                    }
                }
                sAccounts.put(accountKey(record), record);
            }
        }

        private static void saveAccounts() {
            java.io.File file = accountFile();
            java.io.File parent = file.getParentFile();
            if (parent != null) {
                parent.mkdirs();
            }
            java.util.Properties properties = new java.util.Properties();
            properties.setProperty("count", Integer.toString(sAccounts.size()));
            int index = 0;
            for (AccountRecord record : sAccounts.values()) {
                String prefix = "account." + index + ".";
                properties.setProperty(prefix + "name", record.name);
                properties.setProperty(prefix + "type", record.type);
                if (record.password != null) {
                    properties.setProperty(prefix + "password", record.password);
                }
                int j = 0;
                for (java.util.Map.Entry<String, String> entry : record.userData.entrySet()) {
                    properties.setProperty(prefix + "userData." + j + ".key", entry.getKey());
                    properties.setProperty(prefix + "userData." + j + ".value",
                            entry.getValue() == null ? "" : entry.getValue());
                    j++;
                }
                properties.setProperty(prefix + "userData.count", Integer.toString(j));
                j = 0;
                for (java.util.Map.Entry<String, String> entry : record.tokens.entrySet()) {
                    properties.setProperty(prefix + "token." + j + ".key", entry.getKey());
                    properties.setProperty(prefix + "token." + j + ".value",
                            entry.getValue() == null ? "" : entry.getValue());
                    j++;
                }
                properties.setProperty(prefix + "token.count", Integer.toString(j));
                j = 0;
                for (java.util.Map.Entry<String, Integer> entry : record.visibility.entrySet()) {
                    properties.setProperty(prefix + "visibility." + j + ".key", entry.getKey());
                    properties.setProperty(prefix + "visibility." + j + ".value",
                            Integer.toString(entry.getValue()));
                    j++;
                }
                properties.setProperty(prefix + "visibility.count", Integer.toString(j));
                index++;
            }
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(file)) {
                properties.store(out, "droidlet AccountManager store");
            } catch (Throwable t) {
                log("account: unable to save " + file + ": " + t);
            }
        }
    }

    static final class DomainVerificationHandler implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            if ("getDomainVerificationUserState".equals(method.getName())) {
                String packageName = args != null && args.length > 0
                        ? (String) args[0] : null;
                java.util.Map<String, Integer> hosts = new java.util.LinkedHashMap<>();
                try {
                    DroidletPackageRegistry.Entry entry =
                            DroidletPackageRegistry.find(packageName);
                    if (entry != null) {
                        for (Object activity : (List<?>) getFieldValue(
                                entry.parsedPackage, "activities")) {
                            for (Object filter : (List<?>) getFieldValue(
                                    activity, "intents")) {
                                Object authorities = getFieldValue(filter, "mDataAuthorities");
                                if (!(authorities instanceof List)) {
                                    continue;
                                }
                                for (Object authority : (List<?>) authorities) {
                                    Object host = authority.getClass()
                                            .getMethod("getHost").invoke(authority);
                                    if (host instanceof String && !((String) host).isEmpty()) {
                                        hosts.put((String) host,
                                                android.content.pm.verify.domain
                                                        .DomainVerificationUserState
                                                        .DOMAIN_STATE_VERIFIED);
                                    }
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
                if (hosts.isEmpty() && packageName != null) {
                    // Some callers (Aurora Store's onboarding) take the first
                    // entry of the map and would otherwise crash on an empty
                    // collection.
                    hosts.put(packageName,
                            android.content.pm.verify.domain
                                    .DomainVerificationUserState.DOMAIN_STATE_VERIFIED);
                }
                return new android.content.pm.verify.domain.DomainVerificationUserState(
                        java.util.UUID.randomUUID(),
                        packageName != null ? packageName : "",
                        android.os.Process.myUserHandle(),
                        true,
                        hosts);
            }
            return defaultValue(method.getReturnType());
        }
    }

    static final class DeviceIdleControllerHandler implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            if ("isPowerSaveWhitelistApp".equals(name)) {
                // The host has no doze/battery-optimization state.  Treat the
                // app as exempt so apps do not send the user to a settings
                // screen that droidlet does not provide.
                return true;
            }
            if (name.startsWith("getSystemPowerWhitelist")
                    || name.startsWith("getFullPowerWhitelist")) {
                return new String[0];
            }
            return defaultValue(method.getReturnType());
        }
    }

    static final class PowerManagerHandler implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            if ("isWakeLockLevelSupported".equals(name)
                    || "isWakeLockLevelSupportedWithDisplayId".equals(name)
                    || "isInteractive".equals(name)
                    || "isDisplayInteractive".equals(name)) {
                return true;
            }
            if ("getBrightnessConstraint".equals(name)) {
                // PowerManager.BRIGHTNESS_MAX; the host display is not dimmed.
                return 1.0f;
            }
            if ("getPowerSaveState".equals(name)) {
                // android.os.PowerSaveState.Builder().build(); the framework
                // type is not on the overlay's compile classpath.
                try {
                    Class<?> builderClass = Class.forName("android.os.PowerSaveState$Builder");
                    Object builder = builderClass.getDeclaredConstructor().newInstance();
                    return builderClass.getMethod("build").invoke(builder);
                } catch (Throwable t) {
                    return null;
                }
            }
            // acquireWakeLock/releaseWakeLock/userActivity/wakeUp/goToSleep and
            // the battery-saver setters are no-ops.
            return defaultValue(method.getReturnType());
        }
    }

    static final class ThermalServiceHandler implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            if ("getCurrentTemperatures".equals(name)
                    || "getCurrentTemperaturesWithType".equals(name)
                    || "getCurrentCoolingDevices".equals(name)
                    || "getCurrentCoolingDevicesWithType".equals(name)) {
                return java.lang.reflect.Array.newInstance(
                        method.getReturnType().getComponentType(), 0);
            }
            if ("getThermalHeadroomThresholds".equals(name)) {
                return new float[0];
            }
            if ("getThermalHeadroom".equals(name)) {
                // ThermalService reports NaN when the forecast is unavailable.
                return Float.NaN;
            }
            if (name.startsWith("register") || name.startsWith("unregister")) {
                return true;
            }
            // getCurrentThermalStatus: Temperature.THROTTLING_NONE.
            return defaultValue(method.getReturnType());
        }
    }

    static final class VibratorHandler implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            if ("hasVibrator".equals(name) || "hasAmplitudeControl".equals(name)) {
                return true;
            }
            if ("getVibratorIds".equals(name)) {
                return new int[] {0};
            }
            return defaultValue(method.getReturnType());
        }
    }

    static final class UsbManagerHandler implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            if ("getDeviceList".equals(name)) {
                // out Bundle; leave it empty.
                return null;
            }
            if ("getCurrentAccessory".equals(name) || "openDevice".equals(name)
                    || "openAccessory".equals(name)
                    || "openAccessoryForInputStream".equals(name)
                    || "openAccessoryForOutputStream".equals(name)
                    || "getPortStatus".equals(name)) {
                return null;
            }
            if ("getPorts".equals(name)) {
                return new ArrayList<>();
            }
            if ("isAccessoryFfsEnabled".equals(name)) {
                return false;
            }
            Class<?> returnType = method.getReturnType();
            if (returnType.isArray()) {
                return java.lang.reflect.Array.newInstance(returnType.getComponentType(), 0);
            }
            return defaultValue(returnType);
        }
    }

    static final class MediaSessionManagerHandler implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if ("createSession".equals(name)) {
                return localProxy("android.media.session.ISession", new MediaSessionHandler());
            }
            if ("getSessions".equals(name)) {
                return new ArrayList<Object>();
            }
            if ("isGlobalPriorityActive".equals(name)) {
                return false;
            }
            return defaultValue(method.getReturnType());
        }
    }

    static final class MediaSessionHandler implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if ("getController".equals(name)) {
                return localProxy("android.media.session.ISessionController",
                                  new MediaSessionControllerHandler());
            }
            if ("getBinderForSetQueue".equals(name)) {
                return new Binder();
            }
            return defaultValue(method.getReturnType());
        }
    }

    static final class MediaSessionControllerHandler implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            if ("getPackageName".equals(name)) {
                return sPackageName;
            }
            if ("getTag".equals(name)) {
                return "droidlet";
            }
            return defaultValue(method.getReturnType());
        }
    }

    static final class BatteryStatsHandler implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            if ("isCharging".equals(method.getName())) {
                return false;
            }
            return defaultValue(method.getReturnType());
        }
    }

    static final class BatteryPropertiesHandler implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            if ("getProperty".equals(method.getName())) {
                // Non-zero means the property is unavailable; BatteryManager
                // turns that into Integer.MIN_VALUE (not 0/"battery absent").
                return 1;
            }
            return defaultValue(method.getReturnType());
        }
    }

    static final class LocaleManagerHandler implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            if ("getApplicationLocales".equals(name) || "getSystemLocales".equals(name)) {
                // LocaleList.getEmptyLocaleList() is not on the overlay's
                // compile classpath.
                try {
                    return Class.forName("android.os.LocaleList")
                            .getMethod("getEmptyLocaleList").invoke(null);
                } catch (Throwable t) {
                    return null;
                }
            }
            return defaultValue(method.getReturnType());
        }
    }

    static final class StorageManagerHandler implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            if ("mkdirs".equals(name) && args != null && args.length >= 2
                    && args[1] instanceof String) {
                // ContextImpl asks vold to create the app-private directory;
                // the host can simply create it.
                new File((String) args[1]).mkdirs();
                return null;
            }
            if ("getAllocatableBytes".equals(name)) {
                String data = System.getenv("ANDROID_DATA");
                File dir = data == null || data.isEmpty() ? new File("/") : new File(data);
                long free = dir.getUsableSpace();
                // Aurora/WorkManager asks how much it may allocate before a
                // download; a zero answer is reported as "not enough storage".
                return free > 0 ? free : 1024L * 1024L * 1024L;
            }
            if ("getVolumeList".equals(name) || "getVolumes".equals(name)
                    || "getDisks".equals(name) || "getVolumeRecords".equals(name)) {
                Class<?> returnType = method.getReturnType();
                if (returnType.isArray()) {
                    return java.lang.reflect.Array.newInstance(returnType.getComponentType(), 0);
                }
            }
            // fixupAppDir, registerListener and the mount/format setters are
            // no-ops; there is no vold on the host.
            return defaultValue(method.getReturnType());
        }
    }

    static final class LegacyPermissionManagerHandler implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            if (method.getReturnType() == int.class) {
                // PackageManager.PERMISSION_DENIED; the host has no device
                // identifiers, telephony or carrier apps.
                return -1;
            }
            return defaultValue(method.getReturnType());
        }
    }

    static final class InputManagerHandler implements InvocationHandler {
        private Object mVirtualDevice;

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if ("getInputDeviceIds".equals(name)) {
                return new int[] {0, -1};
            }
            if ("getInputDevice".equals(name) || "getInputDeviceByDescriptor".equals(name)) {
                return virtualDevice();
            }
            return defaultValue(method.getReturnType());
        }

        private Object virtualDevice() {
            if (mVirtualDevice != null) {
                return mVirtualDevice;
            }
            try {
                Class<?> deviceClass = Class.forName("android.view.InputDevice");
                Class<?> builderClass = Class.forName("android.view.InputDevice$Builder");
                Class<?> kcmClass = Class.forName("android.view.KeyCharacterMap");
                Object builder = builderClass.getDeclaredConstructor().newInstance();
                int sources = staticInt(deviceClass, "SOURCE_KEYBOARD", 0x101)
                        | staticInt(deviceClass, "SOURCE_DPAD", 0x201);
                builderClass.getMethod("setId", int.class).invoke(builder, 0);
                builderClass.getMethod("setName", String.class)
                        .invoke(builder, "droidlet virtual keyboard");
                builderClass.getMethod("setDescriptor", String.class)
                        .invoke(builder, "droidlet-virtual-keyboard");
                builderClass.getMethod("setIsVirtualDevice", boolean.class)
                        .invoke(builder, true);
                builderClass.getMethod("setSources", int.class).invoke(builder, sources);
                builderClass.getMethod("setKeyboardType", int.class).invoke(builder, 1);
                Object kcm = null;
                String root = System.getenv("ANDROID_ROOT");
                if (root == null || root.isEmpty()) {
                    root = "/system";
                }
                kcm = nativeLoadKeyCharacterMap(root + "/etc/keychars/Virtual.kcm");
                if (kcm == null) {
                    kcm = kcmClass.getMethod("obtainEmptyMap", int.class).invoke(null, 0);
                }
                builderClass.getMethod("setKeyCharacterMap", kcmClass)
                        .invoke(builder, kcm);
                mVirtualDevice = builderClass.getMethod("build").invoke(builder);
                log("input: created virtual keyboard device");
                return mVirtualDevice;
            } catch (Throwable t) {
                log("input: unable to create virtual device: " + t);
                t.printStackTrace(System.err);
                return null;
            }
        }
    }

    static final class AudioManagerHandler implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            if (name.startsWith("is") && method.getReturnType() == boolean.class) {
                return false;
            }
            if ("areNavigationRepeatSoundEffectsEnabled".equals(name)) {
                return false;
            }
            if ("getMode".equals(name)) {
                // AudioManager.MODE_NORMAL.
                return 0;
            }
            if ("getStreamVolume".equals(name) || "getStreamMaxVolume".equals(name)) {
                return 1;
            }
            Class<?> returnType = method.getReturnType();
            if (List.class.isAssignableFrom(returnType)) {
                // AudioManager.getAudioDevicesForAttributes() iterates the
                // service result unconditionally; an empty list means "no
                // routed device information" and lets clients fall back.
                return new ArrayList<>();
            }
            if (returnType.isArray()) {
                return java.lang.reflect.Array.newInstance(returnType.getComponentType(), 0);
            }
            return defaultValue(returnType);
        }
    }

    static final class AppWidgetManagerHandler implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            if ("getAppWidgetIdsForHost".equals(name) || "getAppWidgetIds".equals(name)) {
                return new int[0];
            }
            if ("isRequestPinAppWidgetSupported".equals(name)
                    || "requestPinAppWidget".equals(name)
                    || "hasBindAppWidgetPermission".equals(name)
                    || "isBoundWidgetPackage".equals(name)
                    || "setWidgetPreview".equals(name)
                    || "isFirstConfigActivityPending".equals(name)) {
                return false;
            }
            if ("getMaxBitmapMemory".equals(name)) {
                // 4 MiB, roughly what a small host surface needs.
                return 4 * 1024 * 1024;
            }
            return defaultValue(method.getReturnType());
        }
    }

    static final class UiModeManagerHandler implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            if ("getCurrentModeType".equals(name)) {
                // Configuration.UI_MODE_TYPE_NORMAL.
                return 1;
            }
            if ("getNightMode".equals(name) || "getApplicationNightMode".equals(name)) {
                // UiModeManager.MODE_NIGHT_AUTO.
                return 0;
            }
            if ("getNightModeCustomType".equals(name)) {
                // UiModeManager.MODE_NIGHT_CUSTOM_TYPE_UNKNOWN.
                return -1;
            }
            if ("getContrast".equals(name)) {
                return 0.0f;
            }
            return defaultValue(method.getReturnType());
        }
    }

    static final class NotificationManagerHandler implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if ("enqueueTextToast".equals(name) && method.getReturnType() == boolean.class) {
                Object callback = args != null && args.length > 6 ? args[6] : null;
                DroidletToasts.showText(args != null && args.length > 2
                        ? (CharSequence) args[2] : "", args != null && args.length > 3
                        ? (Integer) args[3] : 0, callback);
                return true;
            }
            if ("enqueueToast".equals(name) && method.getReturnType() == boolean.class) {
                DroidletToasts.showView(args != null && args.length > 2 ? args[2] : null,
                        args != null && args.length > 1 ? args[1] : null,
                        args != null && args.length > 3 ? (Integer) args[3] : 0);
                return true;
            }
            if ("cancelToast".equals(name)) {
                DroidletToasts.cancel(args != null && args.length > 1 ? args[1] : null);
                return null;
            }
            if ("enqueueNotificationWithTag".equals(name)) {
                DroidletNotifications.post((String) args[0], (String) args[1],
                        (String) args[2], ((Number) args[3]).intValue(),
                        (Notification) args[4], false);
                return null;
            }
            if ("cancelNotificationWithTag".equals(name)) {
                DroidletNotifications.cancel((String) args[0], (String) args[2],
                        ((Number) args[3]).intValue());
                return null;
            }
            if ("cancelAllNotifications".equals(name)) {
                DroidletNotifications.cancelAll((String) args[0]);
                return null;
            }
            if ("getAppActiveNotifications".equals(name)) {
                return DroidletNotifications.activeSlice((String) args[0]);
            }
            if ("getActiveNotifications".equals(name)
                    || "getActiveNotificationsWithAttribution".equals(name)) {
                return DroidletNotifications.activeArray((String) args[0]);
            }
            if ("getHistoricalNotifications".equals(name)
                    || "getHistoricalNotificationsWithAttribution".equals(name)) {
                return new StatusBarNotification[0];
            }
            if ("createNotificationChannels".equals(name)
                    || "createNotificationChannelsForPackage".equals(name)) {
                DroidletNotifications.createChannels((String) args[0],
                        args[args.length - 1]);
                return null;
            }
            if ("createNotificationChannelGroups".equals(name)) {
                return null;
            }
            if ("getNotificationChannels".equals(name)) {
                String pkg = args.length > 1 && args[1] != null
                        ? (String) args[1] : (String) args[0];
                return DroidletNotifications.channelsSlice(pkg);
            }
            if ("getNotificationChannelsForPackage".equals(name)) {
                return DroidletNotifications.channelsSlice((String) args[0]);
            }
            if ("getNotificationChannel".equals(name)
                    || "getNotificationChannelForPackage".equals(name)) {
                String pkg;
                String channelId;
                if ("getNotificationChannel".equals(name)) {
                    pkg = (String) args[2];
                    channelId = (String) args[3];
                } else {
                    pkg = (String) args[0];
                    channelId = (String) args[2];
                }
                return DroidletNotifications.channel(pkg, channelId);
            }
            if ("getNotificationChannelGroup".equals(name)
                    || "getNotificationChannelGroupForPackage".equals(name)
                    || "getPopulatedNotificationChannelGroupForPackage".equals(name)
                    || "getConversationNotificationChannel".equals(name)) {
                return null;
            }
            if ("getNotificationChannelGroups".equals(name)
                    || "getNotificationChannelGroupsForPackage".equals(name)
                    || "getNotificationChannelGroupsWithoutChannels".equals(name)
                    || "getRecentBlockedNotificationChannelGroupsForPackage".equals(name)
                    || "getConversations".equals(name)
                    || "getConversationsForPackage".equals(name)
                    || "getNotificationChannelsBypassingDnd".equals(name)
                    || "getPackagesBypassingDnd".equals(name)) {
                return parceledList(new ArrayList<Object>());
            }
            if ("deleteNotificationChannel".equals(name)) {
                DroidletNotifications.deleteChannel((String) args[0], (String) args[1]);
                return null;
            }
            if ("deleteNotificationChannelGroup".equals(name)
                    || "updateNotificationChannelForPackage".equals(name)
                    || "updateNotificationChannelGroupForPackage".equals(name)
                    || "unlockNotificationChannel".equals(name)
                    || "unlockAllNotificationChannels".equals(name)
                    || "setNotificationDelegate".equals(name)) {
                return null;
            }
            if ("getNotificationChannelGroupForPackage".equals(name)) {
                return null;
            }
            if ("getNumNotificationChannelsForPackage".equals(name)) {
                return DroidletNotifications.channelCount((String) args[0]);
            }
            if ("onlyHasDefaultChannel".equals(name)) {
                return DroidletNotifications.channelCount((String) args[0]) <= 1;
            }
            if ("areNotificationsEnabledForPackage".equals(name)
                    || "areNotificationsEnabled".equals(name)
                    || "areBubblesAllowed".equals(name)
                    || "areBubblesEnabled".equals(name)
                    || "isImportanceLocked".equals(name)
                    || "canShowBadge".equals(name)
                    || "canNotifyAsPackage".equals(name)) {
                return true;
            }
            if ("getPackageImportance".equals(name) || "getImportance".equals(name)) {
                // NotificationManager.IMPORTANCE_DEFAULT.
                return 3;
            }
            if ("getNotificationDelegate".equals(name)) {
                return null;
            }
            if ("isNotificationListenerAccessGranted".equals(name)
                    || "isNotificationListenerAccessGrantedForUser".equals(name)
                    || "isNotificationPolicyAccessGranted".equals(name)
                    || "isInCall".equals(name)) {
                return false;
            }
            if ("getEnabledNotificationListeners".equals(name)
                    || "getEnabledNotificationListenerPackages".equals(name)) {
                return new ArrayList<String>();
            }
            if ("getAllowedAssistantAdjustments".equals(name)
                    || "getAllowedAssistantAdjustmentsForUser".equals(name)
                    || "getPackagesWithAnyChannels".equals(name)) {
                return new ArrayList<String>();
            }
            if ("getNotificationHistory".equals(name) || "getZenMode".equals(name)) {
                return null;
            }
            if ("getBubblePreferenceForPackage".equals(name)) {
                return 0;
            }
            if ("getDeletedChannelCount".equals(name)
                    || "getBlockedChannelCount".equals(name)) {
                return 0;
            }
            if ("isPackagePaused".equals(name) || "areChannelsBypassingDnd".equals(name)) {
                return false;
            }
            if ("getActiveNotificationCount".equals(name)) {
                return 0;
            }
            if ("android.content.pm.ParceledListSlice"
                    .equals(method.getReturnType().getName())) {
                return parceledList(new ArrayList<Object>());
            }
            return defaultValue(method.getReturnType());
        }
    }

}
