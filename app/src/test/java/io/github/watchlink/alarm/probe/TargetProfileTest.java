package io.github.watchlink.alarm.probe;

import org.junit.Test;
import static org.junit.Assert.*;

public class TargetProfileTest {
    @Test public void authenticatesExactScopedPackageAndCurrentInstalledUid() {
        for (TargetProfile profile : TargetProfile.values()) {
            assertTrue(profile.matchesIdentity(profile.packageName, 42, 42));
            assertTrue(profile.matchesIdentity(profile.packageName, 51, 51));
            assertFalse(profile.matchesIdentity(profile.packageName, 51, 42));
            assertFalse(profile.matchesIdentity(profile.packageName, 42, 51));
            assertFalse(profile.matchesIdentity(profile.packageName, -1, -1));
            assertFalse(profile.matchesIdentity("other.app", 42, 42));
            assertFalse(profile.matchesIdentity(profile.packageName + ".clone", 42, 42));
            assertFalse(profile.matchesIdentity(null, 42, 42));
        }
    }

    @Test public void unknownSenderHasNoTargetProfile() {
        assertNull(TargetProfile.fromPackage(null));
        assertNull(TargetProfile.fromPackage("com.android.systemui"));
        assertNull(TargetProfile.fromPackage("com.huawei.health.evil"));
    }

    @Test public void remindersUseOnlyClockMainCalendarMainAndHealthPhoneService() {
        TargetProfile clock = TargetProfile.CLOCK;
        TargetProfile calendar = TargetProfile.CALENDAR;
        TargetProfile health = TargetProfile.HEALTH;
        TargetProfile wireless = TargetProfile.WIRELESS_SETTINGS;
        TargetProfile ums = TargetProfile.UMS;
        TargetProfile myDevices = TargetProfile.MY_DEVICES;
        assertTrue(clock.isAlertSource());
        assertTrue(calendar.isAlertSource());
        assertFalse(health.isAlertSource());
        assertFalse(wireless.isAlertSource());
        assertFalse(ums.isAlertSource());
        assertFalse(myDevices.isAlertSource());
        assertTrue(clock.isReminderProcess(clock.packageName));
        assertTrue(calendar.isReminderProcess(calendar.packageName));
        assertFalse(calendar.isReminderProcess(calendar.packageName + ":hlog"));
        assertTrue(wireless.isReminderProcess(wireless.packageName));
        assertFalse(wireless.isReminderProcess(wireless.packageName + ":tzupdate"));
        assertTrue(ums.isReminderProcess(ums.packageName));
        assertFalse(ums.isReminderProcess(ums.packageName + ":remote"));
        assertTrue(myDevices.isReminderProcess(myDevices.packageName));
        assertFalse(myDevices.isReminderProcess(myDevices.packageName + ":remote"));
        assertTrue(health.isReminderProcess(health.packageName + ":PhoneService"));
        assertTrue(health.isHealthDaemonProcess(health.packageName + ":DaemonService"));
        assertFalse(health.isHealthDaemonProcess(health.packageName + ":PhoneService"));
        assertFalse(ums.isHealthDaemonProcess(ums.packageName + ":DaemonService"));
        assertFalse(health.isReminderProcess(health.packageName));
        assertFalse(clock.isReminderProcess(clock.packageName + ":PhoneService"));
        assertFalse(health.isReminderProcess(clock.packageName + ":PhoneService"));
        assertFalse(health.isReminderProcess(health.packageName + ":PhoneServiceHelper"));
        assertFalse(clock.isReminderProcess(null));
    }
}
