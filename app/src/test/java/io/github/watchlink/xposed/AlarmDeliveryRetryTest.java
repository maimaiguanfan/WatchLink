package io.github.watchlink.xposed;

import io.github.watchlink.alarm.probe.TargetProfile;
import io.github.watchlink.validation.HuaweiReminderService;
import org.junit.Test;
import static io.github.watchlink.xposed.AlarmDeliveryRetry.Step.*;
import static org.junit.Assert.*;

public class AlarmDeliveryRetryTest {
    @Test public void healthCanRecoverAfterOldTenSecondDeadlineWithoutRenewingEvent() {
        AlarmDeliveryRetry retry = new AlarmDeliveryRetry(1000, 500);
        int sends = 0;
        for (long offset = 0; offset < 15000; offset += 1000) {
            if (retry.poll(1000 + offset, 500 + offset) == SEND) sends++;
        }
        assertEquals(8, sends);
        assertEquals(EXPIRED, retry.poll(16000, 15500));
        assertEquals(EXPIRED, retry.poll(18000, 17500));
    }

    @Test public void healthReadyBurstIsThrottledAndConfirmedDeliveryStopsRetries() {
        AlarmDeliveryRetry retry = new AlarmDeliveryRetry(1000, 500);
        assertEquals(SEND, retry.poll(1000, 500));
        assertEquals(WAIT, retry.poll(1001, 501));
        assertEquals(SEND, retry.poll(3000, 2500));
        retry.confirmed();
        assertEquals(COMPLETE, retry.poll(5000, 4500));
    }

    @Test public void neitherClockCanMoveOutsideOriginalFreshnessWindow() {
        assertEquals(EXPIRED, new AlarmDeliveryRetry(1000, 500).poll(999, 500));
        assertEquals(EXPIRED, new AlarmDeliveryRetry(1000, 500).poll(1000, 499));
        assertEquals(EXPIRED, new AlarmDeliveryRetry(1000, 500).poll(16000, 501));
        assertEquals(EXPIRED, new AlarmDeliveryRetry(1000, 500).poll(1001, 15500));
    }

    @Test public void acceptedServiceIsQueriedWithoutRedispatchAndStillHasDeliveryDeadline() {
        AlarmDeliveryRetry retry = new AlarmDeliveryRetry(1000, 500);
        DailyAlarmObservation health = new DailyAlarmObservation();
        String identifier = HuaweiReminderService.dailyIdentifier("ring", 7, 1);
        assertEquals(SEND, retry.poll(1000, 500));
        assertEquals("READY", health.arm("ring", 7, 1000, 500, "watch", identifier, 1000, 500, true));
        health.dispatched("ring", 7, "SENT");
        assertFalse(health.releaseUndispatched("ring", 7));
        assertEquals("SENT", health.deliveryStatus(TargetProfile.CLOCK, "ring", 7,
                1000, 500, identifier, 3000, 2500));
        assertNull(health.arm("ring", 7, 1000, 500, "watch", identifier, 3000, 2500, true));
        assertEquals(SEND, retry.poll(3000, 2500));
        health.serviceReceived(7, identifier, 3001, 2501);
        assertEquals("SERVICE_RECEIVED", health.deliveryStatus(TargetProfile.CLOCK, "ring", 7,
                1000, 500, identifier, 5000, 4500));
        assertEquals(EXPIRED, retry.poll(16000, 15500));
    }
}
