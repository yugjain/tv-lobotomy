package com.gathin.tvhome;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.TimeInterpolator;
import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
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
 * At rest over apps it stays as a quiet bare-text whisper and pulses every 10 minutes
 * inside a translucent dark pill so it remains legible over bright HDR video.
 */
public class OverlayService extends Service {

    private static final String TAG = "MessageOverlay";
    private static final String CHANNEL_ID = "message_overlay";
    private static final int NOTIFICATION_ID = 41;
    static final String ACTION_TEST_PULSE = "com.gathin.tvhome.ACTION_TEST_PULSE";

    private static volatile boolean homeVisible;
    private static volatile OverlayService activeInstance;

    private WindowManager windowManager;
    private FrameLayout container;
    private TextView textView;
    private GradientDrawable pillDrawable;
    private Typeface regularTypeface;
    private Typeface mediumTypeface;
    private ValueAnimator pillAnimator;
    private WindowManager.LayoutParams params;
    private int baseX;
    private int baseY;
    private int risePx;
    private int bottomOffsetPx;
    private boolean pulseScheduled;
    private long nextPulseAt;
    private int pulseGeneration;
    private boolean receiverRegistered;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Random random = new Random();
    private final TimeInterpolator fadeInInterpolator = new DecelerateInterpolator();
    private final TimeInterpolator fadeOutInterpolator = new AccelerateDecelerateInterpolator();

    private final BroadcastReceiver eventReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            String action = intent.getAction();
            if (ACTION_TEST_PULSE.equals(action)) {
                if (!Settings.canDrawOverlays(OverlayService.this)) {
                    stopSelf();
                    return;
                }
                ensureOverlayAdded();
                if (container != null) {
                    runPulse(true);
                }
            } else if (Intent.ACTION_SCREEN_ON.equals(action)) {
                onScreenOn();
            }
        }
    };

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
            final int gen = pulseGeneration;
            float restAlpha = homeVisible ? 0f : MessageConfig.OVERLAY_REST_ALPHA;
            textView.animate()
                    .alpha(restAlpha)
                    .translationY(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(MessageConfig.PULSE_FADE_OUT_MS)
                    .setInterpolator(fadeOutInterpolator)
                    .withEndAction(() -> {
                        if (pulseGeneration != gen || textView == null) return;
                        if (regularTypeface != null) {
                            textView.setTypeface(regularTypeface);
                        }
                        if (pillDrawable != null) {
                            pillDrawable.setAlpha(0);
                        }
                    })
                    .start();
            animatePillAlpha(0, MessageConfig.PULSE_FADE_OUT_MS, fadeOutInterpolator);
        }
    };

    private final Runnable pulse = new Runnable() {
        @Override
        public void run() {
            pulseScheduled = false;
            nextPulseAt = 0L;
            if (textView == null) return;
            if (!Settings.canDrawOverlays(OverlayService.this)) {
                stopSelf();
                return;
            }
            if (homeVisible) return;

            scheduleNextPulse(MessageConfig.PULSE_INTERVAL_MS);
            runPulse(false);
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
            instance.handler.post(() -> instance.applyHomeVisibility(visible));
        }
    }

    private void applyHomeVisibility(boolean visible) {
        if (visible != homeVisible) {
            return;
        }
        if (visible) {
            hideImmediately();
        } else {
            showResting();
            scheduleNextPulse(MessageConfig.PULSE_INTERVAL_MS);
        }
    }

    private void scheduleNextPulse(long delayMs) {
        long clamped = Math.max(0L, delayMs);
        handler.removeCallbacks(pulse);
        pulseScheduled = true;
        nextPulseAt = SystemClock.elapsedRealtime() + clamped;
        handler.postDelayed(pulse, clamped);
    }

    private void cancelScheduledPulse() {
        handler.removeCallbacks(pulse);
        pulseScheduled = false;
        nextPulseAt = 0L;
    }

    private void onScreenOn() {
        if (homeVisible || container == null) return;
        if (!Settings.canDrawOverlays(this)) {
            stopSelf();
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (!pulseScheduled || nextPulseAt <= 0L) {
            scheduleNextPulse(MessageConfig.PULSE_INTERVAL_MS);
        } else if (now >= nextPulseAt) {
            scheduleNextPulse(MessageConfig.PULSE_INTERVAL_MS);
            runPulse(false);
        } else {
            scheduleNextPulse(nextPulseAt - now);
        }
    }

    private void runPulse(boolean isTest) {
        if (textView == null) return;
        if (!isTest && homeVisible) return;
        if (!Settings.canDrawOverlays(this)) {
            stopSelf();
            return;
        }

        Log.i(TAG, "pulse start (test=" + isTest + ")");
        pulseGeneration++;
        handler.removeCallbacks(fadeOut);
        cancelPillAnimator();
        textView.animate().cancel();

        textView.setText(MessageConfig.messageForToday());
        if (mediumTypeface != null) {
            textView.setTypeface(mediumTypeface);
        }
        textView.setAlpha(homeVisible ? 0f : MessageConfig.OVERLAY_REST_ALPHA);
        textView.setTranslationY(0f);
        textView.setScaleX(1f);
        textView.setScaleY(1f);
        if (pillDrawable != null) {
            pillDrawable.setAlpha(0);
        }

        textView.animate()
                .alpha(MessageConfig.OVERLAY_PULSE_ALPHA)
                .translationY(-risePx)
                .scaleX(MessageConfig.PULSE_SCALE)
                .scaleY(MessageConfig.PULSE_SCALE)
                .setDuration(MessageConfig.PULSE_FADE_IN_MS)
                .setInterpolator(fadeInInterpolator)
                .start();
        animatePillAlpha(255, MessageConfig.PULSE_FADE_IN_MS, fadeInInterpolator);
        handler.postDelayed(fadeOut, MessageConfig.PULSE_FADE_IN_MS + MessageConfig.PULSE_HOLD_MS);
    }

    private void cancelPillAnimator() {
        if (pillAnimator != null) {
            pillAnimator.cancel();
            pillAnimator = null;
        }
    }

    private void animatePillAlpha(int targetAlpha, long durationMs, TimeInterpolator interpolator) {
        cancelPillAnimator();
        if (pillDrawable == null) return;
        int startAlpha = pillDrawable.getAlpha();
        if (startAlpha == targetAlpha) return;
        ValueAnimator anim = ValueAnimator.ofInt(startAlpha, targetAlpha);
        anim.setDuration(durationMs);
        anim.setInterpolator(interpolator);
        anim.addUpdateListener(a -> {
            if (pillDrawable != null) {
                pillDrawable.setAlpha((Integer) a.getAnimatedValue());
            }
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (pillAnimator == animation) {
                    pillAnimator = null;
                }
            }
        });
        pillAnimator = anim;
        anim.start();
    }

    private void hideImmediately() {
        pulseGeneration++;
        cancelScheduledPulse();
        handler.removeCallbacks(fadeOut);
        cancelPillAnimator();
        if (textView != null) {
            textView.animate().cancel();
            textView.setAlpha(0f);
            textView.setTranslationY(0f);
            textView.setScaleX(1f);
            textView.setScaleY(1f);
            if (regularTypeface != null) {
                textView.setTypeface(regularTypeface);
            }
        }
        if (pillDrawable != null) {
            pillDrawable.setAlpha(0);
        }
    }

    private void showResting() {
        pulseGeneration++;
        handler.removeCallbacks(fadeOut);
        cancelPillAnimator();
        if (textView != null) {
            textView.animate().cancel();
            textView.setText(MessageConfig.messageForToday());
            if (regularTypeface != null) {
                textView.setTypeface(regularTypeface);
            }
            textView.setAlpha(MessageConfig.OVERLAY_REST_ALPHA);
            textView.setTranslationY(0f);
            textView.setScaleX(1f);
            textView.setScaleY(1f);
        }
        if (pillDrawable != null) {
            pillDrawable.setAlpha(0);
        }
    }

    private void ensureOverlayAdded() {
        if (container != null) return;
        addOverlay();
        if (container != null) {
            handler.removeCallbacks(shift);
            handler.postDelayed(shift, MessageConfig.OVERLAY_SHIFT_INTERVAL_MS);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        activeInstance = this;
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        startForeground();

        registerEventReceiver();
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private void registerEventReceiver() {
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(ACTION_TEST_PULSE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(eventReceiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(eventReceiver, filter);
        }
        receiverRegistered = true;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!Settings.canDrawOverlays(this)) {
            Log.w(TAG, "SYSTEM_ALERT_WINDOW is not granted; stopping overlay");
            stopSelf();
            return START_NOT_STICKY;
        }
        ensureOverlayAdded();
        if (container != null) {
            if (!homeVisible && !pulseScheduled) {
                scheduleNextPulse(MessageConfig.PULSE_INTERVAL_MS);
            }
            if (intent != null && ACTION_TEST_PULSE.equals(intent.getAction())) {
                runPulse(true);
            }
        }
        return START_STICKY;
    }

    private void addOverlay() {
        risePx = MessageView.dp(this, MessageConfig.PULSE_RISE_DP);
        int shadowPadPx = MessageView.dp(this, MessageConfig.SHADOW_RADIUS_DP);
        int shadowDyPx = MessageView.dp(this, MessageConfig.SHADOW_DY_DP);
        int pillPadH = MessageView.dp(this, MessageConfig.PILL_PAD_H_DP);
        int pillPadV = MessageView.dp(this, MessageConfig.PILL_PAD_V_DP);
        int sidePadPx = shadowPadPx + MessageView.dp(this, 16f);
        int topPadPx = risePx + shadowPadPx + MessageView.dp(this, 4f);
        int bottomPadPx = Math.max(
                MessageView.dp(this, 3f),
                shadowPadPx + shadowDyPx - pillPadV + MessageView.dp(this, 2f));
        int sideOffsetPx = sidePadPx + pillPadH;
        bottomOffsetPx = bottomPadPx + pillPadV;

        regularTypeface = MessageView.regularTypeface(this);
        mediumTypeface = MessageView.mediumTypeface(this);
        GradientDrawable pill = MessageView.createPulsePill(this);

        TextView overlay = MessageView.create(this);
        overlay.setTypeface(regularTypeface);
        overlay.setBackground(pill);
        overlay.setPadding(pillPadH, pillPadV, pillPadH, pillPadV);
        overlay.setAlpha(homeVisible ? 0f : MessageConfig.OVERLAY_REST_ALPHA);

        FrameLayout wrapper = new FrameLayout(this);
        wrapper.setClipChildren(false);
        wrapper.setClipToPadding(false);
        wrapper.setPadding(sidePadPx, topPadPx, sidePadPx, bottomPadPx);
        wrapper.setFocusable(false);
        wrapper.setFocusableInTouchMode(false);
        wrapper.setClickable(false);
        wrapper.setLongClickable(false);
        wrapper.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        FrameLayout.LayoutParams textLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        textLp.gravity = Gravity.BOTTOM
                | (MessageConfig.MESSAGE_POSITION == MessageConfig.Position.BOTTOM_CENTER
                ? Gravity.CENTER_HORIZONTAL : Gravity.END);
        wrapper.addView(overlay, textLp);

        int screenHeight = getResources().getDisplayMetrics().heightPixels;
        baseX = MessageConfig.MESSAGE_POSITION == MessageConfig.Position.BOTTOM_CENTER
                ? 0 : Math.max(0, MessageView.sideMarginPx(this) - sideOffsetPx);
        baseY = Math.max(0, MessageView.bottomMarginPx(screenHeight) - bottomOffsetPx);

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
        pillDrawable = pill;
        params = lp;
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (container == null || params == null) return;
        int screenHeight = getResources().getDisplayMetrics().heightPixels;
        baseY = Math.max(0, MessageView.bottomMarginPx(screenHeight) - bottomOffsetPx);
        params.y = baseY;
        try {
            windowManager.updateViewLayout(container, params);
        } catch (RuntimeException ignored) {
        }
    }

    @Override
    public void onDestroy() {
        if (activeInstance == this) activeInstance = null;
        pulseGeneration++;
        pulseScheduled = false;
        nextPulseAt = 0L;
        if (receiverRegistered) {
            receiverRegistered = false;
            try {
                unregisterReceiver(eventReceiver);
            } catch (IllegalArgumentException ignored) {
            }
        }
        handler.removeCallbacksAndMessages(null);
        cancelPillAnimator();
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
        pillDrawable = null;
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
