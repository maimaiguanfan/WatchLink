package io.github.watchlink.live;

import io.github.watchlink.setup.WatchLinkPrefs;
import org.junit.Test;
import static org.junit.Assert.*;

public class LiveGateKeyTest {
    private static LiveWindowPayload card(String pkg, String stableKey) {
        return new LiveWindowPayload(LiveWindowPayload.SOURCE_UMS, stableKey, pkg, "标题", "正文",
                "", "", LiveWindowPayload.EVENT_DELIVERY, 30, LiveWindowPayload.OP_UPDATE);
    }

    @Test public void concretePackageUsesLowercasedPkgKey() {
        assertEquals("pkg:com.jingdong.app.mall", LiveGateKey.of(card("com.jingdong.app.mall", "ums:1:default")));
        assertEquals("pkg:com.jd.app.mall", LiveGateKey.of(card("Com.JD.App.Mall", "ums:1:default")));
    }

    @Test public void genericHostPackagesFallBackToStableKey() {
        for (String generic : new String[]{"com.oplus.pantanal.ums", "com.oplus.exsystemservice",
                "com.oplus.sceneservice", "com.oplus.cardservice"}) {
            LiveWindowPayload payload = card(generic, "ums:push:cid:42:abcdef0123456789");
            assertEquals("key:ums:push:cid:42:abcdef0123456789", LiveGateKey.of(payload));
        }
    }

    @Test public void unknownDeliveryRetainsItsSourceSettingWhenCorrelatedAndRetried() {
        var raw = card(LiveWindowPayload.DEFAULT_PACKAGE, "ums:7:unknown");
        var correlated = new LiveDeliverySources().upsert(raw, 1L).get(0);
        assertTrue(correlated.stableKey().startsWith("delivery:"));
        assertEquals(LiveGateKey.of(raw), LiveGateKey.of(correlated));
        var tracker = new LiveWindowTracker();
        var queue = new LiveWindowDelivery();
        queue.offer(tracker.onUpsert(correlated.withObservation(1L), 1L), 1L);
        var scheduled = queue.due(1L).get(0);
        assertEquals(LiveGateKey.prefKeyOf(raw), LiveGateKey.prefKeyOf(scheduled.payload()));
        assertEquals(1, tracker.closeMatching(card -> LiveGateKey.prefKeyOf(raw).equals(LiveGateKey.prefKeyOf(card))).size());
        // UMS may replace a provisional push ID with its real decision key before IPC.
        assertEquals("key:ums:7:real", LiveGateKey.of(raw.withStableKey("ums:7:real")));
    }

    @Test public void selectedSourcesDoNotCloseIndependentCountdownOrGameCards() {
        var timer = io.github.watchlink.timer.TimerCards.close("clock-timer:1")
                .withOperation(LiveWindowPayload.OP_CREATE);
        var game = card("demo.game", "game-fb:ums:9:default");
        var tracker = new LiveWindowTracker();
        tracker.onUpsert(timer, 1L);
        tracker.onUpsert(game, 1L);
        tracker.onUpsert(card("demo.blocked", "ums:9:default"), 1L);
        var closed = tracker.closeMatching(p -> LiveGateKey.prefKeyOf(p) != null);
        assertEquals(1, closed.size());
        assertEquals("demo.blocked", closed.get(0).packageName());
        assertTrue(tracker.isActive(timer.stableKey()));
        assertTrue(tracker.isActive(game.stableKey()));
    }

    @Test public void invalidPackageNormalizesToGenericAndUsesKeyBranch() {
        LiveWindowPayload payload = card("not a package", "ums:7:default");
        assertEquals(LiveWindowPayload.DEFAULT_PACKAGE, payload.packageName());
        assertEquals("key:ums:7:default", LiveGateKey.of(payload));
    }

    @Test public void missingStableKeyOrNullPayloadYieldsNull() {
        assertNull(LiveGateKey.of(null));
        assertNull(LiveGateKey.of(card("com.oplus.pantanal.ums", "   ")));
    }

    @Test public void gateKeyIgnoresOperationAndIsStableAcrossUpdates() {
        LiveWindowPayload create = card("com.taobao.taobao", "ums:536878973:inst").withOperation(LiveWindowPayload.OP_CREATE);
        LiveWindowPayload update = create.withOperation(LiveWindowPayload.OP_UPDATE);
        LiveWindowPayload close = create.withOperation(LiveWindowPayload.OP_CLOSE);
        assertEquals(LiveGateKey.of(create), LiveGateKey.of(update));
        assertEquals(LiveGateKey.of(create), LiveGateKey.of(close));
    }

    @Test public void prefKeyMapsGateKeysIntoSharedPreferenceNamespace() {
        assertEquals("live_gate.v1.pkg.com.jingdong.app.mall",
                LiveGateKey.prefKey("pkg:com.jingdong.app.mall"));
        assertEquals("live_gate.v1.key.ums:push:type:426:ab12",
                LiveGateKey.prefKey("key:ums:push:type:426:ab12"));
        assertNull(LiveGateKey.prefKey(null));
        assertNull(LiveGateKey.prefKey(""));
        assertNull(LiveGateKey.prefKey("pkg:"));
        assertNull(LiveGateKey.prefKey("key:"));
        assertNull(LiveGateKey.prefKey("other:xyz"));
        assertEquals("live_gate.v1.pkg.com.taobao.taobao",
                LiveGateKey.prefKeyOf(card("Com.TaoBao.TaoBao", "ums:1:x")));
        assertEquals("live_gate.v1.key.ums:push:cid:42:abcd",
                LiveGateKey.prefKeyOf(card("com.oplus.pantanal.ums", "ums:push:cid:42:abcd")));
        assertNull(LiveGateKey.prefKeyOf(card("com.oplus.pantanal.ums", " ")));
    }

    @Test public void prefKeyRoundTripsBackToTheSameGateKey() {
        for (String gateKey : new String[]{"pkg:com.jingdong.app.mall", "key:ums:push:type:426:ab12"}) {
            assertEquals(gateKey, LiveGateKey.fromPrefKey(LiveGateKey.prefKey(gateKey)));
        }
        assertEquals("pkg:com.taobao.taobao", LiveGateKey.fromPrefKey("live_gate.v1.pkg.com.taobao.taobao"));
        assertEquals("key:ums:1:default", LiveGateKey.fromPrefKey("live_gate.v1.key.ums:1:default"));
        assertNull(LiveGateKey.fromPrefKey(null));
        assertNull(LiveGateKey.fromPrefKey(WatchLinkPrefs.LIVE_GATE_DEFAULT_KEY));
        assertNull(LiveGateKey.fromPrefKey("live_gate.v1.pkg."));
        assertNull(LiveGateKey.fromPrefKey("live_gate.v1.key."));
        assertNull(LiveGateKey.fromPrefKey("live_catalog_snapshot_v1"));
    }
}
