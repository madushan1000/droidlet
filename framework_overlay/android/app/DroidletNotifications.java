/*
 * Minimal in-process notification store for DroidletLauncher.
 *
 * The host has no SystemUI/status bar, so notifications are recorded and
 * exposed through the normal NotificationManager APIs instead of being drawn.
 * Foreground-service notifications use the same store, which lets apps query
 * their active notifications and makes startForeground/stopForeground behave
 * like the platform contract even without a visible status bar.
 */

package android.app;

import android.os.Bundle;
import android.os.Process;
import android.os.UserHandle;
import android.service.notification.StatusBarNotification;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static android.app.DroidletLauncher.*;

final class DroidletNotifications {
    private DroidletNotifications() {}

    private static final Object sLock = new Object();
    private static final LinkedHashMap<String, ActiveNotification> sActive =
            new LinkedHashMap<>();
    private static final LinkedHashMap<String, LinkedHashMap<String, NotificationChannel>>
            sChannels = new LinkedHashMap<>();
    private static long sNextPostTime = 1;

    // FreeDesktop notification IDs are server-assigned.  Keep the mapping in
    // the process that posted the notification so updates replace the same
    // notification and cancel() can close it.
    private static final LinkedHashMap<String, Integer> sDBusIds = new LinkedHashMap<>();
    private static final Set<String> sDBusCanceled = new HashSet<>();
    private static final ExecutorService sDBusExecutor =
            Executors.newSingleThreadExecutor(r -> {
                Thread thread = new Thread(r, "droidlet-dbus-notify");
                thread.setDaemon(true);
                return thread;
            });
    private static boolean sDBusUnavailable;

    static final class ActiveNotification {
        String packageName;
        String opPackageName;
        String tag;
        int id;
        Notification notification;
        boolean foreground;
        long postTime;
    }

    static void post(String packageName, String opPackageName, String tag, int id,
            Notification notification, boolean foreground) {
        if (packageName == null || notification == null) {
            return;
        }
        synchronized (sLock) {
            String key = key(packageName, tag, id);
            ActiveNotification record = sActive.get(key);
            if (record == null) {
                record = new ActiveNotification();
                record.packageName = packageName;
                record.opPackageName = opPackageName != null ? opPackageName : packageName;
                record.tag = tag;
                record.id = id;
                record.postTime = sNextPostTime++;
                sActive.put(key, record);
            }
            record.notification = notification;
            record.foreground = foreground;
        }
        log("notification: post " + packageName + (tag != null ? " tag=" + tag : "")
                + " id=" + id + (foreground ? " foreground" : ""));
        dbusNotify(packageName, tag, id, notification, foreground);
    }

    static void cancel(String packageName, String tag, int id) {
        boolean removed;
        synchronized (sLock) {
            removed = sActive.remove(key(packageName, tag, id)) != null;
        }
        if (removed) {
            log("notification: cancel " + packageName
                    + (tag != null ? " tag=" + tag : "") + " id=" + id);
        }
        dbusClose(packageName, tag, id);
    }

    static void cancelAll(String packageName) {
        int count = 0;
        synchronized (sLock) {
            java.util.Iterator<Map.Entry<String, ActiveNotification>> iterator =
                    sActive.entrySet().iterator();
            while (iterator.hasNext()) {
                Map.Entry<String, ActiveNotification> entry = iterator.next();
                if (packageName == null
                        || packageName.equals(entry.getValue().packageName)) {
                    iterator.remove();
                    count++;
                }
            }
        }
        if (count > 0) {
            log("notification: cancel all " + packageName + " count=" + count);
        }
        dbusCloseAll(packageName);
    }

    static boolean hasForeground(String packageName) {
        synchronized (sLock) {
            for (ActiveNotification record : sActive.values()) {
                if (record.foreground
                        && (packageName == null || packageName.equals(record.packageName))) {
                    return true;
                }
            }
        }
        return false;
    }

    static Object activeArray(String packageName) {
        List<StatusBarNotification> list = activeList(packageName);
        return list.toArray(new StatusBarNotification[0]);
    }

    static Object activeSlice(String packageName) {
        return parceledList(new ArrayList<Object>(activeList(packageName)));
    }

    private static List<StatusBarNotification> activeList(String packageName) {
        ArrayList<StatusBarNotification> result = new ArrayList<>();
        synchronized (sLock) {
            for (ActiveNotification record : sActive.values()) {
                if (packageName != null && !packageName.equals(record.packageName)) {
                    continue;
                }
                int uid = Process.myUid();
                DroidletPackageRegistry.Entry entry =
                        DroidletPackageRegistry.find(record.packageName);
                if (entry != null) {
                    uid = entry.uid;
                }
                try {
                    result.add(new StatusBarNotification(record.packageName,
                            record.opPackageName, record.id, record.tag, uid, 0,
                            record.notification, new UserHandle(0), null, record.postTime));
                } catch (Throwable t) {
                    log("notification: unable to build StatusBarNotification: " + t);
                }
            }
        }
        return result;
    }

    static void createChannels(String packageName, Object slice) {
        if (packageName == null || slice == null) {
            return;
        }
        try {
            Object listObject = slice.getClass().getMethod("getList").invoke(slice);
            if (!(listObject instanceof List)) {
                return;
            }
            synchronized (sLock) {
                LinkedHashMap<String, NotificationChannel> channels =
                        sChannels.get(packageName);
                if (channels == null) {
                    channels = new LinkedHashMap<>();
                    sChannels.put(packageName, channels);
                }
                for (Object item : (List<?>) listObject) {
                    if (item instanceof NotificationChannel) {
                        NotificationChannel channel = (NotificationChannel) item;
                        channels.put(channel.getId(), channel);
                    }
                }
            }
        } catch (Throwable t) {
            log("notification: unable to store channels for " + packageName + ": " + t);
        }
    }

    static Object channelsSlice(String packageName) {
        ArrayList<Object> result = new ArrayList<>();
        synchronized (sLock) {
            LinkedHashMap<String, NotificationChannel> channels = sChannels.get(packageName);
            if (channels != null) {
                result.addAll(channels.values());
            }
        }
        return parceledList(result);
    }

    static NotificationChannel channel(String packageName, String channelId) {
        synchronized (sLock) {
            LinkedHashMap<String, NotificationChannel> channels = sChannels.get(packageName);
            if (channels == null) {
                return null;
            }
            if (channelId == null) {
                channelId = NotificationChannel.DEFAULT_CHANNEL_ID;
            }
            return channels.get(channelId);
        }
    }

    static void deleteChannel(String packageName, String channelId) {
        synchronized (sLock) {
            LinkedHashMap<String, NotificationChannel> channels = sChannels.get(packageName);
            if (channels != null) {
                channels.remove(channelId);
            }
        }
    }

    static int channelCount(String packageName) {
        synchronized (sLock) {
            LinkedHashMap<String, NotificationChannel> channels = sChannels.get(packageName);
            return channels != null ? channels.size() : 0;
        }
    }

    private static String key(String packageName, String tag, int id) {
        return packageName + "|" + (tag != null ? tag : "") + "|" + id;
    }

    // ---------------------------------------------------------------------
    // FreeDesktop Notifications over D-Bus
    // ---------------------------------------------------------------------

    private static void dbusNotify(final String packageName, final String tag, final int id,
            final Notification notification, final boolean foreground) {
        final String key = key(packageName, tag, id);
        final String summary;
        final String body;
        final String appName = appName(packageName);
        Bundle extras = notification.extras;
        CharSequence title = extras != null
                ? extras.getCharSequence(Notification.EXTRA_TITLE) : null;
        CharSequence text = extras != null
                ? extras.getCharSequence(Notification.EXTRA_TEXT) : null;
        if (text == null && extras != null) {
            text = extras.getCharSequence(Notification.EXTRA_BIG_TEXT);
        }
        if (text == null && extras != null) {
            text = extras.getCharSequence(Notification.EXTRA_SUB_TEXT);
        }
        if (title == null && notification.tickerText != null) {
            title = notification.tickerText;
        }
        summary = clean(title != null ? title.toString() : packageName);
        body = clean(text != null ? text.toString() : "");
        sDBusExecutor.execute(() -> {
            int replaces = 0;
            synchronized (sLock) {
                Integer existing = sDBusIds.get(key);
                if (existing != null) {
                    replaces = existing;
                }
            }
            String output = runDBus(new String[] {
                    "gdbus", "call", "--session",
                    "--dest", "org.freedesktop.Notifications",
                    "--object-path", "/org/freedesktop/Notifications",
                    "--method", "org.freedesktop.Notifications.Notify",
                    "--",
                    variantString(appName),
                    Integer.toString(replaces),
                    variantString("dialog-information"),
                    variantString(summary),
                    variantString(body),
                    "[]",
                    "{}",
                    foreground ? "0" : "-1"
            });
            if (output == null) {
                return;
            }
            int dbusId = parseDbusId(output, replaces);
            boolean canceled;
            synchronized (sLock) {
                sDBusIds.put(key, dbusId);
                canceled = sDBusCanceled.remove(key);
            }
            if (canceled) {
                dbusCloseById(dbusId);
            }
        });
    }

    private static void dbusClose(String packageName, String tag, int id) {
        final String key = key(packageName, tag, id);
        sDBusExecutor.execute(() -> {
            int dbusId = 0;
            synchronized (sLock) {
                Integer value = sDBusIds.remove(key);
                if (value != null) {
                    dbusId = value;
                } else {
                    sDBusCanceled.add(key);
                }
            }
            if (dbusId != 0) {
                dbusCloseById(dbusId);
            }
        });
    }

    private static void dbusCloseAll(String packageName) {
        sDBusExecutor.execute(() -> {
            ArrayList<Integer> ids = new ArrayList<>();
            synchronized (sLock) {
                java.util.Iterator<Map.Entry<String, Integer>> iterator =
                        sDBusIds.entrySet().iterator();
                while (iterator.hasNext()) {
                    Map.Entry<String, Integer> entry = iterator.next();
                    if (packageName == null
                            || entry.getKey().startsWith(packageName + "|")) {
                        ids.add(entry.getValue());
                        iterator.remove();
                    }
                }
            }
            for (int dbusId : ids) {
                dbusCloseById(dbusId);
            }
        });
    }

    private static void dbusCloseById(int dbusId) {
        if (dbusId == 0) {
            return;
        }
        runDBus(new String[] {
                "gdbus", "call", "--session",
                "--dest", "org.freedesktop.Notifications",
                "--object-path", "/org/freedesktop/Notifications",
                "--method", "org.freedesktop.Notifications.CloseNotification",
                Integer.toString(dbusId)
        });
    }

    private static String runDBus(String[] command) {
        if (sDBusUnavailable) {
            return null;
        }
        try {
            ProcessBuilder builder = new ProcessBuilder(command);
            builder.redirectErrorStream(true);
            java.lang.Process process = builder.start();
            StringBuilder output = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream()))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    output.append(line).append('\n');
                }
            }
            int status = process.waitFor();
            if (status != 0) {
                if (!sDBusUnavailable) {
                    sDBusUnavailable = true;
                    log("notification: DBus notifications unavailable: "
                            + output.toString().trim());
                }
                return null;
            }
            return output.toString();
        } catch (Throwable t) {
            if (!sDBusUnavailable) {
                sDBusUnavailable = true;
                log("notification: unable to run gdbus: " + t);
            }
            return null;
        }
    }

    private static int parseDbusId(String output, int fallback) {
        java.util.regex.Matcher matcher =
                java.util.regex.Pattern.compile("(?:uint32\\s+)?(\\d+)")
                        .matcher(output);
        if (matcher.find()) {
            try {
                return Integer.parseInt(matcher.group(1));
            } catch (NumberFormatException ignored) {
            }
        }
        return fallback;
    }

    private static String variantString(String value) {
        if (value == null) {
            value = "";
        }
        StringBuilder result = new StringBuilder("'");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\\' || c == '\'') {
                result.append('\\');
            }
            if (c == '\n' || c == '\r') {
                result.append(' ');
            } else {
                result.append(c);
            }
        }
        return result.append('\'').toString();
    }

    private static String clean(String value) {
        if (value == null) {
            return "";
        }
        return value.replace('\n', ' ').replace('\r', ' ').trim();
    }

    private static String appName(String packageName) {
        if (packageName == null) {
            return "Android";
        }
        if (packageName.equals(sPackageName) && sLabel != null) {
            return sLabel;
        }
        DroidletPackageRegistry.Entry entry = DroidletPackageRegistry.find(packageName);
        if (entry != null && entry.applicationInfo != null) {
            try {
                Object label = getFieldValue(entry.applicationInfo, "nonLocalizedLabel");
                if (label instanceof CharSequence) {
                    return label.toString();
                }
            } catch (Throwable ignored) {
            }
        }
        return packageName;
    }
}
