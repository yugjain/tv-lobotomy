package com.gathin.tvhome;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.util.Random;

/**
 * Draws the daily message in a non-interactive overlay over other apps.
 * At rest over apps it stays invisible (alpha 0) and pulses subtly every 10 minutes
 * so it acts as a deliberate reminder without obstructing subtitles or video.
 */
public class OverlayService extends Service {

    private static final String TAG = "MessageOverlay";
    private static final String CHANNEL_ID = "message_overlay";
    private static final int NOTIFICATION_ID = 41;

    private static volatile boolean homeVisible;
    private static volatile OverlayService activeInstance;

    private WindowManager windowManager;
    private FrameLayout container;
    private TextView textView;
    private WindowManager.LayoutParams params;
    private int baseX;
    private int baseY;
    private int risePx;
    private int shadowPadPx;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Random random = new Random();

    private final Runnable shift = new Runnable() {
        @Override
        public void run() {
            if (container == null || params == null) return;
            if (!Settings.canDrawOverlays(OverlayService.this)) {
                stopSelf();
                return;
            }
            int spread = MessageConfig.OVERLAY_SHIFT_MAX_PX * 2 + 1;
            params.x = baseX + random.nextInt(spread) - MessageConfig.OVERLAY_SHIFT_MAX_PX;
            params.y = Math.max(0, baseY + random.nextInt(spread) - MessageConfig.OVERLAY_SHIFT_MAX_PX);
            try {
                windowManager.updateViewLayout(container, params);
            } catch (RuntimeException ignored) {
                // The window went away between the check and the update; onDestroy handles cleanup.
            }
            handler.postDelayed(this, MessageConfig.OVERLAY_SHIFT_INTERVAL_MS);
        }
    };

    private final Runnable fadeOut = new Runnable() {
        @Override
        public void run() {
            if (textView == null) return;
            textView.animate()
                    .alpha(MessageConfig.OVERLAY_REST_ALPHA)
                    .translationY(0f)
                    .setDuration(MessageConfig.PULSE_FADE_OUT_MS)
                    .setInterpolator(new AccelerateDecelerateInterpolator())
                    .start();
        }
    };

    private final Runnable pulse = new Runnable() {
        @Override
        public void run() {
            if (textView == null) return;
            if (!Settings.canDrawOverlays(OverlayService.this)) {
                stopSelf();
                return;
            }
            handler.postDelayed(this, MessageConfig.PULSE_INTERVAL_MS);
            if (homeVisible) return;

            textView.setText(MessageConfig.messageForToday());
            handler.removeCallbacks(fadeOut);
            textView.animate().cancel();
            textView.setAlpha(MessageConfig.OVERLAY_REST_ALPHA);
            textView.setTranslationY(0f);
            textView.animate()
                    .alpha(MessageConfig.OVERLAY_PULSE_ALPHA)
                    .translationY(-risePx)
                    .setDuration(MessageConfig.PULSE_FADE_IN_MS)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
            handler.postDelayed(fadeOut, MessageConfig.PULSE_FADE_IN_MS + MessageConfig.PULSE_HOLD_MS);
        }
    };

    /** Starts the overlay; returns false when the platform refuses to start the service. */
    static boolean start(Context context) {
        try {
            Intent intent = new Intent(context, OverlayService.class);
            context.startForegroundService(intent);
            return true;
        } catch (RuntimeException e) {
            Log.w(TAG, "could not start overlay service", e);
            return false;
        }
    }

    static void stop(Context context) {
        context.stopService(new Intent(context, OverlayService.class));
    }

    /** Tracks whether the launcher is in the foreground so the overlay hides on Home and rests over apps. */
    static void setHomeVisible(boolean visible) {
        homeVisible = visible;
        OverlayService instance = activeInstance;
        if (instance != null) {
            instance.handler.post(visible ? instance::hideImmediately : instance::showResting);
        }
    }

    private void hideImmediately() {
        handler.removeCallbacks(fadeOut);
        if (textView != null) {
            textView.animate().cancel();
            textView.setAlpha(0f);
            textView.setTranslationY(0f);
        }
    }

    private void showResting() {
        handler.removeCallbacks(fadeOut);
        if (textView != null) {
            textView.animate().cancel();
            textView.setText(MessageConfig.messageForToday());
            textView.setAlpha(MessageConfig.OVERLAY_REST_ALPHA);
            textView.setTranslationY(0f);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        activeInstance = this;
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        startForeground();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!Settings.canDrawOverlays(this)) {
            Log.w(TAG, "SYSTEM_ALERT_WINDOW is not granted; stopping overlay");
            stopSelf();
            return START_NOT_STICKY;
        }
        if (container == null) addOverlay();
        if (container != null) {
            handler.removeCallbacks(shift);
            handler.postDelayed(shift, MessageConfig.OVERLAY_SHIFT_INTERVAL_MS);
            handler.removeCallbacks(pulse);
            handler.postDelayed(pulse, MessageConfig.PULSE_INTERVAL_MS);
        }
        return START_STICKY;
    }

    private void addOverlay() {
        risePx = MessageView.dp(this, MessageConfig.PULSE_RISE_DP);
        shadowPadPx = MessageView.dp(this, MessageConfig.SHADOW_RADIUS_DP);

        TextView overlay = MessageView.create(this);
        overlay.setAlpha(homeVisible ? 0f : MessageConfig.OVERLAY_REST_ALPHA);

        FrameLayout wrapper = new FrameLayout(this);
        wrapper.setClipChildren(false);
        wrapper.setClipToPadding(false);
        wrapper.setPadding(shadowPadPx, risePx, shadowPadPx, shadowPadPx);
        wrapper.setFocusable(false);
        wrapper.setFocusableInTouchMode(false);
        wrapper.setClickable(false);
        wrapper.setLongClickable(false);
        wrapper.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        wrapper.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        int screenHeight = getResources().getDisplayMetrics().heightPixels;
        baseX = MessageConfig.MESSAGE_POSITION == MessageConfig.Position.BOTTOM_CENTER
                ? 0 : Math.max(0, MessageView.sideMarginPx(this) - shadowPadPx);
        baseY = Math.max(0, MessageView.bottomMarginPx(screenHeight) - shadowPadPx);

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.BOTTOM
                | (MessageConfig.MESSAGE_POSITION == MessageConfig.Position.BOTTOM_CENTER
                ? Gravity.CENTER_HORIZONTAL : Gravity.END);
        lp.x = baseX;
        lp.y = baseY;
        lp.setTitle("daily message");

        try {
            windowManager.addView(wrapper, lp);
        } catch (RuntimeException e) {
            Log.w(TAG, "could not add overlay window", e);
            stopSelf();
            return;
        }
        container = wrapper;
        textView = overlay;
        params = lp;
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (container == null || params == null) return;
        int screenHeight = getResources().getDisplayMetrics().heightPixels;
        baseY = Math.max(0, MessageView.bottomMarginPx(screenHeight) - shadowPadPx);
        params.y = baseY;
        try {
            windowManager.updateViewLayout(container, params);
        } catch (RuntimeException ignored) {
        }
    }

    @Override
    public void onDestroy() {
        if (activeInstance == this) activeInstance = null;
        handler.removeCallbacksAndMessages(null);
        if (textView != null) {
            textView.animate().cancel();
        }
        if (container != null && windowManager != null) {
            try {
                windowManager.removeView(container);
            } catch (RuntimeException ignored) {
            }
        }
        container = null;
        textView = null;
        params = null;
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void startForeground() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.overlay_channel_name),
                    NotificationManager.IMPORTANCE_MIN);
            channel.setShowBadge(false);
            manager.createNotificationChannel(channel);
        }

        Notification notification = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_clean_settings)
                .setContentTitle(getString(R.string.overlay_notification_title))
                .setContentText(getString(R.string.overlay_notification_text))
                .setCategory(Notification.CATEGORY_SERVICE)
                .setOngoing(true)
                .setShowWhen(false)
                .build();

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }
}
