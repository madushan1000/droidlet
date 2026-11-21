/*
 * Cross-package ContentProvider support for DroidletLauncher.
 *
 * droidlet has no provider manager daemon.  When an app asks ContentResolver
 * for an authority owned by an auxiliary package, instantiate that package's
 * declared provider with a context/classloader built from the provider's
 * ApplicationInfo.  The provider runs in the caller's process (droidlet has no
 * sandbox); ActivityThread still performs the normal ContentProviderHolder
 * bookkeeping and ContentResolver ref counting.
 */

package android.app;

import android.content.ContentProvider;
import android.content.Context;
import android.content.IContentProvider;
import android.content.pm.ProviderInfo;
import android.util.Log;

import java.util.HashMap;
import java.util.Map;

import static android.app.DroidletLauncher.*;

final class DroidletContentProviders {
    private static final String TAG = "DroidletProviders";

    private static final Map<String, ContentProviderHolder> sHolders = new HashMap<>();

    private DroidletContentProviders() {}

    static ContentProviderHolder getContentProvider(String authority) throws Exception {
        if (authority == null || authority.isEmpty()) {
            return null;
        }
        synchronized (sHolders) {
            ContentProviderHolder cached = sHolders.get(authority);
            if (cached != null) {
                return cached;
            }
        }

        for (DroidletPackageRegistry.Entry entry : DroidletPackageRegistry.entries()) {
            if (entry.parsedPackage == null) {
                continue;
            }
            Object parsed = findParsedProviderByAuthority(entry.parsedPackage, authority);
            if (parsed == null) {
                continue;
            }
            try {
                Object infoObject = generateComponentInfo("Provider", parsed, 0);
                if (!(infoObject instanceof ProviderInfo)) {
                    continue;
                }
                ProviderInfo info = (ProviderInfo) infoObject;
                setField(info, "applicationInfo", entry.applicationInfo);

                Application application = ActivityThread.currentApplication();
                if (application == null) {
                    Log.w(TAG, "no application for provider " + authority);
                    return null;
                }
                Context context = application.createPackageContext(entry.packageName,
                        Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY);
                Class<?> providerClass = Class.forName(info.name, true,
                        context.getClassLoader());
                ContentProvider provider = (ContentProvider) providerClass
                        .getDeclaredConstructor().newInstance();
                provider.attachInfo(context, info);
                IContentProvider icp = provider.getIContentProvider();
                if (icp == null) {
                    Log.w(TAG, "provider " + info.name + " returned no IContentProvider");
                    return null;
                }

                ContentProviderHolder holder = new ContentProviderHolder(info);
                holder.provider = icp;
                holder.noReleaseNeeded = true;
                holder.mLocal = true;
                synchronized (sHolders) {
                    sHolders.put(authority, holder);
                }
                Log.i(TAG, "provider " + info.name + " ready for " + authority);
                return holder;
            } catch (Throwable t) {
                Log.w(TAG, "unable to start provider " + authority + ": " + t);
                t.printStackTrace(System.err);
                return null;
            }
        }
        Log.i(TAG, "no package declares provider " + authority);
        return null;
    }
}
