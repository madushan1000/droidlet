/*
 * In-window Toast rendering for DroidletLauncher.
 *
 * The host has no SystemUI, so a Toast is drawn as a temporary TextView in the
 * current activity's decor view.  View-backed toasts keep using the app's own
 * Toast view; droidlet calls the ITransientNotification callback and lets the
 * normal window path compose it.
 */

package android.app;

import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;

import static android.app.DroidletLauncher.*;
import static android.app.DroidletLauncherActivities.*;
import static android.app.DroidletLauncherStartup.*;

final class DroidletToasts {
    private DroidletToasts() {}

    private static final Handler sHandler = new Handler(Looper.getMainLooper());
    private static Object sTextToast;
    private static Object sTextCallback;
    private static Object sViewCallback;
    private static Object sViewToken;
    private static Runnable sTextRemoval;

    static boolean showText(CharSequence text, int duration, Object callback) {
        final String message = text != null ? text.toString() : "";
        final int millis = duration == 1 /* Toast.LENGTH_LONG */ ? 3500 : 2000;
        postToActivityThread(new Runnable() {
            @Override
            public void run() {
                removeTextToast();
                Activity activity = topActivity();
                if (activity == null) {
                    log("toast: no activity for " + message);
                    return;
                }
                try {
                    View decor = activity.getWindow().getDecorView();
                    if (!(decor instanceof ViewGroup)) {
                        return;
                    }
                    TextView view = new TextView(activity);
                    view.setText(message);
                    view.setTextColor(0xffffffff);
                    view.setTextSize(16.0f);
                    view.setGravity(Gravity.CENTER);
                    GradientDrawable background = new GradientDrawable();
                    background.setColor(0xcc202020);
                    background.setCornerRadius(dp(activity, 12));
                    view.setBackground(background);
                    view.setElevation(dp(activity, 4));
                    int pad = dp(activity, 16);
                    view.setPadding(pad, pad / 2, pad, pad / 2);
                    FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
                    params.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
                    params.bottomMargin = dp(activity, 64);
                    ((ViewGroup) decor).addView(view, params);
                    view.bringToFront();
                    sTextToast = view;
                    sTextCallback = callback;
                    if (callback != null) {
                        invoke(callback, "onToastShown");
                    }
                    sTextRemoval = new Runnable() {
                        @Override
                        public void run() {
                            removeTextToast();
                        }
                    };
                    sHandler.postDelayed(sTextRemoval, millis);
                    log("toast: text " + message);
                } catch (Throwable t) {
                    log("toast: unable to show text: " + t);
                }
            }
        });
        return true;
    }

    static boolean showView(Object callback, Object token, int duration) {
        final int millis = duration == 1 /* Toast.LENGTH_LONG */ ? 3500 : 2000;
        postToActivityThread(new Runnable() {
            @Override
            public void run() {
                hideViewToast();
                if (callback == null) {
                    return;
                }
                try {
                    invoke(callback, "show", token);
                    sViewCallback = callback;
                    sViewToken = token;
                    sHandler.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            if (sViewCallback == callback && sViewToken == token) {
                                hideViewToast();
                            }
                        }
                    }, millis);
                    log("toast: view");
                } catch (Throwable t) {
                    log("toast: unable to show view: " + t);
                }
            }
        });
        return true;
    }

    static void cancel(Object token) {
        postToActivityThread(new Runnable() {
            @Override
            public void run() {
                if (sTextToast != null) {
                    removeTextToast();
                }
                if (sViewToken == token) {
                    hideViewToast();
                }
            }
        });
    }

    private static void removeTextToast() {
        if (sTextRemoval != null) {
            sHandler.removeCallbacks(sTextRemoval);
            sTextRemoval = null;
        }
        Object view = sTextToast;
        sTextToast = null;
        if (view != null) {
            try {
                ViewGroup parent = (ViewGroup) ((View) view).getParent();
                if (parent != null) {
                    parent.removeView((View) view);
                }
            } catch (Throwable ignored) {
            }
        }
        if (sTextCallback != null) {
            invoke(sTextCallback, "onToastHidden");
            sTextCallback = null;
        }
    }

    private static void hideViewToast() {
        Object callback = sViewCallback;
        Object token = sViewToken;
        sViewCallback = null;
        sViewToken = null;
        if (callback != null) {
            try {
                invoke(callback, "hide");
            } catch (Throwable ignored) {
            }
        }
    }

    private static Activity topActivity() {
        try {
            ActivityRecord record = topRecord();
            if (record == null || record.token == null) {
                return null;
            }
            return ActivityThread.currentActivityThread()
                    .getActivity((IBinder) record.token);
        } catch (Throwable t) {
            return null;
        }
    }

    private static int dp(Activity activity, int value) {
        return (int) (value * activity.getResources().getDisplayMetrics().density + 0.5f);
    }

    private static void invoke(Object target, String method, Object... args) {
        try {
            if ("show".equals(method)) {
                target.getClass().getMethod("show", IBinder.class)
                        .invoke(target, args[0]);
            } else {
                target.getClass().getMethod(method).invoke(target);
            }
        } catch (NoSuchMethodException e) {
            try {
                Class<?> iface = Class.forName(method.startsWith("onToast")
                        ? "android.app.ITransientNotificationCallback"
                        : "android.app.ITransientNotification");
                if ("show".equals(method)) {
                    iface.getMethod("show", IBinder.class).invoke(target, args[0]);
                } else {
                    iface.getMethod(method).invoke(target);
                }
            } catch (Throwable t) {
                log("toast: " + method + " failed: " + t);
            }
        } catch (Throwable t) {
            log("toast: " + method + " failed: " + t);
        }
    }
}
