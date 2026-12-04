package io.github.watchlink.setup;

import java.util.HashMap;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class SettingsSnapshotTest {
    @Test public void completeReadsAreImmutableAndLeaveMissingKeysForHostFallback() {
        String key = WatchLinkPrefs.KEY_NOTIFY_REMOVAL_SYNC_ENABLED;
        assertNull(SettingsSnapshot.UNKNOWN.toggle(key));
        assertNull(SettingsSnapshot.read(Map.of()).toggle(key));
        var source = new HashMap<String, Object>();
        source.put(key, true);
        source.put(HealthPurificationConfig.RELEASE_MAIN, true);
        var snapshot = SettingsSnapshot.read(source);
        source.clear();
        assertEquals(Boolean.TRUE, snapshot.toggle(key));
        assertTrue(snapshot.purification().releaseMain());
        assertNull(SettingsSnapshot.read(source).toggle(key));
    }

    @Test public void confirmedWritesReplaceOnlyTheirKeysAndNeverAlterAnOlderView() {
        var old = SettingsSnapshot.read(Map.of(WatchLinkPrefs.KEY_TIMER_ENABLED, true,
                WatchLinkPrefs.KEY_NOTIFY_REMOVAL_SYNC_ENABLED, false));
        var next = old.withValues(Map.of(WatchLinkPrefs.KEY_NOTIFY_REMOVAL_SYNC_ENABLED, true,
                HealthPurificationConfig.RELEASE_MAIN, true));
        assertEquals(Boolean.FALSE, old.toggle(WatchLinkPrefs.KEY_NOTIFY_REMOVAL_SYNC_ENABLED));
        assertEquals(Boolean.TRUE, next.toggle(WatchLinkPrefs.KEY_NOTIFY_REMOVAL_SYNC_ENABLED));
        assertEquals(Boolean.TRUE, next.toggle(WatchLinkPrefs.KEY_TIMER_ENABLED));
        assertFalse(old.purification().releaseMain());
        assertTrue(next.purification().releaseMain());
    }

    @Test public void aWriteBeforeTheFirstFullReadDoesNotInventOtherSettings() {
        var partial = SettingsSnapshot.UNKNOWN.withValues(Map.of(WatchLinkPrefs.KEY_TIMER_ENABLED, true));
        assertEquals(Boolean.TRUE, partial.toggle(WatchLinkPrefs.KEY_TIMER_ENABLED));
        assertNull(partial.toggle(WatchLinkPrefs.KEY_NOTIFY_REMOVAL_SYNC_ENABLED));
        var cleared = SettingsSnapshot.read(Map.of());
        assertNull(cleared.toggle(WatchLinkPrefs.KEY_TIMER_ENABLED));
    }
}
