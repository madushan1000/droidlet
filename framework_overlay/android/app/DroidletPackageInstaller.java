/*
 * In-process PackageInstaller service for DroidletLauncher.
 *
 * There is no system_server package installer.  Sessions stage APK files under
 * the app data directory, commit installs them through DroidletPackageRegistry
 * and report the standard PackageInstaller status Intent to the caller.
 */

package android.app;

import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.PackageInstaller;
import android.content.pm.VersionedPackage;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.system.Os;
import android.system.OsConstants;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static android.app.DroidletLauncher.*;
import static android.app.DroidletLauncherBroadcasts.*;
import static android.app.DroidletLauncherStartup.*;

final class DroidletPackageInstaller {
    private DroidletPackageInstaller() {}

    private static final Object sLock = new Object();
    private static final LinkedHashMap<Integer, SessionRecord> sSessions =
            new LinkedHashMap<>();
    private static final List<Object> sCallbacks = new ArrayList<>();
    private static final ExecutorService sExecutor =
            Executors.newSingleThreadExecutor(r -> {
                Thread thread = new Thread(r, "droidlet-package-installer");
                thread.setDaemon(true);
                return thread;
            });
    private static int sNextSessionId = 1;
    private static Object sService;

    static final class SessionRecord {
        int id;
        int userId;
        String installerPackageName;
        Object params;
        String packageName;
        long sizeBytes;
        File dir;
        boolean sealed;
        boolean committed;
        boolean abandoned;
        final Map<String, File> files = new LinkedHashMap<>();
    }

    static Object service() {
        if (sService == null) {
            try {
                Class<?> iface = Class.forName("android.content.pm.IPackageInstaller");
                sService = Proxy.newProxyInstance(iface.getClassLoader(),
                        new Class<?>[] {iface}, new PackageInstallerHandler());
            } catch (Throwable t) {
                log("unable to create PackageInstaller service: " + t);
            }
        }
        return sService;
    }

    static final class PackageInstallerHandler implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if ("createSession".equals(name)) {
                return createSession((PackageInstaller.SessionParams) args[0],
                        (String) args[1], (String) args[2], args[3] == null
                                ? 0 : ((Number) args[3]).intValue());
            }
            if ("openSession".equals(name)) {
                int id = ((Number) args[0]).intValue();
                SessionRecord record = find(id);
                if (record == null) {
                    throw new IllegalArgumentException("Unknown session " + id);
                }
                return sessionProxy(record);
            }
            if ("abandonSession".equals(name)) {
                abandon(((Number) args[0]).intValue());
                return null;
            }
            if ("getSessionInfo".equals(name)) {
                SessionRecord record = find(((Number) args[0]).intValue());
                return record != null ? sessionInfo(record) : null;
            }
            if ("getAllSessions".equals(name)) {
                return parceledList(sessionInfos(null));
            }
            if ("getMySessions".equals(name)) {
                return parceledList(sessionInfos((String) args[0]));
            }
            if ("getStagedSessions".equals(name)) {
                return parceledList(new ArrayList<Object>());
            }
            if ("registerCallback".equals(name)) {
                synchronized (sLock) {
                    sCallbacks.add(args[0]);
                }
                return null;
            }
            if ("unregisterCallback".equals(name)) {
                synchronized (sLock) {
                    sCallbacks.remove(args[0]);
                }
                return null;
            }
            if ("uninstall".equals(name) || "uninstallExistingPackage".equals(name)) {
                boolean existing = "uninstallExistingPackage".equals(name);
                String pkg = packageName(args[0]);
                Object receiver = existing
                        ? (args.length > 2 ? args[2] : null)
                        : (args.length > 3 ? args[3] : null);
                int flags = !existing && args.length > 2
                        ? ((Number) args[2]).intValue() : 0;
                uninstall(pkg, receiver, flags);
                return null;
            }
            if ("installExistingPackage".equals(name)) {
                String pkg = (String) args[0];
                Object receiver = args.length > 3 ? args[3] : null;
                boolean present = DroidletPackageRegistry.find(pkg) != null;
                if (present) {
                    DroidletPackageRegistry.markInstalled(pkg);
                }
                sendStatus(receiver, -1, present ? PackageInstaller.STATUS_SUCCESS
                        : PackageInstaller.STATUS_FAILURE_INVALID,
                        present ? "already installed" : "package not found", pkg);
                return null;
            }
            if ("setPermissionsResult".equals(name)
                    || "bypassNextStagedInstallerCheck".equals(name)
                    || "bypassNextAllowedApexUpdateCheck".equals(name)
                    || "disableVerificationForUid".equals(name)
                    || "setAllowUnlimitedSilentUpdates".equals(name)
                    || "setSilentUpdatesThrottleTime".equals(name)
                    || "addDeveloperVerificationExperiment".equals(name)
                    || "clearDeveloperVerificationExperiment".equals(name)) {
                return null;
            }
            if ("checkInstallConstraints".equals(name)
                    || "waitForInstallConstraints".equals(name)) {
                return null;
            }
            return defaultValue(method.getReturnType());
        }
    }

    private static Object sessionProxy(final SessionRecord record) throws Exception {
        Class<?> iface = Class.forName("android.content.pm.IPackageInstallerSession");
        return Proxy.newProxyInstance(iface.getClassLoader(), new Class<?>[] {iface},
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args)
                            throws Throwable {
                        String name = method.getName();
                        if ("openWrite".equals(name)) {
                            return openWrite(record, (String) args[0],
                                    ((Number) args[1]).longValue(),
                                    ((Number) args[2]).longValue());
                        }
                        if ("openRead".equals(name)) {
                            return openRead(record, (String) args[0]);
                        }
                        if ("write".equals(name)) {
                            write(record, (String) args[0],
                                    ((Number) args[1]).longValue(),
                                    ((Number) args[2]).longValue(),
                                    (ParcelFileDescriptor) args[3]);
                            return null;
                        }
                        if ("getNames".equals(name)) {
                            synchronized (sLock) {
                                return record.files.keySet().toArray(new String[0]);
                            }
                        }
                        if ("removeSplit".equals(name)) {
                            synchronized (sLock) {
                                File file = record.files.remove((String) args[0]);
                                if (file != null) {
                                    file.delete();
                                }
                            }
                            return null;
                        }
                        if ("close".equals(name)) {
                            return null;
                        }
                        if ("seal".equals(name)) {
                            synchronized (sLock) {
                                record.sealed = true;
                            }
                            return null;
                        }
                        if ("commit".equals(name)) {
                            commit(record, args[0]);
                            return null;
                        }
                        if ("abandon".equals(name)) {
                            abandon(record.id);
                            return null;
                        }
                        if ("getInstallFlags".equals(name)) {
                            return ((PackageInstaller.SessionParams) record.params).installFlags;
                        }
                        if ("isMultiPackage".equals(name) || "isStaged".equals(name)
                                || "isApplicationEnabledSettingPersistent".equals(name)
                                || "isRequestUpdateOwnership".equals(name)) {
                            return false;
                        }
                        if ("getChildSessionIds".equals(name)) {
                            return new int[0];
                        }
                        if ("getParentSessionId".equals(name)) {
                            return -1;
                        }
                        if ("fetchPackageNames".equals(name)) {
                            return new ArrayList<String>();
                        }
                        if ("getDataLoaderParams".equals(name)
                                || "getAppMetadataFd".equals(name)
                                || "openWriteAppMetadata".equals(name)
                                || "getPreVerifiedDomains".equals(name)) {
                            return null;
                        }
                        if ("requestUserPreapproval".equals(name)
                                || "requestChecksums".equals(name)
                                || "stageViaHardLink".equals(name)
                                || "setChecksums".equals(name)
                                || "transfer".equals(name)
                                || "addFile".equals(name)
                                || "removeFile".equals(name)
                                || "removeAppMetadata".equals(name)
                                || "setPreVerifiedDomains".equals(name)) {
                            return null;
                        }
                        return defaultValue(method.getReturnType());
                    }
                });
    }

    private static int createSession(PackageInstaller.SessionParams params,
            String installerPackageName, String attributionTag, int userId) {
        int id;
        synchronized (sLock) {
            id = sNextSessionId++;
            SessionRecord record = new SessionRecord();
            record.id = id;
            record.userId = userId;
            record.installerPackageName = installerPackageName != null
                    ? installerPackageName : sPackageName;
            record.params = params;
            record.packageName = params.appPackageName;
            record.sizeBytes = params.sizeBytes;
            record.dir = new File(DroidletPackageRegistry.androidDataDir(),
                    "installer/sessions/" + id);
            record.dir.mkdirs();
            sSessions.put(id, record);
        }
        log("package installer: created session " + id
                + (recordPackage(id) != null ? " for " + recordPackage(id) : ""));
        notifyCallbacks("onSessionCreated", id);
        return id;
    }

    private static void commit(final SessionRecord record, final Object receiver) {
        synchronized (sLock) {
            if (record.committed || record.abandoned) {
                sendStatus(receiver, record.id, PackageInstaller.STATUS_FAILURE_ABORTED,
                        "session is closed", record.packageName);
                return;
            }
            record.sealed = true;
            record.committed = true;
        }
        sExecutor.execute(() -> {
            String packageName = null;
            try {
                File base = baseApk(record);
                if (base == null || !base.isFile()) {
                    throw new IOException("session has no base APK");
                }
                DroidletPackageRegistry.Entry entry =
                        DroidletPackageRegistry.installAuxiliaryApk(
                                base.getAbsolutePath(), true, splitApks(record));
                packageName = entry.packageName;
                DroidletPackageRegistry.markInstalled(packageName);
                sendStatus(receiver, record.id, PackageInstaller.STATUS_SUCCESS,
                        "installed " + packageName, packageName);
                sendPackageBroadcast(Intent.ACTION_PACKAGE_ADDED, packageName);
                log("package installer: committed session " + record.id
                        + " package=" + packageName);
                notifyCallbacks("onSessionFinished", record.id, true);
            } catch (Throwable t) {
                log("package installer: commit " + record.id + " failed: " + t);
                sendStatus(receiver, record.id, PackageInstaller.STATUS_FAILURE_INVALID,
                        String.valueOf(t), packageName);
                notifyCallbacks("onSessionFinished", record.id, false);
            } finally {
                cleanup(record);
            }
        });
    }

    private static void uninstall(String packageName, Object receiver, int flags) {
        boolean keepData = (flags & android.content.pm.PackageManager.DELETE_KEEP_DATA) != 0;
        boolean removed = packageName != null
                && DroidletPackageRegistry.removePackage(packageName, keepData);
        sendStatus(receiver, -1, removed ? PackageInstaller.STATUS_SUCCESS
                        : PackageInstaller.STATUS_FAILURE_INVALID,
                removed ? "uninstalled " + packageName : "package not found",
                packageName);
        if (removed) {
            sendPackageBroadcast(Intent.ACTION_PACKAGE_REMOVED, packageName);
        }
    }

    private static void sendPackageBroadcast(String action, String packageName) {
        try {
            Intent intent = new Intent(action, Uri.parse("package:" + packageName));
            handleBroadcastIntent(intent, null, 0, null, null, false, false, null, 0);
        } catch (Throwable t) {
            log("package installer: broadcast " + action + " failed: " + t);
        }
    }

    private static void sendStatus(Object receiver, int sessionId, int status,
            String message, String packageName) {
        if (receiver == null) {
            return;
        }
        try {
            Intent intent = new Intent();
            intent.putExtra(PackageInstaller.EXTRA_SESSION_ID, sessionId);
            intent.putExtra(PackageInstaller.EXTRA_STATUS, status);
            intent.putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE, message);
            if (packageName != null) {
                intent.putExtra(PackageInstaller.EXTRA_PACKAGE_NAME, packageName);
            }
            Object target = receiver.getClass().getMethod("getTarget").invoke(receiver);
            Class<?> iface = Class.forName("android.content.IIntentSender");
            iface.getMethod("send", int.class, Intent.class, String.class,
                            android.os.IBinder.class,
                            Class.forName("android.content.IIntentReceiver"),
                            String.class, Bundle.class)
                    .invoke(target, 0, intent, null, null, null, null, null);
        } catch (Throwable t) {
            log("package installer: unable to send status: " + t);
        }
    }

    private static File baseApk(SessionRecord record) {
        synchronized (sLock) {
            File base = record.files.get("base.apk");
            if (base != null) {
                return base;
            }
            // F-Droid writes its single APK under the package name.  Aurora
            // prefixes every stream with the package name and the base is
            // "<package>_base.apk", so prefer that over a config split.
            if (record.packageName != null) {
                File named = record.files.get(record.packageName);
                if (named != null) {
                    return named;
                }
            }
            for (Map.Entry<String, File> entry : record.files.entrySet()) {
                if (entry.getKey().endsWith("_base.apk")) {
                    return entry.getValue();
                }
            }
            File first = null;
            for (Map.Entry<String, File> entry : record.files.entrySet()) {
                if (first == null) {
                    first = entry.getValue();
                }
                if (entry.getKey().endsWith(".apk")) {
                    return entry.getValue();
                }
            }
            // PackageInstaller does not require the stream name to be
            // "base.apk"; F-Droid uses the package name as the stream name.
            return first;
        }
    }

    /** Split APKs staged alongside the base APK, in session order. */
    private static List<File> splitApks(SessionRecord record) {
        List<File> splits = new ArrayList<>();
        synchronized (sLock) {
            File base = baseApk(record);
            for (Map.Entry<String, File> entry : record.files.entrySet()) {
                if (!entry.getKey().endsWith(".apk")) {
                    continue;
                }
                if (base != null && base.equals(entry.getValue())) {
                    continue;
                }
                splits.add(entry.getValue());
            }
        }
        return splits;
    }

    private static ParcelFileDescriptor openWrite(SessionRecord record, String name,
            long offset, long length) throws Exception {
        File file = sessionFile(record, name);
        int mode = ParcelFileDescriptor.MODE_READ_WRITE
                | ParcelFileDescriptor.MODE_CREATE
                | (offset == 0 ? ParcelFileDescriptor.MODE_TRUNCATE : 0);
        ParcelFileDescriptor fd = ParcelFileDescriptor.open(file, mode);
        if (offset > 0) {
            Os.lseek(fd.getFileDescriptor(), offset, OsConstants.SEEK_SET);
        }
        return fd;
    }

    private static ParcelFileDescriptor openRead(SessionRecord record, String name)
            throws Exception {
        File file = sessionFile(record, name);
        if (!file.isFile()) {
            throw new IOException("no such staged file: " + name);
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    private static void write(SessionRecord record, String name, long offset,
            long length, ParcelFileDescriptor source) throws Exception {
        File file = sessionFile(record, name);
        try (RandomAccessFile out = new RandomAccessFile(file, "rw");
             ParcelFileDescriptor.AutoCloseInputStream in =
                     new ParcelFileDescriptor.AutoCloseInputStream(source)) {
            out.seek(Math.max(0, offset));
            byte[] buffer = new byte[64 * 1024];
            long remaining = length;
            while (remaining != 0) {
                int wanted = remaining < 0
                        ? buffer.length : (int) Math.min(buffer.length, remaining);
                int read = in.read(buffer, 0, wanted);
                if (read < 0) {
                    break;
                }
                out.write(buffer, 0, read);
                if (remaining > 0) {
                    remaining -= read;
                }
            }
        }
    }

    private static File sessionFile(SessionRecord record, String name) {
        if (name == null || name.isEmpty() || name.contains("..")
                || name.startsWith("/")) {
            throw new IllegalArgumentException("invalid session file " + name);
        }
        File file = new File(record.dir, name);
        file.getParentFile().mkdirs();
        synchronized (sLock) {
            record.files.put(name, file);
        }
        return file;
    }

    private static void abandon(int id) {
        SessionRecord record;
        synchronized (sLock) {
            record = sSessions.remove(id);
            if (record != null) {
                record.abandoned = true;
            }
        }
        if (record != null) {
            cleanup(record);
            notifyCallbacks("onSessionFinished", id, false);
            log("package installer: abandoned session " + id);
        }
    }

    private static void cleanup(SessionRecord record) {
        DroidletPackageRegistry.deleteRecursively(record.dir);
        synchronized (sLock) {
            sSessions.remove(record.id);
        }
    }

    private static SessionRecord find(int id) {
        synchronized (sLock) {
            return sSessions.get(id);
        }
    }

    private static Object recordPackage(int id) {
        SessionRecord record = find(id);
        return record != null ? record.packageName : null;
    }

    private static List<Object> sessionInfos(String installerPackage) {
        ArrayList<Object> result = new ArrayList<>();
        synchronized (sLock) {
            for (SessionRecord record : sSessions.values()) {
                if (installerPackage == null
                        || installerPackage.equals(record.installerPackageName)) {
                    result.add(sessionInfo(record));
                }
            }
        }
        return result;
    }

    private static PackageInstaller.SessionInfo sessionInfo(SessionRecord record) {
        PackageInstaller.SessionInfo info = new PackageInstaller.SessionInfo();
        info.sessionId = record.id;
        info.userId = record.userId;
        info.installerPackageName = record.installerPackageName;
        info.progress = 0;
        info.sealed = record.sealed;
        info.active = !record.abandoned && !record.committed;
        PackageInstaller.SessionParams params =
                (PackageInstaller.SessionParams) record.params;
        info.mode = params.mode;
        info.installFlags = params.installFlags;
        info.installLocation = params.installLocation;
        info.installReason = params.installReason;
        info.sizeBytes = record.sizeBytes;
        info.appPackageName = record.packageName;
        info.appLabel = params.appLabel;
        info.appIcon = params.appIcon;
        return info;
    }

    private static String packageName(Object versionedPackage) {
        if (versionedPackage == null) {
            return null;
        }
        try {
            return (String) versionedPackage.getClass()
                    .getMethod("getPackageName").invoke(versionedPackage);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void notifyCallbacks(String method, Object... args) {
        List<Object> callbacks;
        synchronized (sLock) {
            callbacks = new ArrayList<>(sCallbacks);
        }
        for (Object callback : callbacks) {
            try {
                for (Method candidate : callback.getClass().getMethods()) {
                    if (!candidate.getName().equals(method)
                            || candidate.getParameterCount() != args.length) {
                        continue;
                    }
                    candidate.invoke(callback, args);
                    break;
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static Object call(Object target, String name, Object fallback) {
        if (target == null) {
            return fallback;
        }
        try {
            return target.getClass().getMethod(name).invoke(target);
        } catch (Throwable t) {
            return fallback;
        }
    }

    private static int callInt(Object target, String name, int fallback) {
        Object value = call(target, name, null);
        return value instanceof Number ? ((Number) value).intValue() : fallback;
    }

    private static long callLong(Object target, String name, long fallback) {
        Object value = call(target, name, null);
        return value instanceof Number ? ((Number) value).longValue() : fallback;
    }
}
