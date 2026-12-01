package io.github.watchlink.live;

import org.junit.Test;
import static org.junit.Assert.*;

public class LiveIconRequestsTest {
    @Test public void deduplicatesPendingAndTriggeredButRetriesFailuresWithBoundedBackoff() {
        var requests = new LiveIconRequests();
        assertTrue(requests.begin("a", 0)); assertFalse(requests.begin("a", 1));
        requests.complete("a", false, 2);
        assertFalse(requests.begin("a", 30_001)); assertTrue(requests.begin("a", 30_002));
        requests.complete("a", false, 30_002);
        assertTrue(requests.begin("a", 60_002)); requests.complete("a", false, 60_002);
        assertFalse(requests.begin("a", 100_000));
        requests.clear(); assertTrue(requests.begin("a", 100_001));
        requests.complete("a", true, 100_001); assertFalse(requests.begin("a", 200_000));
    }
    @Test public void doesNotEvictTriggeredPackagesAndRetriggerAtCapacity() {
        var requests = new LiveIconRequests();
        for (int i = 0; i < LiveIconRequests.CAPACITY; i++) {
            assertTrue(requests.begin("p" + i, 0)); requests.complete("p" + i, true, 1);
        }
        assertFalse(requests.begin("overflow", 2)); assertFalse(requests.begin("p0", 3));
        requests.clear(); assertTrue(requests.begin("overflow", 4));
    }
}
