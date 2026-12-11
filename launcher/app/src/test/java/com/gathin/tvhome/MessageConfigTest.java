package com.gathin.tvhome;

import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class MessageConfigTest {

    @Test
    public void messagesNonEmptyAndMessageForTodayValid() {
        assertNotNull(MessageConfig.MESSAGES);
        assertFalse(MessageConfig.MESSAGES.isEmpty());
        String today = MessageConfig.messageForToday();
        assertNotNull(today);
        assertFalse(today.trim().isEmpty());
        assertTrue(MessageConfig.MESSAGES.contains(today));
    }

    @Test
    public void alphaHierarchyMakesPulseStandOutOverRest() {
        assertTrue(MessageConfig.OVERLAY_REST_ALPHA > 0f);
        assertTrue(MessageConfig.OVERLAY_REST_ALPHA < MessageConfig.OVERLAY_PULSE_ALPHA);
        assertTrue(MessageConfig.OVERLAY_PULSE_ALPHA <= 1f);
        assertTrue(MessageConfig.HOME_TEXT_ALPHA > MessageConfig.OVERLAY_REST_ALPHA);
        assertTrue(MessageConfig.HOME_TEXT_ALPHA <= 1f);
    }

    @Test
    public void pulseTimingMatchesTenMinuteReminderWithElevenSecondHold() {
        assertEquals(600_000L, MessageConfig.PULSE_INTERVAL_MS);
        assertEquals(11_000L, MessageConfig.PULSE_HOLD_MS);
        assertTrue(MessageConfig.PULSE_FADE_IN_MS > 0L);
        assertTrue(MessageConfig.PULSE_FADE_OUT_MS > 0L);
    }

    @Test
    public void pulseMotionAndPillGeometryAreConfigured() {
        assertTrue(MessageConfig.PULSE_RISE_DP >= 10f);
        assertTrue(MessageConfig.PULSE_SCALE > 1f);
        assertTrue(MessageConfig.PILL_RADIUS_DP > 0f);
        assertTrue(MessageConfig.PILL_PAD_H_DP > 0f);
        assertTrue(MessageConfig.PILL_PAD_V_DP > 0f);
        assertTrue(((MessageConfig.PILL_COLOR >>> 24) & 0xFF) > 0);
    }
}
