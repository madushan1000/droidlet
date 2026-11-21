/*
 * Installed-package registry for DroidletLauncher.
 *
 * droidlet historically installed exactly one APK: the one on the command
 * line, and PackageManager only answered for it.  Auxiliary packages make
 * second APKs visible to the framework: a WebView provider, microG, or any
 * other package an app expects to find.  This registry keeps the parsed
 * PackageParser.Package, a fully populated ApplicationInfo, and the install
 * and data directories for each of them.
 *
 * Uids are synthetic Android app ids derived from the package name.  They are
 * a compatibility mapping, not a sandbox: the process keeps the host Linux
 * uid, and DroidletLauncher publishes DROIDLET_APP_UID so that
 * Process.myUid() matches the registry entry.
 */

package android.app;

import java.io.File;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

import static android.app.DroidletLauncher.*;
import static android.app.DroidletLauncherInstall.*;

final class DroidletPackageRegistry {
    private DroidletPackageRegistry() {}

    static final class Entry {
        String packageName;
        String apkPath;
        String nativeLibraryDir;
        String dataDir;
        int uid;
        int targetSdk;
        int minSdk;
        boolean primary;
        Object parsedPackage;
        Object applicationInfo;
    }

    // Insertion order: primary first, then extras in install order.
    private static final LinkedHashMap<String, Entry> sEntries = new LinkedHashMap<>();

    private static final java.util.HashMap<String, Object> sSpoofSignatures =
            new java.util.HashMap<>();
    private static boolean sSpoofParsed;

    static Entry find(String packageName) {
        if (packageName == null) {
            return null;
        }
        return sEntries.get(packageName);
    }

    static List<Entry> entries() {
        return new ArrayList<>(sEntries.values());
    }

    static Entry primary() {
        for (Entry entry : sEntries.values()) {
            if (entry.primary) {
                return entry;
            }
        }
        return null;
    }

    static void registerPrimary(Entry entry) {
        entry.primary = true;
        sEntries.put(entry.packageName, entry);
    }

    static void updatePrimaryApplicationInfo(Object applicationInfo) {
        for (Entry entry : sEntries.values()) {
            if (entry.primary) {
                entry.applicationInfo = applicationInfo;
                return;
            }
        }
    }

    /**
     * Install auxiliary APKs named by DROIDLET_EXTRA_APKS (or
     * DROIDLET_WEBVIEW_APK for the common single-provider case).  Paths are
     * separated by ':'.
     */
    static void installExtraPackages() {
        ArrayList<String> paths = new ArrayList<>();
        addList(paths, System.getenv("DROIDLET_EXTRA_APKS"));
        addList(paths, System.getenv("DROIDLET_WEBVIEW_APK"));
        addList(paths, System.getenv("DROIDLET_MICROG_APK"));
        for (String path : paths) {
            try {
                installAuxiliaryApk(path);
            } catch (Throwable t) {
                log("unable to install auxiliary APK " + path + ": " + t);
                t.printStackTrace(System.err);
            }
        }
        installPersistedPackages();
    }

    static String androidDataDir() {
        String androidData = System.getenv("ANDROID_DATA");
        if (androidData == null || androidData.isEmpty()) {
            androidData = "/tmp/droidlet-data";
        }
        return androidData;
    }

    private static File installedMarker(File installDir) {
        return new File(installDir, "droidlet-installed");
    }

    /** True for an auxiliary package installed through PackageInstaller. */
    static boolean isMarkedInstalled(String packageName) {
        Entry entry = find(packageName);
        if (entry == null || entry.primary) {
            return false;
        }
        return installedMarker(new File(androidDataDir(), "app/" + packageName)).isFile();
    }

    static void markInstalled(String packageName) {
        String androidData = System.getenv("ANDROID_DATA");
        if (androidData == null || androidData.isEmpty()) {
            androidData = "/tmp/droidlet-data";
        }
        File installDir = new File(androidData, "app/" + packageName);
        mkdirs(installDir);
        try {
            if (!installedMarker(installDir).isFile()) {
                installedMarker(installDir).createNewFile();
            }
        } catch (Throwable t) {
            log("unable to mark " + packageName + " installed: " + t);
        }
    }

    static void installPersistedPackages() {
        String androidData = System.getenv("ANDROID_DATA");
        if (androidData == null || androidData.isEmpty()) {
            androidData = "/tmp/droidlet-data";
        }
        File appRoot = new File(androidData, "app");
        File[] dirs = appRoot.listFiles();
        if (dirs == null) {
            return;
        }
        for (File dir : dirs) {
            if (!dir.isDirectory() || !installedMarker(dir).isFile()) {
                continue;
            }
            File apk = new File(dir, "base.apk");
            String packageName = dir.getName();
            if (!apk.isFile() || packageName.equals(sPackageName)
                    || sEntries.containsKey(packageName)) {
                continue;
            }
            try {
                installAuxiliaryApk(apk.getAbsolutePath());
                log("restored installed package " + packageName);
            } catch (Throwable t) {
                log("unable to restore installed package " + packageName + ": " + t);
            }
        }
    }

    static boolean removePackage(String packageName, boolean keepData) {
        Entry entry;
        synchronized (sEntries) {
            entry = sEntries.get(packageName);
            if (entry == null || entry.primary) {
                return false;
            }
            sEntries.remove(packageName);
        }
        String androidData = System.getenv("ANDROID_DATA");
        if (androidData == null || androidData.isEmpty()) {
            androidData = "/tmp/droidlet-data";
        }
        deleteRecursively(new File(androidData, "app/" + packageName));
        if (!keepData) {
            deleteRecursively(new File(androidData, "data/" + packageName));
        }
        log("uninstalled package " + packageName);
        return true;
    }

    static void deleteRecursively(File file) {
        if (file == null || !file.exists()) {
            return;
        }
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteRecursively(child);
            }
        }
        file.delete();
    }

    private static void addList(ArrayList<String> paths, String value) {
        if (value == null || value.isEmpty()) {
            return;
        }
        for (String path : value.split(":")) {
            if (!path.isEmpty() && !paths.contains(path)) {
                paths.add(path);
            }
        }
    }

    static Entry installAuxiliaryApk(String apkPath) throws Exception {
        return installAuxiliaryApk(apkPath, false);
    }

    static Entry installAuxiliaryApk(String apkPath, boolean replace) throws Exception {
        return installAuxiliaryApk(apkPath, replace, java.util.Collections.<File>emptyList());
    }

    /**
     * Install a base APK, optionally with split APKs.  The splits are copied
     * next to base.apk and the package is re-parsed as a cluster, which is
     * what PackageParser expects for bundle-style packages.
     */
    static Entry installAuxiliaryApk(String apkPath, boolean replace,
            List<File> splitApks) throws Exception {
        File sourceApk = new File(apkPath);
        if (!sourceApk.isFile()) {
            throw new IllegalArgumentException("no such APK: " + apkPath);
        }
        Object parsed = parsePackageWithPackageParser(sourceApk.getAbsolutePath());
        String packageName = (String) getFieldValue(parsed, "packageName");
        if (packageName == null || packageName.isEmpty()) {
            throw new IllegalArgumentException("APK does not declare a package: " + apkPath);
        }
        Entry existing = sEntries.get(packageName);
        if (existing != null && !replace) {
            log("auxiliary package already installed: " + packageName);
            return existing;
        }
        if (existing != null && existing.primary) {
            throw new IllegalArgumentException(
                    "cannot replace primary package " + packageName);
        }
        if (existing != null) {
            synchronized (sEntries) {
                sEntries.remove(packageName);
            }
            deleteRecursively(new File(new File(androidDataDir(), "app"), packageName));
        }

        String androidData = System.getenv("ANDROID_DATA");
        if (androidData == null || androidData.isEmpty()) {
            androidData = "/tmp/droidlet-data";
        }

        File installDir = new File(androidData, "app/" + packageName);
        mkdirs(installDir);
        File installedApk = new File(installDir, "base.apk");
        if (!sourceApk.getCanonicalFile().equals(installedApk.getCanonicalFile())) {
            Files.copy(sourceApk.toPath(), installedApk.toPath(),
                    StandardCopyOption.REPLACE_EXISTING);
        }
        if (!splitApks.isEmpty()) {
            for (File split : splitApks) {
                if (split == null || !split.isFile()
                        || "base.apk".equals(split.getName())) {
                    continue;
                }
                Files.copy(split.toPath(),
                        new File(installDir, split.getName()).toPath(),
                        StandardCopyOption.REPLACE_EXISTING);
            }
            // Re-parse from the install directory so parseClusterPackage sees
            // base.apk and every split together.
            parsed = parsePackageWithPackageParser(installedApk.getAbsolutePath());
            Object appInfo = getFieldValue(parsed, "applicationInfo");
            if (appInfo != null) {
                setField(appInfo, "packageName", packageName);
            }
        }

        List<File> nativeApks = new ArrayList<>();
        nativeApks.add(installedApk);
        for (File split : splitApks) {
            if (split != null && split.isFile() && !"base.apk".equals(split.getName())) {
                nativeApks.add(new File(installDir, split.getName()));
            }
        }
        String nativeLibraryDir = extractNativeLibraries(installDir,
                nativeApks.toArray(new File[0]));
        String dataDir = new File(androidData, "data/" + packageName).getAbsolutePath();
        mkdirs(new File(dataDir));
        mkdirs(new File(dataDir, "cache"));
        mkdirs(new File(dataDir, "code_cache"));
        mkdirs(new File(dataDir, "files"));

        int uid = appUidForPackage(packageName);
        Object appInfo = getFieldValue(parsed, "applicationInfo");
        populateApplicationInfo(appInfo, parsed, packageName,
                installedApk.getAbsolutePath(), nativeLibraryDir, dataDir, uid);

        Entry entry = new Entry();
        entry.packageName = packageName;
        entry.apkPath = installedApk.getAbsolutePath();
        entry.nativeLibraryDir = nativeLibraryDir;
        entry.dataDir = dataDir;
        entry.uid = uid;
        entry.targetSdk = (Integer) getFieldValue(appInfo, "targetSdkVersion");
        entry.minSdk = (Integer) getFieldValue(appInfo, "minSdkVersion");
        entry.parsedPackage = parsed;
        entry.applicationInfo = appInfo;
        sEntries.put(packageName, entry);

        if (isWebViewProvider(packageName, parsed, appInfo)) {
            sWebViewProviderPackage = packageName;
        }
        log("installed auxiliary package " + packageName + " (uid=" + uid
                + ", nativeLibraryDir=" + nativeLibraryDir + ") from " + sourceApk);
        return entry;
    }

    static boolean isWebViewProvider(String packageName, Object parsedPackage, Object appInfo) {
        if (!"com.android.webview".equals(packageName)
                && !"com.google.android.webview".equals(packageName)) {
            return false;
        }
        // PackageParser keeps <application> meta-data on Package.mAppMetaData;
        // ApplicationInfo.metaData is only populated by generateApplicationInfo
        // when GET_META_DATA is requested.
        try {
            Object metadata = parsedPackage == null ? null
                    : getFieldValue(parsedPackage, "mAppMetaData");
            if (metadata instanceof android.os.Bundle
                    && ((android.os.Bundle) metadata)
                            .getString("com.android.webview.WebViewLibrary") != null) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        try {
            Object metadata = getFieldValue(appInfo, "metaData");
            if (metadata instanceof android.os.Bundle) {
                return ((android.os.Bundle) metadata)
                        .getString("com.android.webview.WebViewLibrary") != null;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * Generate the public PackageInfo the way PackageManagerService does.
     * PackageParser.generatePackageInfo carries signatures, meta-data,
     * requested permissions and component lists, so every caller (including
     * the WebView update service) sees the same package.
     */
    static Object makePackageInfo(Entry entry, int flags) throws Exception {
        Object parsedPackage = entry != null ? entry.parsedPackage : null;
        Object appInfo = entry != null ? entry.applicationInfo : null;
        String packageName = entry != null ? entry.packageName : sPackageName;
        if (parsedPackage != null) {
            try {
                Class<?> parserClass = Class.forName("android.content.pm.PackageParser");
                Class<?> pkgClass = Class.forName("android.content.pm.PackageParser$Package");
                Class<?> stateClass =
                        Class.forName("android.content.pm.pkg.FrameworkPackageUserState");
                Object state = stateClass.getField("DEFAULT").get(null);
                Method generate = parserClass.getMethod("generatePackageInfo",
                        pkgClass, int[].class, int.class, long.class, long.class,
                        Set.class, stateClass, int.class);
                // PackageManagerService always evaluates components with an
                // explicit direct-boot match; without one PackageParser.isMatch()
                // rejects every activity, service and provider.
                int generateFlags = flags | MATCH_DIRECT_BOOT_AWARE
                        | MATCH_DIRECT_BOOT_UNAWARE | MATCH_DISABLED_COMPONENTS;
                Object info = generate.invoke(null, parsedPackage, new int[0], generateFlags,
                        0L, 0L, java.util.Collections.emptySet(), state, 0);
                if (info != null) {
                    applySignatureSpoof(info, packageName);
                    return info;
                }
            } catch (Throwable t) {
                log("generatePackageInfo failed: " + t);
            }
        }
        Class<?> infoClass = Class.forName("android.content.pm.PackageInfo");
        Object info = infoClass.getDeclaredConstructor().newInstance();
        setField(info, "packageName", packageName);
        setField(info, "applicationInfo", appInfo);
        if (parsedPackage != null) {
            setField(info, "versionName", getFieldValue(parsedPackage, "mVersionName"));
            setField(info, "versionCode", getFieldValue(parsedPackage, "mVersionCode"));
            setField(info, "versionCodeMajor",
                    getFieldValue(parsedPackage, "mVersionCodeMajor"));
        } else {
            setField(info, "versionName", "1.0");
            setField(info, "versionCode", 1);
            setField(info, "versionCodeMajor", 0);
        }
        applySignatureSpoof(info, packageName);
        return info;
    }

    /**
     * Optional signature compatibility map:
     * DROIDLET_SIGNATURE_SPOOF="com.google.android.gms=/path/to/cert.der[:...]".
     * The certificate replaces PackageInfo.signatures for the named package.
     */
    private static void applySignatureSpoof(Object info, String packageName) {
        Object signature = spoofSignature(packageName);
        if (signature == null) {
            return;
        }
        try {
            Class<?> signatureClass = Class.forName("android.content.pm.Signature");
            Object signatures = java.lang.reflect.Array.newInstance(signatureClass, 1);
            java.lang.reflect.Array.set(signatures, 0, signature);
            setField(info, "signatures", signatures);
            // API 28+ callers such as microG's Self-Check read
            // PackageInfo.signingInfo instead of signatures.  Without this
            // the spoofed package still reports its real NOGAPPS certificate.
            Class<?> detailsClass = Class.forName("android.content.pm.SigningDetails");
            Object details = detailsClass.getConstructor(signatures.getClass(), int.class)
                    .newInstance(signatures, 3 /* SIGNING_BLOCK_V3 */);
            Object signingInfo = Class.forName("android.content.pm.SigningInfo")
                    .getConstructor(detailsClass).newInstance(details);
            setField(info, "signingInfo", signingInfo);
            log("signature spoof applied for " + packageName);
        } catch (Throwable t) {
            log("unable to apply signature spoof for " + packageName + ": " + t);
        }
    }

    private static Object spoofSignature(String packageName) {
        ensureSpoofSignatures();
        return sSpoofSignatures.get(packageName);
    }

    private static void ensureSpoofSignatures() {
        if (sSpoofParsed) {
            return;
        }
        sSpoofParsed = true;
        String value = System.getenv("DROIDLET_SIGNATURE_SPOOF");
        if (value == null || value.isEmpty()) {
            return;
        }
        for (String item : value.split(":")) {
            int eq = item.indexOf('=');
            if (eq <= 0 || eq == item.length() - 1) {
                continue;
            }
            String pkg = item.substring(0, eq);
            String path = item.substring(eq + 1);
            try {
                byte[] data = java.nio.file.Files.readAllBytes(
                        java.nio.file.Paths.get(path));
                String text = new String(data, java.nio.charset.StandardCharsets.US_ASCII);
                if (text.contains("BEGIN CERTIFICATE")) {
                    String base64 = text.replaceAll("-----[^-]+-----", "")
                            .replaceAll("\\s", "");
                    data = java.util.Base64.getDecoder().decode(base64);
                }
                Class<?> signatureClass = Class.forName("android.content.pm.Signature");
                Object signature = signatureClass.getConstructor(byte[].class)
                        .newInstance((Object) data);
                sSpoofSignatures.put(pkg, signature);
                log("signature spoof loaded for " + pkg + " from " + path);
            } catch (Throwable t) {
                log("unable to load signature spoof for " + pkg + " from " + path + ": " + t);
            }
        }
    }

    /**
     * Fill in the fields PackageManagerService would normally set during
     * install.  PackageParser already supplies the manifest-derived parts
     * (name, label, theme, meta-data, permissions).
     */
    static void populateApplicationInfo(Object appInfo, Object parsed, String packageName,
            String apkPath, String nativeLibraryDir, String dataDir, int uid)
            throws Exception {
        Class<?> appInfoClass = Class.forName("android.content.pm.ApplicationInfo");
        int flags = appInfo == null ? 0 : (Integer) getFieldValue(appInfo, "flags");
        flags |= staticInt(appInfoClass, "FLAG_HAS_CODE", 1 << 2);
        flags |= staticInt(appInfoClass, "FLAG_SUPPORTS_SCREEN_DENSITIES", 1 << 14);
        flags |= staticInt(appInfoClass, "FLAG_INSTALLED", 1 << 23);
        setField(appInfo, "packageName", packageName);
        setField(appInfo, "sourceDir", apkPath);
        setField(appInfo, "publicSourceDir", apkPath);
        setField(appInfo, "dataDir", dataDir);
        setField(appInfo, "deviceProtectedDataDir", dataDir);
        setField(appInfo, "credentialProtectedDataDir", dataDir);
        setField(appInfo, "nativeLibraryDir", nativeLibraryDir);
        setField(appInfo, "uid", uid);
        setField(appInfo, "enabled", true);
        setField(appInfo, "flags", flags);
        int targetSdk = (Integer) getFieldValue(appInfo, "targetSdkVersion");
        if (targetSdk <= 0) {
            targetSdk = (Integer) getFieldValue(appInfo, "minSdkVersion");
        }
        setField(appInfo, "targetSdkVersion", targetSdk);
        setField(appInfo, "processName", packageName);
        setField(appInfo, "primaryCpuAbi", nativeLibraryDir == null ? null : "x86_64");
        setField(appInfo, "secondaryCpuAbi", null);
    }
}
