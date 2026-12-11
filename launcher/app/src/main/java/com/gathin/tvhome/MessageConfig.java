package com.gathin.tvhome;

import java.time.LocalDate;
import java.util.Collections;
import java.util.List;

/**
 * Everything tunable about the quiet daily message: the words, where it sits, and how it looks.
 * The overlay service reads the same file so the two copies can never drift apart.
 */
final class MessageConfig {

    /** The message shown today. Add another line here and the day-of-year picker will alternate them. */
    static final List<String> MESSAGES = Collections.singletonList("you are what you consume");

    /** Where the message sits on screen. */
    enum Position { BOTTOM_CENTER, BOTTOM_RIGHT }

    static final Position MESSAGE_POSITION = Position.BOTTOM_CENTER;

    static final float TEXT_SIZE_SP = 15f;
    static final float LETTER_SPACING_EM = 0.08f;
    static final float HOME_TEXT_ALPHA = 0.60f;
    static final float OVERLAY_REST_ALPHA = 0.14f;
    static final float OVERLAY_PULSE_ALPHA = 0.92f;
    static final float SHADOW_DX_DP = 0f;
    static final float SHADOW_DY_DP = 1f;
    static final float SHADOW_RADIUS_DP = 5f;
    static final float SHADOW_ALPHA = 0.85f;

    /** Translucent dark pill drawn behind the text only while pulsing over other apps. */
    static final int PILL_COLOR = 0x99000000;
    static final float PILL_RADIUS_DP = 16f;
    static final float PILL_PAD_H_DP = 14f;
    static final float PILL_PAD_V_DP = 5f;

    /** Bottom margin as a fraction of the screen height (~2.7 mm on a 55-inch 16:9 TV). */
    static final float BOTTOM_MARGIN_FRACTION = 0.004f;
    /** Only used if MESSAGE_POSITION is BOTTOM_RIGHT. */
    static final float SIDE_MARGIN_DP = 72f;

    /** Periodic reminder pulse over other apps. */
    static final long PULSE_INTERVAL_MS = 10 * 60 * 1000L;
    static final long PULSE_FADE_IN_MS = 650L;
    static final long PULSE_HOLD_MS = 11000L;
    static final long PULSE_FADE_OUT_MS = 1200L;
    static final float PULSE_RISE_DP = 12f;
    static final float PULSE_SCALE = 1.06f;

    /** The overlay gets a slow, almost invisible drift so it never sits on exact pixels. */
    static final long OVERLAY_SHIFT_INTERVAL_MS = 5 * 60 * 1000L;
    static final int OVERLAY_SHIFT_MAX_PX = 2;

    static String messageForToday() {
        return MESSAGES.get(LocalDate.now().getDayOfYear() % MESSAGES.size());
    }

    private MessageConfig() {
    }
}
