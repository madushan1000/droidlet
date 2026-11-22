/*
 * In-window navigation button for droidlet.
 *
 * There is no SystemUI, so the launcher draws the only system navigation
 * affordance itself: a floating circular back button at the bottom-left of
 * each activity.  It is a PopupWindow so it can sit above WebView/SurfaceView
 * content without changing the activity's view hierarchy.
 */

package android.app;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.PopupWindow;

import java.util.IdentityHashMap;
import java.util.Map;

import static android.app.DroidletLauncher.*;
import static android.app.DroidletLauncherStartup.*;

final class DroidletNavigationBar {
    private DroidletNavigationBar() {}

    // A private window type identifies the button to the WindowSession.  It is
    // not in the normal input-channel list; touches reach it through the
    // overlay rectangle instead.
    static final int WINDOW_TYPE = 2001;

    private static final Map<Object, PopupWindow> sPopups = new IdentityHashMap<>();

    static void install(final Object token, final Activity activity) {
        install(token, activity, 0);
    }

    private static void install(final Object token, final Activity activity, final int attempt) {
        if (activity == null || token == null || disabled()
                || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        synchronized (sPopups) {
            PopupWindow existing = sPopups.get(token);
            if (existing != null && existing.isShowing()) {
                return;
            }
            sPopups.remove(token);
        }
        try {
            View decor = activity.getWindow().getDecorView();
            if (decor.getWindowToken() == null) {
                // WindowManager.addView() happens during handleResumeActivity;
                // the resume transaction can still be queued behind us.
                if (attempt < 20) {
                    new android.os.Handler(android.os.Looper.getMainLooper())
                            .postDelayed(new Runnable() {
                                @Override
                                public void run() {
                                    install(token, activity, attempt + 1);
                                }
                            }, 50);
                }
                return;
            }
            int size = buttonSize();
            BackButton button = new BackButton(activity, size);
            PopupWindow popup = new PopupWindow(button, size, size, false);
            popup.setWindowLayoutType(WINDOW_TYPE);
            popup.setBackgroundDrawable(null);
            popup.setOutsideTouchable(false);
            popup.setClippingEnabled(true);
            popup.setTouchable(true);
            popup.setAnimationStyle(0);
            popup.setElevation(0);
            int margin = Math.max(6, Math.round(16.0f * displayDensityDpi() / 160.0f));
            popup.showAtLocation(decor, Gravity.BOTTOM | Gravity.START, margin, margin);
            synchronized (sPopups) {
                sPopups.put(token, popup);
            }
            log("nav bar: installed on " + activity.getClass().getName());
        } catch (Throwable t) {
            log("nav bar: install failed: " + t);
        }
    }

    static void dismiss(Object token) {
        if (token == null) {
            return;
        }
        PopupWindow popup;
        synchronized (sPopups) {
            popup = sPopups.remove(token);
        }
        if (popup != null) {
            try {
                popup.dismiss();
            } catch (Throwable t) {
                log("nav bar: dismiss failed: " + t);
            }
        }
    }

    private static boolean disabled() {
        String value = System.getenv("DROIDLET_NAV_BAR");
        if ("0".equals(value) || "false".equalsIgnoreCase(value)) {
            return true;
        }
        return System.getenv("DROIDLET_NO_NAV_BAR") != null;
    }

    private static int buttonSize() {
        return Math.max(32, Math.round(48.0f * displayDensityDpi() / 160.0f));
    }

    private static final class BackButton extends View {
        private final Activity mActivity;
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path mPath = new Path();

        BackButton(Activity activity, int size) {
            super(activity);
            mActivity = activity;
            GradientDrawable background = new GradientDrawable();
            background.setShape(GradientDrawable.OVAL);
            background.setColor(0xCC202020);
            setBackground(background);
            setElevation(size * 0.08f);
            mPaint.setColor(0xFFFFFFFF);
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeCap(Paint.Cap.ROUND);
            mPaint.setStrokeJoin(Paint.Join.ROUND);
            setClickable(true);
            setFocusable(true);
            setContentDescription("Back");
            setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View v) {
                    mActivity.onBackPressed();
                }
            });
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float cx = getWidth() / 2.0f;
            float cy = getHeight() / 2.0f;
            float size = Math.min(getWidth(), getHeight()) * 0.27f;
            mPaint.setStrokeWidth(Math.max(2.0f, size * 0.16f));
            mPath.reset();
            mPath.moveTo(cx + size * 0.55f, cy - size);
            mPath.lineTo(cx - size * 0.45f, cy);
            mPath.lineTo(cx + size * 0.55f, cy + size);
            canvas.drawPath(mPath, mPaint);
        }
    }
}
