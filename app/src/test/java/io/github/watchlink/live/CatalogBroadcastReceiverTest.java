package io.github.watchlink.live;

import org.junit.Test;
import static org.junit.Assert.*;

public class CatalogBroadcastReceiverTest {
    @Test public void acceptsOnlyUidThatOwnsTheUmsPackage() {
        assertTrue(CatalogBroadcastReceiver.trustedSender(new String[]{"com.oplus.pantanal.ums"}));
        assertTrue(CatalogBroadcastReceiver.trustedSender(new String[]{"com.other.app", "com.oplus.pantanal.ums"}));
        assertFalse(CatalogBroadcastReceiver.trustedSender(new String[]{"com.other.app"}));
        assertFalse(CatalogBroadcastReceiver.trustedSender(new String[]{"com.oplus.pantanal.ums.clone"}));
        assertFalse(CatalogBroadcastReceiver.trustedSender(new String[0]));
        assertFalse(CatalogBroadcastReceiver.trustedSender(null));
    }
}
