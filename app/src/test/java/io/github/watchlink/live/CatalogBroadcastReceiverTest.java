package io.github.watchlink.live;

import io.github.watchlink.alarm.probe.TargetProfile;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public class CatalogBroadcastReceiverTest {
    @Test public void requiresBothSenderPackageAndInstalledUid() {
        TargetProfile ums = TargetProfile.UMS;
        assertTrue(ums.matchesIdentity(ums.packageName, 10200, 10200));
        assertFalse(ums.matchesIdentity("com.other.app", 10200, 10200));
        assertFalse(ums.matchesIdentity(ums.packageName, 10199, 10200));
        assertFalse(ums.matchesIdentity(null, -1, 10200));
    }

    @Test public void dropsUnsolicitedOrStaleCatalogReplies() {
        String token = UUID.randomUUID().toString();
        assertTrue(CatalogBroadcastReceiver.matches(token, token));
        assertFalse(CatalogBroadcastReceiver.matches(token, UUID.randomUUID().toString()));
        assertFalse(CatalogBroadcastReceiver.matches(null, token));
        assertFalse(CatalogBroadcastReceiver.matches(null, null));
        assertFalse(CatalogBroadcastReceiver.matches("", ""));
    }

    @Test public void enforcesVersionAndUtf8ByteLimitBeforeDelivery() {
        String empty = CatalogSnapshot.encode(null, null, null);
        assertTrue(CatalogTransport.validSnapshot(empty));
        assertFalse(CatalogTransport.validSnapshot(empty.replace("\"v\":1", "\"v\":2")));
        assertFalse(CatalogTransport.validSnapshot(empty.substring(0, empty.length() - 1)));
        String large = empty.replace("[]", "[\"" + "字".repeat(22000) + "\"]");
        assertTrue(large.length() < CatalogSnapshot.MAX_BYTES);
        assertFalse(CatalogTransport.validSnapshot(large));
    }
}
